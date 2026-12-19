package io.github.sn4rmy.lumaris.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/** Read access to the text files of a pack, stored as a folder or a zip. Files are read when asked for; a zip is not kept open. */
public abstract class PackSource {
	/** Far more than a shader needs; keeps a file that unpacks to gigabytes from filling the memory. */
	private static final int MAX_FILE_BYTES = 4 << 20;
	private static final int MAX_ZIP_ENTRIES = 10_000;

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
		return new String(bytes, StandardCharsets.UTF_8);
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
			return new Folder(name, location);
		}
		if (name.endsWith(".zip") && Files.isRegularFile(location)) {
			return Zip.load(name.substring(0, name.length() - 4), location);
		}
		throw new PackError(null, "not a pack folder or zip: " + location);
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
		protected byte[] readBytes(String normalizedPath, int limit) throws IOException {
			try (InputStream in = Files.newInputStream(this.root.resolve(normalizedPath))) {
				return in.readNBytes(limit);
			}
		}
	}

	private static final class Zip extends PackSource {
		private final Path file;
		/** Path with '/' to the entry's own name: some tools write '\\'. */
		private final Map<String, String> entries;

		private Zip(String id, Path file, Map<String, String> entries) {
			super(id);
			this.file = file;
			this.entries = entries;
		}

		static Zip load(String id, Path path) throws PackError {
			Map<String, String> names = new HashMap<>();
			try (ZipFile zip = new ZipFile(path.toFile())) {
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
			} catch (IOException e) {
				throw new PackError(path.getFileName().toString(), "cannot read zip: " + e.getMessage());
			}
			return new Zip(id, path, names);
		}

		@Override
		protected boolean contains(String normalizedPath) {
			return this.entries.containsKey(normalizedPath);
		}

		@Override
		protected byte @Nullable [] readBytes(String normalizedPath, int limit) throws IOException {
			try (ZipFile zip = new ZipFile(this.file.toFile())) {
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
