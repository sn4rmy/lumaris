package io.github.sn4rmy.refract.vk;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.pipeline.BlendEquation;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.game.GameCapture;
import io.github.sn4rmy.refract.pack.PackDefinition.Blend;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackDefinition.Program;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.joml.Matrix4f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the game's recorded sky, particle, weather or cloud draws ({@link GameCapture}) with one pack program, inside the render pass
 * of a sky or translucent pass. Pipelines are made the first time a game pipeline shows up: vertex input from its vertex format, its
 * topology and culling, depth writes from its depth state; blending follows the pass ({@link Mode}).
 */
final class GameDraw {
	enum Mode {
		/** The sky pass: no depth, the game's own blending per element (opaque disc, translucent sunrise, additive sun and stars). */
		SKY,
		/** The translucent pass: premultiplied "over" into the layer, depth-tested against translucent_depth. */
		TRANSLUCENT
	}

	static final int UNIFORM_SIZE = 2 * 64;
	private static final int FLAG_COLOR = 1;
	private static final int FLAG_UV = 2;
	private static final int FLAG_LIGHT = 4;
	private static final int FLAG_CLOUDS = 8;

	private final VkDevice vk;
	private final VulkanDevice device;
	private final Mode mode;
	private final String what;
	private final long setLayout;
	private final long pipelineLayout;
	private final long constantBuffer;
	final long uniformBuffer;
	final Barriers.State uniformSync = new Barriers.State();
	private final ByteBuffer uniformBytes;
	private final List<Runnable> destroyers;
	private final Map<RenderPipeline, Long> pipelines = new IdentityHashMap<>();
	private long vertexModule;
	private long fragmentModule;
	private long renderPass;
	private Pass pass;
	private Program program;
	private ByteBuffer specData;
	private int optionCount;
	private VkSpecializationMapEntry.Buffer specEntries;

	/** Set 3 of the pass in this frame, its storage; 0 without storage. */
	long storageSet;

