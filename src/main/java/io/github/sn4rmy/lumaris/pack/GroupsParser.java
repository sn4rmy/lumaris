package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.BiomeGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlockGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.DimensionGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.EntityGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ItemGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ParticleGroup;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The sections that give a name to blocks, entities, particles, items, biomes and dimensions (docs/FORMAT.md §2). */
final class GroupsParser {
	/** Block ids are 16 bits in some vertex formats (Sodium's). */
	static final int MAX_BLOCK_GROUPS = 65535;
	/** Entity ids share the overlay coordinates of the game's vertices with the overlay itself: 22 bits, capped like block groups. */
	static final int MAX_ENTITY_GROUPS = 65535;
	/** The id of a particle's group shares 16 bits of its vertices with the block group of a crumb ({@code particle.ParticleIds}). */
	private static final int MAX_PARTICLE_GROUPS = 255;
	private static final int MAX_ITEM_GROUPS = 65535;
	private static final double DEFAULT_BIOME_FADE = 5.0;

	private static final String ID = "[a-z0-9_.-]+:[a-z0-9_./-]+";
	private static final Pattern PLAIN = Pattern.compile(ID);
	private static final Pattern ID_OR_TAG = Pattern.compile("#?" + ID);
	/** A block or tag, optionally with the values of some block state properties. */
	private static final Pattern BLOCK = Pattern.compile("#?" + ID + "(\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?");

	/** What the entries of a section are. {@code fields}: those of a group, the first one lists its ids; {@code isNot}: said of a wrong id. */
	private enum Kind {
		BLOCK_GROUP(MAX_BLOCK_GROUPS, BLOCK, "is not a block (namespace:path) or a tag (#namespace:path), optionally with states ([lit=true,half=upper])", "blocks"),
		ENTITY_GROUP(MAX_ENTITY_GROUPS, ID_OR_TAG, "is not an entity or block entity type id (namespace:path) or an entity type tag (#namespace:path)", "types"),
		PARTICLE_GROUP(MAX_PARTICLE_GROUPS, PLAIN, "is not the id of a particle (namespace:path), like minecraft:flame", "particles"),
		ITEM_GROUP(MAX_ITEM_GROUPS, ID_OR_TAG, "is not the id of an item (namespace:path) or a tag (#namespace:path)", "items"),
		BIOME_GROUP(FrameData.MAX_BIOME_GROUPS, ID_OR_TAG, "is not a biome id (namespace:path) or a tag (#namespace:path)", "biomes", "fade");

		final int limit;
		final Pattern id;
		final String isNot;
		final String[] fields;
		/** "block group" */
		final String text = name().toLowerCase(Locale.ROOT).replace('_', ' ');
		/** "block_" */
		final String prefix = this.text.replace("group", "").replace(' ', '_');

		Kind(int limit, Pattern id, String isNot, String... fields) {
			this.limit = limit;
			this.id = id;
			this.isNot = isNot;
			this.fields = fields;
		}
	}

	private interface Maker<G> {
		G make(String name, List<String> ids, Json.Obj group) throws PackError;
	}

	private GroupsParser() {
	}

	static List<BlockGroup> blocks(Json.@Nullable Value value, PackNames names) throws PackError {
		return groups(value, Kind.BLOCK_GROUP, names, (name, ids, group) -> new BlockGroup(name, ids, null));
	}

	static List<EntityGroup> entities(Json.@Nullable Value value, PackNames names) throws PackError {
		return groups(value, Kind.ENTITY_GROUP, names, (name, ids, group) -> new EntityGroup(name, ids, null));
	}

	static List<ParticleGroup> particles(Json.@Nullable Value value, PackNames names) throws PackError {
		return groups(value, Kind.PARTICLE_GROUP, names, (name, ids, group) -> new ParticleGroup(name, ids));
	}

	static List<ItemGroup> items(Json.@Nullable Value value, PackNames names) throws PackError {
		return groups(value, Kind.ITEM_GROUP, names, (name, ids, group) -> new ItemGroup(name, ids));
	}

	static List<BiomeGroup> biomes(Json.@Nullable Value value, PackNames names) throws PackError {
		return groups(value, Kind.BIOME_GROUP, names, (name, ids, group) -> {
			double fade = group.has("fade") ? number(group.get("fade"), "fade") : DEFAULT_BIOME_FADE;
			if (fade < 0.0 || fade > 3600.0) {
				throw err(group.get("fade"), "'fade' is a number of seconds from 0 to 3600");
			}
			return new BiomeGroup(name, ids, (float) fade);
		});
	}

	private static <G> List<G> groups(Json.@Nullable Value value, Kind kind, PackNames names, Maker<G> maker) throws PackError {
		List<G> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		List<Json.Value> items = array(value, kind.prefix + "groups").items();
		if (items.size() > kind.limit) {
			throw err(value, "at most " + kind.limit + " " + kind.text + "s");
		}
		for (Json.Value item : items) {
			Json.Obj group = object(item, kind.text);
			allowFields(group, kind.fields);
			Json.Value nameValue = required(group, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, kind.text + " name");
			names.declare(nameValue, kind.prefix + name, kind.text + " '" + name + "'");
			List<String> ids = new ArrayList<>();
			for (Json.Str id : ids(required(group, kind.fields[0]), kind.fields[0])) {
				if (!kind.id.matcher(id.value()).matches()) {
					throw err(id, "'" + id.value() + "' " + kind.isNot);
				}
				ids.add(id.value());
			}
			groups.add(maker.make(name, List.copyOf(ids), group));
		}
		return groups;
	}

	static List<DimensionGroup> dimensions(Json.@Nullable Value value, PackNames names) throws PackError {
		List<DimensionGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		names.declare(value, "dimension", "the dimension");
		names.declare(value, "dimension_" + PackDefinition.DEFAULT_DIMENSION, "the default dimension group");
		Map<String, String> seen = new HashMap<>();
		for (Map.Entry<String, Json.Value> entry : object(value, "dimensions").fields().entrySet()) {
			String name = entry.getKey();
			checkName(entry.getValue(), name, "dimension group name");
			if (name.equals(PackDefinition.DEFAULT_DIMENSION)) {
				throw err(entry.getValue(), "'default' is every dimension that is in no group, it cannot be listed");
			}
			names.declare(entry.getValue(), "dimension_" + name, "dimension group '" + name + "'");
			List<String> ids = new ArrayList<>();
			for (Json.Str item : ids(entry.getValue(), name)) {
				String id = item.value();
				if (!PLAIN.matcher(id).matches()) {
					throw err(item, "'" + id + "' is not a dimension id (namespace:path)");
				}
				String other = seen.putIfAbsent(id, name);
				if (other != null) {
					throw err(item, "'" + id + "' is already in dimension group '" + other + "'");
				}
				ids.add(id);
			}
			groups.add(new DimensionGroup(name, List.copyOf(ids)));
		}
		return groups;
	}
}
