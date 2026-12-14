package io.github.sn4rmy.refract.terrain;

import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.pack.PackDefinition.BlockGroup;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The block id written into every terrain face (docs/FORMAT.md, block_groups). Chunk meshes are built on worker threads: the mesh
 * builder sets the block being tesselated with {@link #begin}, and the face writer reads it with {@link #current}.
 */
public final class BlockIds {
	private record Group(Set<Block> blocks, List<TagKey<Block>> tags) {}

	private static volatile List<BlockGroup> definition = List.of();
	private static volatile List<Group> groups = List.of();
	private static final ThreadLocal<int[]> CURRENT = ThreadLocal.withInitial(() -> new int[1]);

	private BlockIds() {
	}

	/** Installs the block groups of the active pack. Returns true if the mapping changed, i.e. chunks must be rebuilt. */
	public static boolean install(List<BlockGroup> newDefinition) {
		if (newDefinition.equals(definition)) {
			return false;
		}
		List<Group> resolved = new ArrayList<>();
		for (BlockGroup group : newDefinition) {
			Set<Block> blocks = new HashSet<>();
			List<TagKey<Block>> tags = new ArrayList<>();
			for (String entry : group.blocks()) {
				if (entry.startsWith("#")) {
					tags.add(TagKey.create(Registries.BLOCK, Identifier.parse(entry.substring(1))));
				} else {
					var block = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(entry));
					if (block.isPresent()) {
						blocks.add(block.get());
					} else {
						RefractClient.LOGGER.warn("Block group '{}': unknown block '{}' (ignored)", group.name(), entry);
					}
				}
			}
			resolved.add(new Group(Set.copyOf(blocks), List.copyOf(tags)));
		}
		groups = List.copyOf(resolved);
		definition = List.copyOf(newDefinition);
		return true;
	}

	/** 1 + the index of the first group containing the block, 0 if none. */
	public static int idOf(BlockState state) {
		List<Group> current = groups;
		if (current.isEmpty()) {
			return 0;
		}
		Block block = state.getBlock();
		for (int i = 0; i < current.size(); i++) {
			Group group = current.get(i);
			if (group.blocks.contains(block)) {
				return i + 1;
			}
			for (TagKey<Block> tag : group.tags) {
				if (state.is(tag)) {
					return i + 1;
				}
			}
		}
		return 0;
	}

	public static void begin(BlockState state) {
		CURRENT.get()[0] = idOf(state);
	}

	public static int current() {
		return CURRENT.get()[0];
	}
}
