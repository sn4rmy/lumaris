package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.github.sn4rmy.lumaris.mixin.FrontendGpuDeviceAccessor;
import io.github.sn4rmy.lumaris.mixin.VulkanGpuSamplerAccessor;
import io.github.sn4rmy.lumaris.pack.PackError;
import java.nio.LongBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import static org.lwjgl.vulkan.VK10.*;

/**
 * What Lumaris takes from Mojang's Vulkan backend: the device, the command encoder and the handles of images, buffers and samplers. None of
 * this is an API, and the mixins hook fixed places of the renderer, so fabric.mod.json names the one game version all of it was checked against.
 */
public final class VkBridge {
	private VkBridge() {
	}

	/** The Vulkan backend device, or null when the game runs on another backend (or has no device yet). */
	public static @Nullable VulkanDevice device() {
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device instanceof FrontendGpuDevice frontend && ((FrontendGpuDeviceAccessor) frontend).lumaris$backend() instanceof VulkanDevice vulkan) {
			return vulkan;
		}
		return null;
	}

	public static VulkanCommandEncoder encoder(VulkanDevice device) {
		return device.createCommandEncoder();
	}

	public static long vkBuffer(GpuBuffer buffer) {
		return ((VulkanGpuBuffer) buffer).vkBuffer();
	}

	public static long vkImage(GpuTexture texture) {
		return ((VulkanGpuTexture) texture).vkImage();
	}

	public static long vkView(GpuTextureView view) {
		return ((VulkanGpuTextureView) view).vkImageView();
	}

	/** 0 for a draw of the game that has no sampler of its own for a texture: Lumaris's then. */
	public static long vkSampler(@Nullable GpuSampler sampler) {
		return sampler != null ? ((VulkanGpuSamplerAccessor) (Object) sampler).lumaris$vkSampler() : 0L;
	}

	/** vkCmdUpdateBuffer in pieces of at most 64 KiB, the most one call may write. Reads {@code data} from its position to its limit. */
	static void updateBuffer(VkCommandBuffer cmd, long buffer, long offset, java.nio.ByteBuffer data) {
		int start = data.position();
		int end = data.limit();
		for (int at = start; at < end; at += 65536) {
			data.position(at).limit(Math.min(end, at + 65536));
			vkCmdUpdateBuffer(cmd, buffer, offset + at - start, data);
		}
		data.position(start).limit(end);
	}

	/** Same global barrier Mojang emits after each of its operations. */
	public static void fullBarrier(VkCommandBuffer cmd) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VulkanCommandEncoder.memoryBarrier(cmd, stack);
		}
	}

	/** Copies a whole colour image into another, stretching it if their sizes differ. Both in the general layout, barriers are the caller's. */
	public static void blit(VkCommandBuffer cmd, MemoryStack stack, long src, int width, int height, long dst, int toWidth, int toHeight, boolean nearest) {
		VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
		region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
		region.srcOffsets(1).set(width, height, 1);
		region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
		region.dstOffsets(1).set(toWidth, toHeight, 1);
		vkCmdBlitImage(cmd, src, VK_IMAGE_LAYOUT_GENERAL, dst, VK_IMAGE_LAYOUT_GENERAL, region,
			nearest || width == toWidth && height == toHeight ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
	}

	public static void check(int result, String what) {
		if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY) {
			throw new MemoryException("not enough " + (result == VK_ERROR_OUT_OF_DEVICE_MEMORY ? "video memory" : "memory")
				+ " for this pack: choose a lower profile in its settings, or a smaller window");
		}
		if (result != VK_SUCCESS) {
			throw new VulkanException(what + " failed: VkResult " + result);
		}
	}

	public static long createSampler(VkDevice device, boolean nearest) {
		return createSampler(device, nearest, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, 0.0F);
	}

	/** {@code addressMode} on all three axes; {@code maxLod} VK_LOD_CLAMP_NONE to reach every mip level. */
	public static long createSampler(VkDevice device, boolean nearest, int addressMode, float maxLod) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int filter = nearest ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
			var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
				.magFilter(filter)
				.minFilter(filter)
				.mipmapMode(nearest ? VK_SAMPLER_MIPMAP_MODE_NEAREST : VK_SAMPLER_MIPMAP_MODE_LINEAR)
				.addressModeU(addressMode)
				.addressModeV(addressMode)
				.addressModeW(addressMode)
				.maxLod(maxLod);
			LongBuffer out = stack.mallocLong(1);
			check(vkCreateSampler(device, info, null, out), "vkCreateSampler");
			return out.get(0);
		}
	}

	/**
	 * A copy of one of the game's samplers (VulkanGpuSampler) that filters linearly and adds {@code mipBias} to the mip level.
	 *
	 * @param sharp texels stay squares near the camera; only the mip levels blend
	 */
	static long createSampler(VkDevice device, GpuSampler game, float mipBias, boolean sharp) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int filter = sharp ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
			float maxLod = (float) game.getMaxLod().orElse(VK_LOD_CLAMP_NONE);
			var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
				.magFilter(filter)
				.minFilter(filter)
				.mipmapMode(maxLod > 0.25F ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
				.addressModeU(VulkanConst.toVk(game.getAddressModeU()))
				.addressModeV(VulkanConst.toVk(game.getAddressModeV()))
				.mipLodBias(mipBias)
				.maxLod(Math.max(0.25F, maxLod))
				.anisotropyEnable(!sharp && game.getMaxAnisotropy() > 1)
				.maxAnisotropy(game.getMaxAnisotropy());
			LongBuffer out = stack.mallocLong(1);
			check(vkCreateSampler(device, info, null, out), "vkCreateSampler");
			return out.get(0);
		}
	}

	/**
	 * Depth comparison sampler for shadow maps: returns 1 where {@code reference <= stored depth}. Linear filtering blends four
	 * comparisons (hardware 2x2 PCF). Outside the map the border is depth 1.0, so everything there compares as lit.
	 */
	public static long createShadowSampler(VkDevice device, boolean nearest) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int filter = nearest ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
			var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
				.magFilter(filter)
				.minFilter(filter)
				.mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
				.addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
				.addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
				.addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
				.borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE)
				.compareEnable(true)
				.compareOp(VK_COMPARE_OP_LESS_OR_EQUAL)
				.maxLod(0.0F);
			LongBuffer out = stack.mallocLong(1);
			check(vkCreateSampler(device, info, null, out), "vkCreateSampler");
			return out.get(0);
		}
	}

	public static boolean hasFormatFeatures(VkDevice device, int format, int features) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var props = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(device.getPhysicalDevice(), format, props);
			return (props.optimalTilingFeatures() & features) == features;
		}
	}

	/** VkSubgroupFeatureFlagBits the GPU supports in all of these shader stages. */
	static int subgroupOperations(VkDevice device, int stages) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var subgroup = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
			var props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(subgroup);
			VK11.vkGetPhysicalDeviceProperties2(device.getPhysicalDevice(), props);
			return (subgroup.supportedStages() & stages) == stages ? subgroup.supportedOperations() : 0;
		}
	}

	/** What the player is told about {@code e}, which stopped a pack; {@code what} is for errors nobody expected. */
	public static PackError packError(String what, Throwable e) {
		return e instanceof MemoryException ? new PackError(e.getMessage(), e) : e.getCause() instanceof PackError error ? error : new PackError(what + ": " + e, e);
	}

	public static class VulkanException extends RuntimeException {
		public VulkanException(String message) {
			super(message);
		}
	}

	/** No memory left, which is no mistake of the pack: the message says what the player can do. */
	static final class MemoryException extends VulkanException {
		MemoryException(String message) {
			super(message);
		}
	}
}
