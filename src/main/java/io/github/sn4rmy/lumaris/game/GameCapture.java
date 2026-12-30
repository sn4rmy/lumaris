package io.github.sn4rmy.lumaris.game;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.LineRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.ParticleRenderPipelineVariant;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT16;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;

/**
 * The game's draws that do not go through models or terrain (sky, particles, weather, clouds), recorded for the pack's programs
 * (docs/FORMAT.md §4.9). The game's renderer draws into a {@link RenderPass} that keeps the bound state and turns every draw the pack
 * can take into a {@link Draw}; draws it cannot take go on to the real render pass. Render thread only.
 */
public final class GameCapture {
	/**
	 * One draw as Vulkan handles. {@code vertexBuffer} is 0 for draws without vertices (clouds); {@code indexBuffer} is 0 for
	 * non-indexed draws. {@code info*} / {@code faces*} are the clouds' CloudInfo uniform and CloudFaces texel buffer, {@code mark} and
	 * {@code lineWidth} the outline's block ({@link io.github.sn4rmy.lumaris.entity.BlockMark}) and its width as a part of the picture's height.
	 */
	public record Draw(GameCategory category, RenderPipeline pipeline, long vertexBuffer, long vertexOffset, long indexBuffer, int vkIndexType,
		int count, int first, int baseVertex, long transformsBuffer, long transformsOffset, long transformsSize, long textureView, long textureSampler,
		long lightmapView, long lightmapSampler, long infoBuffer, long infoOffset, long infoSize, long facesBuffer, long facesOffset, long facesSize,
		int mark, float lineWidth) {}

	/** The vertex formats {@code <lumaris_game.glsl>} reads. */
	public static final List<VertexFormat> FORMATS = List.of(DefaultVertexFormat.POSITION, DefaultVertexFormat.POSITION_COLOR,
		DefaultVertexFormat.POSITION_TEX, DefaultVertexFormat.POSITION_TEX_COLOR, DefaultVertexFormat.PARTICLE);

	/** Compiled pipelines do not name their source; the game's pipeline cache is watched instead. */
	private static final Map<CompiledRenderPipeline, RenderPipeline> SOURCES = new WeakHashMap<>();
	private static final Map<GameCategory, List<Draw>> DRAWS = new EnumMap<>(GameCategory.class);
	private static Set<GameCategory> taken = EnumSet.noneOf(GameCategory.class);
	/** Draws recorded since the pack was installed, per category (for tests and the log). */
	private static final int[] RECORDED = new int[GameCategory.values().length];
	private static @Nullable Recorder recorder;
	/** One white pixel, for draws without a texture: a program can multiply by it all the same. */
	private static @Nullable GpuTextureView white;
	private static @Nullable GpuBuffer horizon;

	private GameCapture() {
	}

	/** The categories the loaded pack draws itself (none when no pack is loaded). */
	public static void install(Set<GameCategory> categories) {
		taken = categories.isEmpty() ? EnumSet.noneOf(GameCategory.class) : EnumSet.copyOf(categories);
		DRAWS.clear();
		Arrays.fill(RECORDED, 0);
		if (taken.isEmpty()) {
			if (white != null) {
				white.texture().close();
				white.close();
				white = null;
			}
			if (horizon != null) {
				horizon.close();
				horizon = null;
			}
		}
		if (white == null && !taken.isEmpty()) {
			GpuDevice device = RenderSystem.getDevice();
			GpuTexture texture = device.createTexture("lumaris white", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				device.createCommandEncoder().writeToTexture(texture, stack.malloc(4).putInt(0, -1), 0, 0, 0, 0, 1, 1);
			}
			white = device.createTextureView(texture);
		}
	}

