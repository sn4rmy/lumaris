package io.github.sn4rmy.lumaris.compat.sodium;

import java.util.Optional;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/**
 * Whether Sodium is present, and in a version whose internals the Sodium path was written against. No Sodium classes here: this is
 * loaded by the mixin plugin and at startup whether Sodium is installed or not.
 */
public final class SodiumSupport {
	/** Sodium versions (without build metadata) the path is tested with; the internals it reads are not an API. */
	private static final Set<String> SUPPORTED = Set.of("0.9.4");

	private SodiumSupport() {
	}

	public static Optional<String> installedVersion() {
		return FabricLoader.getInstance().getModContainer("sodium").map(ModContainer::getMetadata).map(m -> m.getVersion().getFriendlyString());
	}

	public static boolean supported() {
		return installedVersion().map(v -> SUPPORTED.contains(v.split("\\+", 2)[0])).orElse(false);
	}

	public static String supportedVersions() {
		return String.join(", ", SUPPORTED);
	}
}
