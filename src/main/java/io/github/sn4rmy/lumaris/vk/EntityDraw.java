package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Kind;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the game's models of the frame ({@link EntityCapture}) with the entity or hand program of a terrain, shadow or translucent
 * pass, inside that pass's render pass, from the game's own staged vertex buffers.
 */
final class EntityDraw {
	enum Mode {
		/** Opaque models into the gbuffer, writing depth. */
		GBUFFER,
		MOTION,
		/** The hand into motion_vectors, with last frame's vertices next to this frame's ({@link HandMotion}). */
		HAND_MOTION,
		SHADOW,
		/** Translucent models, blended, writing translucent_depth. */
		TRANSLUCENT,
		/** Translucent parts of the hand, blended, tested against hand_depth without writing it. */
		TRANSLUCENT_HAND,
		/**
		 * The mostly opaque pixels of translucent models (player skins) into the game's depth, at the end of the terrain pass, with
		 * Lumaris's own shaders: the translucent pass draws these models only after the game's main pass, and without their depth the
		 * game's block outline, particles and name tags behind a player would be drawn over it.
		 */
		DEPTH;

		boolean blended() {
			return this == TRANSLUCENT || this == TRANSLUCENT_HAND;
		}

		boolean motion() {
			return this == MOTION || this == HAND_MOTION;
		}
	}

	private static final String DEPTH_VERTEX = """
		#version 460
		#define LUMARIS_VERTEX_SHADER 1
		#include <lumaris_entity.glsl>
		layout(location = 0) out vec2 uv;
		layout(location = 1) out float alpha;

		void main() {
		    EntityVertex v = entityVertex();
		    uv = v.uv;
		    alpha = v.color.a;
		    gl_Position = entityClipPosition(v.position);
		}
		""";
	private static final String DEPTH_FRAGMENT = """
		#version 460
		#include <lumaris_entity.glsl>
		layout(location = 0) in vec2 uv;
		layout(location = 1) in float alpha;

		void main() {
		    if (texture(entityTexture, uv).a * alpha < 0.5) discard;
		}
		""";
	/** {@code OverlayTexture.NO_OVERLAY}: u = 0, v = 10. */
	private static final short NO_OVERLAY_V = 10;

	private final VkDevice vk;
	private final VulkanDevice device;
	private final Mode mode;
	private final boolean shadow;
	private final List<Runnable> destroyers;
	private final long frameSetLayout;
	private final long inputSetLayout;
	private final long storageSetLayout;
	/** Both made by {@link #layout}, once the shaders are known. */
	private long setLayout;
	private long pipelineLayout;
	/** The binding of the game's vertex buffer, for programs that ask for the other corners of a face. */
	private static final int VERTICES = 5;
	private boolean readsVertices;
	/** The bindings of the material maps of the texture ({@link MaterialMaps}). */
	private static final int NORMAL_MAP = 6;
	private static final int SPECULAR_MAP = 7;
	private boolean readsNormals;
	private boolean readsSpecular;
	private long mapSampler;
	/** What a vertex format lacks, read with stride 0: overlay coordinates, normal, colour, light, texture coordinates (4, 4, 4, 4, 8 bytes). */
	private final long constantBuffer;
	private static final int CONSTANTS = 24;
	/** The lightmap coordinate of light 15. */
	private static final short FULL_LIGHT = 240;
	private final long[] pipelines = new long[Kind.values().length];
	private final long[] blockEntityPipelines = new long[Kind.values().length];

	/** Set 3 of the pass in this frame, its storage; 0 without storage. */
	long storageSet;

