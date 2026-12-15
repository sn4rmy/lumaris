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

/**
 * A 2D color or depth image owned by Refract, allocated from the game's VMA allocator. Lives in VK_IMAGE_LAYOUT_GENERAL once initialized.
 * A layered image ({@link #create(VulkanDevice, int, int, int, int, int)}) is a 2D array: {@link #view} sees all layers, and
 * {@link #layerViews} one each (for framebuffers).
 */
public final class GpuImage {
	public final int width;
	public final int height;
	public final int format;
	public final long image;
	public final long view;
	/** VK_IMAGE_ASPECT_COLOR_BIT or VK_IMAGE_ASPECT_DEPTH_BIT. */
	public final int aspect;
	/** Array layers; {@link #layerViews} is empty for a plain 2D image. */
	public final int layers;
	public final long[] layerViews;
	private final long allocation;
	final Barriers.State sync = new Barriers.State();

	private GpuImage(int width, int height, int format, long image, long view, int aspect, int layers, long[] layerViews, long allocation) {
		this.width = width;
		this.height = height;
		this.format = format;
		this.image = image;
		this.view = view;
		this.aspect = aspect;
		this.layers = layers;
		this.layerViews = layerViews;
		this.allocation = allocation;
	}

	public static GpuImage create(VulkanDevice device, int width, int height, int format, int usage) {
		return create(device, width, height, format, usage, 0);
	}

	/** {@code layers} 0: a plain 2D image; otherwise a 2D array of that many layers. */
	public static GpuImage create(VulkanDevice device, int width, int height, int format, int usage, int layers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
				.imageType(VK_IMAGE_TYPE_2D)
				.format(format)
				.mipLevels(1)
				.arrayLayers(Math.max(1, layers))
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

			int aspect = format == VK_FORMAT_D32_SFLOAT ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
			long[] views = new long[layers + 1];
			for (int i = 0; i <= layers; i++) {
				boolean whole = i == layers;
				VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
					.image(image)
					.viewType(whole && layers > 0 ? VK_IMAGE_VIEW_TYPE_2D_ARRAY : VK_IMAGE_VIEW_TYPE_2D)
					.format(format);
				viewInfo.subresourceRange().aspectMask(aspect).levelCount(1).baseArrayLayer(whole ? 0 : i).layerCount(whole ? Math.max(1, layers) : 1);
				LongBuffer viewOut = stack.mallocLong(1);
				int result = vkCreateImageView(device.vkDevice(), viewInfo, null, viewOut);
				if (result != VK_SUCCESS) {
					for (int j = 0; j < i; j++) {
						vkDestroyImageView(device.vkDevice(), views[j], null);
					}
					vmaDestroyImage(device.vma(), image, allocation);
					VkBridge.check(result, "vkCreateImageView");
				}
				views[i] = viewOut.get(0);
			}
			long[] layerViews = java.util.Arrays.copyOf(views, layers);
			return new GpuImage(width, height, format, image, views[layers], aspect, Math.max(1, layers), layerViews, allocation);
		}
	}

	public void destroy(VulkanDevice device) {
		for (long layerView : this.layerViews) {
			vkDestroyImageView(device.vkDevice(), layerView, null);
		}
		vkDestroyImageView(device.vkDevice(), this.view, null);
		vmaDestroyImage(device.vma(), this.image, this.allocation);
	}
}