	/** {@code storageSetLayout}: set 3 of the pass (its storage), 0 if it has none. */
	GameDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode, String what, long frameSetLayout, long inputSetLayout, long storageSetLayout) {
		this.device = device;
		this.vk = device.vkDevice();
		this.mode = mode;
		this.what = what;
		this.destroyers = destroyers;
		this.uniformBytes = MemoryUtil.memCalloc(UNIFORM_SIZE);
		destroyers.add(() -> MemoryUtil.memFree(this.uniformBytes));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(6, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			for (int i = 2; i < 5; i++) {
				bindings.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			}
			bindings.get(5).binding(5).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.setLayout = layout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));

			VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
			push.get(0).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS).offset(0).size(16);
			VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
				.pSetLayouts(VkBridge.drawSetLayouts(stack, frameSetLayout, inputSetLayout, layout, storageSetLayout))
				.pPushConstantRanges(push);
			VkBridge.check(vkCreatePipelineLayout(this.vk, layoutInfo, null, out), "vkCreatePipelineLayout");
			long pipelineLayout = out.get(0);
			this.pipelineLayout = pipelineLayout;
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, pipelineLayout, null));

			this.constantBuffer = createBuffer(stack, 32, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT, true);
			this.uniformBuffer = createBuffer(stack, UNIFORM_SIZE, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		}
	}

	private long createBuffer(MemoryStack stack, int size, int usage, boolean zeroed) {
		VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
		VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO);
		if (zeroed) {
			alloc.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
		}
		LongBuffer buffer = stack.mallocLong(1);
		PointerBuffer allocation = stack.mallocPointer(1);
		VmaAllocationInfo allocInfo = VmaAllocationInfo.calloc(stack);
		VkBridge.check(vmaCreateBuffer(this.device.vma(), bufferInfo, alloc, buffer, allocation, allocInfo), "vmaCreateBuffer");
		if (zeroed) {
			MemoryUtil.memSet(allocInfo.pMappedData(), 0, size);
			vmaFlushAllocation(this.device.vma(), allocation.get(0), 0, size);
		}
		long b = buffer.get(0);
		long a = allocation.get(0);
		this.destroyers.add(() -> vmaDestroyBuffer(this.device.vma(), b, a));
		return b;
	}

	/** Compiles the program; pipelines are made later, per game pipeline, for {@code renderPass}. */
	void prepare(Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, ByteBuffer optionSpecData, int optionCount)
		throws PackError {
		ByteBuffer vertexSpirv = compiler.compile(program.vertex(), ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		try {
			fragmentSpirv = compiler.compile(program.fragment(), ShaderCompiler.Stage.FRAGMENT);
			shaders.program(program).texture(2, 0, "the game's texture", false, false).texture(2, 1, "the lightmap", false, false)
				.uniforms(2, 2, "the game pass uniforms", UNIFORM_SIZE).uniforms(2, 3, "the game draw uniforms", 160).uniforms(2, 4, "the cloud uniforms", 48)
				.texelBuffer(2, 5, "the cloud faces", "isamplerBuffer", false).pushConstants(16)
				.attribute(0, VK_FORMAT_R32G32B32_SFLOAT).attribute(1, VK_FORMAT_R8G8B8A8_UNORM).attribute(2, VK_FORMAT_R32G32_SFLOAT).attribute(3, VK_FORMAT_R16G16_SINT)
				.checkGraphics(compiler, program.vertex(), vertexSpirv, program.fragment(), fragmentSpirv);
			long vm = Pipelines.module(this.vk, vertexSpirv);
			this.destroyers.add(() -> Pipelines.destroyModule(this.vk, vm));
			this.vertexModule = vm;
			long fm = Pipelines.module(this.vk, fragmentSpirv);
			this.destroyers.add(() -> Pipelines.destroyModule(this.vk, fm));
			this.fragmentModule = fm;
		} finally {
			MemoryUtil.memFree(vertexSpirv);
			if (fragmentSpirv != null) {
				MemoryUtil.memFree(fragmentSpirv);
			}
		}
		this.renderPass = renderPass;
		this.pass = pass;
		this.program = program;
		this.optionCount = optionCount;
		ByteBuffer spec = MemoryUtil.memAlloc(Math.max(4, optionCount * 4));
		MemoryUtil.memCopy(MemoryUtil.memAddress(optionSpecData), MemoryUtil.memAddress(spec), optionCount * 4L);
		this.specData = spec;
		VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(Math.max(1, optionCount));
		for (int i = 0; i < optionCount; i++) {
			entries.get(i).constantID(i).offset(i * 4).size(4);
		}
		this.specEntries = entries;
		this.destroyers.add(() -> {
			MemoryUtil.memFree(spec);
			entries.free();
		});
		// the pipelines are made lazily but destroyed with the pack
		this.destroyers.add(() -> {
			for (long pipeline : this.pipelines.values()) {
				if (pipeline != 0L) {
					vkDestroyPipeline(this.vk, pipeline, null);
				}
			}
			this.pipelines.clear();
		});
	}


	/** The pipeline for draws of a game pipeline, made on first use; 0 if it cannot be made (the draws are then skipped, logged once). */
	private long pipeline(RenderPipeline source) {
		Long known = this.pipelines.get(source);
		if (known != null) {
			return known;
		}
		long pipeline = 0L;
		try {
			pipeline = createPipeline(source);
		} catch (RuntimeException e) {
			RefractClient.LOGGER.warn("Refract: cannot draw the game's {} with the pack's {} program: {}", source.getLocation(), this.what, e.getMessage());
		}
		this.pipelines.put(source, pipeline);
		return pipeline;
	}

	/** True if the game blends the pipeline's draws (translucent particles), false for opaque ones. */
	static boolean blended(RenderPipeline source) {
		List<ColorTargetState> targets = source.getColorTargetStates();
		return !targets.isEmpty() && targets.getFirst() != null && targets.getFirst().blendFunction().isPresent();
	}

	/** The GAME_* number of {@code <refract_game.glsl>}. */
	private static int element(GameCapture.Draw draw) {
		return switch (draw.category()) {
			case CLOUDS -> 9;
			case WEATHER -> 8;
			case PARTICLES -> blended(draw.pipeline()) ? 7 : 6;
			case SKY -> switch (draw.pipeline().getLocation().getPath()) {
				case "pipeline/sky_disc" -> 1;
				case "pipeline/sunrise_sunset" -> 2;
				case "pipeline/celestial" -> 3;
				case "pipeline/stars" -> 4;
				case "pipeline/end_sky" -> 5;
				default -> 0;
			};
		};
	}

	private static int flags(RenderPipeline source) {
		VertexFormat format = GameCapture.format(source);
		if (format == null) {
			return FLAG_CLOUDS;
		}
		return (format.contains("Color") ? FLAG_COLOR : 0) | (format.contains("UV0") ? FLAG_UV : 0) | (format.contains("UV2") ? FLAG_LIGHT : 0);
	}

	private long createPipeline(RenderPipeline source) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSpecializationInfo spec = VkSpecializationInfo.calloc(stack).pMapEntries(this.specEntries).pData(this.specData);
			if (this.optionCount == 0) {
				spec = null;
			}
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(this.vertexModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(this.fragmentModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);

			// locations: 0 position, 1 colour, 2 uv, 3 light (see ShaderCompiler.GAME_HEADER); missing ones read the zero binding
			VertexFormat format = GameCapture.format(source);
			VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(2, stack);
			bindings.get(0).binding(0).stride(format != null ? format.getVertexSize() : 0).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
			bindings.get(1).binding(1).stride(0).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
			VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(4, stack);
			attribute(attributes.get(0), 0, format, "Position", VK_FORMAT_R32G32B32_SFLOAT);
			attribute(attributes.get(1), 1, format, "Color", VK_FORMAT_R8G8B8A8_UNORM);
			attribute(attributes.get(2), 2, format, "UV0", VK_FORMAT_R32G32_SFLOAT);
			attribute(attributes.get(3), 3, format, "UV2", VK_FORMAT_R16G16_SINT);
			VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
				.pVertexBindingDescriptions(bindings)
				.pVertexAttributeDescriptions(attributes);
			VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
				.topology(VulkanConst.toVk(source.getPrimitiveTopology()));
			VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL)
				.lineWidth(1.0F)
				.frontFace(VK_FRONT_FACE_CLOCKWISE)
				.cullMode(source.isCull() ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE);
			DepthStencilState depthState = source.getDepthStencilState();
			VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default();
			if (this.mode == Mode.TRANSLUCENT) {
				depth.depthTestEnable(depthState != null)
					.depthWriteEnable(depthState != null && depthState.writeDepth())
					.depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
			}
			VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
				.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			VkPipelineColorBlendAttachmentState.Buffer blendAttachments = Blending.states(stack, this.pass, this.program, Blend.OVER);
			if (this.mode == Mode.SKY) {
				// the game's own blending, where the pack does not say otherwise
				List<String> outputs = this.pass.colorOutputs();
				ColorTargetState target = source.getColorTargetStates().isEmpty() ? null : source.getColorTargetStates().getFirst();
				for (int i = 0; i < outputs.size(); i++) {
					if (this.program.writes(outputs.get(i)) && !this.program.blend().containsKey(outputs.get(i))) {
						gameBlend(blendAttachments.get(i), target);
					}
				}
			}
			VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(blendAttachments);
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
				.renderPass(this.renderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(Pipelines.graphics(this.vk, info, out), "vkCreateGraphicsPipelines");
			return out.get(0);
		}
	}

	private static void attribute(VkVertexInputAttributeDescription attribute, int location, VertexFormat format, String name, int vkFormat) {
		VertexFormatElement element = format != null ? format.getElement(name) : null;
		attribute.location(location).format(vkFormat);
		if (element != null) {
			attribute.binding(0).offset(element.offset());
		} else {
			attribute.binding(1).offset(0);
		}
	}

	/** The game's colour blending for this element (the sky pass), or none; alpha accumulates coverage. */
	private static void gameBlend(VkPipelineColorBlendAttachmentState state, ColorTargetState target) {
		state.colorWriteMask(target != null ? VulkanConst.toVk(target) : 0xF);
		BlendFunction function = target != null ? target.blendFunction().orElse(null) : null;
		state.blendEnable(function != null);
		if (function != null) {
			BlendEquation color = function.color();
			state.srcColorBlendFactor(VulkanConst.toVk(color.sourceFactor())).dstColorBlendFactor(VulkanConst.toVk(color.destFactor()))
				.colorBlendOp(VulkanConst.toVk(color.op()))
				.alphaBlendOp(VK_BLEND_OP_ADD);
			// alpha is coverage: additive elements (sun, moon, stars) add light and leave it; the others are put over it
			if (color.destFactor() == BlendFactor.ONE) {
				state.srcAlphaBlendFactor(VK_BLEND_FACTOR_ZERO).dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE);
			} else {
				state.srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE).dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
			}
		}
	}

	/** Records the pass uniform update. Must happen outside a render pass. */
	void updateUniforms(VkCommandBuffer cmd, Matrix4f projection, Matrix4f viewRotation) {
		projection.get(0, this.uniformBytes);
		viewRotation.get(64, this.uniformBytes);
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, this.uniformBytes);
	}

	/** Draws the recorded draws inside the pass's begun render pass. */
	void draw(VkCommandBuffer cmd, MemoryStack stack, List<GameCapture.Draw> draws, long frameSet, long inputSet, long linearSampler,
		long nearestSampler) {
		if (draws.isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
		sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2 * draws.size());
		sizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(3 * draws.size());
		sizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(draws.size());
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateDescriptorPool(this.vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(draws.size()).pPoolSizes(sizes),
			null, out), "vkCreateDescriptorPool");
		long pool = out.get(0);
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));
		// every set needs a texel buffer: draws without clouds get a view of the zero buffer
		long zeroView = bufferView(stack, encoder, this.constantBuffer, 0L, 32L);

		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 0, stack.longs(frameSet, inputSet), null);
		RenderPipeline bound = null;
		for (GameCapture.Draw draw : draws) {
			long pipeline = pipeline(draw.pipeline());
			if (pipeline == 0L) {
				continue;
			}
			try (MemoryStack frame = stack.push()) {
				if (draw.pipeline() != bound) {
					bound = draw.pipeline();
					vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
					vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_ALL_GRAPHICS, 0, frame.ints(flags(bound), element(draw), 0, 0));
				}
				VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(frame).sType$Default().descriptorPool(pool)
					.pSetLayouts(frame.longs(this.setLayout));
				LongBuffer setOut = frame.mallocLong(1);
				VkBridge.check(vkAllocateDescriptorSets(this.vk, allocInfo, setOut), "vkAllocateDescriptorSets");
				long set = setOut.get(0);
				boolean clouds = draw.facesBuffer() != 0L;
				long facesView = clouds ? bufferView(frame, encoder, draw.facesBuffer(), draw.facesOffset(), draw.facesSize()) : zeroView;
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(6, frame);
				image(frame, writes.get(0), set, 0, draw.textureView(), draw.textureSampler() != 0L ? draw.textureSampler() : nearestSampler);
				image(frame, writes.get(1), set, 1, draw.lightmapView(), draw.lightmapSampler() != 0L ? draw.lightmapSampler() : linearSampler);
				uniform(frame, writes.get(2), set, 2, this.uniformBuffer, 0L, UNIFORM_SIZE);
				uniform(frame, writes.get(3), set, 3, draw.transformsBuffer(), draw.transformsOffset(), draw.transformsSize());
				if (clouds) {
					uniform(frame, writes.get(4), set, 4, draw.infoBuffer(), draw.infoOffset(), draw.infoSize());
				} else {
					uniform(frame, writes.get(4), set, 4, this.uniformBuffer, 0L, UNIFORM_SIZE);
				}
				writes.get(5).sType$Default().dstSet(set).dstBinding(5).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
					.pTexelBufferView(frame.longs(facesView));
				vkUpdateDescriptorSets(this.vk, writes, null);
				VkBridge.bindDrawSets(cmd, frame, this.pipelineLayout, set, this.storageSet);
				long vertexBuffer = draw.vertexBuffer() != 0L ? draw.vertexBuffer() : this.constantBuffer;
				vkCmdBindVertexBuffers(cmd, 0, frame.longs(vertexBuffer, this.constantBuffer), frame.longs(draw.vertexBuffer() != 0L ? draw.vertexOffset() : 0L, 0L));
				if (draw.indexBuffer() != 0L) {
					vkCmdBindIndexBuffer(cmd, draw.indexBuffer(), 0L, draw.vkIndexType());
					vkCmdDrawIndexed(cmd, draw.count(), 1, draw.first(), draw.baseVertex(), 0);
				} else {
					vkCmdDraw(cmd, draw.count(), 1, draw.first(), 0);
				}
			}
		}
	}

	private long bufferView(MemoryStack stack, VulkanCommandEncoder encoder, long buffer, long offset, long size) {
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateBufferView(this.vk, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(buffer).format(VK_FORMAT_R8_SINT)
			.offset(offset).range(size), null, out), "vkCreateBufferView");
		long view = out.get(0);
		encoder.queueForDestroy(() -> vkDestroyBufferView(this.vk, view, null));
		return view;
	}

	private static void image(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long view, long sampler) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
	}

	private static void uniform(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long buffer, long offset, long size) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer).offset(offset).range(size));
	}
}
