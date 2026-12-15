package io.github.sn4rmy.refract.entity;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.sn4rmy.refract.mixin.VulkanGpuSamplerAccessor;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.jspecify.annotations.Nullable;

import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT16;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;

/**
 * The opaque models of the frame that a pack draws itself (entities, block entities, items in the world, and the first-person hand).
 * In the world slot (and the hand slot) the game's solid feature phase is replayed into a render pass that records instead of
 * drawing; later, while the game executes that phase for real, the same draws are skipped. Render thread only.
 */
public final class EntityCapture {
	/**
	 * One indexed draw of the game's staged feature buffers, as Vulkan handles. The textures are the draw's own (entity texture,
	 * overlay, lightmap); {@code transforms*} is its DynamicTransforms uniform slice.
	 */
	public record Draw(EntityPipelines.Kind kind, long vertexBuffer, int baseVertex, long indexBuffer, int vkIndexType, int firstIndex, int indexCount,
		long textureView, long textureSampler, long overlayView, long overlaySampler, long lightmapView, long lightmapSampler,
		long transformsBuffer, long transformsOffset, long transformsSize) {}

	private static final RenderPass RECORDING_PASS = (RenderPass) Proxy.newProxyInstance(EntityCapture.class.getClassLoader(),
		new Class<?>[]{RenderPass.class}, (proxy, method, args) -> {
			if (method.getName().equals("equals")) {
				return proxy == args[0];
			}
			if (method.getName().equals("hashCode")) {
				return System.identityHashCode(proxy);
			}
			return null;
		});

	private static FeatureRenderDispatcher.@Nullable PreparedFrame featureFrame;
	private static boolean recording;
	private static boolean skipping;
	/** While recording or skipping: player skins count as taken (the hand's frame). */
	private static boolean skins;
	/** Feature frames whose model draws the pack drew this frame (the level's, the hand's), and whether skins were taken from them. */
	private static final Map<FeatureRenderDispatcher.PreparedFrame, Boolean> DRAWN = new IdentityHashMap<>();
	private static List<Draw> draws = new ArrayList<>();

	private EntityCapture() {
	}

	/** The game's main pass will execute this prepared feature frame. */
	public static void captureFrame(FeatureRenderDispatcher.PreparedFrame frame) {
		featureFrame = frame;
	}

	/** The level's prepared feature frame of this frame, if the main pass has been set up. */
	public static FeatureRenderDispatcher.@Nullable PreparedFrame levelFrame() {
		return featureFrame;
	}

	/**
	 * Collects the opaque model draws of a prepared feature frame that the pack takes: its solid phase, and with {@code withSkins} also
	 * the player skins of its translucent phase ({@link EntityPipelines#kindOf(RenderPipeline, boolean)}). Outside any render pass: the
	 * shared quad index buffer may grow.
	 */
	public static List<Draw> record(FeatureRenderDispatcher.@Nullable PreparedFrame frame, boolean withSkins) {
		draws = new ArrayList<>();
		if (frame == null) {
			return draws;
		}
		recording = true;
		skins = withSkins;
		try {
			frame.executeSolid(RECORDING_PASS);
			if (withSkins) {
				frame.executeTranslucent(RECORDING_PASS);
			}
		} finally {
			recording = false;
			skins = false;
		}
		return draws;
	}

	/** The pack drew {@link #record}'s draws of this feature frame: the game must skip them. */
	public static void markDrawn(FeatureRenderDispatcher.PreparedFrame frame, boolean withSkins) {
		DRAWN.put(frame, withSkins);
	}

	public static boolean recording() {
		return recording;
	}

	/** Around the game's own execution of the solid phase of a feature frame. */
	public static void beginSolid(FeatureRenderDispatcher.PreparedFrame frame) {
		if (!recording) {
			skipping = DRAWN.containsKey(frame);
			skins = Boolean.TRUE.equals(DRAWN.get(frame));
		}
	}

	/** Around the game's own execution of the translucent phase: only frames whose skins the pack took skip anything there. */
	public static void beginTranslucent(FeatureRenderDispatcher.PreparedFrame frame) {
		if (!recording) {
			skipping = Boolean.TRUE.equals(DRAWN.get(frame));
			skins = skipping;
		}
	}

	public static void endPhase() {
		if (!recording) {
			skipping = false;
			skins = false;
		}
	}

	public static void endFrame() {
		featureFrame = null;
		DRAWN.clear();
		skipping = false;
		skins = false;
		draws = new ArrayList<>();
	}

	/** From {@code PreparedRenderType.draw}: true if the game must not draw it (recorded now, or drawn by the pack). */
	public static boolean intercept(PreparedRenderType type, StagedVertexBuffer.ExecuteInfo info, RenderPipeline pipeline) {
		if (!recording && !skipping) {
			return false;
		}
		EntityPipelines.Kind kind = info.topology() == PrimitiveTopology.QUADS ? EntityPipelines.kindOf(pipeline, skins) : null;
		if (recording) {
			if (kind != null) {
				draws.add(toDraw(kind, type, info));
			}
			return true;
		}
		return kind != null;
	}

	private static Draw toDraw(EntityPipelines.Kind kind, PreparedRenderType type, StagedVertexBuffer.ExecuteInfo info) {
		Minecraft mc = Minecraft.getInstance();
		GpuTextureView texture = null;
		GpuSampler textureSampler = null;
		GpuTextureView overlay = mc.gameRenderer.overlayTexture().getTextureView();
		GpuSampler overlaySampler = null;
		GpuTextureView lightmap = mc.gameRenderer.lightmap();
		GpuSampler lightmapSampler = null;
		for (PreparedRenderType.Texture t : type.textures()) {
			switch (t.name()) {
				case "Sampler0" -> {
					texture = t.textureView();
					textureSampler = t.sampler();
				}
				case "Sampler1" -> {
					overlay = t.textureView();
					overlaySampler = t.sampler();
				}
				case "Sampler2" -> {
					lightmap = t.textureView();
					lightmapSampler = t.sampler();
				}
				default -> {
				}
			}
		}
		if (texture == null || textureSampler == null) {
			throw new IllegalStateException("render type " + type.name() + " has no Sampler0");
		}
		// the game's index buffer of the draw: its own sorted one, or the shared quad indices (grown here, outside a render pass)
		long indexBuffer = ((VulkanGpuBuffer) info.indexBuffer()).vkBuffer();
		return new Draw(kind, ((VulkanGpuBuffer) info.vertexBuffer()).vkBuffer(), info.baseVertex(), indexBuffer,
			info.indexType() == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16, info.firstIndex(), info.indexCount(),
			view(texture), sampler(textureSampler), view(overlay), sampler(overlaySampler), view(lightmap), sampler(lightmapSampler),
			((VulkanGpuBuffer) type.dynamicTransforms().buffer()).vkBuffer(), type.dynamicTransforms().offset(), type.dynamicTransforms().length());
	}

	private static long view(GpuTextureView view) {
		return ((VulkanGpuTextureView) view).vkImageView();
	}

	/** 0 when the draw has no sampler of its own for the texture: Refract's then. */
	private static long sampler(@Nullable GpuSampler sampler) {
		return sampler != null ? ((VulkanGpuSamplerAccessor) (Object) sampler).refract$vkSampler() : 0L;
	}
}
