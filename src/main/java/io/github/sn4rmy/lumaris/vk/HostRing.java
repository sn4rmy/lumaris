package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * Host-written buffers for data the CPU builds every frame (draw commands, instance data). One buffer per frame slot, shared by all
 * {@link #acquire}s of that frame (each gets its own range): the game keeps at most two submissions in flight, so a slot is reused
 * only after the GPU is done with it.
 */
final class HostRing {
	private static final int SLOTS = 3;

	private final VulkanDevice device;
	private final int usage;
	private final @Nullable PackBuffer[] buffers = new PackBuffer[SLOTS];
	private int slot = -1;
	private long frame = Long.MIN_VALUE;
	/** Bytes of the current slot handed out this frame. */
	private long used;

	HostRing(VulkanDevice device, int usage) {
		this.device = device;
		this.usage = usage;
	}

	/** {@code data} covers exactly the acquired range, which starts at {@code offset} in {@code buffer}. */
	record Slot(PackBuffer in, long offset, ByteBuffer data) {
		long buffer() {
			return this.in.handle();
		}

		void flush() {
			this.in.flush(this.offset, this.data.capacity());
		}
	}

	/** A range of at least {@code size} bytes for this frame ({@code frame}: any number that changes every frame). Write it, then {@link Slot#flush}. */
	Slot acquire(long size, long frame) {
		if (frame != this.frame) {
			this.frame = frame;
			this.slot = (this.slot + 1) % SLOTS;
			this.used = 0L;
		}
		int slot = this.slot;
		long offset = (this.used + 255L) & ~255L;
		PackBuffer buffer = this.buffers[slot];
		if (buffer == null || buffer.size() < offset + size) {
			// a new, larger buffer; the old one stays alive until the GPU is done with this frame, which may still read earlier ranges
			if (buffer != null) {
				buffer.destroyLater();
				this.buffers[slot] = null;
			}
			buffer = PackBuffer.host(this.device, Math.max(64 * 1024, Long.highestOneBit(offset + size - 1) << 1), this.usage);
			this.buffers[slot] = buffer;
			offset = 0L;
		}
		this.used = offset + size;
		return new Slot(buffer, offset, buffer.data(offset, size));
	}

	/** Frees every slot. The GPU must be idle. */
	void destroy() {
		for (int i = 0; i < SLOTS; i++) {
			if (this.buffers[i] != null) {
				this.buffers[i].destroy();
				this.buffers[i] = null;
			}
		}
	}
}
