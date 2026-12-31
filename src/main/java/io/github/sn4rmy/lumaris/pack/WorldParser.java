package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.BlockGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Buffer;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.lumaris.shader.OwnShaders;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The {@code world_...} fields: buffers in which shaders find what is in the world (docs/FORMAT.md §3.5 to §3.9). */
final class WorldParser {
	/** How far {@code moving} of world_rays reaches without a distance of its own. */
	private static final int MOVING_DISTANCE = 48;

	private final Numbers numbers;
	private final Conditions conditions;
	private final Map<String, Buffer> buffers;
	private @Nullable VoxelVolume voxels;
	private List<Json.Value> lightExclude = List.of();
	private @Nullable RayVolume rays;
	/** The names in {@code moving}, read after the passes. */
	private Json.@Nullable Value movingBlocks;
	private boolean raysOff;

	/** The buffers of the fields in {@code root} are added to {@code buffers}. */
	WorldParser(Json.Obj root, Numbers numbers, Conditions conditions, Map<String, Buffer> buffers) throws PackError {
		this.numbers = numbers;
		this.conditions = conditions;
		this.buffers = buffers;
		if (root.has(PackDefinition.WORLD_VOXELS)) {
			voxels(object(root.get(PackDefinition.WORLD_VOXELS), "world_voxels"));
		}
		list(root, PackDefinition.WORLD_ENTITIES, 1024, PackDefinition.ENTITY_HEADER_BYTES, PackDefinition.ENTITY_STRIDE);
		list(root, PackDefinition.WORLD_PARTICLES, 4096, PackDefinition.PARTICLE_HEADER_BYTES, PackDefinition.PARTICLE_STRIDE);
		if (root.has(PackDefinition.WORLD_CHANGES)) {
			changes(root.get(PackDefinition.WORLD_CHANGES));
		}
		if (root.has(PackDefinition.WORLD_RAYS)) {
			rays(root.get(PackDefinition.WORLD_RAYS));
		}
	}

	@Nullable VoxelVolume voxels() {
		return this.voxels;
	}

	/** The volume without the light of the groups its {@code exclude} names, which are read after the passes. */
	@Nullable VoxelVolume voxels(List<BlockGroup> groups) throws PackError {
		if (this.lightExclude.isEmpty()) {
			return this.voxels;
		}
		Set<Integer> excluded = new TreeSet<>();
		Map<String, Integer> names = numbers(groups);
		for (Json.Value item : this.lightExclude) {
			excluded.add(group(item, "world_voxels.lights.exclude", names));
		}
		return this.voxels.excluding(List.copyOf(excluded));
	}

	/** Null if the pack has no scene for rays, or has none now. {@code terrain}: the terrain pass, null without one. */
	@Nullable RayVolume rays(List<BlockGroup> groups, @Nullable Pass terrain) throws PackError {
		if (this.movingBlocks == null) {
			return this.rays;
		}
		String field = "world_rays.moving";
		Set<Integer> ids = new TreeSet<>();
		Map<String, Integer> names = numbers(groups);
		for (Json.Value item : this.movingBlocks instanceof Json.Arr several ? several.items() : List.of(this.movingBlocks)) {
			ids.add(group(item, field, names));
		}
		if (ids.isEmpty()) {
			throw err(this.movingBlocks, field + " needs a block group");
		}
		if (this.rays == null || this.rays.moving() == null || terrain == null) {
			return this.rays == null ? null : new RayVolume(this.rays.distance(), this.rays.entities(), null);
		}
		Program program = terrain.program();
		if (program.vertex().equals(OwnShaders.TERRAIN_VERTEX)) {
			throw err(this.movingBlocks, field + ": the vertex shader of the terrain pass is what moves blocks, and pass '" + terrain.name() + "' has none of its own");
		}
		if (program.tessControl() != null || program.geometry() != null) {
			throw err(this.movingBlocks, field + " works with a vertex shader alone, and pass '" + terrain.name() + "' has tessellation or a geometry shader");
		}
		return new RayVolume(this.rays.distance(), this.rays.entities(), new RayVolume.Moving(this.rays.moving().distance(), List.copyOf(ids)));
	}

	/** The number shaders know each block group by. */
	private static Map<String, Integer> numbers(List<BlockGroup> groups) {
		Map<String, Integer> numbers = new HashMap<>();
		for (int i = 0; i < groups.size(); i++) {
			numbers.putIfAbsent(groups.get(i).name(), i + 1);
		}
		return numbers;
	}

	private static int group(Json.Value item, String field, Map<String, Integer> numbers) throws PackError {
		String name = string(item, field);
		Integer number = numbers.get(name);
		if (number == null) {
			throw err(item, field + ": '" + name + "' is not a block group of this pack");
		}
		return number;
	}

	/** The pack has a scene for rays, but the player or the GPU does without. */
	boolean raysOff() {
		return this.raysOff;
	}

