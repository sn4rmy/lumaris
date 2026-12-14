package io.github.sn4rmy.refract.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.mixin.DrawIndirectAccessor;
import io.github.sn4rmy.refract.mixin.VulkanGpuSamplerAccessor;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.shadow.ShadowSections;
import io.github.sn4rmy.refract.terrain.ExternalTerrain;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.pipeline.variant.TerrainRenderPipelineVariant;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the game's opaque terrain with a pack's shaders, from the game's own chunk buffers. Two uses:
 * <ul>
 * <li>terrain pass: replays the indirect draws the game recorded for the camera this frame, into the pack's targets, depth-tested
 * against the game's depth buffer without writing it;</li>
 * <li>shadow pass: draws the sections inside the shadow frustum (own list and indirect commands, see {@link ShadowSections}) into
 * {@code shadow_depth}.</li>
 * </ul>
 * When another mod draws the terrain ({@link ExternalTerrain}, e.g. Sodium), the terrain pass draws that mod's sections from its
 * meshes instead, with the matching {@code <refract_terrain.glsl>} and vertex input.
 */
final class TerrainDraw {
	/** std140 RefractTerrain: two mat4, ivec4, vec4. */
	static final int UNIFORM_SIZE = 2 * 64 + 2 * 16;
	/** Instance data per chunk section: ivec3 position, float visibility, ivec2 buffer offsets (DynamicGpuData.ChunkSectionInfo). */
	private static final int SECTION_INFO_STRIDE = 24;
	private static final int DRAW_COMMAND_STRIDE = 20;
	private static final int TEXEL_SIZE = 16;
	private static final int SPEC_ID_CUTOUT = 1000;
	private static final ChunkSectionLayer[] LAYERS = ShadowSections.LAYERS;

	/** Draws sharing buffers: {@code drawCount} indirect commands at {@code commandOffset} of {@code commandBuffer}. */
	private record DrawGroup(int layer, GpuBufferSlice vertexBuffer, @Nullable GpuBuffer indexBuffer, long indexOffset,
		@Nullable IndexType indexType, long commandBuffer, long commandOffset, int drawCount) {}

	private final VulkanDevice device;
	private final VkDevice vk;
	private final boolean shadow;
	final long setLayout;
	final long uniformBuffer;
	final Barriers.State uniformSync = new Barriers.State();
	private final ByteBuffer uniformBytes;
	private final long[] pipelines = new long[LAYERS.length];
	private final List<Runnable> destroyers;
	/** Terrain pass only: clears the targets where the first-person hand is (see {@link #drawHandCutout}). */
	long handSetLayout;
	private long handPipelineLayout;
	private long handPipeline;
	/** Instance data and indirect commands built on the CPU each frame: shadow pass, and terrain pass with an external renderer. */
	private @Nullable HostRing shadowBuffers;
	private final @Nullable ExternalTerrain external;
	private final IntArrayList externalInstances = new IntArrayList();
	private final IntArrayList externalCommands = new IntArrayList();
	private boolean loggedExternalWait;
	private final ShadowSections shadowSections = new ShadowSections();
	private boolean loggedShadowSections;
	private static boolean warnedNoCapture;
	private static boolean warnedNoShadowTerrain;

	static String header() {
		ExternalTerrain external = ExternalTerrain.active();
		if (external != null) {
			return external.terrainHeader();
		}
		TerrainRenderPipelineVariant v = TerrainRenderPipelineVariant.SOLID;
		return ShaderCompiler.terrainHeader(v.vertexFaceSize() / TEXEL_SIZE, v.vertexBakedFaceSize() / TEXEL_SIZE, v.vertexBakedFaceSize() / 4 / TEXEL_SIZE);
	}

