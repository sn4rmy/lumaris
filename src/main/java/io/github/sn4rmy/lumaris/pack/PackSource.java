package io.github.sn4rmy.lumaris.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/** Read access to the text files of a pack, stored as a folder or a zip. Files are read when asked for; a zip is not kept open. */
public abstract class PackSource {
	/** Far more than a shader needs; keeps a file that unpacks to gigabytes from filling the memory. */
	private static final int MAX_FILE_BYTES = 4 << 20;
	private static final int MAX_ZIP_ENTRIES = 10_000;
	/** What packs for OptiFine and Iris have in {@code shaders}, and packs for Lumaris do not. */
	private static final Pattern OPTIFINE = Pattern.compile("([^/]+/)?shaders/([^/]+\\.(properties|[vfgc]sh)|world-?\\d+/.*)");

	private final String id;

	protected PackSource(String id) {
		this.id = id;
	}

	public String id() {
		return this.id;
	}

	/** Reads a text file. {@code path} is relative to the pack root and uses '/'. */
	public String read(String path) throws PackError {
		String normalized = normalize(path);
		byte[] bytes;
		try {
			bytes = contains(normalized) ? readBytes(normalized, MAX_FILE_BYTES + 1) : null;
		} catch (IOException e) {
			throw new PackError(normalized, "cannot read file: " + e.getMessage());
		}
		if (bytes == null) {
			throw new PackError(null, "file not found in pack: '" + normalized + "'");
		}
		if (bytes.length > MAX_FILE_BYTES) {
			throw new PackError(normalized, "file is larger than " + (MAX_FILE_BYTES >> 20) + " MB");
		}
		String text = new String(bytes, StandardCharsets.UTF_8);
		// some Windows editors start a file with a byte order mark
		return text.startsWith("\uFEFF") ? text.substring(1) : text;
	}

	/** Reads a binary file (a texture) of at most {@code limit} bytes. */
	public byte[] readBinary(String path, int limit) throws PackError {
		String normalized = normalize(path);
		byte[] bytes;
		try {
			bytes = contains(normalized) ? readBytes(normalized, limit + 1) : null;
		} catch (IOException e) {
			throw new PackError(normalized, "cannot read file: " + e.getMessage());
		}
		if (bytes == null) {
			throw new PackError(null, "file not found in pack: '" + normalized + "'");
		}
		if (bytes.length > limit) {
			throw new PackError(normalized, "file is larger than " + (limit >> 20) + " MB");
		}
		return bytes;
	}

	public boolean exists(String path) {
		try {
			return contains(normalize(path));
		} catch (PackError e) {
			return false;
		}
	}

	protected abstract boolean contains(String normalizedPath) throws PackError;

	/** Whether this is a pack for OptiFine or Iris, by itself or in a folder of its own. */
	boolean isForOptiFine() {
		return false;
	}

	/** At most {@code limit} bytes of a file that {@link #contains} found; null if it is gone since. */
	protected abstract byte @Nullable [] readBytes(String normalizedPath, int limit) throws IOException;

	/** Rejects absolute paths, paths that leave the pack and names that do not work on every system, so that a pack behaves the same everywhere. */
	public static String normalize(String path) throws PackError {
		String p = path.replace('\\', '/');
		if (p.startsWith("/") || p.contains(":")) {
			throw new PackError(null, "path must be relative to the pack root: " + path);
		}
		StringBuilder out = new StringBuilder();
		for (String part : p.split("/")) {
			if (part.isEmpty() || part.equals(".")) {
				continue;
			}
			if (part.equals("..")) {
				throw new PackError(null, "path may not contain '..': " + path);
			}
			if (!part.equals(part.strip())) {
				throw new PackError(null, "path has a space at the start or end of a name: '" + path + "'");
			}
			if (part.chars().anyMatch(c -> c < ' ' || "<>\"|?*".indexOf(c) >= 0)) {
				throw new PackError(null, "path may not contain any of < > \" | ? * : '" + path + "'");
			}
			if (!out.isEmpty()) {
				out.append('/');
			}
			out.append(part);
		}
		if (out.isEmpty()) {
			throw new PackError(null, "empty path");
		}
		return out.toString();
	}

	public static PackSource open(Path location) throws PackError {
		String name = location.getFileName().toString();
		if (Files.isDirectory(location)) {
			return new Folder(name, packRoot(location));
		}
		String zipId = zipId(name);
		if (zipId != null && Files.isRegularFile(location)) {
			return Zip.load(zipId, location);
		}
		throw new PackError(null, "not a pack folder or zip: " + location);
	}

	/** The pack id of a zip with this file name, or null if it is not a zip. */
	static @Nullable String zipId(String fileName) {
		return fileName.toLowerCase(Locale.ROOT).endsWith(".zip") ? fileName.substring(0, fileName.length() - 4) : null;
	}

	/** Packs for OptiFine and Iris too: the list says that they do not run, or the player would look for them. */
	static boolean isPackFolder(Path folder) {
		return Files.isRegularFile(packRoot(folder).resolve(PackParser.PACK_JSON)) || hasOptiFineShaders(folder);
	}

