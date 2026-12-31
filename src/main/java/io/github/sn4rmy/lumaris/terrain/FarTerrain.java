package io.github.sn4rmy.lumaris.terrain;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.sn4rmy.lumaris.vk.FrameData;
import org.jspecify.annotations.Nullable;

/**
 * Another mod's simplified land beyond the chunks (Distant Horizons), drawn by the {@code "far"} programs of a pack (docs/FORMAT.md §4.19).
 * The implementation lives in a {@code compat} package and is installed at startup only when its mod is there; the core never references the
 * mod's classes. {@code far_vertex.glsl} decodes the quads. Render thread only.
 */
public interface FarTerrain {
	/** Bytes of a quad in {@link Sink}'s buffers: two texels of four words. */
	int QUAD_BYTES = 32;

	/** For log messages. */
	String name();

	/** The player has not turned this land off in the mod's settings. */
	boolean enabled();

	/**
	 * What the pack that is loaded wants: to draw this land itself ({@code DRAWS}), none of it because it covers the game's picture with its own
	 * ({@code HIDES}), or the mod's own drawing ({@code LEAVES}, also without a pack). {@code blocksChanged}: the ids of blocks are not what they were.
	 */
	void use(Use use, boolean blocksChanged);

	enum Use { LEAVES, HIDES, DRAWS }

	/** How far the land reaches from the camera, in blocks. */
	float distance();

	/** Before anything is recorded for a frame: picks what of the land the camera sees, and hands new pieces to the GPU. {@link #collect} is for its camera. */
	void prepare(FrameData frame);

	/** Pieces of land from the nearest to the farthest, or the other way round for {@code translucent} ones; without sides that face away from the camera. */
	void collect(boolean translucent, Sink sink);

	/** The corners of the models that quads name; null while nothing is there to draw. */
	@Nullable GpuBuffer models();

	/** How the texels of the blocks' textures differ from the average colour: tiles of 16 x 16, 256 in a row; null while nothing is there to draw. */
	@Nullable GpuTextureView texture();

	interface Sink {
		/**
		 * {@code count} quads from number {@code first} of {@code quads}, some or all of a piece. Their corner is at {@code x}, {@code y}, {@code z} in the world, and they
		 * cover {@code width} blocks from there on. {@code models}: there may be plants and the like among them.
		 */
		void piece(GpuBuffer quads, int first, int count, int x, int y, int z, int width, boolean models);
	}

	final class Holder {
		private static @Nullable FarTerrain active;

		private Holder() {
		}
	}

	static @Nullable FarTerrain active() {
		return Holder.active;
	}

	/** Null for none. */
	static void install(@Nullable FarTerrain terrain) {
		Holder.active = terrain;
	}
}
