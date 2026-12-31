package io.github.sn4rmy.lumaris.entity;

import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.vk.MaterialMaps;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT16;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;

/**
 * The models of the frame that a pack draws itself (entities, block entities, items in the world, and the first-person hand). In the
 * world slot (and the hand slot) the game's solid and/or translucent feature phase is replayed into a render pass that records
 * instead of drawing; later, while the game executes that phase for real, the same draws are skipped. Render thread only.
 */
public final class EntityCapture {
	/**
	 * One indexed draw of the game's staged feature buffers, as Vulkan handles. The textures are the draw's own (entity texture,
	 * overlay, lightmap); {@code transforms*} is its DynamicTransforms uniform slice. {@code copyable}: the vertices can be copied, {@code readable}: shaders
	 * can read them as a texel buffer. {@code texture}: its name, for the material maps, null while no pack reads them.
	 */
	public record Draw(EntityPipelines.Kind kind, long vertexBuffer, int baseVertex, long indexBuffer, int vkIndexType, int firstIndex, int indexCount,
		long textureView, long textureSampler, long overlayView, long overlaySampler, long lightmapView, long lightmapSampler,
		long transformsBuffer, long transformsOffset, long transformsSize, boolean copyable, boolean readable, @Nullable Identifier texture) {}

	private static final RenderPass RECORDING_PASS = (RenderPass) Proxy.newProxyInstance(EntityCapture.class.getClassLoader(),
		new Class<?>[]{RenderPass.class}, (proxy, method, args) -> {
			return switch (method.getName()) {
				case "equals" -> proxy == args[0];
				case "hashCode" -> System.identityHashCode(proxy);
				// feature renderers of other mods choose their pipeline by these before they draw
				case "layout" -> RenderPassLayouts.COLOR_DEPTH;
				case "activeSubpass" -> RenderPassLayouts.COLOR_DEPTH.subpass(0);
				default -> null;
			};
		});

	private static FeatureRenderDispatcher.@Nullable PreparedFrame featureFrame;
	private static boolean recording;
	/** What is taken while recording, or skipped while the game executes a phase; NONE otherwise. */
	private static Takes takes = Takes.NONE;
	private static boolean translucentPhase;
	/** Feature frames in use whose models the pack draws (the level's, the hand's), and what it takes from them. */
	private static final Map<FeatureRenderDispatcher.PreparedFrame, Takes> DRAWN = new IdentityHashMap<>();
	/** What the game must leave out of the level's feature frame, whenever that comes: the pack has failed in this frame ({@link #abandon}). */
	private static Takes abandoned = Takes.NONE;
	private static List<Draw> draws = new ArrayList<>();
	/** The game's phases that {@link #record} has been through. */
	private static final Set<Object> RECORDED = Collections.newSetFromMap(new IdentityHashMap<>());

	private EntityCapture() {
	}

	/** The game's main pass will execute this prepared feature frame. */
	public static void captureFrame(FeatureRenderDispatcher.PreparedFrame frame) {
		featureFrame = frame;
		if (abandoned.any()) {
			markDrawn(frame, abandoned);
		}
	}

	/**
	 * The pack failed, and the level's models of this frame may already carry entity ids in their overlay coordinates, where the game's
	 * shader would read past its texture and draw them black. So for this one frame they are not drawn at all. {@code what}: whose vertices
	 * carry ids (EntityTags.takes).
	 */
	public static void abandon(Takes what) {
		abandoned = what;
		if (featureFrame != null) {
			markDrawn(featureFrame, what);
		}
	}

	/** The level's prepared feature frame of this frame, if the main pass has been set up. */
	public static FeatureRenderDispatcher.@Nullable PreparedFrame levelFrame() {
		return featureFrame;
	}