	private static boolean hasOptiFineShaders(Path folder) {
		List<Path> places = new ArrayList<>(children(folder));
		places.addFirst(folder);
		return places.stream().flatMap(place -> children(place.resolve("shaders")).stream())
			.anyMatch(child -> OPTIFINE.matcher("shaders/" + child.getFileName() + (Files.isDirectory(child) ? "/" : "")).matches());
	}

	/** What is directly in a folder; nothing if it is none or cannot be read. */
	private static List<Path> children(Path folder) {
		if (!Files.isDirectory(folder)) {
			return List.of();
		}
		try (Stream<Path> children = Files.list(folder)) {
			return children.toList();
		} catch (IOException | UncheckedIOException e) {
			return List.of();
		}
	}

	/**
	 * Where the pack.json of a pack folder is: in the folder, or in the only folder directly inside that has one. "Download ZIP" on GitHub
	 * puts everything into such a folder, and unpacking a zip often adds one.
	 */
	private static Path packRoot(Path folder) {
		if (Files.isRegularFile(folder.resolve(PackParser.PACK_JSON))) {
			return folder;
		}
		List<Path> inner = children(folder).stream().filter(child -> Files.isRegularFile(child.resolve(PackParser.PACK_JSON))).toList();
		return inner.size() == 1 ? inner.getFirst() : folder;
	}

	/** The same for a zip: its files by their path from the pack root. */
	private static Map<String, String> packRoot(Map<String, String> names) {
		if (names.containsKey(PackParser.PACK_JSON)) {
			return names;
		}
		List<String> inner = names.keySet().stream().filter(name -> name.indexOf('/') > 0 && name.substring(name.indexOf('/') + 1).equals(PackParser.PACK_JSON)).toList();
		if (inner.size() != 1) {
			return names;
		}
		String prefix = inner.getFirst().substring(0, inner.getFirst().indexOf('/') + 1);
		Map<String, String> inside = new HashMap<>();
		names.forEach((name, entry) -> {
			if (name.startsWith(prefix)) {
				inside.put(name.substring(prefix.length()), entry);
			}
		});
		return inside;
	}

	private static final class Folder extends PackSource {
		private final Path root;

		Folder(String id, Path root) {
			super(id);
			this.root = root;
		}

		@Override
		protected boolean contains(String normalizedPath) throws PackError {
			try {
				return Files.isRegularFile(this.root.resolve(normalizedPath));
			} catch (InvalidPathException e) {
				throw new PackError(null, "invalid path: " + e.getMessage());
			}
		}

		@Override
		boolean isForOptiFine() {
			return hasOptiFineShaders(this.root);
		}

		@Override
		protected byte[] readBytes(String normalizedPath, int limit) throws IOException {
			try (InputStream in = Files.newInputStream(this.root.resolve(normalizedPath))) {
				return in.readNBytes(limit);
			}
		}
	}

	private static final class Zip extends PackSource {
		private final Path file;
		private final Charset charset;
		/** Path from the pack root with '/' to the entry's own name: some tools write '\\'. */
		private final Map<String, String> entries;

		private Zip(String id, Path file, Charset charset, Map<String, String> entries) {
			super(id);
			this.file = file;
			this.charset = charset;
			this.entries = entries;
		}

		static Zip load(String id, Path path) throws PackError {
			try {
				return load(id, path, StandardCharsets.UTF_8);
			} catch (IOException e) {
				try {
					// Windows writes names in its old code page without saying so: this reads Latin names right and the rest somehow
					return load(id, path, StandardCharsets.ISO_8859_1);
				} catch (IOException ignored) {
					throw new PackError(path.getFileName().toString(), "cannot read zip: " + e.getMessage());
				}
			}
		}

		private static Zip load(String id, Path path, Charset charset) throws IOException, PackError {
			Map<String, String> names = new HashMap<>();
			try (ZipFile zip = new ZipFile(path.toFile(), charset)) {
				if (zip.size() > MAX_ZIP_ENTRIES) {
					throw new PackError(path.getFileName().toString(), "zip has more than " + MAX_ZIP_ENTRIES + " files");
				}
				var entries = zip.entries();
				while (entries.hasMoreElements()) {
					ZipEntry entry = entries.nextElement();
					if (!entry.isDirectory()) {
						names.put(entry.getName().replace('\\', '/'), entry.getName());
					}
				}
			}
			return new Zip(id, path, charset, packRoot(names));
		}

		@Override
		protected boolean contains(String normalizedPath) {
			return this.entries.containsKey(normalizedPath);
		}

		@Override
		boolean isForOptiFine() {
			return this.entries.keySet().stream().anyMatch(name -> OPTIFINE.matcher(name).matches());
		}

		@Override
		protected byte @Nullable [] readBytes(String normalizedPath, int limit) throws IOException {
			try (ZipFile zip = new ZipFile(this.file.toFile(), this.charset)) {
				ZipEntry entry = zip.getEntry(this.entries.get(normalizedPath));
				if (entry == null) {
					return null;
				}
				try (InputStream in = zip.getInputStream(entry)) {
					return in.readNBytes(limit);
				}
			}
		}
	}
}
