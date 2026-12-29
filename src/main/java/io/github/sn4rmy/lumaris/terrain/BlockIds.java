package io.github.sn4rmy.lumaris.terrain;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlockGroup;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;
import org.slf4j.event.Level;
import org.lwjgl.system.MemoryUtil;

/**
 * The block id written into every terrain face (docs/FORMAT.md, block_groups). Chunk meshes are built on worker threads: the mesh
 * builder sets the block being tesselated with {@link #begin}, and the face writer reads it with {@link #current}.
 */
public final class BlockIds {
	private static final int FACE_ID_OFFSET = 24;
	/** Blocks of one entry: a block or a tag, with the values some of its properties must have. */
	private record Rule(@Nullable Block block, @Nullable TagKey<Block> tag, Map<String, String> properties) {
		boolean matches(BlockState state) {
			if (this.tag != null ? !state.is(this.tag) : state.getBlock() != this.block) {
				return false;
			}
			for (Map.Entry<String, String> wanted : this.properties.entrySet()) {
				Property<?> property = state.getBlock().getStateDefinition().getProperty(wanted.getKey());
				if (property == null || !valueName(state, property).equals(wanted.getValue())) {
					return false;
				}
			}
			return true;
		}

		private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
			return property.getName(state.getValue(property));
		}
	}

	/** Which block states a group has and the id they get. */
	private record Matcher(List<Rule> rules, int id) {}

	/** The rules of every group, and 1 + the id of each block state looked up so far (0: not yet), by the state's registry id. */
	private record Mapping(List<Matcher> groups, int[] ids) {}

	private static final Mapping EMPTY = new Mapping(List.of(), new int[0]);

	private static volatile List<BlockGroup> definition = List.of();
	private static volatile Mapping mapping = EMPTY;
	private static final ThreadLocal<int[]> CURRENT = ThreadLocal.withInitial(() -> new int[1]);

	private BlockIds() {
	}

	/** Installs the block groups of the active pack. Returns true if the mapping changed, i.e. chunks must be rebuilt. */
	public static boolean install(List<BlockGroup> newDefinition) {
		if (newDefinition.equals(definition)) {
			return false;
		}
		List<Matcher> resolved = new ArrayList<>();
		for (BlockGroup group : newDefinition) {
			List<Rule> rules = new ArrayList<>();
			for (String entry : group.blocks()) {
				Rule rule = rule(group, entry);
				if (rule != null) {
					rules.add(rule);
				}
			}
			resolved.add(new Matcher(List.copyOf(rules), group.number() != 0 ? group.number() : resolved.size() + 1));
		}
		mapping = resolved.isEmpty() ? EMPTY : new Mapping(List.copyOf(resolved), new int[Block.BLOCK_STATE_REGISTRY.size()]);
		definition = List.copyOf(newDefinition);
		return true;
	}

	/** Old packs name the blocks of every version and many mods: that some are missing is no news. */
	private static Level level(BlockGroup group) {
		return group.number() != 0 ? Level.DEBUG : Level.WARN;
	}

	private static @Nullable Rule rule(BlockGroup group, String entry) {
		int bracket = entry.indexOf('[');
		String id = bracket < 0 ? entry : entry.substring(0, bracket);
		Map<String, String> properties = new LinkedHashMap<>();
		if (bracket >= 0) {
			for (String pair : entry.substring(bracket + 1, entry.length() - 1).split(",")) {
				int equals = pair.indexOf('=');
				properties.put(pair.substring(0, equals), pair.substring(equals + 1));
			}
		}
		if (id.startsWith("#")) {
			return new Rule(null, TagKey.create(Registries.BLOCK, Identifier.parse(id.substring(1))), Map.copyOf(properties));
		}
		Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id)).orElse(null);
		if (block == null) {
			LumarisClient.LOGGER.atLevel(level(group)).log("[Lumaris] Block group '{}': unknown block '{}' (ignored)", group.name(), id);
			return null;
		}
		for (Map.Entry<String, String> wanted : properties.entrySet()) {
			Property<?> property = block.getStateDefinition().getProperty(wanted.getKey());
			if (property == null || property.getValue(wanted.getValue()).isEmpty()) {
				LumarisClient.LOGGER.atLevel(level(group)).log("[Lumaris] Block group '{}': '{}' has no state {}={} (ignored)", group.name(), id, wanted.getKey(), wanted.getValue());
				return null;
			}
		}
		return new Rule(block, null, Map.copyOf(properties));
	}

	/**
	 * Tags have changed (joining a world, a data pack reload): the ids found so far may be wrong. Returns true if one of them is, i.e.
	 * chunks must be rebuilt.
	 */
	public static boolean tagsChanged() {
		Mapping current = mapping;
		if (current.groups.stream().noneMatch(group -> group.rules.stream().anyMatch(rule -> rule.tag != null))) {
			return false;
		}
		mapping = new Mapping(current.groups, new int[current.ids.length]);
		for (int i = 0; i < current.ids.length; i++) {
			if (current.ids[i] != 0 && current.ids[i] != find(current.groups, Block.stateById(i)) + 1) {
				return true;
			}
		}
		return false;
	}

	/** The id of the first group containing the block state (1 + its index, or its own number), 0 if none. */
	public static int idOf(BlockState state) {
		Mapping current = mapping;
		if (current == EMPTY) {
			return 0;
		}
		int index = Block.getId(state);
		boolean known = index >= 0 && index < current.ids.length;
		if (known && current.ids[index] != 0) {
			return current.ids[index] - 1;
		}
		int id = find(current.groups, state);
		if (known) {
			current.ids[index] = id + 1;
		}
		return id;
	}

	private static int find(List<Matcher> groups, BlockState state) {
		for (Matcher group : groups) {
			for (Rule rule : group.rules) {
				if (rule.matches(state)) {
					return group.id;
				}
			}
		}
		return 0;
	}

	public static void begin(BlockState state) {
		CURRENT.get()[0] = idOf(state) | state.getLightEmission() << 16;
	}

	/** The id of the block at hand, and in the bits above 16 the light it gives off. */
	public static int current() {
		return CURRENT.get()[0];
	}

	/** A face of an earlier block is written now, with the {@link #current} id of that time. */
	public static void resume(int id) {
		CURRENT.get()[0] = id;
	}

	/** Bytes 24..27 of a 32-byte terrain face: the {@link #current} block. Returns {@code face}. */
	public static long writeInto(long face, int faceSize) {
		if (faceSize >= FACE_ID_OFFSET + 4) {
			MemoryUtil.memPutInt(face + FACE_ID_OFFSET, current());
		}
		return face;
	}
}