	TerrainDraw(VulkanDevice device, List<Runnable> destroyers, boolean shadow) {
		this.device = device;
		this.vk = device.vkDevice();
		this.shadow = shadow;
		this.destroyers = destroyers;
		this.uniformBytes = MemoryUtil.memCalloc(UNIFORM_SIZE);
		destroyers.add(() -> MemoryUtil.memFree(this.uniformBytes));
		// pack shaders are compiled against the external header, so both passes need its vertex input
		this.external = ExternalTerrain.active();
		if (shadow || this.external != null) {
			HostRing ring = new HostRing(device, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			this.shadowBuffers = ring;
			destroyers.add(ring::destroy);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(4, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, info, null, out), "vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.setLayout = layout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));

			VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
				.size(UNIFORM_SIZE)
				.usage(VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(device.vma(), bufferInfo, alloc, buffer, allocation, null), "vmaCreateBuffer");
			long b = buffer.get(0);
			long a = allocation.get(0);
			this.uniformBuffer = b;
			destroyers.add(() -> vmaDestroyBuffer(device.vma(), b, a));
		}
	}

	/**
	 * Terrain pass: the color targets are cleared, the game's depth is loaded and tested. Shadow pass: no color targets, the depth
	 * target is cleared and written.
	 */
	long renderPass(List<Integer> colorFormats, int depthFormat, Consumer<Long> register) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int count = colorFormats.size();
			VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(count + 1, stack);
			VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(Math.max(1, count), stack);
			for (int i = 0; i < count; i++) {
				attachments.get(i)
					.format(colorFormats.get(i))
					.samples(VK_SAMPLE_COUNT_1_BIT)
					.loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
					.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
					.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
					.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
					.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
					.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
				refs.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_GENERAL);
			}
			attachments.get(count)
				.format(depthFormat)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.loadOp(this.shadow ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
				.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
				.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
				.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
				.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
				.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
			VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack).attachment(count).layout(VK_IMAGE_LAYOUT_GENERAL);
			VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
			subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(count).pDepthStencilAttachment(depthRef);
			if (count > 0) {
				subpass.get(0).pColorAttachments(refs);
			}
			VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments).pSubpasses(subpass);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateRenderPass(this.vk, info, null, out), "vkCreateRenderPass");
			long renderPass = out.get(0);
			register.accept(renderPass);
			return renderPass;
		}
	}

	/** One pipeline per opaque layer; the cutout one gets the game's alpha threshold as specialization constant 1000. */
	void createPipelines(Pass pass, ShaderCompiler compiler, long pipelineLayout, long renderPass, ByteBuffer optionSpecData, int optionCount,
		Consumer<Long> register) throws PackError {
		ByteBuffer vertexSpirv = compiler.compile(pass.vertex(), ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		long vertexModule = 0L;
		long fragmentModule = 0L;
		try {
			fragmentSpirv = compiler.compile(pass.fragment(), ShaderCompiler.Stage.FRAGMENT);
			vertexModule = shaderModule(vertexSpirv);
			fragmentModule = shaderModule(fragmentSpirv);
			for (int i = 0; i < LAYERS.length; i++) {
				TerrainRenderPipelineVariant variant = LAYERS[i] == ChunkSectionLayer.CUTOUT ? TerrainRenderPipelineVariant.CUTOUT : TerrainRenderPipelineVariant.SOLID;
				float cutout = variant.hasAlphaCutout() ? variant.alphaCutoutThreshold() : 0.0F;
				this.pipelines[i] = createPipeline(pass, vertexModule, fragmentModule, pipelineLayout, renderPass, optionSpecData, optionCount, cutout);
				register.accept(this.pipelines[i]);
			}
			if (!this.shadow) {
				createHandCutout(pass.outputs().size(), renderPass);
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

	/**
	 * The game draws the hand with its own projection and then writes its depth into the main depth buffer, so the hand's depth is
	 * not comparable to the terrain's: a block closer to the eye than the hand model passes the depth test and covers the hand.
	 * A full-screen draw after the terrain therefore resets every target to 0 where the hand's own depth buffer has the hand.
	 */
	private void createHandCutout(int outputs, long renderPass) throws PackError {
		StringBuilder fragment = new StringBuilder("""
			#version 460
			layout(set = 0, binding = 0) uniform sampler2D handDepth;
			""");
		for (int i = 0; i < outputs; i++) {
			fragment.append("layout(location = ").append(i).append(") out vec4 out").append(i).append(";\n");
		}
		fragment.append("void main() {\n    if (texelFetch(handDepth, ivec2(gl_FragCoord.xy), 0).r == 0.0) discard;\n");
		for (int i = 0; i < outputs; i++) {
			fragment.append("    out").append(i).append(" = vec4(0.0);\n");
		}
		fragment.append("}\n");

		ByteBuffer vertexSpirv = ShaderCompiler.compileInternal("<refract:fullscreen.vert>", ShaderCompiler.FULLSCREEN_VERTEX, ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		long vertexModule = 0L;
		long fragmentModule = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			fragmentSpirv = ShaderCompiler.compileInternal("<refract:hand_cutout.frag>", fragment.toString(), ShaderCompiler.Stage.FRAGMENT);
			vertexModule = shaderModule(vertexSpirv);
			fragmentModule = shaderModule(fragmentSpirv);

			VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
			binding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(binding), null, out),
				"vkCreateDescriptorSetLayout");
			long setLayout = out.get(0);
			this.handSetLayout = setLayout;
			this.destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, setLayout, null));
			VkBridge.check(vkCreatePipelineLayout(this.vk, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout)), null, out),
				"vkCreatePipelineLayout");
			long layout = out.get(0);
			this.handPipelineLayout = layout;
			this.destroyers.add(() -> vkDestroyPipelineLayout(this.vk, layout, null));

			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main"));
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main"));
			VkPipelineColorBlendAttachmentState.Buffer blendAttachments = VkPipelineColorBlendAttachmentState.calloc(outputs, stack);
			for (int i = 0; i < outputs; i++) {
				blendAttachments.get(i).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
			}
			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pStages(stages)
				.pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
				.pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
				.pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
				.pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE).lineWidth(1.0F))
				.pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
				.pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default())
				.pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(blendAttachments))
				.pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
				.layout(layout)
				.renderPass(renderPass)
				.subpass(0);
			VkBridge.check(vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out), "vkCreateGraphicsPipelines (hand cutout)");
			long pipeline = out.get(0);
			this.handPipeline = pipeline;
			this.destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null));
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

	/** Terrain pass, after the terrain draws and inside the same render pass: see {@link #createHandCutout}. */
	void drawHandCutout(VkCommandBuffer cmd, MemoryStack stack, long handSet) {
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.handPipeline);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.handPipelineLayout, 0, stack.longs(handSet), null);
		vkCmdDraw(cmd, 3, 1, 0, 0);
	}

	private long shaderModule(ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateShaderModule(this.vk, info, null, out), "vkCreateShaderModule");
			return out.get(0);
		}
	}

	private long createPipeline(Pass pass, long vertexModule, long fragmentModule, long pipelineLayout, long renderPass, ByteBuffer optionSpecData,
		int optionCount, float cutout) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer specData = stack.calloc(4, optionCount * 4 + 4);
			MemoryUtil.memCopy(MemoryUtil.memAddress(optionSpecData), MemoryUtil.memAddress(specData), optionCount * 4L);
			specData.putFloat(optionCount * 4, cutout);
			VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(optionCount + 1, stack);
			for (int i = 0; i < optionCount; i++) {
				entries.get(i).constantID(i).offset(i * 4).size(4);
			}
			entries.get(optionCount).constantID(SPEC_ID_CUTOUT).offset(optionCount * 4).size(4);
			VkSpecializationInfo spec = VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(specData);

			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);

			VkPipelineVertexInputStateCreateInfo vertexInput;
			if (this.external != null) {
				vertexInput = this.external.vertexInput(stack);
			} else {
				VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
				binding.get(0).binding(0).stride(SECTION_INFO_STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
				VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(3, stack);
				attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SINT).offset(0);
				attributes.get(1).location(1).binding(0).format(VK_FORMAT_R32_SFLOAT).offset(12);
				attributes.get(2).location(2).binding(0).format(VK_FORMAT_R32G32_SINT).offset(16);
				vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
					.pVertexBindingDescriptions(binding)
					.pVertexAttributeDescriptions(attributes);
			}
			VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
				.topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL)
				.lineWidth(1.0F);
			VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true);
			if (this.shadow) {
				// both sides: thin geometry (leaves, plants, panes) must cast shadows whichever side faces the light
				raster.cullMode(VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_CLOCKWISE);
				depth.depthWriteEnable(true).depthCompareOp(VK_COMPARE_OP_LESS_OR_EQUAL);
			} else {
				// same culling as the game's terrain; a small depth bias towards the camera so our depth wins ties against the game's
				raster.cullMode(VK_CULL_MODE_BACK_BIT)
					.frontFace(VK_FRONT_FACE_CLOCKWISE)
					.depthBiasEnable(true)
					.depthBiasConstantFactor(4.0F)
					.depthBiasSlopeFactor(0.5F);
				depth.depthWriteEnable(false).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
			}
			VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
				.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			int count = this.shadow ? 0 : pass.outputs().size();
			VkPipelineColorBlendAttachmentState.Buffer blendAttachments = VkPipelineColorBlendAttachmentState.calloc(Math.max(1, count), stack);
			for (int i = 0; i < count; i++) {
				blendAttachments.get(i).blendEnable(false).colorWriteMask(
					VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT
				);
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
				.layout(pipelineLayout)
				.renderPass(renderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			int result = vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out);
			if (result != VK_SUCCESS) {
				throw new PackError(pass.fragment(), "pass '" + pass.name() + "': vkCreateGraphicsPipelines failed (VkResult " + result + ")");
			}
			return out.get(0);
		}
	}

	/** Records the terrain uniform update with the given matrices. Must happen outside a render pass. */
	void updateUniforms(VkCommandBuffer cmd, Matrix4f projection, Matrix4f modelView, FrameData frame) {
		ByteBuffer b = this.uniformBytes;
		projection.get(0, b);
		modelView.get(64, b);
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		b.putInt(128, bx).putInt(132, by).putInt(136, bz).putInt(140, 0);
		b.putFloat(144, (float) (bx - frame.cameraX)).putFloat(148, (float) (by - frame.cameraY)).putFloat(152, (float) (bz - frame.cameraZ)).putFloat(156, 0.0F);
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, b);
	}

	/**
	 * Terrain pass: draws the captured camera terrain inside the already begun render pass. Returns false if there was nothing to
	 * draw from: the game did not draw terrain this frame, or not through the multi-draw-indirect path.
	 */
	boolean drawCaptured(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long lightmapSampler) {
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		if (captured == null || !(captured.sections() instanceof ChunkSectionsToRender.DrawIndirect indirect)) {
			if (!warnedNoCapture) {
				warnedNoCapture = true;
				String reason;
				if (FabricLoader.getInstance().isModLoaded("sodium")) {
					reason = "Sodium draws terrain with its own renderer";
				} else if (captured != null) {
					reason = "the game draws terrain without multi-draw indirect";
				} else {
					reason = "the game's terrain draw was not seen this frame";
				}
				RefractClient.LOGGER.warn("Terrain pass is not supported here ({}): its targets stay empty and the pack sees the game's own image",
					reason);
			}
			return false;
		}
		DrawIndirectAccessor access = (DrawIndirectAccessor) (Object) indirect;
		GpuBufferSlice sectionInfos = access.refract$sectionInfos();
		if (sectionInfos.buffer() == null) {
			return true;
		}
		List<DrawGroup> groups = new ArrayList<>();
		for (int l = 0; l < LAYERS.length; l++) {
			for (ChunkSectionsToRender.GpuMultiDrawIndexedIndirect group : access.refract$drawGroups().get(LAYERS[l])) {
				if (group.drawCount() <= 0) {
					continue;
				}
				GpuBufferSlice index = group.indexBuffer();
				GpuBufferSlice commands = group.indirectCommandBuffer();
				groups.add(new DrawGroup(l, group.vertexBuffer(), index != null ? index.buffer() : null, index != null ? index.offset() : 0L,
					index != null ? group.indexType() : null, ((VulkanGpuBuffer) commands.buffer()).vkBuffer(), commands.offset(), group.drawCount()));
			}
		}
		long atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
		long atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		drawGroups(cmd, stack, pipelineLayout, atlasView, atlasSampler, lightmapSampler,
			((VulkanGpuBuffer) sectionInfos.buffer()).vkBuffer(), sectionInfos.offset(), groups);
		return true;
	}

	/** True if the pass draws another mod's terrain: call {@link #prepareExternal} and {@link #drawExternal}. */
	boolean usesExternal() {
		return this.external != null;
	}

	/** Sections sharing a vertex buffer: {@code count} indirect commands from {@code firstCommand}. */
	private record ExternalGroup(int layer, long vertexBuffer, int firstCommand, int count) {}

	record PreparedExternal(long buffer, ByteBuffer data, long commandOffset, List<ExternalGroup> groups) {}

	/**
	 * Pass with an external renderer, before the render pass begins: one instance record and one indirect command per section. The
	 * terrain pass takes the sections the renderer drew this frame, the shadow pass every loaded section inside
	 * {@code shadowViewProjection}. Null while the meshes are not in the extended format yet (right after a pack was loaded).
	 */
	@Nullable PreparedExternal prepareExternal(FrameData frame, @Nullable Matrix4f shadowViewProjection) {
		ExternalTerrain external = this.external;
		if (external == null || !external.extendedMeshesReady()) {
			if (external != null && !this.loggedExternalWait) {
				this.loggedExternalWait = true;
				RefractClient.LOGGER.info("{} pass: waiting for {} to rebuild its chunks with Refract's vertex data", this.shadow ? "Shadow" : "Terrain",
					external.name());
			}
			return null;
		}
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		IntArrayList instances = this.externalInstances;
		IntArrayList commands = this.externalCommands;
		instances.clear();
		commands.clear();
		List<ExternalGroup> groups = new ArrayList<>();
		int[] maxIndexCount = {0};
		for (int layer = 0; layer < LAYERS.length; layer++) {
			Map<Long, IntArrayList> byBuffer = new LinkedHashMap<>();
			ExternalTerrain.SectionSink sink = (vertexBuffer, baseVertex, vertexCount, x, y, z) -> {
				int instance = instances.size() / 4;
				instances.add(x);
				instances.add(y);
				instances.add(z);
				instances.add(0);
				int indexCount = vertexCount / 4 * 6;
				maxIndexCount[0] = Math.max(maxIndexCount[0], indexCount);
				IntArrayList list = byBuffer.computeIfAbsent(vertexBuffer, k -> new IntArrayList());
				list.add(indexCount);
				list.add(1);
				list.add(0);
				list.add(baseVertex);
				list.add(instance);
			};
			if (shadowViewProjection != null) {
				external.collectShadow(layer, shadowViewProjection, frame.cameraX, frame.cameraY, frame.cameraZ, sink);
			} else {
				external.collect(layer, bx, by, bz, sink);
			}
			for (Map.Entry<Long, IntArrayList> entry : byBuffer.entrySet()) {
				groups.add(new ExternalGroup(layer, entry.getKey(), commands.size() / 5, entry.getValue().size() / 5));
				commands.addAll(entry.getValue());
			}
		}
		if (this.shadow && !this.loggedShadowSections && !instances.isEmpty()) {
			this.loggedShadowSections = true;
			RefractClient.LOGGER.info("Shadow pass: {} {} sections in the shadow frustum", instances.size() / 4, external.name());
		}
		if (groups.isEmpty()) {
			return new PreparedExternal(0L, ByteBuffer.allocate(0), 0L, List.of());
		}
		// the shared quad index buffer grows outside a render pass
		RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(maxIndexCount[0]);

		long instanceBytes = (long) instances.size() * 4;
		long commandOffset = (instanceBytes + 15) & ~15L;
		long total = commandOffset + (long) commands.size() * 4;
		HostRing.Slot slot = this.shadowBuffers.acquire(total);
		ByteBuffer data = slot.data();
		for (int i = 0; i < instances.size(); i++) {
			data.putInt(i * 4, instances.getInt(i));
		}
		for (int i = 0; i < commands.size(); i++) {
			data.putInt((int) commandOffset + i * 4, commands.getInt(i));
		}
		this.shadowBuffers.flush(slot, total);
		return new PreparedExternal(slot.buffer(), data, commandOffset, groups);
	}

	/** Draws what {@link #prepareExternal} collected, inside the already begun render pass. */
	void drawExternal(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long linearSampler, PreparedExternal prepared) {
		if (prepared.groups().isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		long atlasView;
		long atlasSampler;
		if (captured != null) {
			atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
			atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		} else {
			GpuTextureView atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
			atlasView = ((VulkanGpuTextureView) atlas).vkImageView();
			atlasSampler = linearSampler;
		}
		long lightmapView = ((VulkanGpuTextureView) Minecraft.getInstance().gameRenderer.lightmap()).vkImageView();

		long pool = createFramePool(stack, 1);
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));
		long set = allocateSet(stack, pool);
		// binding 0 (the vanilla texel buffer) is not used by the external header, so it stays unwritten
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
		writes.get(0).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(atlasSampler).imageView(atlasView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(1).sType$Default().dstSet(set).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(linearSampler).imageView(lightmapView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(2).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(0).range(UNIFORM_SIZE));
		vkUpdateDescriptorSets(this.vk, writes, null);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 2, stack.longs(set), null);

		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) quads.getBuffer()).vkBuffer(), 0L, indexType(quads.type()));
		boolean indirect = RenderSystem.isMultidrawIndirectAvailable();
		int maxDrawCount = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount());
		int boundLayer = -1;
		for (ExternalGroup group : prepared.groups()) {
			if (group.layer() != boundLayer) {
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelines[group.layer()]);
				boundLayer = group.layer();
			}
			vkCmdBindVertexBuffers(cmd, 0, stack.longs(group.vertexBuffer(), prepared.buffer()), stack.longs(0L, 0L));
			long offset = prepared.commandOffset() + (long) group.firstCommand() * DRAW_COMMAND_STRIDE;
			if (indirect) {
				int remaining = group.count();
				while (remaining > 0) {
					int count = Math.min(remaining, maxDrawCount);
					vkCmdDrawIndexedIndirect(cmd, prepared.buffer(), offset, count, DRAW_COMMAND_STRIDE);
					remaining -= count;
					offset += (long) count * DRAW_COMMAND_STRIDE;
				}
			} else {
				ByteBuffer data = prepared.data();
				for (int i = 0; i < group.count(); i++) {
					int at = (int) offset + i * DRAW_COMMAND_STRIDE;
					vkCmdDrawIndexed(cmd, data.getInt(at), 1, 0, data.getInt(at + 12), data.getInt(at + 16));
				}
			}
		}
	}

	/** Shadow pass, before the render pass begins: the sections inside the shadow frustum and their draw commands. */
	@Nullable PreparedShadow prepareShadow(Matrix4f shadowViewProjection, FrameData frame) {
		ShadowSections sections = this.shadowSections;
		if (FabricLoader.getInstance().isModLoaded("sodium")) {
			// a Sodium version without the Sodium path: the game's chunk storage is empty
			if (!warnedNoShadowTerrain) {
				warnedNoShadowTerrain = true;
				RefractClient.LOGGER.warn("Shadow pass has no terrain to draw (Sodium draws terrain with its own renderer): shadow_depth stays clear");
			}
			return null;
		}
		if (!RenderSystem.isMultidrawIndirectAvailable() || !sections.collect(shadowViewProjection, frame.cameraX, frame.cameraY, frame.cameraZ)) {
			if (!warnedNoShadowTerrain) {
				warnedNoShadowTerrain = true;
				RefractClient.LOGGER.warn("Shadow pass has no terrain to draw ({}): shadow_depth stays clear",
					RenderSystem.isMultidrawIndirectAvailable() ? "the game's chunk renderer is not in use" : "the GPU lacks indirect draws with a first instance");
			}
			return null;
		}
		if (!this.loggedShadowSections && sections.sections > 0) {
			this.loggedShadowSections = true;
			RefractClient.LOGGER.info("Shadow pass: {} chunk sections in the shadow frustum", sections.sections);
		}
		if (sections.groups.isEmpty()) {
			return new PreparedShadow(0L, 0L, List.of());
		}
		// the shared quad index buffer must be large enough for sections the camera did not draw this frame
		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		if (sections.largestSequentialIndexCount > 0) {
			quads.getBuffer(sections.largestSequentialIndexCount);
		}

		long infoBytes = (long) sections.infos.size() * 4;
		long commandOffset = (infoBytes + 15) & ~15L;
		long total = commandOffset + (long) sections.commands.size() * 4;
		HostRing.Slot slot = this.shadowBuffers.acquire(total);
		ByteBuffer data = slot.data();
		for (int i = 0; i < sections.infos.size(); i++) {
			data.putInt(i * 4, sections.infos.getInt(i));
		}
		for (int i = 0; i < sections.commands.size(); i++) {
			data.putInt((int) commandOffset + i * 4, sections.commands.getInt(i));
		}
		this.shadowBuffers.flush(slot, total);

		List<DrawGroup> groups = new ArrayList<>(sections.groups.size());
		for (ShadowSections.Group g : sections.groups) {
			groups.add(new DrawGroup(g.layer(), g.vertexBuffer().slice(), g.indexBuffer(), 0L, g.indexType(), slot.buffer(),
				commandOffset + (long) g.firstCommand() * DRAW_COMMAND_STRIDE, g.count()));
		}
		return new PreparedShadow(slot.buffer(), 0L, groups);
	}

	record PreparedShadow(long instanceBuffer, long instanceOffset, List<DrawGroup> groups) {}

	/** Shadow pass: draws what {@link #prepareShadow} collected, inside the already begun render pass. */
	void drawShadow(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long linearSampler, PreparedShadow prepared) {
		if (prepared.groups().isEmpty()) {
			return;
		}
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		long atlasView;
		long atlasSampler;
		if (captured != null) {
			atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
			atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		} else {
			GpuTextureView atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
			atlasView = ((VulkanGpuTextureView) atlas).vkImageView();
			atlasSampler = linearSampler;
		}
		drawGroups(cmd, stack, pipelineLayout, atlasView, atlasSampler, linearSampler, prepared.instanceBuffer(), prepared.instanceOffset(),
			prepared.groups());
	}

	private void drawGroups(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long atlasView, long atlasSampler, long lightmapSampler,
		long instanceBuffer, long instanceOffset, List<DrawGroup> groups) {
		if (groups.isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
		long lightmapView = ((VulkanGpuTextureView) lightmap).vkImageView();
		int maxDrawCount = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount());
		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);

		long pool = createFramePool(stack, groups.size());
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));

		vkCmdBindVertexBuffers(cmd, 0, stack.longs(instanceBuffer), stack.longs(instanceOffset));
		int boundLayer = -1;
		for (DrawGroup group : groups) {
			if (group.layer() != boundLayer) {
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelines[group.layer()]);
				boundLayer = group.layer();
			}
			long set = allocateSet(stack, pool);
			long texelView = createTexelView(stack, group.vertexBuffer());
			encoder.queueForDestroy(() -> vkDestroyBufferView(this.vk, texelView, null));
			writeSet(stack, set, texelView, atlasView, atlasSampler, lightmapView, lightmapSampler);
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 2, stack.longs(set), null);

			if (group.indexBuffer() != null) {
				vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) group.indexBuffer()).vkBuffer(), group.indexOffset(), indexType(group.indexType()));
			} else {
				vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) quads.getBuffer()).vkBuffer(), 0L, indexType(quads.type()));
			}

			long offset = group.commandOffset();
			int remaining = group.drawCount();
			while (remaining > 0) {
				int count = Math.min(remaining, maxDrawCount);
				vkCmdDrawIndexedIndirect(cmd, group.commandBuffer(), offset, count, DRAW_COMMAND_STRIDE);
				remaining -= count;
				offset += (long) count * DRAW_COMMAND_STRIDE;
			}
		}
	}

	private static int indexType(@Nullable IndexType type) {
		return type == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16;
	}

	private long createFramePool(MemoryStack stack, int sets) {
		VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
		sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(sets);
		sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2 * sets);
		sizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(sets);
		VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(sets).pPoolSizes(sizes);
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateDescriptorPool(this.vk, info, null, out), "vkCreateDescriptorPool");
		return out.get(0);
	}

	private long allocateSet(MemoryStack stack, long pool) {
		VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool).pSetLayouts(stack.longs(this.setLayout));
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkAllocateDescriptorSets(this.vk, info, out), "vkAllocateDescriptorSets");
		return out.get(0);
	}

	private long createTexelView(MemoryStack stack, GpuBufferSlice slice) {
		VkBufferViewCreateInfo info = VkBufferViewCreateInfo.calloc(stack).sType$Default()
			.buffer(((VulkanGpuBuffer) slice.buffer()).vkBuffer())
			.format(VK_FORMAT_R32G32B32A32_UINT)
			.offset(slice.offset())
			.range(slice.length());
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateBufferView(this.vk, info, null, out), "vkCreateBufferView");
		return out.get(0);
	}

	private void writeSet(MemoryStack stack, long set, long texelView, long atlasView, long atlasSampler, long lightmapView, long lightmapSampler) {
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
		writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
			.pTexelBufferView(stack.longs(texelView));
		writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(atlasSampler).imageView(atlasView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(2).sType$Default().dstSet(set).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(lightmapSampler).imageView(lightmapView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(3).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(0).range(UNIFORM_SIZE));
		vkUpdateDescriptorSets(this.vk, writes, null);
	}
}