	private void add(String name, int bytes, Json.Value at) {
		this.buffers.put(name, new Buffer(name, new Setting(bytes, null), false, at.line()));
	}

	private void voxels(Json.Obj world) throws PackError {
		allowFields(world, "radius", "lights", "color", "shape");
		List<Json.Value> radius = array(required(world, "radius"), "world_voxels.radius").items();
		if (radius.size() != 3) {
			throw err(world, "world_voxels.radius needs three half extents in blocks");
		}
		Json.Value limit = world.get("lights");
		int lightMin = 1;
		if (limit instanceof Json.Obj spec) {
			allowFields(spec, "limit", "min_emission", "exclude");
			if (spec.has("min_emission")) {
				lightMin = this.numbers.whole(spec.get("min_emission"), "world_voxels.lights.min_emission", 1, 15);
			}
			if (spec.has("exclude")) {
				this.lightExclude = array(spec.get("exclude"), "world_voxels.lights.exclude").items();
			}
			limit = spec.get("limit");
			if (limit == null) {
				throw err(spec, "world_voxels.lights needs 'limit', the most sources to list");
			}
		}
		int lights = limit == null ? 0 : this.numbers.whole(limit, "world_voxels.lights", 0, 8192);
		Json.Value colour = world.get("color");
		Json.Value shape = world.get("shape");
		this.voxels = new VoxelVolume(radius(radius.get(0)), radius(radius.get(1)), radius(radius.get(2)), lights, lightMin, List.of(),
			colour != null && this.conditions.test(colour, "world_voxels.color"), shape != null ? (Boolean) this.conditions.test(shape, "world_voxels.shape") : null);
		add(PackDefinition.WORLD_VOXELS, this.voxels.bytes(), world);
	}

	private int radius(Json.Value v) throws PackError {
		int blocks = this.numbers.whole(v, "world_voxels.radius", 16, 128);
		if (v instanceof Json.Num && blocks % 16 != 0) {
			throw err(v, "world_voxels.radius must be multiples of 16 from 16 to 128");
		}
		// what comes out of an option goes to the nearest one
		return (blocks + 8) / 16 * 16;
	}

	/** A field with the most entries its buffer holds. */
	private void list(Json.Obj root, String name, int limit, int header, int stride) throws PackError {
		if (root.has(name)) {
			add(name, header + stride * this.numbers.whole(root.get(name), name, 1, limit), root.get(name));
		}
	}

	private void changes(Json.Value value) throws PackError {
		int capacity = integer(value, "world_changes");
		if (capacity < 64 || capacity > 65536 || Integer.bitCount(capacity) != 1) {
			throw err(value, "world_changes is the number of records the ring holds, a power of two from 64 to 65536");
		}
		if (this.voxels == null) {
			throw err(value, "world_changes tells what changed inside world_voxels, so it needs world_voxels");
		}
		add(PackDefinition.WORLD_CHANGES, PackDefinition.CHANGES_HEADER_BYTES + 16 * capacity, value);
	}

	private void rays(Json.Value value) throws PackError {
		Json.Value distance = value;
		boolean on = true;
		int entities = 0;
		RayVolume.Moving moving = null;
		if (value instanceof Json.Obj spec) {
			allowFields(spec, "distance", "entities", "moving", "enabled");
			distance = required(spec, "distance");
			on = this.conditions.test(spec.get("enabled"), "world_rays.enabled");
			Json.Value models = spec.get("entities");
			boolean modelsOn = models != null;
			if (models instanceof Json.Obj o) {
				allowFields(o, "distance", "enabled");
				models = required(o, "distance");
				modelsOn = this.conditions.test(o.get("enabled"), "world_rays.entities.enabled");
			}
			int reach = models != null ? this.numbers.whole(models, "world_rays.entities", 0, 128) : 0;
			entities = modelsOn ? reach : 0;
			this.movingBlocks = spec.get("moving");
			boolean moves = this.movingBlocks != null;
			int movingReach = MOVING_DISTANCE;
			if (this.movingBlocks instanceof Json.Obj o) {
				allowFields(o, "blocks", "distance", "enabled");
				this.movingBlocks = required(o, "blocks");
				movingReach = o.has("distance") ? this.numbers.whole(o.get("distance"), "world_rays.moving.distance", 16, 128) : movingReach;
				moves = this.conditions.test(o.get("enabled"), "world_rays.moving.enabled");
			}
			// the vertex shader writes down where the blocks go
			if (moves && this.conditions.feature(GpuFeatures.Feature.VERTEX_STORES.id())) {
				moving = new RayVolume.Moving(movingReach, List.of());
			}
		}
		RayVolume volume = new RayVolume(this.numbers.whole(distance, "world_rays.distance", 32, 512), entities, moving);
		this.raysOff = !on || !this.conditions.feature(GpuFeatures.Feature.RAY_QUERY.id());
		this.rays = this.raysOff ? null : volume;
		add(PackDefinition.WORLD_RAYS, volume.bytes(), value);
	}
}
