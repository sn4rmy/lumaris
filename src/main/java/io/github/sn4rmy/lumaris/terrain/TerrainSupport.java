package io.github.sn4rmy.lumaris.terrain;

import org.jspecify.annotations.Nullable;

/**
 * Why the terrain, translucent and shadow passes cannot get the world's blocks in this game, if they cannot: a renderer mod in a version
 * the runtime does not know, or a changed renderer whose faces carry no block ids. Set at startup; packs that need terrain then refuse to
 * load with this reason instead of drawing nothing or wrong groups. No game classes here: the mixin plugin uses it.
 */
public final class TerrainSupport {
	/** Instance data per chunk section: ivec3 position, float visibility, ivec2 buffer offsets (DynamicGpuData.ChunkSectionInfo). */
	public static final int SECTION_INFO_STRIDE = 24;

	private static @Nullable String problem;

	private TerrainSupport() {
	}

	/** Records the first reason; later ones are usually its consequences. */
	public static void unavailable(String reason) {
		if (problem == null) {
			problem = reason;
		}
	}

	public static @Nullable String problem() {
		return problem;
	}
}
