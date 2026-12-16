package io.github.sn4rmy.refract.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.refract.entity.EntityCapture;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackDefinition.Program;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * A hand program (docs/FORMAT.md §4.7, §4.8), drawn with the hand's projection.
 * <ul>
 * <li>Terrain pass: in the hand slot, just before the game draws the first-person hand, it draws the hand's opaque models into the
 * terrain pass's outputs (loaded, not cleared) and into the game's hand depth (hand_depth). Then it clears the game's overlay to
 * transparent wherever the hand now is: the main pass drew water, particles and the like there, behind the hand, and the game draws
 * only what is left of the hand (glint, translucent parts) on top.</li>
 * <li>Translucent pass ({@code translucent}): after the pass's world draws, it blends the hand's translucent models into the pass's
 * outputs, tested against hand_depth without writing it.</li>
 * </ul>
 */
final class HandDraw {
	private static final String CLEAR_VERTEX = """
		#version 460
		void main() {
		    vec2 position = vec2(float((gl_VertexIndex << 1) & 2), float(gl_VertexIndex & 2)) * 2.0 - 1.0;
		    gl_Position = vec4(position, 0.0, 1.0);
		}
		""";
	private static final String CLEAR_FRAGMENT = """
		#version 460
		layout(location = 0) out vec4 color;
		void main() {
		    color = vec4(0.0);
		}
		""";

	private final VkDevice vk;
	private final boolean translucent;
	private final EntityDraw entities;
	private final long renderPass;
	private final long uniformBuffer;
	private final ByteBuffer uniformBytes;
	private long clearRenderPass;
	private long clearPipelineLayout;
	private long clearPipeline;
	private final long[] framebuffer = new long[2];
	private long clearFramebuffer;
	private int width;
	private int height;

	HandDraw(VulkanDevice device, List<Runnable> destroyers, Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long frameSetLayout,
		long inputSetLayout, List<Integer> colorFormats, int sceneFormat, ByteBuffer specData, int optionCount, boolean translucent) throws PackError {
		this.vk = device.vkDevice();
		this.translucent = translucent;
		this.uniformBytes = MemoryUtil.memCalloc(TerrainDraw.UNIFORM_SIZE);
		destroyers.add(() -> MemoryUtil.memFree(this.uniformBytes));
		this.uniformBuffer = createUniformBuffer(device, destroyers);
		this.renderPass = TerrainDraw.renderPass(this.vk, colorFormats, VK_FORMAT_D32_SFLOAT, false,
			rp -> destroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
		this.entities = new EntityDraw(device, destroyers, translucent ? EntityDraw.Mode.TRANSLUCENT_HAND : EntityDraw.Mode.GBUFFER, frameSetLayout,
			inputSetLayout);
		this.entities.createPipelines(pass, program, compiler, shaders, this.renderPass, specData, optionCount,
			pipeline -> destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null)));
		if (translucent) {
			return;
		}

