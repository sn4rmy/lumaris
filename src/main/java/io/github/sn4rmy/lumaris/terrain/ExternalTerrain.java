package io.github.sn4rmy.lumaris.terrain;

import io.github.sn4rmy.lumaris.shadow.ShadowVolume;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;

/**
 * Another mod's chunk renderer (Sodium) that builds and draws terrain instead of the game. Lumaris then draws the same sections
 * from that mod's meshes, decoded by a matching {@code <lumaris_terrain.glsl>}. Implementations live in {@code compat} packages and
 * are installed at startup only when their mod is present; the core never references the mod's classes.
 */
public interface ExternalTerrain {
	/** For log messages. */
	String name();

	/** The {@code <lumaris_terrain.glsl>} that decodes this renderer's meshes (same functions as the vanilla one). */
	String terrainHeader();

	/** Vertex binding 0: the renderer's vertex buffer, binding 1: one {@link #INSTANCE_STRIDE}-byte record per section. */
	VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack);

	/**
	 * Asks for meshes that carry Lumaris's extra vertex data (normal, tint, block id), or for the renderer's own compact ones.
	 * Returns true if the request changed, i.e. chunks must be rebuilt.
	 */
	boolean requestExtendedMeshes(boolean extended);

	/** True once the renderer's current meshes were built with the extra data (after the rebuild that follows a request). */
	boolean extendedMeshesReady();

	/** Where the meshes of the sections are, for the ray tracing scene. */
	SectionMeshes sectionMeshes();

	/** Layer numbers: {@code 0} solid, {@code 1} cutout, {@code 2} translucent. */
	int TRANSLUCENT = 2;

	/**
	 * Every section the renderer drew this frame in the given layer, in its drawing order (back to front for {@link #TRANSLUCENT}).
	 * Render thread, after the renderer prepared its frame.
	 */
	void collect(int layer, int cameraBlockX, int cameraBlockY, int cameraBlockZ, SectionSink sink);

	/** The shadow pass of a frame begins: {@link #selectShadow} follows for each cascade it draws. */
	void beginShadowFrame();

	/** Picks the loaded sections whose bounds touch {@code volume}, also those the camera does not see, for {@link #collectShadow}. */
	void selectShadow(ShadowVolume volume, double cameraX, double cameraY, double cameraZ);

	/**
	 * What the sections picked last have in the given layer.
	 *
	 * @param light unit vector towards the light: sides of solid blocks that face away from it may be left out; null to get them all
	 */
	void collectShadow(int layer, @Nullable Vector3f light, int cameraBlockX, int cameraBlockY, int cameraBlockZ, SectionSink sink);

	/** Per-section instance record: ivec4, xyz = section origin minus the camera's block position. */
	int INSTANCE_STRIDE = 16;

	interface SectionSink {
		/**
		 * One indexed draw, a section can take several: {@code indexCount} indices from {@code firstIndex} of {@code vkIndexBuffer}
		 * (32-bit), or of the shared quad index buffer (0,1,2, 2,3,0, …) when it is 0, relative to {@code baseVertex} of
		 * {@code vkVertexBuffer}. The origin is relative to the camera's block position.
		 */
		void section(long vkVertexBuffer, long vkIndexBuffer, int firstIndex, int indexCount, int baseVertex, int originX, int originY, int originZ);
	}

	final class Holder {
		private static @Nullable ExternalTerrain active;

		private Holder() {
		}
	}

	static @Nullable ExternalTerrain active() {
		return Holder.active;
	}

	static void install(ExternalTerrain terrain) {
		Holder.active = terrain;
	}
}
