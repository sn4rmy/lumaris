package io.github.sn4rmy.refract.terrain;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.jspecify.annotations.Nullable;

/** What the game drew opaque terrain with in the current frame, recorded when it draws it. Render thread only. */
public final class TerrainCapture {
	public record Frame(ChunkSectionsToRender sections, GpuSampler atlasSampler, GpuTextureView atlas) {}

	private static @Nullable Frame frame;
	private static long capturedIn = -1;
	private static long currentFrame;

	private TerrainCapture() {
	}

	public static void capture(ChunkSectionsToRender sections, GpuSampler sampler, GpuTextureView atlas) {
		frame = new Frame(sections, sampler, atlas);
		capturedIn = currentFrame;
	}

	/** The terrain drawn in this frame, or null if the vanilla terrain renderer did not run (e.g. replaced by another mod). */
	public static @Nullable Frame thisFrame() {
		return capturedIn == currentFrame ? frame : null;
	}

	/** Called once per frame after Refract's work, so stale captures are never used. */
	public static void endFrame() {
		currentFrame++;
		frame = null;
	}
}
