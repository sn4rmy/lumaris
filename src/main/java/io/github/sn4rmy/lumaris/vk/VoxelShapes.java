package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.lumaris.terrain.BlockShapes;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The table of shapes that the sections of {@link WorldVoxels} point into, filled as blocks turn up. Entries stay until the level
 * changes: after a resource reload, sections that wait for their turn still point to the old ones.
 */
final class VoxelShapes {
	/** The first two entries, like SHAPE_EMPTY and SHAPE_WHOLE in the header. */
	private static final int EMPTY = 0, WHOLE = 1;
	private final long buffer;
	private final long offset;
	private final Reference2IntOpenHashMap<BlockState> states = new Reference2IntOpenHashMap<>();
	private final Map<IntBuffer, Integer> table = new HashMap<>();
	/** Entries that are not on the GPU yet, the last ones of the table. */
	private final List<int[]> added = new ArrayList<>();
	private final ByteBuffer entry = ByteBuffer.allocateDirect(4 * VoxelVolume.SHAPE_WORDS).order(ByteOrder.nativeOrder());
	/** -1 until the first frame in a world: a pack chosen before the game starts loads before the game has its models. */
	private int generation = -1;
	private int worked;
	private boolean warned;

	/** {@code offset}: of the table in the buffer, in bytes. */
	VoxelShapes(long buffer, long offset) {
		this.buffer = buffer;
		this.offset = offset;
		this.states.defaultReturnValue(-1);
		clear();
	}

	/** Forgets every shape; no section on the GPU may still refer to one. */
	void clear() {
		this.states.clear();
		this.table.clear();
		this.added.clear();
		add(BlockShapes.EMPTY);
		add(BlockShapes.WHOLE);
	}

	/** True once after the game's models changed: every section needs its shapes again. */
	boolean changed() {
		int current = BlockShapes.generation();
		if (current == this.generation) {
			return false;
		}
		boolean first = this.generation < 0;
		this.generation = current;
		this.states.clear();
		return !first;
	}

	/** The block's place in the table. */
	int of(BlockState state) {
		int index = this.states.getInt(state);
		if (index < 0) {
			index = state.isAir() ? EMPTY : add(BlockShapes.of(state));
			this.worked++;
			this.states.put(state, index);
		}
		return index;
	}

	private int add(int[] shape) {
		IntBuffer key = IntBuffer.wrap(shape);
		Integer known = this.table.get(key);
		if (known != null) {
			return known;
		}
		int index = this.table.size();
		if (index == VoxelVolume.SHAPES) {
			if (!this.warned) {
				this.warned = true;
				LumarisClient.LOGGER.warn("[Lumaris] world_voxels: more than {} different block shapes, further ones count as whole blocks", VoxelVolume.SHAPES);
			}
			return WHOLE;
		}
		this.table.put(key, index);
		this.added.add(shape);
		return index;
	}

	/** Uploads what is new. Returns how many blocks were worked out since the last call, each up to about 0.1 ms. */
	int upload(VkCommandBuffer cmd) {
		int first = this.table.size() - this.added.size();
		for (int i = 0; i < this.added.size(); i++) {
			this.entry.asIntBuffer().put(this.added.get(i));
			VkBridge.updateBuffer(cmd, this.buffer, this.offset + (long) (first + i) * this.entry.capacity(), this.entry);
		}
		this.added.clear();
		int count = this.worked;
		this.worked = 0;
		return count;
	}
}
