package io.github.sn4rmy.refract.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.refract.pack.PackDefinition.FileKind;
import io.github.sn4rmy.refract.pack.PackDefinition.FileTexture;
import io.github.sn4rmy.refract.pack.PackDefinition.Resource;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.pack.PackSource;
import io.github.sn4rmy.refract.pack.TextureFormat;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Textures a pack loads from its files (docs/FORMAT.md §3.3): decoded or checked here, then copied to the GPU once, when the pack
 * loads, through a staging buffer and a command buffer of their own that the render thread waits for.
 */
final class TextureFiles {
	/** Far more than a lookup table or noise volume needs. */
	private static final int MAX_FILE_BYTES = 256 << 20;

	private TextureFiles() {
	}

	/** The texels of a file resource in its format, level 0, and their size: width, height, depth. */
	record Texels(ByteBuffer data, int width, int height, int depth) {}

	/** Reads and decodes the file of {@code r}. The returned buffer is allocated with {@link MemoryUtil#memAlloc} and must be freed. */
	static Texels read(PackSource source, Resource r) throws PackError {
		FileTexture file = r.file();
		byte[] bytes = source.readBinary(file.path(), MAX_FILE_BYTES);
		return file.kind() == FileKind.PNG ? decodePng(file.path(), bytes, r.format()) : raw(r, bytes);
	}

