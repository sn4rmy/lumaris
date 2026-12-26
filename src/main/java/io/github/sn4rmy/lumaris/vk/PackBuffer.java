package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/** A buffer in the game's memory allocator. {@code mapped}: its address for the CPU, 0 for one in the GPU's own memory. */
record PackBuffer(VulkanDevice device, long handle, long allocation, long size, long mapped) {
	/** {@code usage} of a buffer with uniforms, written with vkCmdUpdateBuffer. */
	static final int UNIFORMS = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;

	/** In the GPU's own memory. */
	static PackBuffer gpu(VulkanDevice device, long size, int usage) {
		return create(device, size, usage, VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE, 0);
	}

	/** Written by the CPU: {@link #data}, then {@link #flush}. */
	static PackBuffer host(VulkanDevice device, long size, int usage) {
		return create(device, size, usage, VMA_MEMORY_USAGE_AUTO, VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
	}

	private static PackBuffer create(VulkanDevice device, long size, int usage, int memory, int flags) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(memory).flags(flags);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VmaAllocationInfo allocated = VmaAllocationInfo.calloc(stack);
			VkBridge.check(vmaCreateBuffer(device.vma(), info, alloc, buffer, allocation, allocated), "vmaCreateBuffer");
			return new PackBuffer(device, buffer.get(0), allocation.get(0), size, flags != 0 ? allocated.pMappedData() : 0L);
		}
	}

	ByteBuffer data(long offset, long size) {
		return MemoryUtil.memByteBuffer(this.mapped + offset, (int) size);
	}

	void flush(long offset, long size) {
		vmaFlushAllocation(this.device.vma(), this.allocation, offset, size);
	}

	/** Lives as long as what {@code destroyers} belong to. */
	PackBuffer until(List<Runnable> destroyers) {
		destroyers.add(this::destroy);
		return this;
	}

	/** The GPU must be done with it. */
	void destroy() {
		vmaDestroyBuffer(this.device.vma(), this.handle, this.allocation);
	}

	/** Once the GPU is done with the frame that is being recorded. */
	void destroyLater() {
		VkBridge.encoder(this.device).queueForDestroy(this::destroy);
	}
}
