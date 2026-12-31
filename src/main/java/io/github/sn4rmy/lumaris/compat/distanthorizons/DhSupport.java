package io.github.sn4rmy.lumaris.compat.distanthorizons;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;

/** Whether Distant Horizons is there, in a version Lumaris can draw. None of its classes here. */
public final class DhSupport {
	/** The first version with block ids and a renderer that other mods can replace on Vulkan (API 7.4). */
	private static final String OLDEST = "3.5.0";

	private DhSupport() {
	}

	private static Optional<Version> version() {
		return FabricLoader.getInstance().getModContainer("distanthorizons").map(mod -> mod.getMetadata().getVersion());
	}

	/** At startup. */
	public static void init() {
		Version version = version().orElse(null);
		if (version == null) {
			return;
		}
		String text = version.getFriendlyString();
		try {
			if (version.compareTo(SemanticVersion.parse(OLDEST)) < 0) {
				LumarisClient.LOGGER.warn("[Lumaris] Distant Horizons {} is too old for shader packs, its land stays away while one is on (needed: {})", text, OLDEST);
				return;
			}
			FarTerrain.install(new DhTerrain());
			LumarisClient.LOGGER.info("[Lumaris] Distant Horizons {} found: packs with 'far' programs draw its land", text);
		} catch (VersionParsingException | LinkageError e) {
			LumarisClient.LOGGER.warn("[Lumaris] Distant Horizons {} works in a way this Lumaris does not know, packs draw without its land", text, e);
		}
	}
}
