package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Host-written buffers for data the CPU builds every frame (draw commands, instance data). One buffer per frame slot, shared by all
 * {@link #acquire}s of that frame (each gets its own range): the game keeps at most two submissions in flight, so a slot is reused
 * only after the GPU is done with it.
 */
final class HostRing {
	private static final int SLOTS = 3;

	private final VulkanDevice device;
	private final int usage;
	private final long[] buffers = new long[SLOTS];
	private final long[] allocations = new long[SLOTS];
	private final long[] mapped = new long[SLOTS];
	private final long[] sizes = new long[SLOTS];
	private int slot = -1;
	private long frame = Long.MIN_VALUE;
	/** Bytes of the current slot handed out this frame. */
	private long used;

	HostRing(VulkanDevice device, int usage) {
		this.device = device;
		this.usage = usage;
	}

	/** {@code data} covers exactly the acquired range, which starts at {@code offset} in {@code buffer}. */
	record Slot(long buffer, long allocation, long offset, ByteBuffer data) {}

	/** A range of at least {@code size} bytes for this frame ({@code frame}: any number that changes every frame). Write it, then {@link #flush}. */
	Slot acquire(long size, long frame) {
		if (frame != this.frame) {
			this.frame = frame;
			this.slot = (this.slot + 1) % SLOTS;
			this.used = 0L;
		}
		int slot = this.slot;
		long offset = (this.used + 255L) & ~255L;
		if (this.sizes[slot] < offset + size) {
			// a new, larger buffer; the old one stays alive until the GPU is done with this frame, which may still read earlier ranges
			if (this.buffers[slot] != 0L) {
				long buffer = this.buffers[slot];
				long allocation = this.allocations[slot];
				VkBridge.encoder(this.device).queueForDestroy(() -> vmaDestroyBuffer(this.device.vma(), buffer, allocation));
				this.buffers[slot] = 0L;
				this.sizes[slot] = 0L;
			}
			create(slot, Math.max(64 * 1024, Long.highestOneBit(offset + size - 1) << 1));
			offset = 0L;
		}
		this.used = offset + size;
		return new Slot(this.buffers[slot], this.allocations[slot], offset, MemoryUtil.memByteBuffer(this.mapped[slot] + offset, (int) size));
	}

	void flush(Slot slot, long size) {
		vmaFlushAllocation(this.device.vma(), slot.allocation(), slot.offset(), size);
	}

	private void create(int slot, long size) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(this.usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack)
				.usage(VMA_MEMORY_USAGE_AUTO)
				.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT | VMA_ALLOCATION_CREATE_MAPPED_BIT);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VmaAllocationInfo allocInfo = VmaAllocationInfo.calloc(stack);
			VkBridge.check(vmaCreateBuffer(this.device.vma(), info, alloc, buffer, allocation, allocInfo), "vmaCreateBuffer");
			this.buffers[slot] = buffer.get(0);
			this.allocations[slot] = allocation.get(0);
			this.mapped[slot] = allocInfo.pMappedData();
			this.sizes[slot] = size;
		}
	}

	/** Frees every slot. The GPU must be idle. */
	void destroy() {
		for (int i = 0; i < SLOTS; i++) {
			if (this.buffers[i] != 0L) {
				vmaDestroyBuffer(this.device.vma(), this.buffers[i], this.allocations[i]);
				this.buffers[i] = 0L;
				this.sizes[i] = 0L;
			}
		}
	}
}
