package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * A color or depth image owned by Lumaris, allocated from the game's VMA allocator: 2D, a 2D array (one layer per shadow cascade) or 3D,
 * with one or more mip levels. Lives in VK_IMAGE_LAYOUT_GENERAL once initialized. {@link #view} sees everything (for sampling),
 * {@link #targetView} mip level 0 (for framebuffers and storage), {@link #layerViews} level 0 of one layer each.
 */
public final class GpuImage {
	public final int width;
	public final int height;
	/** 1 unless {@link #volume}. */
	public final int depth;
	public final boolean volume;
	public final int format;
	public final long image;
	public final long view;
	public final long targetView;
	/** VK_IMAGE_ASPECT_COLOR_BIT or VK_IMAGE_ASPECT_DEPTH_BIT. */
	public final int aspect;
	/** Array layers; {@link #layerViews} is empty for an image that is not an array. */
	public final int layers;
	public final long[] layerViews;
	public final int mipLevels;
	private final long allocation;
	final Barriers.State sync = new Barriers.State();

	private GpuImage(int width, int height, int depth, boolean volume, int format, long image, long view, long targetView, int aspect, int layers,
		long[] layerViews, int mipLevels, long allocation) {
		this.width = width;
		this.height = height;
		this.depth = depth;
		this.volume = volume;
		this.format = format;
		this.image = image;
		this.view = view;
		this.targetView = targetView;
		this.aspect = aspect;
		this.layers = layers;
		this.layerViews = layerViews;
		this.mipLevels = mipLevels;
		this.allocation = allocation;
	}

	public static GpuImage create(VulkanDevice device, int width, int height, int format, int usage) {
		return create(device, width, height, format, usage, 0);
	}

	/** {@code layers} 0: a plain 2D image; otherwise a 2D array of that many layers. */
	public static GpuImage create(VulkanDevice device, int width, int height, int format, int usage, int layers) {
		return create(device, width, height, 1, false, format, usage, layers, 1);
	}

	/** Mip levels of a full chain down to 1x1x1. */
	public static int fullMipChain(int width, int height, int depth) {
		return 32 - Integer.numberOfLeadingZeros(Math.max(width, Math.max(height, depth)));
	}

	/** {@code volume}: a 3D image of {@code depth} slices (then {@code layers} must be 0). */
	public static GpuImage create(VulkanDevice device, int width, int height, int depth, boolean volume, int format, int usage, int layers, int mipLevels) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
				.imageType(volume ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D)
				.format(format)
				.mipLevels(mipLevels)
				.arrayLayers(Math.max(1, layers))
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
			info.extent().set(width, height, volume ? depth : 1);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer imageOut = stack.mallocLong(1);
			PointerBuffer allocOut = stack.mallocPointer(1);
			VkBridge.check(vmaCreateImage(device.vma(), info, alloc, imageOut, allocOut, null), "vmaCreateImage");
			long image = imageOut.get(0);
			long allocation = allocOut.get(0);

			int aspect = format == VK_FORMAT_D32_SFLOAT ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
			int wholeType = volume ? VK_IMAGE_VIEW_TYPE_3D : layers > 0 ? VK_IMAGE_VIEW_TYPE_2D_ARRAY : VK_IMAGE_VIEW_TYPE_2D;
			List<Long> views = new ArrayList<>();
			try {
				long view = createView(device, stack, image, wholeType, format, aspect, 0, mipLevels, 0, Math.max(1, layers));
				views.add(view);
				long targetView = view;
				if (mipLevels > 1) {
					targetView = createView(device, stack, image, wholeType, format, aspect, 0, 1, 0, Math.max(1, layers));
					views.add(targetView);
				}
				long[] layerViews = new long[layers];
				for (int i = 0; i < layers; i++) {
					layerViews[i] = createView(device, stack, image, VK_IMAGE_VIEW_TYPE_2D, format, aspect, 0, 1, i, 1);
					views.add(layerViews[i]);
				}
				return new GpuImage(width, height, volume ? depth : 1, volume, format, image, view, targetView, aspect, Math.max(1, layers), layerViews,
					mipLevels, allocation);
			} catch (RuntimeException e) {
				for (long view : views) {
					vkDestroyImageView(device.vkDevice(), view, null);
				}
				vmaDestroyImage(device.vma(), image, allocation);
				throw e;
			}
		}
	}

	private static long createView(VulkanDevice device, MemoryStack stack, long image, int type, int format, int aspect, int baseLevel, int levels,
		int baseLayer, int layers) {
		VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
			.image(image)
			.viewType(type)
			.format(format);
		viewInfo.subresourceRange().aspectMask(aspect).baseMipLevel(baseLevel).levelCount(levels).baseArrayLayer(baseLayer).layerCount(layers);
		LongBuffer viewOut = stack.mallocLong(1);
		VkBridge.check(vkCreateImageView(device.vkDevice(), viewInfo, null, viewOut), "vkCreateImageView");
		return viewOut.get(0);
	}

	public void destroy(VulkanDevice device) {
		for (long layerView : this.layerViews) {
			vkDestroyImageView(device.vkDevice(), layerView, null);
		}
		if (this.targetView != this.view) {
			vkDestroyImageView(device.vkDevice(), this.targetView, null);
		}
		vkDestroyImageView(device.vkDevice(), this.view, null);
		vmaDestroyImage(device.vma(), this.image, this.allocation);
	}
}