	private static Texels decodePng(String path, byte[] bytes, TextureFormat format) throws PackError {
		ByteBuffer encoded = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer w = stack.mallocInt(1);
			IntBuffer h = stack.mallocInt(1);
			IntBuffer channels = stack.mallocInt(1);
			ByteBuffer rgba = STBImage.stbi_load_from_memory(encoded, w, h, channels, 4);
			if (rgba == null) {
				throw new PackError(path, "cannot read the PNG: " + STBImage.stbi_failure_reason());
			}
			try {
				int texels = w.get(0) * h.get(0);
				int keep = format.components();
				ByteBuffer out = MemoryUtil.memAlloc(texels * keep);
				for (int i = 0; i < texels; i++) {
					for (int c = 0; c < keep; c++) {
						out.put(i * keep + c, rgba.get(i * 4 + c));
					}
				}
				return new Texels(out, w.get(0), h.get(0), 1);
			} finally {
				STBImage.stbi_image_free(rgba);
			}
		} finally {
			MemoryUtil.memFree(encoded);
		}
	}

	/** Raw texels; an RGB layout gets its alpha (1) added. */
	private static Texels raw(Resource r, byte[] bytes) throws PackError {
		int width = (int) r.size().get(0).value();
		int height = (int) r.size().get(1).value();
		int depth = r.volume() ? (int) r.size().get(2).value() : 1;
		long texels = (long) width * height * depth;
		String layout = r.file().layout();
		// bytes of one channel in an RGB layout
		int channel = layout == null ? 0 : switch (layout) {
			case "rgb8" -> 1;
			case "rgb16f" -> 2;
			default -> 4;
		};
		long expected = texels * (layout == null ? r.format().texelBytes() : 3L * channel);
		if (bytes.length != expected) {
			throw new PackError(r.file().path(), "resource '" + r.name() + "': " + width + "x" + height + (r.volume() ? "x" + depth : "") + " texels of "
				+ (layout != null ? layout : r.format().id()) + " are " + expected + " bytes, but the file has " + bytes.length);
		}
		ByteBuffer out = MemoryUtil.memAlloc((int) (texels * r.format().texelBytes()));
		if (layout == null) {
			out.put(bytes).flip();
			return new Texels(out, width, height, depth);
		}
		byte[] one = switch (channel) {
			case 1 -> new byte[] {(byte) 0xFF};
			case 2 -> new byte[] {0x00, 0x3C}; // half 1.0, little-endian
			default -> new byte[] {0x00, 0x00, (byte) 0x80, 0x3F}; // float 1.0
		};
		for (long i = 0; i < texels; i++) {
			out.put(bytes, (int) (i * 3 * channel), 3 * channel).put(one);
		}
		return new Texels(out.flip(), width, height, depth);
	}

	/**
	 * Copies {@code texels} into level 0 of {@code image} (still in VK_IMAGE_LAYOUT_UNDEFINED), builds its mip chain if it has one, leaves it
	 * in VK_IMAGE_LAYOUT_GENERAL readable by every later command on the queue, and waits for the GPU.
	 */
	static void upload(VulkanDevice device, GpuImage image, Texels texels) {
		VkDevice vk = device.vkDevice();
		int queueFamily = device.graphicsQueue().queueFamilyIndex();
		VkQueue queue = device.graphicsQueue().vkQueue();
		long size = texels.data().remaining();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO)
				.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
			LongBuffer bufferOut = stack.mallocLong(1);
			PointerBuffer allocationOut = stack.mallocPointer(1);
			VmaAllocationInfo allocationInfo = VmaAllocationInfo.calloc(stack);
			VkBridge.check(vmaCreateBuffer(device.vma(), bufferInfo, alloc, bufferOut, allocationOut, allocationInfo), "vmaCreateBuffer");
			long buffer = bufferOut.get(0);
			long allocation = allocationOut.get(0);
			long pool = 0L;
			long fence = 0L;
			try {
				MemoryUtil.memCopy(MemoryUtil.memAddress(texels.data()), allocationInfo.pMappedData(), size);
				vmaFlushAllocation(device.vma(), allocation, 0, size);

				LongBuffer longOut = stack.mallocLong(1);
				VkBridge.check(vkCreateCommandPool(vk, VkCommandPoolCreateInfo.calloc(stack).sType$Default().flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT)
					.queueFamilyIndex(queueFamily), null, longOut), "vkCreateCommandPool");
				pool = longOut.get(0);
				PointerBuffer cmdOut = stack.mallocPointer(1);
				VkBridge.check(vkAllocateCommandBuffers(vk, VkCommandBufferAllocateInfo.calloc(stack).sType$Default().commandPool(pool)
					.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), cmdOut), "vkAllocateCommandBuffers");
				VkCommandBuffer cmd = new VkCommandBuffer(cmdOut.get(0), vk);
				VkBridge.check(vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
					.flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer");
				record(cmd, stack, buffer, image, texels);
				VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");

				VkBridge.check(vkCreateFence(vk, VkFenceCreateInfo.calloc(stack).sType$Default(), null, longOut), "vkCreateFence");
				fence = longOut.get(0);
				VkBridge.check(vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(cmd)), fence), "vkQueueSubmit");
				VkBridge.check(vkWaitForFences(vk, stack.longs(fence), true, Long.MAX_VALUE), "vkWaitForFences");
			} finally {
				if (fence != 0L) {
					vkDestroyFence(vk, fence, null);
				}
				if (pool != 0L) {
					vkDestroyCommandPool(vk, pool, null);
				}
				vmaDestroyBuffer(device.vma(), buffer, allocation);
			}
		}
	}

	private static void record(VkCommandBuffer cmd, MemoryStack stack, long buffer, GpuImage image, Texels texels) {
		VkImageMemoryBarrier.Buffer toGeneral = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
			.oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.image(image.image);
		toGeneral.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toGeneral);

		VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
		copy.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
		copy.imageExtent().set(texels.width(), texels.height(), texels.depth());
		vkCmdCopyBufferToImage(cmd, buffer, image.image, VK_IMAGE_LAYOUT_GENERAL, copy);

		VkMemoryBarrier.Buffer transfer = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
		VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
		int w = texels.width();
		int h = texels.height();
		int d = texels.depth();
		for (int level = 1; level < image.mipLevels; level++) {
			vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, transfer, null, null);
			int nw = Math.max(1, w / 2);
			int nh = Math.max(1, h / 2);
			int nd = Math.max(1, d / 2);
			region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1).layerCount(1);
			region.srcOffsets(1).set(w, h, d);
			region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
			region.dstOffsets(1).set(nw, nh, nd);
			vkCmdBlitImage(cmd, image.image, VK_IMAGE_LAYOUT_GENERAL, image.image, VK_IMAGE_LAYOUT_GENERAL, region, VK_FILTER_LINEAR);
			w = nw;
			h = nh;
			d = nd;
		}

		VkMemoryBarrier.Buffer done = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, done, null, null);
	}
}
