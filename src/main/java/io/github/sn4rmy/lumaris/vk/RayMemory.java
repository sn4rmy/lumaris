package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.LinkedHashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Buffers on the GPU that have an address, which building and reading ray tracing geometry needs. The game's allocator is made without
 * them, so this is one of our own; it exists only while a pack traces rays.
 */
final class RayMemory {
	/** Memory is taken in blocks of this size: the scene grows and shrinks with the player's way through the world. */
	static final long BLOCK = 16L << 20;

	record Buffer(long handle, long allocation, long address, long size) {}

	/** A buffer that makes way for a larger one when it gets too small. */
	final class Growing {
		private final int usage;
		private @Nullable Buffer buffer;

		Growing(int usage) {
			this.usage = usage;
		}

		/** False if there is no memory left for {@code size} bytes: then the buffer is still the one it was. */
		boolean fit(long size) {
			if (this.buffer != null && this.buffer.size() >= size) {
				return true;
			}
			Buffer larger = create(Math.max(1L << 20, Long.highestOneBit(size - 1) << 1), this.usage);
			if (larger == null) {
				return false;
			}
			Buffer old = this.buffer;
			this.buffer = larger;
			if (old != null) {
				later(() -> RayMemory.this.free(old));
			}
			return true;
		}

		long handle() {
			return this.buffer.handle();
		}

		long address() {
			return this.buffer.address();
		}

		void free() {
			if (this.buffer != null) {
				RayMemory.this.free(this.buffer);
			}
		}
	}

	private final VulkanDevice device;
	private final VkDevice vk;
	private final long allocator;
	/** What waits for the GPU to be done with it. */
	private final Set<Runnable> waiting = new LinkedHashSet<>();

	RayMemory(VulkanDevice device) {
		this.device = device;
		this.vk = device.vkDevice();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var instance = this.vk.getPhysicalDevice().getInstance();
			VmaAllocatorCreateInfo info = VmaAllocatorCreateInfo.calloc(stack).flags(VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT).instance(instance)
				.vulkanApiVersion(VK_API_VERSION_1_2).device(this.vk).physicalDevice(this.vk.getPhysicalDevice()).preferredLargeHeapBlockSize(BLOCK)
				.pVulkanFunctions(VmaVulkanFunctions.calloc(stack).set(instance, this.vk));
			PointerBuffer out = stack.callocPointer(1);
			VkBridge.check(vmaCreateAllocator(info, out), "vmaCreateAllocator");
			this.allocator = out.get(0);
		}
	}

	/** Bytes of the GPU's own memory. */
	long videoMemory() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
			vkGetPhysicalDeviceMemoryProperties(this.vk.getPhysicalDevice(), memory);
			long largest = 0L;
			for (int i = 0; i < memory.memoryHeapCount(); i++) {
				if ((memory.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) {
					largest = Math.max(largest, memory.memoryHeaps(i).size());
				}
			}
			return largest;
		}
	}

	/** Null if there is no memory left. */
	@Nullable Buffer create(long size, int usage) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			// never in memory of the CPU instead: the scene would be slower than leaving something out
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE)
				.requiredFlags(VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			int result = vmaCreateBuffer(this.allocator, info, alloc, buffer, allocation, null);
			if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY || result == VK_ERROR_FEATURE_NOT_PRESENT) {
				return null;
			}
			VkBridge.check(result, "vmaCreateBuffer");
			long address = vkGetBufferDeviceAddress(this.vk, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer.get(0)));
			return new Buffer(buffer.get(0), allocation.get(0), address, size);
		}
	}

	/** A buffer for the CPU to read what the GPU copied there. */
	record Readback(long handle, long allocation, long data, int size) {}

	Readback readback(int size) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO)
				.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VmaAllocationInfo allocated = VmaAllocationInfo.calloc(stack);
			VkBridge.check(vmaCreateBuffer(this.allocator, info, alloc, buffer, allocation, allocated), "vmaCreateBuffer");
			return new Readback(buffer.get(0), allocation.get(0), allocated.pMappedData(), size);
		}
	}

	/** The GPU must be done with it. */
	IntBuffer read(Readback from) {
		vmaInvalidateAllocation(this.allocator, from.allocation(), 0L, from.size());
		return MemoryUtil.memIntBuffer(from.data(), from.size() / Integer.BYTES);
	}

	void free(Readback buffer) {
		vmaDestroyBuffer(this.allocator, buffer.handle(), buffer.allocation());
	}

	void free(Buffer buffer) {
		vmaDestroyBuffer(this.allocator, buffer.handle(), buffer.allocation());
	}

	/** Runs {@code destroy} when the GPU is done with everything recorded so far. */
	void later(Runnable destroy) {
		this.waiting.add(destroy);
		VkBridge.encoder(this.device).queueForDestroy(() -> {
			// after destroy() there is nothing left to do
			if (this.waiting.remove(destroy)) {
				destroy.run();
			}
		});
	}

	/** The GPU must be idle, and every buffer freed or waiting. */
	void destroy() {
		this.waiting.forEach(Runnable::run);
		this.waiting.clear();
		vmaDestroyAllocator(this.allocator);
	}
}
