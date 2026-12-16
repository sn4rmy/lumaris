package io.github.sn4rmy.refract.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Read access to the files of a pack, stored as a folder or a zip. Zip contents are read eagerly.
 */
public abstract class PackSource {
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
		String content = readRaw(normalized);
		if (content == null) {
			throw new PackError(null, "file not found in pack: '" + normalized + "'");
		}
		return content;
	}

	public boolean exists(String path) {
		try {
			return readRaw(normalize(path)) != null;
		} catch (PackError e) {
			return false;
		}
	}

	protected abstract String readRaw(String normalizedPath) throws PackError;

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
		protected String readRaw(String normalizedPath) throws PackError {
			Path file;
			try {
				file = this.root.resolve(normalizedPath);
			} catch (InvalidPathException e) {
				throw new PackError(null, "invalid path: " + e.getMessage());
			}
			if (!Files.isRegularFile(file)) {
				return null;
			}
			try {
				return Files.readString(file, StandardCharsets.UTF_8);
			} catch (IOException e) {
				throw new PackError(normalizedPath, "cannot read file: " + e.getMessage());
			}
		}
	}

	private static final class Zip extends PackSource {
		private final Map<String, String> files;

		private Zip(String id, Map<String, String> files) {
			super(id);
			this.files = files;
		}

		static Zip load(String id, Path path) throws PackError {
			Map<String, String> files = new HashMap<>();
			try (ZipFile zip = new ZipFile(path.toFile())) {
				var entries = zip.entries();
				while (entries.hasMoreElements()) {
					ZipEntry entry = entries.nextElement();
					if (entry.isDirectory()) {
						continue;
					}
					try (var in = zip.getInputStream(entry)) {
						files.put(entry.getName().replace('\\', '/'), new String(in.readAllBytes(), StandardCharsets.UTF_8));
					}
				}
			} catch (IOException e) {
				throw new PackError(path.getFileName().toString(), "cannot read zip: " + e.getMessage());
			}
			return new Zip(id, files);
		}

		@Override
		protected String readRaw(String normalizedPath) {
			return this.files.get(normalizedPath);
		}
	}
}