	/**
	 * Collects the model draws of a prepared feature frame that the pack takes ({@link EntityPipelines#kindOf(RenderPipeline, Takes,
	 * boolean)}), in the game's order: its solid phase, then its translucent phase. Outside any render pass.
	 */
	public static List<Draw> record(FeatureRenderDispatcher.@Nullable PreparedFrame frame, Takes what) {
		draws = new ArrayList<>();
		if (frame == null || !what.any()) {
			return draws;
		}
		recording = true;
		takes = what;
		try {
			if (what.fromSolidPhase()) {
				translucentPhase = false;
				frame.executeSolid(RECORDING_PASS);
			}
			if (what.fromTranslucentPhase()) {
				translucentPhase = true;
				frame.executeTranslucent(RECORDING_PASS);
			}
		} finally {
			recording = false;
			takes = Takes.NONE;
			translucentPhase = false;
			RECORDED.clear();
		}
		return draws;
	}

	/** While recording: whether this phase has been recorded already. */
	public static boolean recorded(Object phase) {
		return recording && !RECORDED.add(phase);
	}

	/** The pack draws (or drew) {@link #record}'s draws of this feature frame: the game must skip them. */
	public static void markDrawn(FeatureRenderDispatcher.PreparedFrame frame, Takes what) {
		DRAWN.put(frame, what);
	}

	/** The game is done with this frame. It uses the same object again for the hand and the screen effects, where the mark must not apply. */
	public static void closeFrame(FeatureRenderDispatcher.PreparedFrame frame) {
		DRAWN.remove(frame);
		if (frame == featureFrame) {
			featureFrame = null;
		}
	}

	public static boolean recording() {
		return recording;
	}

	/** Around the game's own execution of the solid phase of a feature frame. */
	public static void beginSolid(FeatureRenderDispatcher.PreparedFrame frame) {
		if (!recording) {
			takes = DRAWN.getOrDefault(frame, Takes.NONE);
			translucentPhase = false;
		}
	}

	/** Around the game's own execution of the translucent phase of a feature frame. */
	public static void beginTranslucent(FeatureRenderDispatcher.PreparedFrame frame) {
		if (!recording) {
			takes = DRAWN.getOrDefault(frame, Takes.NONE);
			translucentPhase = true;
		}
	}

	public static void endPhase() {
		if (!recording) {
			takes = Takes.NONE;
			translucentPhase = false;
		}
	}

	public static void endFrame() {
		featureFrame = null;
		abandoned = Takes.NONE;
		DRAWN.clear();
		takes = Takes.NONE;
		translucentPhase = false;
		draws = new ArrayList<>();
	}

	/** From {@code PreparedRenderType.draw}: true if the game must not draw it (recorded now, or drawn by the pack). */
	public static boolean intercept(PreparedRenderType type, StagedVertexBuffer.ExecuteInfo info, RenderPipeline pipeline) {
		if (!recording && !takes.any()) {
			return false;
		}
		EntityPipelines.Kind kind = info.topology() == PrimitiveTopology.QUADS ? EntityPipelines.kindOf(pipeline, takes, translucentPhase) : null;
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
		if (kind.endPortal() && overlaySampler != null) {
			// the game has the sky behind the stars first; for a pack the stars are the texture
			GpuTextureView sky = texture;
			GpuSampler skySampler = textureSampler;
			texture = overlay;
			textureSampler = overlaySampler;
			overlay = sky;
			overlaySampler = skySampler;
		}
		if (texture == null || textureSampler == null) {
			throw new IllegalStateException("render type " + type.name() + " has no Sampler0");
		}
		// the game's index buffer of the draw: its own sorted one, or the shared quad indices, which the game has grown already
		long indexBuffer = VkBridge.vkBuffer(info.indexBuffer());
		return new Draw(kind, VkBridge.vkBuffer(info.vertexBuffer()), info.baseVertex(), indexBuffer,
			info.indexType() == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16, info.firstIndex(), info.indexCount(),
			VkBridge.vkView(texture), VkBridge.vkSampler(textureSampler), VkBridge.vkView(overlay), VkBridge.vkSampler(overlaySampler),
			VkBridge.vkView(lightmap), VkBridge.vkSampler(lightmapSampler),
			VkBridge.vkBuffer(type.dynamicTransforms().buffer()), type.dynamicTransforms().offset(), type.dynamicTransforms().length(),
			(info.vertexBuffer().usage() & GpuBuffer.USAGE_COPY_SRC) != 0, (info.vertexBuffer().usage() & GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER) != 0,
			MaterialMaps.nameOf(texture));
	}

}