	/** {@code storageSetLayout}: set 3 of the pass (its storage), 0 if it has none. */
	EntityDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode, long frameSetLayout, long inputSetLayout, long storageSetLayout) {
		this.device = device;
		this.vk = device.vkDevice();
		this.mode = mode;
		this.shadow = mode == Mode.SHADOW;
		this.destroyers = destroyers;
		this.frameSetLayout = frameSetLayout;
		this.inputSetLayout = inputSetLayout;
		this.storageSetLayout = storageSetLayout;
		PackBuffer constants = PackBuffer.host(device, CONSTANTS, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT).until(destroyers);
		ByteBuffer data = constants.data(0, CONSTANTS);
		MemoryUtil.memSet(data, 0);
		data.putShort(2, NO_OVERLAY_V);
		data.putInt(8, -1);
		data.putShort(12, FULL_LIGHT).putShort(14, FULL_LIGHT);
		constants.flush(0, CONSTANTS);
		this.constantBuffer = constants.handle();
	}

	/** Two textures fewer without maps: some GPUs allow a pass only 16. */
	private void layout(boolean maps) {
		int[] types = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
			VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER,
			VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER};
		this.setLayout = Descriptors.setLayout(this.vk, this.destroyers, VK_SHADER_STAGE_ALL_GRAPHICS, maps ? types : Arrays.copyOf(types, NORMAL_MAP));
		this.pipelineLayout = Descriptors.pipelineLayout(this.vk, this.destroyers, 0, 0,
			Descriptors.drawSetLayouts(this.frameSetLayout, this.inputSetLayout, this.setLayout, this.storageSetLayout));
	}

	/** Its shaders read the maps of the models' textures. */
	boolean readsMaps() {
		return this.readsNormals || this.readsSpecular;
	}

	void createPipelines(Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, OptionConstants options, PipelineBuilds builds) throws PackError {
		createPipelines(pass, program, Map.of(), Set.of(), compiler, shaders, renderPass, options, builds);
	}

	/** {@code program}: null if the pass draws only {@code parts}, of which those kinds are drawn that are in {@code kinds}. */
	void createPipelines(Pass pass, @Nullable Program program, Map<ModelPart, Program> parts, Set<Kind> kinds, ShaderCompiler compiler, ShaderInterface shaders, long renderPass,
		OptionConstants options, PipelineBuilds builds) throws PackError {
		shaders.texture(2, 0, "the entity texture").texture(2, 1, "the overlay texture").texture(2, 2, "the lightmap")
			.uniforms(2, 3, "the entity pass uniforms", TerrainDraw.UNIFORM_SIZE).uniforms(2, 4, "the entity draw uniforms", 64)
			.texelBuffer(2, VERTICES, "the vertices of the models", "usamplerBuffer", true)
			.texture(2, NORMAL_MAP, "the normal map").texture(2, SPECULAR_MAP, "the specular map");
		attributes(shaders);
		List<Program> programs = new ArrayList<>(parts.values());
		Program blockEntities = program == null ? null : program.others().get(Program.BLOCK_ENTITIES);
		if (program != null) {
			programs.add(program);
		}
		if (blockEntities != null) {
			programs.add(blockEntities);
		}
		Map<Program, ProgramStages> compiled = new IdentityHashMap<>();
		for (Program one : programs) {
			if (!compiled.containsKey(one)) {
				compiled.put(one, builds.stages(one, compiler, shaders));
			}
		}
		this.readsVertices = shaders.used(2, VERTICES);
		this.readsNormals = shaders.used(2, NORMAL_MAP);
		this.readsSpecular = shaders.used(2, SPECULAR_MAP);
		layout(readsMaps());
		if (readsMaps()) {
			this.mapSampler = VkBridge.createSampler(this.vk, true, VK_SAMPLER_ADDRESS_MODE_REPEAT, VK_LOD_CLAMP_NONE);
			this.destroyers.add(() -> vkDestroySampler(this.vk, this.mapSampler, null));
		}
		if (program != null) {
			createPipelines(pass, program, compiled.get(program), renderPass, options, builds, this.pipelines);
		}
		if (blockEntities != null) {
			createPipelines(pass, blockEntities, compiled.get(blockEntities), renderPass, options, builds, this.blockEntityPipelines);
		}
		for (Map.Entry<ModelPart, Program> part : parts.entrySet()) {
			Program own = part.getValue();
			ProgramStages stages = compiled.get(own);
			for (Kind kind : kinds) {
				if (kind.part == part.getKey() && kind.translucent == this.mode.blended()) {
					builds.add(() -> createPipeline(pass, own, kind, stages, renderPass, options), pipeline -> this.pipelines[kind.ordinal()] = pipeline);
				}
			}
		}
	}

	private void createPipelines(Pass pass, Program program, ProgramStages stages, long renderPass, OptionConstants options, PipelineBuilds builds, long[] into) {
		for (Kind kind : Kind.values()) {
			if (kind.onlyForRays() || kind.part != null || kind == Kind.PATTERN && !this.mode.blended()) {
				continue;
			}
			builds.add(() -> createPipeline(pass, program, kind, stages, renderPass, options),
				pipeline -> into[kind.ordinal()] = pipeline);
		}
	}

	/** The vertex attributes of {@link #createPipeline}. */
	private ShaderInterface attributes(ShaderInterface shaders) {
		if (this.mode == Mode.HAND_MOTION) {
			shaders.attribute(6, VK_FORMAT_R32G32B32_SFLOAT);
		}
		return shaders.attribute(0, VK_FORMAT_R32G32B32_SFLOAT).attribute(1, VK_FORMAT_R8G8B8A8_UNORM).attribute(2, VK_FORMAT_R32G32_SFLOAT)
			.attribute(3, VK_FORMAT_R16G16_SINT).attribute(4, VK_FORMAT_R16G16_SINT).attribute(5, VK_FORMAT_R8G8B8A8_SNORM);
	}


	private static VertexFormat format(Kind kind) {
		return kind.endPortal() ? DefaultVertexFormat.POSITION : kind.onlyForRays() ? DefaultVertexFormat.ENTITY_GLINT_SPECIAL : kind.blockFormat ? DefaultVertexFormat.BLOCK : DefaultVertexFormat.ENTITY;
	}

	/** Bytes of one vertex. */
	static int stride(Kind kind) {
		return format(kind).getVertexSize();
	}

	/** The same for {@link io.github.sn4rmy.lumaris.shader.RayShaders#models}: words of a vertex, then where colour, uv, overlay (0: none) and light are. */
	static int wordLayout(Kind kind) {
		VertexFormat format = format(kind);
		int overlay = kind.blockFormat ? 0 : offset(format, "UV1") / 4;
		return stride(kind) / 4 | offset(format, "Color") / 4 << 4 | offset(format, "UV0") / 4 << 8 | overlay << 12 | offset(format, "UV2") / 4 << 16;
	}

	/** {@code lumaris_entityLayout}: words of a vertex, and the first one of its uv above them; 0 for vertices without. Bit 16: cracks, with a {@link BlockMark}. */
	private static int cornerLayout(Kind kind) {
		return kind.endPortal() ? 0 : stride(kind) / 4 | offset(format(kind), "UV0") / 4 << 8 | (kind.cracks() ? 1 << 16 : 0);
	}

	private static int offset(VertexFormat format, String name) {
		return format.getElement(name).offset();
	}

	/** The game's vertex layout of a kind of model: 0 position, 1 colour, 2 uv, 3 overlay + entity id, 4 light, 5 normal (lumaris_entity.glsl), {@code previous}: 6 last frame's position. */
	private static VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack, Kind kind, boolean previous) {
		VertexFormat format = format(kind);
		VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(previous ? 3 : 2, stack);
		bindings.get(0).binding(0).stride(format.getVertexSize()).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
		bindings.get(1).binding(1).stride(0).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
		VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(previous ? 7 : 6, stack);
		attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(offset(format, "Position"));
		boolean bare = kind.endPortal();
		int own = bare ? 1 : 0;
		attributes.get(1).location(1).binding(own).format(VK_FORMAT_R8G8B8A8_UNORM).offset(bare ? 8 : offset(format, "Color"));
		attributes.get(2).location(2).binding(own).format(VK_FORMAT_R32G32_SFLOAT).offset(bare ? 16 : offset(format, "UV0"));
		attributes.get(4).location(4).binding(own).format(VK_FORMAT_R16G16_SINT).offset(bare ? 12 : offset(format, "UV2"));
		if (kind.blockFormat || bare) {
			attributes.get(3).location(3).binding(1).format(VK_FORMAT_R16G16_SINT).offset(0);
			attributes.get(5).location(5).binding(1).format(VK_FORMAT_R8G8B8A8_SNORM).offset(4);
		} else {
			attributes.get(3).location(3).binding(0).format(VK_FORMAT_R16G16_SINT).offset(offset(format, "UV1"));
			attributes.get(5).location(5).binding(0).format(VK_FORMAT_R8G8B8A8_SNORM).offset(offset(format, "Normal"));
		}
		if (previous) {
			bindings.get(2).binding(2).stride(format.getVertexSize()).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
			attributes.get(6).location(6).binding(2).format(VK_FORMAT_R32G32B32_SFLOAT).offset(offset(format, "Position"));
		}
		return VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
			.pVertexBindingDescriptions(bindings)
			.pVertexAttributeDescriptions(attributes);
	}

	/**
	 * {@link Mode#DEPTH}: pipelines for the translucent kinds inside the terrain pass's render pass ({@code colorCount} colour
	 * attachments, none written). The same transform as the entity programs (an invariant gl_Position) and a small bias away from the
	 * camera, so the translucent pass's own draws of these models still pass the depth test.
	 */
	void createDepthPipelines(long renderPass, int colorCount, List<Runnable> destroyers) throws PackError {
		layout(false);
		try (ProgramStages stages = ProgramStages.builtIn(this.vk, "<lumaris:model_depth.vert>", DEPTH_VERTEX, "<lumaris:model_depth.frag>", DEPTH_FRAGMENT)) {
			for (Kind kind : Kind.values()) {
				if (!kind.translucent || kind.onlyForRays() || kind.part != null || kind == Kind.PATTERN) {
					continue;
				}
				try (MemoryStack stack = MemoryStack.stackPush()) {
					// calloc: blending off, nothing written
					var info = Pipelines.describe(stack, vertexInput(stack, kind, false), kind.cull ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE, VK_FRONT_FACE_CLOCKWISE,
						colorCount > 0 ? VkPipelineColorBlendAttachmentState.calloc(colorCount, stack) : null, this.pipelineLayout, renderPass);
					// reverse-Z: negative is away from the camera
					info.pRasterizationState().depthBiasEnable(true).depthBiasConstantFactor(-2.0F).depthBiasSlopeFactor(-1.0F);
					info.pDepthStencilState(Pipelines.depth(stack, true, true, VK_COMPARE_OP_GREATER_OR_EQUAL));
					stages.apply(info.get(0), stack, null, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
					long pipeline = Pipelines.graphics(this.vk, stack, info);
					this.pipelines[kind.ordinal()] = pipeline;
					destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null));
				}
			}
		}
	}

	private long createPipeline(Pass pass, Program program, Kind kind, ProgramStages stages, long renderPass, OptionConstants options) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = Pipelines.describe(stack, vertexInput(stack, kind, this.mode == Mode.HAND_MOTION),
				this.shadow || !kind.cull ? VK_CULL_MODE_NONE : VK_CULL_MODE_BACK_BIT, VK_FRONT_FACE_CLOCKWISE,
				pass.colorOutputs().isEmpty() ? null : Blending.states(stack, pass, program, this.mode.blended() ? Blend.OVER : Blend.OFF), this.pipelineLayout, renderPass);
			if (kind.cracks()) {
				// as the game does: right on the face of the block, reverse-Z
				info.pRasterizationState().depthBiasEnable(true).depthBiasConstantFactor(10.0F).depthBiasSlopeFactor(1.0F);
			}
			info.pDepthStencilState(Pipelines.depth(stack, !this.mode.motion(), this.mode != Mode.TRANSLUCENT_HAND && !this.mode.motion() && !kind.overlay(),
				this.shadow ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_GREATER_OR_EQUAL));
			stages.apply(info.get(0), stack, options.info(stack, kind.alphaCutout, cornerLayout(kind)), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			return Pipelines.graphics(this.vk, stack, info, program.fragment(), "pass '" + pass.name() + "', entities");
		}
	}

	/** The vertices of end portals have no room for the id of their entity group: it goes along as the number of the instance. */
	private static int endPortalId(Kind kind) {
		return switch (kind) {
			case END_PORTAL -> EntityTags.groupId(BlockEntityTypes.END_PORTAL, Blocks.END_PORTAL.defaultBlockState());
			case END_GATEWAY -> EntityTags.groupId(BlockEntityTypes.END_GATEWAY, Blocks.END_GATEWAY.defaultBlockState());
			default -> 0;
		};
	}

	/**
	 * Draws the captured models inside the pass's begun render pass. {@code passUniform} is the pass's LumarisTerrain buffer (its w
	 * component says whether the draw's own model-view applies); samplers stand in where a draw has none of its own.
	 */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform,
		long linearSampler, long nearestSampler) {
		draw(cmd, stack, draws, frameSet, inputSet, passUniform, 0L, linearSampler, nearestSampler);
	}

	/** {@code passUniformOffset}: where the pass's LumarisTerrain starts in {@code passUniform} (the shadow pass has one per cascade). */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, long passUniformOffset,
		long linearSampler, long nearestSampler) {
		draw(cmd, stack, draws, frameSet, inputSet, passUniform, passUniformOffset, linearSampler, nearestSampler, 0L, new long[0]);
	}

	/** {@code previousVertices}: for {@link Mode#HAND_MOTION}, last frame's vertices, those of each draw from its place in {@code previousOffsets}. */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, long passUniformOffset,
		long linearSampler, long nearestSampler, long previousVertices, long[] previousOffsets) {
		if (draws.isEmpty()) {
			return;
		}
		long pool = Descriptors.framePool(this.device, draws.size(), VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, (readsMaps() ? 5 : 3) * draws.size(),
			VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 2 * draws.size(), VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER, draws.size());
		Map<Long, Long> vertexViews = new HashMap<>();

		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 0, stack.longs(frameSet, inputSet), null);
		int boundKind = -1;
		for (int i = 0; i < draws.size(); i++) {
			EntityCapture.Draw draw = draws.get(i);
			if (this.pipelines[draw.kind().ordinal()] == 0L) {
				continue;
			}
			try (MemoryStack frame = stack.push()) {
				long blockEntities = this.blockEntityPipelines[draw.kind().ordinal()];
				if (draw.kind().ordinal() != boundKind || blockEntities != 0L) {
					boundKind = draw.kind().ordinal();
					vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelines[boundKind]);
				}
				long set = Descriptors.allocate(this.vk, pool, this.setLayout);
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5 + (this.readsVertices ? 1 : 0) + (readsMaps() ? 2 : 0), frame);
				Descriptors.texture(frame, writes.get(0), set, 0, draw.textureView(), draw.textureSampler() != 0L ? draw.textureSampler() : nearestSampler);
				Descriptors.texture(frame, writes.get(1), set, 1, draw.overlayView(), draw.overlaySampler() != 0L ? draw.overlaySampler() : nearestSampler);
				Descriptors.texture(frame, writes.get(2), set, 2, draw.lightmapView(), draw.lightmapSampler() != 0L ? draw.lightmapSampler() : linearSampler);
				Descriptors.uniforms(frame, writes.get(3), set, 3, passUniform, passUniformOffset, TerrainDraw.UNIFORM_SIZE);
				Descriptors.uniforms(frame, writes.get(4), set, 4, draw.transformsBuffer(), draw.transformsOffset(), draw.transformsSize());
				if (this.readsVertices) {
					long buffer = draw.readable() ? draw.vertexBuffer() : this.constantBuffer;
					writes.get(5).sType$Default().dstSet(set).dstBinding(VERTICES).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
						.pTexelBufferView(frame.longs(vertexViews.computeIfAbsent(buffer, this::bufferView)));
				}
				if (readsMaps()) {
					int next = this.readsVertices ? 6 : 5;
					Descriptors.texture(frame, writes.get(next), set, NORMAL_MAP, MaterialMaps.view(this.readsNormals ? draw.texture() : null, MaterialMaps.Layer.NORMAL), this.mapSampler);
					Descriptors.texture(frame, writes.get(next + 1), set, SPECULAR_MAP, MaterialMaps.view(this.readsSpecular ? draw.texture() : null, MaterialMaps.Layer.SPECULAR),
						this.mapSampler);
				}
				vkUpdateDescriptorSets(this.vk, writes, null);
				Descriptors.bindDrawSets(cmd, frame, this.pipelineLayout, set, this.storageSet);
				vkCmdBindIndexBuffer(cmd, draw.indexBuffer(), 0L, draw.vkIndexType());
				if (this.mode == Mode.HAND_MOTION) {
					vkCmdBindVertexBuffers(cmd, 0, frame.longs(draw.vertexBuffer(), this.constantBuffer, previousVertices),
						frame.longs((long) draw.baseVertex() * stride(draw.kind()), 0L, previousOffsets[i]));
					vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), 0, 0);
				} else {
					vkCmdBindVertexBuffers(cmd, 0, frame.longs(draw.vertexBuffer(), this.constantBuffer), frame.longs(0L, 0L));
					vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), draw.baseVertex(), endPortalId(draw.kind()));
					if (blockEntities != 0L) {
						vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blockEntities);
						vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), draw.baseVertex(), 0);
					}
				}
			}
		}
	}

	/** The words of a buffer for this frame. */
	private long bufferView(long buffer) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateBufferView(this.vk, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(buffer).format(VK_FORMAT_R32_UINT)
				.range(VK_WHOLE_SIZE), null, out), "vkCreateBufferView");
			long view = out.get(0);
			VkBridge.encoder(this.device).queueForDestroy(() -> vkDestroyBufferView(this.vk, view, null));
			return view;
		}
	}
}
