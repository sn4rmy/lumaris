package io.github.sn4rmy.refract.vk;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.refract.entity.EntityCapture;
import io.github.sn4rmy.refract.entity.EntityPipelines.Kind;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackDefinition.Program;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.shader.ShaderInterface;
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
		SHADOW,
		/** Translucent models, blended, writing translucent_depth. */
		TRANSLUCENT,
		/** Translucent parts of the hand, blended, tested against hand_depth without writing it. */
		TRANSLUCENT_HAND;

		boolean blended() {
			return this == TRANSLUCENT || this == TRANSLUCENT_HAND;
		}
	}

	private static final int SPEC_ID_CUTOUT = 1000;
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

	EntityDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode, long frameSetLayout, long inputSetLayout) {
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
				.pSetLayouts(stack.longs(frameSetLayout, inputSetLayout, layout));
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

	void createPipelines(Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, ByteBuffer optionSpecData, int optionCount,
		Consumer<Long> register) throws PackError {
		ByteBuffer vertexSpirv = compiler.compile(program.vertex(), ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		long vertexModule = 0L;
		long fragmentModule = 0L;
		try {
			fragmentSpirv = compiler.compile(program.fragment(), ShaderCompiler.Stage.FRAGMENT);
			shaders.texture(2, 0, "the entity texture", false, false).texture(2, 1, "the overlay texture", false, false).texture(2, 2, "the lightmap", false, false)
				.uniforms(2, 3, "the entity pass uniforms", TerrainDraw.UNIFORM_SIZE).uniforms(2, 4, "the entity draw uniforms", 64);
			attributes(shaders).checkGraphics(compiler, program.vertex(), vertexSpirv, program.fragment(), fragmentSpirv);
			vertexModule = shaderModule(vertexSpirv);
			fragmentModule = shaderModule(fragmentSpirv);
			for (Kind kind : Kind.values()) {
				this.pipelines[kind.ordinal()] = createPipeline(pass, program, kind, vertexModule, fragmentModule, renderPass, optionSpecData, optionCount);
				register.accept(this.pipelines[kind.ordinal()]);
			}
		} finally {
			if (vertexModule != 0L) {
				vkDestroyShaderModule(this.vk, vertexModule, null);
			}
			if (fragmentModule != 0L) {
				vkDestroyShaderModule(this.vk, fragmentModule, null);
			}
			MemoryUtil.memFree(vertexSpirv);
			if (fragmentSpirv != null) {
				MemoryUtil.memFree(fragmentSpirv);
			}
		}
	}

	/** The vertex attributes of {@link #createPipeline}. */
	private static ShaderInterface attributes(ShaderInterface shaders) {
		return shaders.attribute(0, VK_FORMAT_R32G32B32_SFLOAT).attribute(1, VK_FORMAT_R8G8B8A8_UNORM).attribute(2, VK_FORMAT_R32G32_SFLOAT)
			.attribute(3, VK_FORMAT_R16G16_SINT).attribute(4, VK_FORMAT_R16G16_SINT).attribute(5, VK_FORMAT_R8G8B8A8_SNORM);
	}

	private long shaderModule(ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateShaderModule(this.vk, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, out), "vkCreateShaderModule");
			return out.get(0);
		}
	}

	private static int offset(VertexFormat format, String name) {
		return format.getElement(name).offset();
	}

	private long createPipeline(Pass pass, Program program, Kind kind, long vertexModule, long fragmentModule, long renderPass, ByteBuffer optionSpecData,
		int optionCount) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer specData = stack.calloc(4, optionCount * 4 + 4);
			MemoryUtil.memCopy(MemoryUtil.memAddress(optionSpecData), MemoryUtil.memAddress(specData), optionCount * 4L);
			specData.putFloat(optionCount * 4, kind.alphaCutout);
			VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(optionCount + 1, stack);
			for (int i = 0; i < optionCount; i++) {
				entries.get(i).constantID(i).offset(i * 4).size(4);
			}
			entries.get(optionCount).constantID(SPEC_ID_CUTOUT).offset(optionCount * 4).size(4);
			VkSpecializationInfo spec = VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(specData);
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);

			// locations: 0 position, 1 colour, 2 uv, 3 overlay + entity id, 4 light, 5 normal (see ShaderCompiler.ENTITY_HEADER)
			VertexFormat format = kind.blockFormat ? DefaultVertexFormat.BLOCK : DefaultVertexFormat.ENTITY;
			VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(2, stack);
			bindings.get(0).binding(0).stride(format.getVertexSize()).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
			bindings.get(1).binding(1).stride(0).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
			VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(6, stack);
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
			VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
				.pVertexBindingDescriptions(bindings)
				.pVertexAttributeDescriptions(attributes);
			VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
				.topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL)
				.lineWidth(1.0F)
				.frontFace(VK_FRONT_FACE_CLOCKWISE)
				.cullMode(this.shadow || !kind.cull ? VK_CULL_MODE_NONE : VK_CULL_MODE_BACK_BIT);
			VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
				.depthTestEnable(true)
				.depthWriteEnable(this.mode != Mode.TRANSLUCENT_HAND)
				.depthCompareOp(this.shadow ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_GREATER_OR_EQUAL);
			VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
				.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			int count = TerrainDraw.colorOutputs(pass).size();
			VkPipelineColorBlendAttachmentState.Buffer blendAttachments = VkPipelineColorBlendAttachmentState.calloc(Math.max(1, count), stack);
			for (int i = 0; i < count; i++) {
				TerrainDraw.blendState(blendAttachments.get(i), this.mode.blended());
			}
			VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
			if (count > 0) {
				blend.pAttachments(blendAttachments);
			}
			VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
				.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pStages(stages)
				.pVertexInputState(vertexInput)
				.pInputAssemblyState(assembly)
				.pViewportState(viewport)
				.pRasterizationState(raster)
				.pMultisampleState(multisample)
				.pDepthStencilState(depth)
				.pColorBlendState(blend)
				.pDynamicState(dynamic)
				.layout(this.pipelineLayout)
				.renderPass(renderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			int result = vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out);
			if (result != VK_SUCCESS) {
				throw new PackError(program.fragment(), "pass '" + pass.name() + "', entities: vkCreateGraphicsPipelines failed (VkResult " + result + ")");
			}
			return out.get(0);
		}
	}

	/**
	 * Draws the captured models inside the pass's begun render pass. {@code passUniform} is the pass's RefractTerrain buffer (its w
	 * component says whether the draw's own model-view applies); samplers stand in where a draw has none of its own.
	 */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, int passUniformSize,
		long linearSampler, long nearestSampler) {
		draw(cmd, stack, draws, frameSet, inputSet, passUniform, 0L, passUniformSize, linearSampler, nearestSampler);
	}

	/** {@code passUniformOffset}: where the pass's RefractTerrain starts in {@code passUniform} (the shadow pass has one per cascade). */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, long passUniform, long passUniformOffset,
		int passUniformSize, long linearSampler, long nearestSampler) {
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
		for (EntityCapture.Draw draw : draws) {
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
				vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 2, frame.longs(set), null);
				vkCmdBindVertexBuffers(cmd, 0, frame.longs(draw.vertexBuffer(), this.constantBuffer), frame.longs(0L, 0L));
				vkCmdBindIndexBuffer(cmd, draw.indexBuffer(), 0L, draw.vkIndexType());
				vkCmdDrawIndexed(cmd, draw.indexCount(), 1, draw.firstIndex(), draw.baseVertex(), 0);
			}
		}
	}

	private static void image(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long view, long sampler) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
	}
}
