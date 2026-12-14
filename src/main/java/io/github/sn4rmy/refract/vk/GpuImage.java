package io.github.sn4rmy.refract.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/** A 2D color or depth image owned by Refract, allocated from the game's VMA allocator. Lives in VK_IMAGE_LAYOUT_GENERAL once initialized. */
public final class GpuImage {
	public final int width;
	public final int height;
	public final int format;
	public final long image;
	public final long view;
	/** VK_IMAGE_ASPECT_COLOR_BIT or VK_IMAGE_ASPECT_DEPTH_BIT. */
	public final int aspect;
	private final long allocation;
	final Barriers.State sync = new Barriers.State();

	private GpuImage(int width, int height, int format, long image, long view, int aspect, long allocation) {
		this.width = width;
		this.height = height;
		this.format = format;
		this.image = image;
		this.view = view;
		this.aspect = aspect;
		this.allocation = allocation;
	}

	public static GpuImage create(VulkanDevice device, int width, int height, int format, int usage) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
				.imageType(VK_IMAGE_TYPE_2D)
				.format(format)
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
			info.extent().set(width, height, 1);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer imageOut = stack.mallocLong(1);
			PointerBuffer allocOut = stack.mallocPointer(1);
			VkBridge.check(vmaCreateImage(device.vma(), info, alloc, imageOut, allocOut, null), "vmaCreateImage");
			long image = imageOut.get(0);
			long allocation = allocOut.get(0);

			VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
				.image(image)
				.viewType(VK_IMAGE_VIEW_TYPE_2D)
				.format(format);
			int aspect = format == VK_FORMAT_D32_SFLOAT ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
			viewInfo.subresourceRange().aspectMask(aspect).levelCount(1).layerCount(1);
			LongBuffer viewOut = stack.mallocLong(1);
			int result = vkCreateImageView(device.vkDevice(), viewInfo, null, viewOut);
			if (result != VK_SUCCESS) {
				vmaDestroyImage(device.vma(), image, allocation);
				VkBridge.check(result, "vkCreateImageView");
			}
			return new GpuImage(width, height, format, image, viewOut.get(0), aspect, allocation);
		}
	}

	public void destroy(VulkanDevice device) {
		vkDestroyImageView(device.vkDevice(), this.view, null);
		vmaDestroyImage(device.vma(), this.image, this.allocation);
	}
}
