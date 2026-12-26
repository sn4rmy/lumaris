package io.github.sn4rmy.lumaris.terrain;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.jspecify.annotations.Nullable;

/**
 * What the game is about to draw the opaque terrain with in the current frame: the chunk draws it prepared for the main pass, and the
 * atlas and sampler of the main pass. Recorded before the main pass draws anything. Render thread only.
 */
public final class TerrainCapture {
	public record Frame(ChunkSectionsToRender sections, GpuSampler atlasSampler, GpuTextureView atlas) {}

	private static @Nullable ChunkSectionsToRender sections;
	private static @Nullable Frame frame;
	private static long sectionsIn = -1;
	private static long capturedIn = -1;
	private static long currentFrame;
	private static final List<Runnable> DEFERRED = new ArrayList<>();

	private TerrainCapture() {
	}

	/** The game's main pass was set up with these chunk draws (vanilla's own, or another renderer's subclass). */
	public static void captureSections(ChunkSectionsToRender prepared) {
		sections = prepared;
		sectionsIn = currentFrame;
	}

	/** The main pass is about to start: its atlas and terrain sampler are known now. */
	public static void captureTextures(GpuSampler sampler, GpuTextureView atlas) {
		if (sectionsIn == currentFrame && sections != null) {
			frame = new Frame(sections, sampler, atlas);
			capturedIn = currentFrame;
		}
	}

	/** The terrain of this frame, or null if the game's main pass has not been set up (yet) in this frame. */
	public static @Nullable Frame thisFrame() {
		return capturedIn == currentFrame ? frame : null;
	}

	/**
	 * The game uploads new chunk meshes and re-sorted translucent indices at the end of its level render. The upload frees each section's
	 * old space in the shared chunk buffers and writes the new data wherever the allocator puts it, so draws captured earlier in the frame
	 * may then read another section's indices. When the pack replays captured terrain after that point (the translucent pass, in the post
	 * slot), the upload waits until the pack's commands are recorded, and so does the building of chunks right before it, which uploads by
	 * itself when the game's staging buffer is full.
	 */
	public static void defer(Runnable chunkWork) {
		DEFERRED.add(chunkWork);
	}

	/** Runs what was deferred of the game's work on chunks. Call outside any render pass, after the pack's post slot. */
	public static void runDeferred() {
		if (!DEFERRED.isEmpty()) {
			List<Runnable> work = List.copyOf(DEFERRED);
			DEFERRED.clear();
			work.forEach(Runnable::run);
		}
	}

	/** Called once per frame after Lumaris's work, so stale captures are never used. */
	public static void endFrame() {
		currentFrame++;
		frame = null;
		sections = null;
	}
}
