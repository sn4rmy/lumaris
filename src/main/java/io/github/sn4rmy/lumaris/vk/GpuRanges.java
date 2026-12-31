package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Thousands of pieces of data of a few bytes to a megabyte in a few large buffers of the game, so that one draw call can take many of them.
 * The game puts a barrier after every upload and Lumaris around its own work, so a range that was freed can be written again at once: the GPU
 * is done with it by then. Render thread only.
 */
public final class GpuRanges {
	/** A range of units in {@code buffer}. */
	public record Range(GpuBuffer buffer, int first, int count) {}

	private static final class Block {
		final GpuBuffer buffer;
		final int units;
		/** Where free ranges start, and how long they are. */
		final TreeMap<Integer, Integer> free = new TreeMap<>();
		int used;

		Block(GpuBuffer buffer, int units) {
			this.buffer = buffer;
			this.units = units;
			this.free.put(0, units);
		}
	}

	private final String name;
	private final int unitBytes;
	private final int blockUnits;
	private final int usage;
	private final List<Block> blocks = new ArrayList<>();

	/** {@code usage}: a GpuBuffer.USAGE_ besides copying into it. */
	public GpuRanges(String name, int unitBytes, int blockBytes, int usage) {
		this.name = name;
		this.unitBytes = unitBytes;
		this.blockUnits = blockBytes / unitBytes;
		this.usage = usage | GpuBuffer.USAGE_COPY_DST;
	}

	/** The rest of {@code data}, which is whole units and at least one, on the GPU. */
	public Range upload(ByteBuffer data) {
		int count = data.remaining() / this.unitBytes;
		Range range = take(count);
		RenderSystem.getDevice().createCommandEncoder()
			.writeToBuffer(new GpuBufferSlice(range.buffer, (long) range.first * this.unitBytes, (long) count * this.unitBytes), data);
		return range;
	}

	private Range take(int count) {
		for (Block block : this.blocks) {
			for (Map.Entry<Integer, Integer> gap : block.free.entrySet()) {
				if (gap.getValue() >= count) {
					return take(block, gap.getKey(), gap.getValue(), count);
				}
			}
		}
		int units = Math.max(this.blockUnits, count);
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> this.name, this.usage, (long) units * this.unitBytes);
		Block block = new Block(buffer, units);
		this.blocks.add(block);
		return take(block, 0, units, count);
	}

	private static Range take(Block block, int start, int length, int count) {
		block.free.remove(start);
		if (length > count) {
			block.free.put(start + count, length - count);
		}
		block.used += count;
		return new Range(block.buffer, start, count);
	}

	public void free(Range range) {
		for (Block block : this.blocks) {
			if (block.buffer != range.buffer) {
				continue;
			}
			block.used -= range.count;
			if (block.used == 0) {
				this.blocks.remove(block);
				block.buffer.close();
				return;
			}
			int start = range.first;
			int length = range.count;
			Integer after = block.free.remove(start + length);
			if (after != null) {
				length += after;
			}
			Map.Entry<Integer, Integer> before = block.free.lowerEntry(start);
			if (before != null && before.getKey() + before.getValue() == start) {
				start = before.getKey();
				length += before.getValue();
			}
			block.free.put(start, length);
			return;
		}
	}

	public long usedBytes() {
		return this.blocks.stream().mapToLong(block -> (long) block.used * this.unitBytes).sum();
	}

	public long bytes() {
		return this.blocks.stream().mapToLong(block -> (long) block.units * this.unitBytes).sum();
	}
}
