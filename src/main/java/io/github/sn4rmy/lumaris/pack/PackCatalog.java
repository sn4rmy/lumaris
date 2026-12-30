package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.compat.legacy.OldPacks;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/**
 * Where packs live and which ones are there: folders and zips in {@code .minecraft/shaderpacks/}, native packs next to those for OptiFine
 * and Iris, and the packs inside the mod's jar. A pack of the player with the same id wins over the one in the jar.
 */
public final class PackCatalog {
	public static final String PACKS_DIR = "shaderpacks";
	/** Where the packs were in the first alpha, and still are in the jar. */
	private static final String OLD_PACKS_DIR = "lumarispacks";
	/** Extra folder to look for packs in, set by development runs. */
	private static final String EXTRA_PACK_DIR_PROPERTY = "lumaris.extraPackDir";

	/**
	 * A pack that was found: parsed, or the error that makes it unusable. An old one is not parsed, its settings are in all of its shaders:
	 * {@link LoadedPack#describe} reads them.
	 *
	 * @param bundled it is in the mod's jar
	 * @param old it was made for OptiFine or Iris
	 */
	public record Entry(String id, Path location, boolean bundled, boolean old, @Nullable PackDefinition definition, @Nullable PackError error) {}

	private PackCatalog() {
	}

	/** {@code .minecraft/shaderpacks/}, created if missing. */
	public static Path packsDir() {
		Path dir = FabricLoader.getInstance().getGameDir().resolve(PACKS_DIR);
		try {
			Files.createDirectories(dir);
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot create {}: {}", dir, e.getMessage());
		}
		return dir;
	}

	/** The folder in the mod's jar with the packs that come with it; development runs have none. */
	private static @Nullable Path bundledDir() {
		return FabricLoader.getInstance().getModContainer(LumarisClient.MOD_ID).flatMap(mod -> mod.findPath(OLD_PACKS_DIR)).orElse(null);
	}

	private static List<Path> searchDirs() {
		List<Path> dirs = new ArrayList<>();
		dirs.add(packsDir());
		dirs.add(FabricLoader.getInstance().getGameDir().resolve(OLD_PACKS_DIR));
		String extra = System.getProperty(EXTRA_PACK_DIR_PROPERTY);
		if (extra != null && !extra.isBlank()) {
			dirs.add(Path.of(extra));
		}
		Path bundled = bundledDir();
		if (bundled != null) {
			dirs.add(bundled);
		}
		return dirs;
	}

	/** The folder or zip of pack {@code id}; the first search folder that has it wins. */
	public static Path find(String id) throws PackError {
		List<Path> dirs = searchDirs();
		for (Path dir : dirs) {
			Path folder = dir.resolve(id);
			if (Files.isDirectory(folder)) {
				return folder;
			}
			Path zip = dir.resolve(id + ".zip");
			if (Files.isRegularFile(zip)) {
				return zip;
			}
			// the extension in other letters (.ZIP), where the file system tells them apart
			for (Path child : children(dir)) {
				if (id.equals(PackSource.zipId(child.getFileName().toString())) && Files.isRegularFile(child)) {
					return child;
				}
			}
		}
		throw new PackError(null, "pack '" + id + "' not found in " + packsDir());
	}

	/** What is directly in a search folder, sorted by name; nothing if it does not exist. */
	private static List<Path> children(Path dir) {
		if (!Files.isDirectory(dir)) {
			return List.of();
		}
		try (Stream<Path> children = Files.list(dir)) {
			return children.sorted().toList();
		} catch (IOException | UncheckedIOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot list {}: {}", dir, e.getMessage());
			return List.of();
		}
	}

	/** Whether this file or folder is a pack that {@link #install} can take. */
	public static boolean isPack(Path path) {
		if (path.getFileName() == null) {
			return false;
		}
		if (Files.isDirectory(path)) {
			return PackSource.isPackFolder(path);
		}
		try {
			PackSource source = PackSource.open(path);
			return source.exists(PackParser.PACK_JSON) || source.isForOptiFine();
		} catch (PackError e) {
			return false;
		}
	}

	/** Whether {@link #packsDir} has something of this name. */
	public static boolean isInstalled(Path pack) {
		return Files.exists(packsDir().resolve(pack.getFileName().toString()));
	}

	/** Copies a pack that is not {@link #isInstalled} to {@link #packsDir}. False if that failed. */
	public static boolean install(Path pack) {
		Path target = packsDir().resolve(pack.getFileName().toString());
		try (Stream<Path> files = Files.walk(pack)) {
			for (Path file : (Iterable<Path>) files::iterator) {
				Files.copy(file, target.resolve(pack.relativize(file).toString()));
			}
			return true;
		} catch (IOException | UncheckedIOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot copy {} to {}: {}", pack, target, e.getMessage());
			return false;
		}
	}

	/** Every pack there is, sorted by id. The game stands still meanwhile, so no shaders are read here. */
	public static List<Entry> scan() {
		Map<String, Path> found = new LinkedHashMap<>();
		for (Path dir : searchDirs()) {
			for (Path child : children(dir)) {
				String name = child.getFileName().toString();
				String zipId = PackSource.zipId(name);
				if (Files.isDirectory(child)) {
					if (PackSource.isPackFolder(child)) {
						found.putIfAbsent(name, child);
					}
				} else if (zipId != null && Files.isRegularFile(child)) {
					found.putIfAbsent(zipId, child);
				}
			}
		}
		Path bundledDir = bundledDir();
		List<Entry> entries = new ArrayList<>();
		for (Map.Entry<String, Path> pack : found.entrySet()) {
			Path location = pack.getValue();
			boolean bundled = location.getParent().equals(bundledDir);
			boolean old = false;
			try {
				PackSource source = PackSource.open(location);
				old = LoadedPack.isOld(source);
				if (old) {
					OldPacks.check(source);
				}
				entries.add(new Entry(pack.getKey(), location, bundled, old, old ? null : PackParser.parse(source), null));
			} catch (PackError e) {
				entries.add(new Entry(pack.getKey(), location, bundled, old, null, e));
			} catch (RuntimeException | Error e) {
				// errors too (out of memory, stack overflow): one bad pack must not take the list or the game down
				entries.add(new Entry(pack.getKey(), location, bundled, old, null, new PackError("cannot read pack: " + e, e)));
			}
		}
		entries.sort(Comparator.comparing(Entry::id));
		return entries;
	}
}