	/**
	 * A bowl from the rim of the game's sky disc down to below the player, in the colour of the fog. The game leaves the lower half of the
	 * sky to the clear colour, but programs of OptiFine packs are used to being asked about it.
	 */
	public static void drawHorizon(RenderPass pass, Vector4fc color) {
		if (horizon == null) {
			try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(10 * DefaultVertexFormat.POSITION.getVertexSize())) {
				BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.TRIANGLE_FAN, DefaultVertexFormat.POSITION);
				builder.addVertex(0.0F, -16.0F, 0.0F);
				for (int i = -180; i <= 180; i += 45) {
					double angle = Math.toRadians(i);
					builder.addVertex((float) (-512.0 * Math.cos(angle)), 16.0F, (float) (512.0 * Math.sin(angle)));
				}
				try (MeshData mesh = builder.buildOrThrow()) {
					horizon = RenderSystem.getDevice().createBuffer(() -> "lumaris horizon", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
				}
			}
		}
		pass.setPipeline(RenderSystem.getCompiledPipeline(RenderPipelines.sky(new RenderPipelines.SkyParameters(SkyRenderer.SkyElement.SKY_DISC)), pass.activeSubpass()));
		pass.setUniform("DynamicTransforms", RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy(),
			new Vector4f(color.x(), color.y(), color.z(), 1.0F)));
		pass.setVertexBuffer(0, horizon.slice());
		pass.draw(10, 1, 0, 0);
	}

	/** How the outline of a block is drawn: over what is there, without a depth of its own. The game keeps its pipelines, so this is always the same one. */
	public static RenderPipeline outline() {
		return RenderPipelines.lines(new RenderPipelines.LinesParameters(LineRenderPipelineVariant.TRANSLUCENT_NO_DEPTH_WRITE, null));
	}

	/** See {@link #white}; there while a pack takes something. */
	public static GpuTextureView white() {
		return white;
	}

	public static boolean takes(GameCategory category) {
		return taken.contains(category);
	}

	public static boolean recording() {
		return recorder != null;
	}

	/** From the game's pipeline cache. */
	public static void compiled(RenderPipeline source, CompiledRenderPipeline compiled) {
		SOURCES.put(compiled, source);
	}

	/**
	 * Runs {@code body} with a recording render pass. Draws the pack can take are recorded (and with {@code tee} also drawn into
	 * {@code target}); everything else goes to {@code target}, or nowhere if it is null.
	 */
	public static void record(GameCategory category, @Nullable RenderPass target, boolean tee, Consumer<RenderPass> body) {
		Recorder r = new Recorder(category, target, tee);
		recorder = r;
		try {
			body.accept(r);
		} finally {
			recorder = null;
		}
	}

	/** This frame's recorded draws of the category, in the game's order. */
	public static List<Draw> draws(GameCategory category) {
		return DRAWS.getOrDefault(category, List.of());
	}

	/** How many draws of the category were recorded since the pack was loaded. */
	public static int recorded(GameCategory category) {
		return RECORDED[category.ordinal()];
	}

	public static void endFrame() {
		DRAWS.clear();
	}

	/** The pipeline's vertex format; null for pipelines without vertex buffers (clouds). */
	public static @Nullable VertexFormat format(RenderPipeline pipeline) {
		List<@Nullable VertexFormat> formats = pipeline.getVertexFormatBindings();
		return formats.isEmpty() ? null : formats.getFirst();
	}

	/** True if {@code <lumaris_game.glsl>} can read the pipeline's vertices. */
	public static boolean supported(GameCategory category, RenderPipeline pipeline) {
		VertexFormat format = format(pipeline);
		if (category == GameCategory.CLOUDS) {
			return format == null;
		}
		if (category == GameCategory.OUTLINE) {
			return pipeline == outline();
		}
		PrimitiveTopology topology = pipeline.getPrimitiveTopology();
		return format != null && FORMATS.contains(format) && (topology == PrimitiveTopology.QUADS || topology == PrimitiveTopology.TRIANGLES
			|| topology == PrimitiveTopology.TRIANGLE_FAN || topology == PrimitiveTopology.TRIANGLE_STRIP);
	}

	/** The pipelines the game itself draws the category with, as far as the pack can take them. Other mods may bring more. */
	public static List<RenderPipeline> known(GameCategory category) {
		Stream<RenderPipeline> pipelines = switch (category) {
			case PARTICLES -> Stream.of(ParticleRenderPipelineVariant.OPAQUE, ParticleRenderPipelineVariant.TRANSLUCENT).map(GameCapture::particle);
			case WEATHER -> Stream.of(particle(ParticleRenderPipelineVariant.WEATHER));
			case CLOUDS -> Stream.of(true, false).map(fancy -> RenderPipelines.clouds(new RenderPipelines.CloudParameters(fancy)));
			case OUTLINE -> Stream.of(outline());
			case SKY -> Arrays.stream(SkyRenderer.SkyElement.values()).map(element -> RenderPipelines.sky(new RenderPipelines.SkyParameters(element)));
		};
		return pipelines.filter(pipeline -> supported(category, pipeline)).toList();
	}

	private static RenderPipeline particle(ParticleRenderPipelineVariant variant) {
		return RenderPipelines.particle(new RenderPipelines.ParticleParameters(variant, null));
	}

	private record Texture(GpuTextureView view, @Nullable GpuSampler sampler) {}

	private static final class Recorder implements RenderPass {
		private final GameCategory category;
		private final @Nullable RenderPass target;
		private final boolean tee;
		private @Nullable RenderPipeline pipeline;
		private final Map<String, Object> uniforms = new HashMap<>();
		private @Nullable GpuBufferSlice vertexBuffer;
		private @Nullable GpuBuffer indexBuffer;
		private IndexType indexType = IndexType.SHORT;

		Recorder(GameCategory category, @Nullable RenderPass target, boolean tee) {
			this.category = category;
			this.target = target;
			this.tee = tee;
		}

		/** True if the draw was recorded and must not reach the target (unless tee). */
		private boolean take(boolean indexed, int count, int first, int baseVertex) {
			RenderPipeline p = this.pipeline;
			if (count == 0) {
				return true;
			}
			if (p == null || !supported(this.category, p) || (indexed && this.indexBuffer == null)
				|| (this.category != GameCategory.CLOUDS && this.vertexBuffer == null)) {
				return false;
			}
			if (!(this.uniforms.get("DynamicTransforms") instanceof GpuBufferSlice transforms)) {
				return false;
			}
			GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
			Texture texture = this.uniforms.get("Sampler0") instanceof Texture t ? t : new Texture(white, null);
			Texture light = this.uniforms.get("Sampler2") instanceof Texture t ? t : new Texture(lightmap, null);
			long infoBuffer = 0L;
			long infoOffset = 0L;
			long infoSize = 0L;
			long facesBuffer = 0L;
			long facesOffset = 0L;
			long facesSize = 0L;
			if (this.category == GameCategory.CLOUDS) {
				if (!(this.uniforms.get("CloudInfo") instanceof GpuBufferSlice info) || !(this.uniforms.get("CloudFaces") instanceof GpuBufferSlice faces)) {
					return false;
				}
				infoBuffer = VkBridge.vkBuffer(info.buffer());
				infoOffset = info.offset();
				infoSize = info.length();
				facesBuffer = VkBridge.vkBuffer(faces.buffer());
				facesOffset = faces.offset();
				facesSize = faces.length();
			}
			long vertex = this.vertexBuffer != null ? VkBridge.vkBuffer(this.vertexBuffer.buffer()) : 0L;
			long vertexOffset = this.vertexBuffer != null ? this.vertexBuffer.offset() : 0L;
			long index = indexed ? VkBridge.vkBuffer(this.indexBuffer) : 0L;
			int vkIndexType = this.indexType == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16;
			DRAWS.computeIfAbsent(this.category, c -> new ArrayList<>()).add(new GameCapture.Draw(this.category, p, vertex, vertexOffset, index, vkIndexType, count,
				first, baseVertex, VkBridge.vkBuffer(transforms.buffer()), transforms.offset(), transforms.length(),
				VkBridge.vkView(texture.view()), VkBridge.vkSampler(texture.sampler()),
				VkBridge.vkView(light.view()), VkBridge.vkSampler(light.sampler()), infoBuffer, infoOffset, infoSize, facesBuffer, facesOffset, facesSize, 0, 0.0F));
			RECORDED[this.category.ordinal()]++;
			return true;
		}

		@Override
		public RenderPassLayout layout() {
			return this.target != null ? this.target.layout() : RenderPassLayouts.COLOR_ONLY;
		}

		@Override
		public RenderPassLayout.Subpass activeSubpass() {
			return this.target != null ? this.target.activeSubpass() : RenderPassLayouts.COLOR_ONLY.subpass(0);
		}

		@Override
		public void nextSubpass() {
			if (this.target != null) {
				this.target.nextSubpass();
			}
		}

		@Override
		public void pushDebugGroup(Supplier<String> label) {
			if (this.target != null) {
				this.target.pushDebugGroup(label);
			}
		}

		@Override
		public void popDebugGroup() {
			if (this.target != null) {
				this.target.popDebugGroup();
			}
		}

		@Override
		public void writeTimestamp(GpuQueryPool pool, int index) {
			if (this.target != null) {
				this.target.writeTimestamp(pool, index);
			}
		}

		@Override
		public void setPipeline(CompiledRenderPipeline pipeline) {
			this.pipeline = SOURCES.get(pipeline);
			if (this.target != null) {
				this.target.setPipeline(pipeline);
			}
		}

		@Override
		public void setUniform(String name, @Nullable GpuTextureView textureView) {
			setUniform(name, textureView, null);
		}

		@Override
		public void setUniform(String name, @Nullable GpuTextureView textureView, @Nullable GpuSampler sampler) {
			if (textureView != null) {
				this.uniforms.put(name, new Texture(textureView, sampler));
			} else {
				this.uniforms.remove(name);
			}
			if (this.target != null) {
				this.target.setUniform(name, textureView, sampler);
			}
		}

		@Override
		public void setUniform(String name, GpuBuffer value) {
			this.uniforms.put(name, value.slice());
			if (this.target != null) {
				this.target.setUniform(name, value);
			}
		}

		@Override
		public void setUniform(String name, GpuBufferSlice value) {
			this.uniforms.put(name, value);
			if (this.target != null) {
				this.target.setUniform(name, value);
			}
		}

		@Override
		public void pushConstants(ByteBuffer value) {
			if (this.target != null) {
				this.target.pushConstants(value);
			}
		}

		@Override
		public void setViewport(int x, int y, int width, int height) {
			if (this.target != null) {
				this.target.setViewport(x, y, width, height);
			}
		}

		@Override
		public void enableScissor(int x, int y, int width, int height) {
			if (this.target != null) {
				this.target.enableScissor(x, y, width, height);
			}
		}

		@Override
		public void disableScissor() {
			if (this.target != null) {
				this.target.disableScissor();
			}
		}

		@Override
		public void setVertexBuffer(int slot, @Nullable GpuBufferSlice vertexBuffer) {
			if (slot == 0) {
				this.vertexBuffer = vertexBuffer;
			}
			if (this.target != null) {
				this.target.setVertexBuffer(slot, vertexBuffer);
			}
		}

		@Override
		public void setIndexBuffer(GpuBuffer indexBuffer, IndexType indexType) {
			this.indexBuffer = indexBuffer;
			this.indexType = indexType;
			if (this.target != null) {
				this.target.setIndexBuffer(indexBuffer, indexType);
			}
		}

		@Override
		public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
			boolean taken = instanceCount == 1 && firstInstance == 0 && take(true, indexCount, firstIndex, vertexOffset);
			if (this.target != null && (!taken || this.tee)) {
				this.target.drawIndexed(indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
			}
		}

		@Override
		public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
			boolean taken = instanceCount == 1 && firstInstance == 0 && take(false, vertexCount, firstVertex, 0);
			if (this.target != null && (!taken || this.tee)) {
				this.target.draw(vertexCount, instanceCount, firstVertex, firstInstance);
			}
		}

		@Override
		public void multiDrawIndexed(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
			if (this.target != null) {
				this.target.multiDrawIndexed(drawParameters, instanceCount, firstInstance, drawCount);
			}
		}

		@Override
		public void multiDrawIndexed(PointerBuffer firstIndexOffsets, IntBuffer indexCounts, IntBuffer vertexOffsets, int drawCount) {
			if (this.target != null) {
				this.target.multiDrawIndexed(firstIndexOffsets, indexCounts, vertexOffsets, drawCount);
			}
		}

		@Override
		public void drawIndexedIndirect(GpuBufferSlice commands, int drawCount) {
			if (this.target != null) {
				this.target.drawIndexedIndirect(commands, drawCount);
			}
		}

		@Override
		public <T> void drawMultipleIndexed(Collection<RenderPass.Draw<T>> draws, Collection<String> dynamicUniforms, T uniformArgument) {
			if (this.target != null) {
				this.target.drawMultipleIndexed(draws, dynamicUniforms, uniformArgument);
			}
		}

		@Override
		public void multiDraw(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
			if (this.target != null) {
				this.target.multiDraw(drawParameters, instanceCount, firstInstance, drawCount);
			}
		}

		@Override
		public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
			if (this.target != null) {
				this.target.multiDraw(firstVertices, vertexCounts, drawCount);
			}
		}

		@Override
		public void drawIndirect(GpuBufferSlice commands, int drawCount) {
			if (this.target != null) {
				this.target.drawIndirect(commands, drawCount);
			}
		}

		@Override
		public void close() {
		}
	}
}
