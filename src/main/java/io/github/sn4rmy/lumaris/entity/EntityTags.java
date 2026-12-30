package io.github.sn4rmy.lumaris.entity;

import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.BlockEntityRenderStateAccessor;
import io.github.sn4rmy.lumaris.pack.PackDefinition.EntityGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Entity ids of the active pack (docs/FORMAT.md, entity_groups). While the game submits an entity or block entity, its id is
 * {@link #current()}; the submit methods put it into the overlay coordinates of the draws the pack takes ({@link #encodeOverlay}).
 * Render thread only.
 */
public final class EntityTags {
	private record Group(Set<EntityType<?>> entities, Set<BlockEntityType<?>> blockEntities, List<TagKey<EntityType<?>>> tags,
		List<TagKey<BlockEntityType<?>>> blockEntityTags, int id) {}

	/** In the id of block entities for a pack that knows them by its block groups; the rest is the {@link BlockIds id of the block}. */
	public static final int BLOCK_ENTITY = 1 << 17;
	/** In the id of items for a pack that numbers them; the low 16 bits are 1 + the number then, not an entity's. */
	public static final int ITEM = 1 << 18;
	/** With {@link #ITEM}: a block as an item, its number is that of the block. */
	public static final int BLOCK_ITEM = 1 << 19;
	/** With {@link #ITEM}: from this bit on 1 + the index of who has the item, 0 for anybody else. Packs ask for both numbers of these. */
	public static final int HOLDER = 20;
	public static final List<String> HOLDERS = List.of("minecraft:item", "minecraft:item_frame", "minecraft:player");

	private static List<Group> groups = List.of();
	private static boolean blockIds;
	private static final Map<EntityType<?>, Integer> ENTITY_IDS = new IdentityHashMap<>();
	private static final Map<BlockEntityType<?>, Integer> BLOCK_ENTITY_IDS = new IdentityHashMap<>();
	private static boolean active;
	/** What the pack takes from the level's models, and from the hand's while it is submitted. */
	private static Takes worldTakes = Takes.NONE;
	private static Takes takes = Takes.NONE;
	private static int current;
	private static final Map<Item, Integer> ITEM_IDS = new IdentityHashMap<>();
	/** Between begin and end: only there an item may take the id over. */
	private static boolean inside;
	private static int holder;
	private static List<EntityType<?>> holders = List.of();
	private static int behindItem;

	private EntityTags() {
	}

	/**
	 * Installs the groups of a pack that draws models ({@code world}: what it takes from the level's; {@code hand}: whether it draws
	 * hand models at all), or turns tagging off. {@code foreign}: a pack of another format, block entities carry {@link #BLOCK_ENTITY}
	 * and the id of their block, and items that it numbers their number.
	 */
	public static void install(List<EntityGroup> definition, Takes world, boolean hand, PackDefinition.@Nullable Foreign foreign) {
		blockIds = foreign != null;
		ITEM_IDS.clear();
		holders = List.of();
		if (foreign != null) {
			holders = HOLDERS.stream().<EntityType<?>>map(name -> BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(name))).toList();
			foreign.items().forEach((number, names) -> {
				for (String name : names) {
					Identifier id = Identifier.tryParse(name);
					if (id != null && number >= 0 && number < 0xFFFF) {
						BuiltInRegistries.ITEM.getOptional(id).ifPresent(item -> ITEM_IDS.putIfAbsent(item, number + 1));
					}
				}
			});
		}
		active = world.any() || hand;
		worldTakes = world;
		takes = world;
		tagsChanged();
		current = 0;
		List<Group> resolved = new ArrayList<>();
		for (EntityGroup group : definition) {
			Set<EntityType<?>> entities = new HashSet<>();
			Set<BlockEntityType<?>> blockEntities = new HashSet<>();
			List<TagKey<EntityType<?>>> tags = new ArrayList<>();
			List<TagKey<BlockEntityType<?>>> blockEntityTags = new ArrayList<>();
			for (String entry : group.types()) {
				if (entry.startsWith("#")) {
					Identifier id = Identifier.parse(entry.substring(1));
					tags.add(TagKey.create(Registries.ENTITY_TYPE, id));
					blockEntityTags.add(TagKey.create(Registries.BLOCK_ENTITY_TYPE, id));
					continue;
				}
				Identifier id = Identifier.parse(entry);
				var entity = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
				var blockEntity = BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id);
				entity.ifPresent(entities::add);
				blockEntity.ifPresent(blockEntities::add);
				if (entity.isEmpty() && blockEntity.isEmpty() && group.number() == 0) {
					LumarisClient.LOGGER.warn("[Lumaris] Entity group '{}': unknown entity or block entity type '{}' (ignored)", group.name(), entry);
				}
			}
			resolved.add(new Group(Set.copyOf(entities), Set.copyOf(blockEntities), List.copyOf(tags), List.copyOf(blockEntityTags),
				group.number() != 0 ? group.number() : resolved.size() + 1));
		}
		groups = List.copyOf(resolved);
	}

	/** Tags have changed: the ids found so far may be wrong. */
	public static void tagsChanged() {
		ENTITY_IDS.clear();
		BLOCK_ENTITY_IDS.clear();
	}

	/** True while a pack that draws entities is loaded: the submits of the level's frame carry entity ids. */
	public static boolean active() {
		return active;
	}

	public static void beginEntity(EntityType<?> type) {
		inside = true;
		holder = 1 + holders.indexOf(type);
		current = groupId(type);
	}

	public static int groupId(EntityType<?> type) {
		return ENTITY_IDS.computeIfAbsent(type, EntityTags::idOf);
	}

	public static void beginEntity(EntityRenderState state) {
		beginEntity(state.entityType);
		current = EntityMotion.track(state, current);
	}

	public static int groupId(BlockEntityType<?> type, BlockState block) {
		return blockIds ? BLOCK_ENTITY | BlockIds.idOf(block) : BLOCK_ENTITY_IDS.computeIfAbsent(type, EntityTags::idOf);
	}

	public static void beginBlockEntity(BlockEntityRenderState state) {
		inside = true;
		holder = 0;
		current = groupId(state.blockEntityType, ((BlockEntityRenderStateAccessor) state).lumaris$blockState());
	}

	/**
	 * A model of this type is submitted to a feature frame other than the level's (the first-person hand, the shadow map's own), from
	 * which the pack takes {@code what}.
	 */
	public static void beginEntity(EntityType<?> type, Takes what) {
		beginEntity(type);
		takes = what;
	}

	public static void beginBlockEntity(BlockEntityRenderState state, Takes what) {
		beginBlockEntity(state);
		takes = what;
	}

	/** What the pack takes from the models being submitted (see EntityPipelines.carriesId). */
	public static Takes takes() {
		return takes;
	}

	public static void end() {
		inside = false;
		current = 0;
		takes = worldTakes;
	}

	/** An item, or armour made of it, is submitted as part of the entity. {@link #endItem} follows. */
	public static void beginItem(@Nullable Item item) {
		behindItem = current;
		if (!inside || !blockIds || item == null) {
			return;
		}
		boolean block = item instanceof BlockItem && !(item instanceof SolidBucketItem);
		int id = block ? BlockIds.idOf(((BlockItem) item).getBlock().defaultBlockState()) : ITEM_IDS.getOrDefault(item, 0);
		// there is no room for two ids: an item without a number leaves the entity's
		if (id != 0) {
			current = current & BLOCK_ENTITY | ITEM | (block ? BLOCK_ITEM : 0) | holder << HOLDER | id;
		}
	}

	public static void endItem() {
		current = behindItem;
	}

	public static int current() {
		return current;
	}

	private static int idOf(EntityType<?> type) {
		for (Group group : groups) {
			if (group.entities.contains(type)) {
				return group.id;
			}
			for (TagKey<EntityType<?>> tag : group.tags) {
				if (type.builtInRegistryHolder().is(tag)) {
					return group.id;
				}
			}
		}
		return 0;
	}

	private static int idOf(BlockEntityType<?> type) {
		for (Group group : groups) {
			if (group.blockEntities.contains(type)) {
				return group.id;
			}
			for (TagKey<BlockEntityType<?>> tag : group.blockEntityTags) {
				if (type.builtInRegistryHolder().is(tag)) {
					return group.id;
				}
			}
		}
		return 0;
	}

	/**
	 * Packed overlay coordinates ({@code u | v << 16}, each 0..15) with the current entity id in the bits above: 11 bits next to u,
	 * 11 next to v. Only for draws the pack takes: the game's own shaders would read the overlay texture out of range.
	 */
	public static int encodeOverlay(int overlayCoords) {
		int id = current;
		if (id == 0) {
			return overlayCoords;
		}
		int u = (overlayCoords & 0xF) | ((id & 0x7FF) << 4);
		int v = ((overlayCoords >>> 16) & 0xF) | (((id >>> 11) & 0x7FF) << 4);
		return u | v << 16;
	}
}
