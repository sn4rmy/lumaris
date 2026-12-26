package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Kind;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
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
	private final long setLayout;
	private final long pipelineLayout;
	/** Overlay coordinates and normal for vertex formats that lack them: read with stride 0. */
	private final long constantBuffer;
	private final long[] pipelines = new long[Kind.values().length];

	/** Set 3 of the pass in this frame, its storage; 0 without storage. */
	long storageSet;

	/** {@code storageSetLayout}: set 3 of the pass (its storage), 0 if it has none. */
	EntityDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode, long frameSetLayout, long inputSetLayout, long storageSetLayout) {
		this.device = device;
		this.vk = device.vkDevice();
		this.mode = mode;
		this.shadow = mode == Mode.SHADOW;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(5, stack);
			for (int i = 0; i < 3; i++) {
				bindings.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			}
			bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(4).binding(4).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.setLayout = layout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));

			VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
				.pSetLayouts(VkBridge.drawSetLayouts(stack, frameSetLayout, inputSetLayout, layout, storageSetLayout));
			VkBridge.check(vkCreatePipelineLayout(this.vk, layoutInfo, null, out), "vkCreatePipelineLayout");
			long pipelineLayout = out.get(0);
			this.pipelineLayout = pipelineLayout;
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, pipelineLayout, null));

			VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default().size(16).usage(VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO)
				.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VmaAllocationInfo allocInfo = VmaAllocationInfo.calloc(stack);
			VkBridge.check(vmaCreateBuffer(device.vma(), bufferInfo, alloc, buffer, allocation, allocInfo), "vmaCreateBuffer");
			ByteBuffer data = MemoryUtil.memByteBuffer(allocInfo.pMappedData(), 16);
			MemoryUtil.memSet(data, 0);
			data.putShort(0, (short) 0).putShort(2, NO_OVERLAY_V);
			vmaFlushAllocation(device.vma(), allocation.get(0), 0, 16);
			long b = buffer.get(0);
			long a = allocation.get(0);
			this.constantBuffer = b;
			destroyers.add(() -> vmaDestroyBuffer(device.vma(), b, a));
		}
	}

	void createPipelines(Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, OptionConstants options,
		PipelineBuilds builds) throws PackError {
		shaders.texture(2, 0, "the entity texture").texture(2, 1, "the overlay texture").texture(2, 2, "the lightmap")
			.uniforms(2, 3, "the entity pass uniforms", TerrainDraw.UNIFORM_SIZE).uniforms(2, 4, "the entity draw uniforms", 64);
		ProgramStages stages = builds.stages(program, compiler, attributes(shaders));
		for (Kind kind : Kind.values()) {
			if (kind.onlyForRays()) {
				continue;
			}
			builds.add(() -> createPipeline(pass, program, kind, stages, renderPass, options),
				pipeline -> this.pipelines[kind.ordinal()] = pipeline);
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
		return kind.onlyForRays() ? DefaultVertexFormat.ENTITY_GLINT_SPECIAL : kind.blockFormat ? DefaultVertexFormat.BLOCK : DefaultVertexFormat.ENTITY;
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

	private static int offset(VertexFormat format, String name) {
		return format.getElement(name).offset();
	}

	/** The game's vertex layout of a kind of model: 0 position, 1 colour, 2 uv, 3 overlay + entity id, 4 light, 5 normal (ShaderCompiler.ENTITY_HEADER), {@code previous}: 6 last frame's position. */
	private static VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack, Kind kind, boolean previous) {
		VertexFormat format = format(kind);
		VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(previous ? 3 : 2, stack);
		bindings.get(0).binding(0).stride(format.getVertexSize()).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
		bindings.get(1).binding(1).stride(0).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
		VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(previous ? 7 : 6, stack);
		attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(offset(format, "Position"));
		attributes.get(1).location(1).binding(0).format(VK_FORMAT_R8G8B8A8_UNORM).offset(offset(format, "Color"));
		attributes.get(2).location(2).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(offset(format, "UV0"));
		attributes.get(4).location(4).binding(0).format(VK_FORMAT_R16G16_SINT).offset(offset(format, "UV2"));
		if (kind.blockFormat) {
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
	void createDepthPipelines(long renderPass, int colorCount, Consumer<Long> register) throws PackError {
		try (ProgramStages stages = ProgramStages.builtIn(this.vk, "<lumaris:model_depth.vert>", DEPTH_VERTEX, "<lumaris:model_depth.frag>", DEPTH_FRAGMENT)) {
			for (Kind kind : Kind.values()) {
				if (!kind.translucent || kind.onlyForRays()) {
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
					register.accept(pipeline);
				}
			}
		}
	}

	private long createPipeline(Pass pass, Program program, Kind kind, ProgramStages stages, long renderPass, OptionConstants options) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = Pipelines.describe(stack, vertexInput(stack, kind, this.mode == Mode.HAND_MOTION),
				this.shadow || !kind.cull ? VK_CULL_MODE_NONE : VK_CULL_MODE_BACK_BIT, VK_FRONT_FACE_CLOCKWISE,
				pass.colorOutputs().isEmpty() ? null : Blending.states(stack, pass, program, this.mode.blended() ? Blend.OVER : Blend.OFF), this.pipelineLayout, renderPass);
			info.pDepthStencilState(Pipelines.depth(stack, !this.mode.motion(), this.mode != Mode.TRANSLUCENT_HAND && !this.mode.motion(),
				this.shadow ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_GREATER_OR_EQUAL));
			stages.apply(info.get(0), stack, options.info(stack, kind.alphaCutout), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			return Pipelines.graphics(this.vk, stack, info, program.fragment(), "pass '" + pass.name() + "', entities");
		}
	}

	/**
	 * Draws the captured models inside the pass's begun render pass. {@code passUniform} is the pass's LumarisTerrain buffer (its w
	 * component says whether the draw's own model-view applies); samplers stand in where a draw has none of its own.
	 */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, int passUniformSize,
		long linearSampler, long nearestSampler) {
		draw(cmd, stack, draws, frameSet, inputSet, passUniform, 0L, passUniformSize, linearSampler, nearestSampler);
	}

	/** {@code passUniformOffset}: where the pass's LumarisTerrain starts in {@code passUniform} (the shadow pass has one per cascade). */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, long passUniformOffset,
		int passUniformSize, long linearSampler, long nearestSampler) {
		draw(cmd, stack, draws, frameSet, inputSet, passUniform, passUniformOffset, passUniformSize, linearSampler, nearestSampler, 0L, new long[0]);
	}

	/** {@code previousVertices}: for {@link Mode#HAND_MOTION}, last frame's vertices, those of each draw from its place in {@code previousOffsets}. */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, long passUniformOffset,
		int passUniformSize, long linearSampler, long nearestSampler, long previousVertices, long[] previousOffsets) {
		if (draws.isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
		sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(3 * draws.size());
		sizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(2 * draws.size());
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateDescriptorPool(this.vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(draws.size()).pPoolSizes(sizes),
			null, out), "vkCreateDescriptorPool");
		long pool = out.get(0);
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));

		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 0, stack.longs(frameSet, inputSet), null);
		int boundKind = -1;
		for (int i = 0; i < draws.size(); i++) {
			EntityCapture.Draw draw = draws.get(i);
			if (this.pipelines[draw.kind().ordinal()] == 0L) {
				continue;
			}
			try (MemoryStack frame = stack.push()) {
				if (draw.kind().ordinal() != boundKind) {
					boundKind = draw.kind().ordinal();
					vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelines[boundKind]);
				}
				VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(frame).sType$Default().descriptorPool(pool)
					.pSetLayouts(frame.longs(this.setLayout));
				LongBuffer setOut = frame.mallocLong(1);
				VkBridge.check(vkAllocateDescriptorSets(this.vk, allocInfo, setOut), "vkAllocateDescriptorSets");
				long set = setOut.get(0);
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, frame);
				image(frame, writes.get(0), set, 0, draw.textureView(), draw.textureSampler() != 0L ? draw.textureSampler() : nearestSampler);
				image(frame, writes.get(1), set, 1, draw.overlayView(), draw.overlaySampler() != 0L ? draw.overlaySampler() : nearestSampler);
				image(frame, writes.get(2), set, 2, draw.lightmapView(), draw.lightmapSampler() != 0L ? draw.lightmapSampler() : linearSampler);
				writes.get(3).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
					.pBufferInfo(VkDescriptorBufferInfo.calloc(1, frame).buffer(passUniform).offset(passUniformOffset).range(passUniformSize));
				writes.get(4).sType$Default().dstSet(set).dstBinding(4).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
					.pBufferInfo(VkDescriptorBufferInfo.calloc(1, frame).buffer(draw.transformsBuffer()).offset(draw.transformsOffset()).range(draw.transformsSize()));
				vkUpdateDescriptorSets(this.vk, writes, null);
				VkBridge.bindDrawSets(cmd, frame, this.pipelineLayout, set, this.storageSet);
				vkCmdBindIndexBuffer(cmd, draw.indexBuffer(), 0L, draw.vkIndexType());
				if (this.mode == Mode.HAND_MOTION) {
					vkCmdBindVertexBuffers(cmd, 0, frame.longs(draw.vertexBuffer(), this.constantBuffer, previousVertices),
						frame.longs((long) draw.baseVertex() * stride(draw.kind()), 0L, previousOffsets[i]));
					vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), 0, 0);
				} else {
					vkCmdBindVertexBuffers(cmd, 0, frame.longs(draw.vertexBuffer(), this.constantBuffer), frame.longs(0L, 0L));
					vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), draw.baseVertex(), 0);
				}
			}
		}
	}

	private static void image(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long view, long sampler) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
	}
}
