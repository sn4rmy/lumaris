package io.github.sn4rmy.lumaris.vk;

import java.nio.LongBuffer;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/** Render passes with one subpass and their framebuffers. Every attachment is stored and stays in VK_IMAGE_LAYOUT_GENERAL. */
final class RenderPasses {
	private RenderPasses() {
	}

	/**
	 * {@code clear}: which colour targets start cleared, the others are loaded. The depth target comes after them; {@code depthFormat}
	 * VK_FORMAT_UNDEFINED: there is none.
	 */
	static long create(VkDevice vk, List<Runnable> destroyers, List<Integer> colorFormats, boolean[] clear, int depthFormat, boolean clearDepth) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int count = colorFormats.size();
			boolean depth = depthFormat != VK_FORMAT_UNDEFINED;
			VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(depth ? count + 1 : count, stack);
			VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(count, stack);
			for (int i = 0; i < count; i++) {
				attachment(attachments.get(i), colorFormats.get(i), clear[i]);
				refs.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_GENERAL);
			}
			VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
			subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(count);
			if (count > 0) {
				subpass.get(0).pColorAttachments(refs);
			}
			if (depth) {
				attachment(attachments.get(count), depthFormat, clearDepth);
				subpass.get(0).pDepthStencilAttachment(VkAttachmentReference.calloc(stack).attachment(count).layout(VK_IMAGE_LAYOUT_GENERAL));
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateRenderPass(vk, VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments).pSubpasses(subpass), null, out),
				"vkCreateRenderPass");
			long renderPass = out.get(0);
			destroyers.add(() -> vkDestroyRenderPass(vk, renderPass, null));
			return renderPass;
		}
	}

	private static void attachment(VkAttachmentDescription attachment, int format, boolean clear) {
		attachment.format(format)
			.samples(VK_SAMPLE_COUNT_1_BIT)
			.loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
			.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
			.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
			.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
			.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
			.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
	}

	static long framebuffer(VkDevice vk, List<Runnable> destroyers, long renderPass, int width, int height, long... views) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(renderPass).pAttachments(stack.longs(views))
				.width(width).height(height).layers(1);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateFramebuffer(vk, info, null, out), "vkCreateFramebuffer");
			long framebuffer = out.get(0);
			destroyers.add(() -> vkDestroyFramebuffer(vk, framebuffer, null));
			return framebuffer;
		}
	}

	/** All of the framebuffer and the depth from 0 to {@code maxDepth}. */
	static void viewport(VkCommandBuffer cmd, MemoryStack stack, int width, int height, float maxDepth) {
		vkCmdSetViewport(cmd, 0, VkViewport.calloc(1, stack).width(width).height(height).maxDepth(maxDepth));
	}

	/** Begins the render pass on all of the framebuffer. {@code clear}: a value per attachment, null if none is cleared. */
	static void begin(VkCommandBuffer cmd, long renderPass, long framebuffer, int width, int height, VkClearValue.@Nullable Buffer clear) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(renderPass).framebuffer(framebuffer);
			if (clear != null) {
				begin.pClearValues(clear);
			}
			begin.renderArea().extent().set(width, height);
			vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
			viewport(cmd, stack, width, height, 1.0F);
			VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
			scissor.get(0).extent().set(width, height);
			vkCmdSetScissor(cmd, 0, scissor);
		}
	}
}