		this.clearRenderPass = TerrainDraw.renderPass(this.vk, List.of(sceneFormat), VK_FORMAT_D32_SFLOAT, false,
			rp -> destroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreatePipelineLayout(this.vk, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			this.clearPipelineLayout = layout;
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, layout, null));
		}
		this.clearPipeline = createClearPipeline();
		destroyers.add(() -> vkDestroyPipeline(this.vk, this.clearPipeline, null));
	}

	private static long createUniformBuffer(VulkanDevice device, List<Runnable> destroyers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default()
				.size(TerrainDraw.UNIFORM_SIZE)
				.usage(VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(device.vma(), info, alloc, buffer, allocation, null), "vmaCreateBuffer");
			long b = buffer.get(0);
			long a = allocation.get(0);
			destroyers.add(() -> vmaDestroyBuffer(device.vma(), b, a));
			return b;
		}
	}

	/** A full-screen triangle at the far plane that passes the depth test only where the hand is (reverse-Z: hand depth > 0). */
	private long createClearPipeline() throws PackError {
		ByteBuffer vertexSpirv = ShaderCompiler.compileInternal("<refract:hand_clear.vert>", CLEAR_VERTEX, ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		long vertexModule = 0L;
		long fragmentModule = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			fragmentSpirv = ShaderCompiler.compileInternal("<refract:hand_clear.frag>", CLEAR_FRAGMENT, ShaderCompiler.Stage.FRAGMENT);
			vertexModule = shaderModule(stack, vertexSpirv);
			fragmentModule = shaderModule(stack, fragmentSpirv);
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main"));
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main"));
			VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
			attachment.get(0).blendEnable(false)
				.colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pStages(stages)
				.pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
				.pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
				.pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
				.pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1.0F))
				.pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
				.pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(true).depthWriteEnable(false).depthCompareOp(VK_COMPARE_OP_LESS))
				.pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(attachment))
				.pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
					.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
				.layout(this.clearPipelineLayout)
				.renderPass(this.clearRenderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out), "vkCreateGraphicsPipelines");
			return out.get(0);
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

	private long shaderModule(MemoryStack stack, ByteBuffer spirv) {
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateShaderModule(this.vk, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, out), "vkCreateShaderModule");
		return out.get(0);
	}

	/** Screen-sized state: framebuffers over the terrain pass's outputs (per frame parity), the game's colour and the hand depth. */
	void createFramebuffers(long[][] outputViews, long sceneColorView, long handDepthView, int width, int height, List<Runnable> sizedDestroyers) {
		this.width = width;
		this.height = height;
		for (int parity = 0; parity < 2; parity++) {
			long[] views = new long[outputViews[parity].length + 1];
			System.arraycopy(outputViews[parity], 0, views, 0, outputViews[parity].length);
			views[views.length - 1] = handDepthView;
			this.framebuffer[parity] = framebuffer(this.renderPass, views, sizedDestroyers);
		}
		if (!this.translucent) {
			this.clearFramebuffer = framebuffer(this.clearRenderPass, new long[] {sceneColorView, handDepthView}, sizedDestroyers);
		}
	}

	private long framebuffer(long renderPass, long[] views, List<Runnable> sizedDestroyers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack).sType$Default()
				.renderPass(renderPass)
				.pAttachments(stack.longs(views))
				.width(this.width)
				.height(this.height)
				.layers(1);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateFramebuffer(this.vk, info, null, out), "vkCreateFramebuffer");
			long framebuffer = out.get(0);
			sizedDestroyers.add(() -> vkDestroyFramebuffer(this.vk, framebuffer, null));
			return framebuffer;
		}
	}

	/** The pass uniforms of the hand program: the hand's projection; the draws' own model-view (the camera rotation) applies. */
	void updateUniforms(VkCommandBuffer cmd, FrameData frame) {
		ByteBuffer b = this.uniformBytes;
		frame.handProjection.get(0, b);
		frame.view.get(64, b);
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		b.putInt(128, bx).putInt(132, by).putInt(136, bz).putInt(140, 1);
		b.putFloat(144, (float) (bx - frame.cameraX)).putFloat(148, (float) (by - frame.cameraY)).putFloat(152, (float) (bz - frame.cameraZ)).putFloat(156, 0.0F);
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, b);
	}

	/** Records the hand's draws; around them the caller puts barriers (the terrain pass's: full ones, in the hand slot). */
	void record(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, int parity, long linearSampler,
		long nearestSampler) {
		VkViewport.Buffer viewport = VkViewport.calloc(1, stack).x(0).y(0).width(this.width).height(this.height).minDepth(0).maxDepth(1);
		VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
		scissor.get(0).extent().set(this.width, this.height);

		VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(this.renderPass).framebuffer(this.framebuffer[parity]);
		begin.renderArea().extent().set(this.width, this.height);
		vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
		vkCmdSetViewport(cmd, 0, viewport);
		vkCmdSetScissor(cmd, 0, scissor);
		this.entities.draw(cmd, stack, draws, frameSet, inputSet, this.uniformBuffer, TerrainDraw.UNIFORM_SIZE, linearSampler, nearestSampler);
		vkCmdEndRenderPass(cmd);
		if (this.translucent) {
			return;
		}

		// the clear pass tests against the depth just written
		VkBridge.fullBarrier(cmd);
		VkRenderPassBeginInfo clear = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(this.clearRenderPass).framebuffer(this.clearFramebuffer);
		clear.renderArea().extent().set(this.width, this.height);
		vkCmdBeginRenderPass(cmd, clear, VK_SUBPASS_CONTENTS_INLINE);
		vkCmdSetViewport(cmd, 0, viewport);
		vkCmdSetScissor(cmd, 0, scissor);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.clearPipeline);
		vkCmdDraw(cmd, 3, 1, 0, 0);
		vkCmdEndRenderPass(cmd);
	}
}
