package io.github.sn4rmy.lumaris.vk;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The {@code world_changes} buffer (docs/FORMAT.md §3.5, What changed in the world): a ring of what changed inside {@code world_voxels}, so a pack can update its
 * own data where the world changed instead of rebuilding it. Records are numbered from the start; a shader keeps the number it read up
 * to and finds out from the head whether the ring overwrote records it has not read.
 */
final class WorldChanges {
	static final int SECTION = 1, REMOVED = 2, LIGHT_ADDED = 3, LIGHT_REMOVED = 4, RELIT = 5;
	static final int HEADER_BYTES = 32;
	private final long buffer;
	private final int capacity;
	private final ByteBuffer ring;
	private final ByteBuffer header = ByteBuffer.allocateDirect(HEADER_BYTES).order(ByteOrder.nativeOrder());
	/** Records written so far, as an unsigned count that may wrap. */
	private int head;
	private int uploaded;
	private int frameStart;

	WorldChanges(long buffer, int capacity) {
		this.buffer = buffer;
		this.capacity = capacity;
		this.ring = ByteBuffer.allocateDirect(16 * capacity).order(ByteOrder.nativeOrder());
	}

	/** {@code box}: the changed blocks inside the section, 4 bits per coordinate (min x, y, z, max x, y, z). */
	void section(int kind, int sx, int sy, int sz, int box) {
		add(sx, sy, sz, kind | box << 4);
	}

	/** {@code light}: as {@link WorldVoxels} keeps it, block index in the section, emission and group. */
	void light(int kind, int sx, int sy, int sz, int light) {
		int i = light & 0xfff;
		add(16 * sx + (i & 15), 16 * sy + (i >> 8), 16 * sz + ((i >> 4) & 15), kind | ((light >>> 12) & 15) << 4 | (light >>> 16) << 8);
	}

	private void add(int x, int y, int z, int w) {
		int at = 16 * (this.head & (this.capacity - 1));
		this.ring.putInt(at, x).putInt(at + 4, y).putInt(at + 8, z).putInt(at + 12, w);
		this.head++;
	}

	/** Another world: readers must start over from the voxels. */
	void lose() {
		this.head += this.capacity + 1;
		this.uploaded = this.head;
		this.frameStart = this.head;
	}

	/** Uploads the records written since the last call and the header. {@code ox, oy, oz}: the volume's origin in blocks. */
	void upload(VkCommandBuffer cmd, int ox, int oy, int oz) {
		int count = this.head - this.uploaded;
		if (Integer.compareUnsigned(count, this.capacity) >= 0) {
			VkBridge.updateBuffer(cmd, this.buffer, HEADER_BYTES, this.ring.clear());
		} else if (count > 0) {
			int first = this.uploaded & (this.capacity - 1);
			int end = first + count;
			VkBridge.updateBuffer(cmd, this.buffer, HEADER_BYTES + 16L * first, this.ring.clear().position(16 * first).limit(16 * Math.min(end, this.capacity)));
			if (end > this.capacity) {
				VkBridge.updateBuffer(cmd, this.buffer, HEADER_BYTES, this.ring.clear().limit(16 * (end - this.capacity)));
			}
		}
		this.ring.clear();
		this.uploaded = this.head;
		this.header.clear();
		this.header.putInt(this.head).putInt(this.frameStart).putInt(this.capacity).putInt(0).putInt(ox).putInt(oy).putInt(oz).putInt(0).flip();
		VkBridge.updateBuffer(cmd, this.buffer, 0, this.header);
		this.frameStart = this.head;
	}
}
