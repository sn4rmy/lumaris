package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.api.LumarisMaterials;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.OptionType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import org.jspecify.annotations.Nullable;

/** Parses and validates pack.json against format version 0. */
public final class PackParser {
	public static final String PACK_JSON = "pack.json";
	public static final int FORMAT_VERSION = 0;
	/** The version of the running mod, set when the client starts; null in tools that run without it (no version checks then). */
	public static volatile @Nullable String runtimeVersion;
	public static final int DEFAULT_SHADOW_RESOLUTION = 2048;
	public static final int MIN_SHADOW_RESOLUTION = 256;
	public static final int MAX_SHADOW_RESOLUTION = 8192;
	/** Largest literal width, height or depth of a resource with a fixed size; the GPU's own limit is checked when the pack loads. */
	public static final int MAX_FIXED_SIZE = 16384;
	/** Range of a resource's scale; an option's value is clamped to it. */
	public static final double MIN_SCALE = 0.01;
	public static final double MAX_SCALE = 4.0;
	/** Largest literal entry of a compute pass's {@code invocations}. */
	public static final int MAX_INVOCATIONS = 1 << 24;
	/** Largest literal size of a storage buffer; the GPU's own limit is checked when the pack loads. */
	public static final int MAX_BUFFER_BYTES = 1 << 30;
	public static final double DEFAULT_SHADOW_DISTANCE = 128.0;
	public static final double MIN_SHADOW_DISTANCE = 16.0;
	public static final double MAX_SHADOW_DISTANCE = 1024.0;
	public static final double DEFAULT_SHADOW_LIGHT_STEP = 0.5;
	public static final double MAX_SHADOW_LIGHT_STEP = 10.0;
	public static final int MAX_SHADOW_CASCADES = 4;
	public static final int MAX_CASCADE_INTERVAL = 8;
	public static final double MAX_SUN_TILT = 90.0;
	public static final double DEFAULT_BIOME_FADE = 5.0;
	public static final double DEFAULT_CASCADE_SPLIT = 0.75;

	private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
	private static final Pattern MIP = Pattern.compile("([ir])(?:\\+([0-9]+))?|([0-9]+)");
	private static final int MAX_REPEAT = 64;
	public static final int MAX_UPDATE_FRAMES = 1024;
	private static final Pattern SHADER_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
	private static final Pattern BLOCK_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
	/** A block or tag, optionally with the values of some block state properties. */
	private static final Pattern BLOCK_ENTRY = Pattern.compile("#?[a-z0-9_.-]+:[a-z0-9_./-]+(\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?");
	/** Lowercase words an option cannot be called in a shader: GLSL 4.60 keywords, words it reserves, and names Lumaris's own shader code uses. */
	private static final Set<String> GLSL_RESERVED = Set.of((
		"const uniform buffer shared attribute varying coherent volatile restrict readonly writeonly atomic_uint layout centroid flat smooth "
		+ "noperspective patch sample invariant precise break continue do for while switch case default if else subroutine in out inout int void bool "
		+ "true false float double discard return struct uint lowp mediump highp precision sampler "
		+ "vec2 vec3 vec4 ivec2 ivec3 ivec4 bvec2 bvec3 bvec4 uvec2 uvec3 uvec4 dvec2 dvec3 dvec4 mat2 mat3 mat4 dmat2 dmat3 dmat4 "
		+ "mat2x2 mat2x3 mat2x4 mat3x2 mat3x3 mat3x4 mat4x2 mat4x3 mat4x4 dmat2x2 dmat2x3 dmat2x4 dmat3x2 dmat3x3 dmat3x4 dmat4x2 dmat4x3 dmat4x4 "
		+ "common partition active asm class union enum typedef template this resource goto inline noinline public static extern external interface "
		+ "long short half fixed unsigned superp input output hvec2 hvec3 hvec4 fvec2 fvec3 fvec4 filter sizeof cast namespace using "
		+ "main frame terrain uv feature texture abs all any ceil clamp cross dot equal floor fwidth inversesqrt isinf isnan length max min mix normalize "
			+ "round sign sqrt transpose"
	).split(" "));

	/** Far more than a pack needs; some checks compare every entry with every other. */
	private static final int MAX_ENTRIES = 1000;

	/**
	 * What {@code "enabled"} conditions depend on.
	 *
	 * @param optionValues the configured values of the pack's options, which may come from one of its profiles
	 * @param dimension id of the dimension the player is in, null for no world
	 * @param features ids of the optional GPU features that are on
	 * @param upscaler what enlarges the picture, null if the world is drawn at the window's size
	 */
	public record Environment(BiFunction<List<Option>, List<PackDefinition.Profile>, List<Object>> optionValues, @Nullable String dimension, Collection<String> features,
		@Nullable Upscaler upscaler) {
		/** Default option values, no world, every GPU feature: for reading a pack without running it. */
		public static final Environment DEFAULT = new Environment((options, profiles) -> options.stream().map(Option::defaultValue).toList(), null,
			Arrays.stream(GpuFeatures.Feature.values()).map(GpuFeatures.Feature::id).toList());

		public Environment(BiFunction<List<Option>, List<PackDefinition.Profile>, List<Object>> optionValues, @Nullable String dimension, Collection<String> features) {
			this(optionValues, dimension, features, null);
		}
	}

	private PackParser() {
	}

	public static PackDefinition parse(PackSource source) throws PackError {
		return parse(source, Environment.DEFAULT);
	}

	/** The pack as it runs in {@code environment}: passes and programs that are not enabled there are left out. */
	public static PackDefinition parse(PackSource source, Environment environment) throws PackError {
		PackDefinition pack = read(source, environment);
		if (environment.upscaler() != null && !pack.upscales()) {
			// nothing enlarges the picture, so the world is drawn at full size and "upscaling" is false
			return read(source, new Environment(environment.optionValues(), environment.dimension(), environment.features()));
		}
		return pack;
	}

	private static PackDefinition read(PackSource source, Environment environment) throws PackError {
		if (!source.exists(PACK_JSON) && source.isForOptiFine()) {
			throw new PackError(null, "this is a shader pack for OptiFine or Iris, and Lumaris cannot run those: it takes packs made for Lumaris");
		}
		if (!source.exists(PACK_JSON)) {
			throw new PackError(PACK_JSON, "missing pack.json at the root of pack '" + source.id() + "'" + source.hint(PACK_JSON));
		}
		Json.Obj root = object(Json.parse(PACK_JSON, source.read(PACK_JSON)), "pack.json root");
		// versions before anything else: a pack for a newer Lumaris should say so, not fail on a field or a short form this one does not know
		checkMinLumaris(root.fields().get("min_lumaris"));
		checkFormatVersion(required(root, "format_version"));
		PackShorthand shorthand = new PackShorthand(source);
		Json.Obj obj = shorthand.expand(root);
		allowFields(obj, "format_version", "min_lumaris", "name", "description", "options", "profiles", "resources", "passes", "final", "jitter", "block_groups", "entity_groups", "particle_groups", "hide",
			"requires", "dimensions", "biome_groups", "pages", "option_macros", "sun_tilt", "fog_culling", "directional_shade", "wetness_time", "world_voxels", "world_entities", "world_particles", "world_changes", "world_rays", "mod_materials");

		if (obj.fields().containsKey("option_macros")) {
			// carried out by PackShorthand
			bool(obj.fields().get("option_macros"), "option_macros");
		}
		String name = string(required(obj, "name"), "name");
		String description = obj.fields().containsKey("description") ? string(obj.fields().get("description"), "description") : "";

		Map<String, String> constants = new HashMap<>();
		List<Option> options = shorthand.in("options", () -> parseOptions(obj.fields().get("options"), constants));
		List<PackDefinition.Page> pages = shorthand.in("pages", () -> parsePages(obj.fields().get("pages"), options));
		List<PackDefinition.DimensionGroup> dimensions = parseDimensions(obj.fields().get("dimensions"), constants);
		String dimension = PackDefinition.dimensionGroup(dimensions, environment.dimension());
		List<String> dimensionNames = new ArrayList<>(List.of(PackDefinition.DEFAULT_DIMENSION));
		dimensions.forEach(group -> dimensionNames.add(group.name()));
		List<PackDefinition.Profile> profiles = shorthand.in("profiles", () -> parseProfiles(obj.fields().get("profiles"), options));
		List<Object> values = environment.optionValues().apply(options, profiles);
		Conditions conditions = new Conditions(options, values, dimensionNames, dimension, environment.features(), environment.upscaler());
		List<PackDefinition.Buffer> buffers = new ArrayList<>();
		List<Resource> resources = parseResources(obj.fields().get("resources"), options, source, buffers);
		PackDefinition.VoxelVolume voxels = null;
		List<Json.Value> lightExclude = List.of();
		if (obj.fields().containsKey(PackDefinition.WORLD_VOXELS)) {
			Json.Obj world = object(obj.fields().get(PackDefinition.WORLD_VOXELS), "world_voxels");
			allowFields(world, "radius", "lights", "colour", "shape");
			List<Json.Value> radius = array(required(world, "radius"), "world_voxels.radius").items();
			if (radius.size() != 3) {
				throw err(world, "world_voxels.radius needs three half extents in blocks");
			}
			Json.Value limit = world.fields().get("lights");
			int lightMin = 1;
			if (limit instanceof Json.Obj spec) {
				allowFields(spec, "limit", "min_emission", "exclude");
				Json.Value min = spec.fields().get("min_emission");
				if (min != null) {
					lightMin = whole(min, "world_voxels.lights.min_emission", 1, 15, options, conditions);
				}
				if (spec.fields().containsKey("exclude")) {
					lightExclude = array(spec.fields().get("exclude"), "world_voxels.lights.exclude").items();
				}
				limit = spec.fields().get("limit");
				if (limit == null) {
					throw err(spec, "world_voxels.lights needs 'limit', the most sources to list");
				}
			}
			int lights = limit == null ? 0 : whole(limit, "world_voxels.lights", 0, 8192, options, conditions);
			Json.Value colour = world.fields().get("colour");
			Json.Value shape = world.fields().get("shape");
			voxels = new PackDefinition.VoxelVolume(radius(radius.get(0), options, conditions), radius(radius.get(1), options, conditions),
				radius(radius.get(2), options, conditions), lights, lightMin, List.of(), colour != null && conditions.test(colour, "world_voxels.colour"),
				shape != null ? (Boolean) conditions.test(shape, "world_voxels.shape") : null);
			buffers.add(new PackDefinition.Buffer(PackDefinition.WORLD_VOXELS, new PackDefinition.Setting(voxels.bytes(), null), false, world.line()));
		}
		Json.Value entities = obj.fields().get(PackDefinition.WORLD_ENTITIES);
		if (entities != null) {
			int limit = whole(entities, "world_entities", 1, 1024, options, conditions);
			int bytes = PackDefinition.ENTITY_HEADER_BYTES + PackDefinition.ENTITY_STRIDE * limit;
			buffers.add(new PackDefinition.Buffer(PackDefinition.WORLD_ENTITIES, new PackDefinition.Setting(bytes, null), false, entities.line()));
		}
		Json.Value particles = obj.fields().get(PackDefinition.WORLD_PARTICLES);
		if (particles != null) {
			int limit = whole(particles, "world_particles", 1, 4096, options, conditions);
			int bytes = PackDefinition.PARTICLE_HEADER_BYTES + PackDefinition.PARTICLE_STRIDE * limit;
			buffers.add(new PackDefinition.Buffer(PackDefinition.WORLD_PARTICLES, new PackDefinition.Setting(bytes, null), false, particles.line()));
		}
		Json.Value changes = obj.fields().get(PackDefinition.WORLD_CHANGES);
		if (changes != null) {
			int capacity = integer(changes, "world_changes");
			if (capacity < 64 || capacity > 65536 || Integer.bitCount(capacity) != 1) {
				throw err(changes, "world_changes is the number of records the ring holds, a power of two from 64 to 65536");
			}
			if (voxels == null) {
				throw err(changes, "world_changes tells what changed inside world_voxels, so it needs world_voxels");
			}
			int bytes = PackDefinition.CHANGES_HEADER_BYTES + 16 * capacity;
			buffers.add(new PackDefinition.Buffer(PackDefinition.WORLD_CHANGES, new PackDefinition.Setting(bytes, null), false, changes.line()));
		}
		PackDefinition.RayVolume rays = null;
		Json.Value raysValue = obj.fields().get(PackDefinition.WORLD_RAYS);
		if (raysValue != null) {
			Json.Value distance = raysValue;
			boolean on = true;
			int rayEntities = 0;
			if (raysValue instanceof Json.Obj spec) {
				allowFields(spec, "distance", "entities", "enabled");
				distance = required(spec, "distance");
				on = conditions.test(spec.fields().get("enabled"), "world_rays.enabled");
				Json.Value models = spec.fields().get("entities");
				boolean modelsOn = models != null;
				if (models instanceof Json.Obj o) {
					allowFields(o, "distance", "enabled");
					models = required(o, "distance");
					modelsOn = conditions.test(o.fields().get("enabled"), "world_rays.entities.enabled");
				}
				int reach = models != null ? whole(models, "world_rays.entities", 0, 128, options, conditions) : 0;
				rayEntities = modelsOn ? reach : 0;
			}
			PackDefinition.RayVolume volume = new PackDefinition.RayVolume(whole(distance, "world_rays.distance", 32, 512, options, conditions), rayEntities);
			rays = on && environment.features().contains(GpuFeatures.Feature.RAY_QUERY.id()) ? volume : null;
			buffers.add(new PackDefinition.Buffer(PackDefinition.WORLD_RAYS, new PackDefinition.Setting(volume.bytes(), null), false, raysValue.line()));
		}
		Set<String> resourceNames = new HashSet<>();
		for (Resource r : resources) {
			resourceNames.add(r.name());
		}

		Json.Value passesValue = required(obj, "passes");
		List<Pass> disabled = new ArrayList<>();
		Map<String, Map<String, Json.Value>> bypasses = new HashMap<>();
		List<Pass> passes = parsePasses(passesValue, resources, resourceNames, buffers, options, source, conditions, disabled, bypasses);
		if (passes.stream().allMatch(pass -> pass.type() == PassType.UPSCALE)) {
			// an upscale pass alone has nothing to enlarge
			throw err(passesValue, disabled.isEmpty() ? "'passes' must contain at least one pass" + (passes.isEmpty() ? "" : " besides the upscale pass")
				: "every pass is turned off by its 'enabled'");
		}
		if (raysValue != null && rays == null) {
			// no rays now: the passes go without, and their shaders see that LUMARIS_RAYS is missing
			passes.replaceAll(pass -> pass.withoutStorage(PackDefinition.WORLD_RAYS));
			disabled.replaceAll(pass -> pass.withoutStorage(PackDefinition.WORLD_RAYS));
			buffers.removeIf(buffer -> buffer.name().equals(PackDefinition.WORLD_RAYS));
		}
		checkUpdates(passes, resources, buffers, voxels, obj);

		String finalResource = null;
		Json.Value finalValue = obj.fields().get("final");
		if (finalValue != null && !(finalValue instanceof Json.Null)) {
			finalResource = string(finalValue, "final");
			if (!resourceNames.contains(finalResource)) {
				throw err(finalValue, "'final' must name a pack resource, '" + finalResource + "' is not one");
			}
			if (find(resources, finalResource).file() != null) {
				throw err(finalValue, "'final' cannot be a resource loaded from a file");
			}
			if (find(resources, finalResource).format().integer()) {
				throw err(finalValue, "'final' cannot be an integer resource ('" + finalResource + "' is " + find(resources, finalResource).format().id() + ")");
			}
		}

		String jitter = parseJitter(obj.fields().get("jitter"), options);
		List<PackDefinition.BlockGroup> blockGroups = shorthand.in("block_groups", () -> parseBlockGroups(obj.fields().get("block_groups"), constants));
		List<PackDefinition.EntityGroup> entityGroups = shorthand.in("entity_groups", () -> parseEntityGroups(obj.fields().get("entity_groups"), constants));
		List<PackDefinition.ParticleGroup> particleGroups = shorthand.in("particle_groups", () -> parseParticleGroups(obj.fields().get("particle_groups"), constants));
		boolean modMaterials = obj.fields().containsKey("mod_materials") && bool(obj.fields().get("mod_materials"), "mod_materials");
		if (modMaterials) {
			materialGroups(false).forEach((material, ids) -> blockGroups.add(new PackDefinition.BlockGroup("", List.copyOf(ids), material)));
			materialGroups(true).forEach((material, ids) -> entityGroups.add(new PackDefinition.EntityGroup("", List.copyOf(ids), material)));
			if (blockGroups.size() > MAX_BLOCK_GROUPS || entityGroups.size() > MAX_ENTITY_GROUPS) {
				throw err(obj.fields().get("mod_materials"), "too many groups including mod materials (maximum 65535 of each kind)");
			}
		}
		if (!lightExclude.isEmpty()) {
			voxels = voxels.excluding(lightGroups(lightExclude, blockGroups));
		}
		List<PackDefinition.BiomeGroup> biomeGroups = shorthand.in("biome_groups", () -> parseBiomeGroups(obj.fields().get("biome_groups"), constants));
		PackDefinition.Setting sunTilt = obj.fields().containsKey("sun_tilt")
			? setting(obj.fields().get("sun_tilt"), "sun_tilt", 0.0, -MAX_SUN_TILT, MAX_SUN_TILT, false, options) : null;
		Set<String> hide = parseHide(obj.fields().get("hide"), conditions, particleGroups);
		List<String> requires = parseRequires(obj.fields().get("requires"));
		Set<String> fileResources = new HashSet<>();
		for (Resource r : resources) {
			if (r.file() != null) {
				fileResources.add(r.name());
			}
		}
		finalResource = bypass(passes, disabled, bypasses, resources, finalResource);
		Set<String> displaySized = displaySized(passes, resources);
		boolean upscales = !displaySized.isEmpty() && (finalResource != null ? displaySized.contains(finalResource)
			: passes.stream().anyMatch(p -> p.outputs().contains(PackDefinition.SCENE_COLOR) && readsAny(p, displaySized)));
		Upscaler upscaler = upscales ? environment.upscaler() : null;
		if (upscaler == null) {
			finalResource = withoutUpscale(passes, resources, finalResource);
		} else {
			passes.replaceAll(pass -> pass.type() != PassType.UPSCALE ? pass
				: upscaler == Upscaler.FSR ? withWorldInputs(pass) : pass.withInputs(pass.inputs().subList(0, 1)));
		}
		// nothing writes them now, so they keep the value they are cleared to
		Set<String> unwritten = new HashSet<>();
		for (Pass pass : disabled) {
			unwritten.addAll(pass.writes());
		}
		for (Pass pass : passes) {
			unwritten.removeAll(pass.writes());
		}
		unwritten.removeAll(List.of(PackDefinition.TRANSLUCENT_DEPTH, PackDefinition.SCENE_COLOR));
		Set<String> ready = new HashSet<>(fileResources);
		buffers.stream().map(PackDefinition.Buffer::name).filter(PackDefinition::isWorldBuffer).forEach(ready::add);
		ready.addAll(unwritten);
		if (passes.stream().anyMatch(p -> p.inputs().stream().anyMatch(i -> i.resource().equals(PackDefinition.MOTION)))) {
			resources.add(new Resource(PackDefinition.MOTION, TextureFormat.RG16F, PackDefinition.Setting.ONE, null, false, null, false, Mipmaps.NONE, null, 1));
			PackDefinition.Program motion = new PackDefinition.Program(null, null, null, null, PackDefinition.MOTION_PASS, null, Map.of());
			passes.add(0, new Pass(PackDefinition.MOTION_PASS, PassType.FULLSCREEN, motion, null,
				List.of(new Input(PackDefinition.SCENE_DEPTH, true, false, PackDefinition.Wrap.CLAMP),
					new Input(PackDefinition.HAND_DEPTH, true, false, PackDefinition.Wrap.CLAMP)),
				List.of(PackDefinition.MOTION), List.of(), null, false, null, null, null, Map.of(), new PackDefinition.Names(
					List.of(PackDefinition.SCENE_DEPTH, PackDefinition.HAND_DEPTH), List.of(PackDefinition.MOTION), List.of()), PackDefinition.Draw.TRIANGLE, null, Map.of(), 1,
				null, null, null));
		}
		RenderGraph.Result graph = RenderGraph.build(passes, finalResource, finalValue != null ? finalValue : passesValue, ready);
		return new PackDefinition(source.id(), name, description, List.copyOf(options), List.copyOf(profiles), List.copyOf(resources), List.copyOf(passes),
			graph.schedule(), graph.unused(), finalResource, jitter, List.copyOf(blockGroups), List.copyOf(entityGroups), List.copyOf(particleGroups), Set.copyOf(hide), graph.worldSlot(),
			requires, List.copyOf(buffers), voxels, rays, modMaterials,
			!obj.fields().containsKey("directional_shade") || bool(obj.fields().get("directional_shade"), "directional_shade"),
			obj.fields().containsKey("fog_culling") && bool(obj.fields().get("fog_culling"), "fog_culling"),
			parseWetnessTime(obj.fields().get("wetness_time")), List.copyOf(biomeGroups), sunTilt,
			List.copyOf(dimensions), dimension, List.copyOf(disabled), Set.copyOf(unwritten), pages, upscales, upscaler, displaySized);
	}

	private static float[] parseWetnessTime(Json.@Nullable Value v) throws PackError {
		if (v == null) {
			return PackDefinition.DEFAULT_WETNESS_TIME;
		}
		if (!(v instanceof Json.Arr array) || array.items().size() != 2) {
			throw err(v, "'wetness_time' must be two numbers: seconds to get wet and seconds to dry");
		}
		float[] out = new float[2];
		for (int i = 0; i < 2; i++) {
			double seconds = number(array.items().get(i), "wetness_time");
			if (!(seconds >= 0.0 && seconds <= 3600.0)) {
				throw err(array.items().get(i), "'wetness_time' must be between 0 and 3600 seconds");
			}
			out[i] = (float) seconds;
		}
		return out;
	}

	/**
	 * Carries out the {@code bypass} of disabled passes: whoever would read such an output reads the named input instead. Returns the
	 * resource that {@code final} means then.
	 */
	private static @Nullable String bypass(List<Pass> passes, List<Pass> disabled, Map<String, Map<String, Json.Value>> bypasses, List<Resource> resources,
		@Nullable String finalResource) throws PackError {
		Map<String, Json.Value> replaced = new HashMap<>();
		for (Pass pass : disabled) {
			for (Map.Entry<String, Json.Value> entry : bypasses.getOrDefault(pass.name(), Map.of()).entrySet()) {
				if (passes.stream().anyMatch(p -> p.writes().contains(entry.getKey()))) {
					// another pass writes it as well: readers get what that one leaves
					continue;
				}
				replaced.put(entry.getKey(), entry.getValue());
			}
		}
		return replaced.isEmpty() ? finalResource : replace(passes, replaced, "'bypass'", resources, finalResource);
	}

	/** Without upscaling its pass does not run: whoever reads what it writes reads its colour input, which has the display's size then. */
	private static @Nullable String withoutUpscale(List<Pass> passes, List<Resource> resources, @Nullable String finalResource) throws PackError {
		Pass upscale = passes.stream().filter(p -> p.type() == PassType.UPSCALE).findFirst().orElse(null);
		if (upscale == null) {
			return finalResource;
		}
		passes.remove(upscale);
		return replace(passes, Map.of(upscale.outputs().getFirst(), new Json.Str(upscale.inputs().getFirst().resource(), upscale.line())),
			"the upscale pass", resources, finalResource);
	}

	/** An upscale pass that runs FSR also reads the depth of the world and the hand, and their motion if the pack gives no motion of its own. */
	private static Pass withWorldInputs(Pass upscale) {
		List<Input> inputs = new ArrayList<>(upscale.inputs());
		if (upscale.upscaleInput("motion") == null) {
			inputs.add(new Input(PackDefinition.MOTION, true, false, PackDefinition.Wrap.CLAMP));
		}
		inputs.add(new Input(PackDefinition.SCENE_DEPTH, true, false, PackDefinition.Wrap.CLAMP));
		inputs.add(new Input(PackDefinition.HAND_DEPTH, true, false, PackDefinition.Wrap.CLAMP));
		return upscale.withInputs(inputs);
	}

	/** Gives readers of a resource the one it is {@code replaced} with, because of what {@code reason} names. */
	private static @Nullable String replace(List<Pass> passes, Map<String, Json.Value> replaced, String reason, List<Resource> resources,
		@Nullable String finalResource) throws PackError {
		for (int i = 0; i < passes.size(); i++) {
			Pass pass = passes.get(i);
			List<Input> inputs = new ArrayList<>();
			for (Input input : pass.inputs()) {
				String base = input.baseName();
				Json.Value at = replaced.get(base);
				String target = follow(replaced, base);
				if (at == null) {
					inputs.add(input);
					continue;
				}
				if (pass.writes().contains(target)) {
					throw err(at, "pass '" + pass.name() + "' reads '" + base + "', which " + reason + " replaces with '" + target + "', but the pass writes '" + target + "'");
				}
				if (!input.mip().equals(Mip.ALL)) {
					checkMip(at, resources, target, input.mip(), pass.iterations(), false);
				}
				if (pass.type().world() && PackDefinition.isFrameResource(target)) {
					throw err(at, "pass '" + pass.name() + "' reads '" + base + "', which " + reason + " replaces with '" + target
						+ "', but it runs before the game draws the frame and cannot read that");
				}
				if (input.isPrevious()) {
					Resource r = resources.stream().filter(x -> x.name().equals(target)).findFirst().orElse(null);
					if (r == null || !r.history()) {
						throw err(at, "pass '" + pass.name() + "' reads 'prev:" + base + "', so " + reason + " needs \"history\": true on '" + target + "' too");
					}
				}
				boolean nearest = PackDefinition.isGameResource(target) && !target.equals(PackDefinition.SCENE_COLOR) && !target.equals(PackDefinition.SKY_COLOR);
				Input other = input.of(input.isPrevious() ? PackDefinition.PREV_PREFIX + target : target);
				inputs.add(nearest ? other.asNearest() : other);
			}
			passes.set(i, pass.withInputs(inputs));
		}
		return finalResource != null ? follow(replaced, finalResource) : null;
	}

	private static boolean readsAny(Pass pass, Set<String> names) {
		return pass.reads().stream().anyMatch(input -> !input.isPrevious() && names.contains(input.resource()));
	}

	/**
	 * What is written once the picture has the display's size: the output of the upscale pass and everything made from it in the same frame
	 * (docs/FORMAT.md §4.18). Empty without an upscale pass.
	 */
	private static Set<String> displaySized(List<Pass> passes, List<Resource> resources) throws PackError {
		Set<String> names = new HashSet<>();
		Set<Pass> after = new HashSet<>();
		for (Pass pass : passes) {
			if (pass.type() == PassType.UPSCALE) {
				after.add(pass);
				names.add(pass.outputs().getFirst());
			}
		}
		boolean grew = !names.isEmpty();
		while (grew) {
			grew = false;
			for (int i = 0; i < passes.size(); i++) {
				Pass pass = passes.get(i);
				// or it goes on with an image such a pass, listed before it, wrote
				if (after.contains(pass) || !readsAny(pass, names) && passes.subList(0, i).stream()
					.noneMatch(p -> after.contains(p) && p.writes().stream().anyMatch(name -> names.contains(name) && pass.writes().contains(name)))) {
					continue;
				}
				if (pass.type().world() || pass.type() == PassType.TRANSLUCENT) {
					throw new PackError(PACK_JSON, pass.line(), "pass '" + pass.name() + "' draws the world, which has the size before upscaling, and cannot "
						+ "use what the upscale pass or a later pass writes (last frame's image is there as 'prev:' of a resource with history)");
				}
				after.add(pass);
				pass.writes().stream().filter(name -> resources.stream().anyMatch(r -> r.name().equals(name))).forEach(names::add);
				grew = true;
			}
		}
		for (Pass pass : passes) {
			for (String name : pass.writes()) {
				if (after.contains(pass) || !names.contains(name)) {
					continue;
				}
				Resource r = find(resources, name);
				if (r.size() == null && !r.shadowSize()) {
					throw new PackError(PACK_JSON, pass.line(), "pass '" + pass.name() + "' writes '" + name + "' before the upscale pass and another pass writes it "
						+ "after it, where resources have the display's size: use two resources");
				}
			}
		}
		return Set.copyOf(names);
	}

	/** Where a chain of bypassed passes ends. A pass reads its input from another pass, so a loop would be one in the graph, but is cut here. */
	private static String follow(Map<String, Json.Value> replaced, String name) {
		Set<String> seen = new HashSet<>();
		while (replaced.get(name) instanceof Json.Str s && seen.add(name)) {
			name = s.value();
		}
		return name;
	}

	private static List<PackDefinition.DimensionGroup> parseDimensions(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<PackDefinition.DimensionGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		declare(constants, value, "dimension", "the dimension");
		declare(constants, value, "dimension_" + PackDefinition.DEFAULT_DIMENSION, "the default dimension group");
		Map<String, String> seen = new HashMap<>();
		Json.Obj o = object(value, "dimensions");
		for (Map.Entry<String, Json.Value> entry : o.fields().entrySet()) {
			String name = entry.getKey();
			checkName(entry.getValue(), name, "dimension group name");
			if (name.equals(PackDefinition.DEFAULT_DIMENSION)) {
				throw err(entry.getValue(), "'default' is every dimension that is in no group, it cannot be listed");
			}
			declare(constants, entry.getValue(), "dimension_" + name, "dimension group '" + name + "'");
			List<String> ids = new ArrayList<>();
			for (Json.Str item : ids(entry.getValue(), name)) {
				String id = item.value();
				if (!BLOCK_ID.matcher(id).matches()) {
					throw err(item, "'" + id + "' is not a dimension id (namespace:path)");
				}
				String other = seen.putIfAbsent(id, name);
				if (other != null) {
					throw err(item, "'" + id + "' is already in dimension group '" + other + "'");
				}
				ids.add(id);
			}
			groups.add(new PackDefinition.DimensionGroup(name, List.copyOf(ids)));
		}
		return groups;
	}

	private static Map<LumarisMaterials.Material, List<String>> materialGroups(boolean entity) {
		Map<LumarisMaterials.Material, List<String>> groups = new java.util.LinkedHashMap<>();
		LumarisMaterials.snapshot(entity).forEach((id, m) -> groups.computeIfAbsent(m, key -> new ArrayList<>()).add(id));
		return groups;
	}

	/** Block ids are 16 bits in some vertex formats (Sodium's). */
	private static final int MAX_BLOCK_GROUPS = 65535;

	private static List<PackDefinition.BlockGroup> parseBlockGroups(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<PackDefinition.BlockGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		Set<String> names = new HashSet<>();
		Json.Arr items = array(value, "block_groups");
		if (items.items().size() > MAX_BLOCK_GROUPS) {
			throw err(value, "at most " + MAX_BLOCK_GROUPS + " block groups");
		}
		for (Json.Value item : items.items()) {
			Json.Obj o = object(item, "block group");
			allowFields(o, "name", "blocks");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, "block group name");
			if (!names.add(name)) {
				throw err(nameValue, "duplicate block group '" + name + "'");
			}
			declare(constants, nameValue, "block_" + name, "block group '" + name + "'");
			List<String> blocks = new ArrayList<>();
			for (Json.Str entry : ids(required(o, "blocks"), "blocks")) {
				String id = entry.value();
				if (!BLOCK_ENTRY.matcher(id).matches()) {
					throw err(entry, "'" + id + "' is not a block (namespace:path) or a tag (#namespace:path), optionally with states ([lit=true,half=upper])");
				}
				blocks.add(id);
			}
			groups.add(new PackDefinition.BlockGroup(name, List.copyOf(blocks), null));
		}
		return groups;
	}

	/** Block group ids (1 + index) of the names in world_voxels.lights.exclude. */
	private static List<Integer> lightGroups(List<Json.Value> names, List<PackDefinition.BlockGroup> groups) throws PackError {
		Map<String, Integer> known = new HashMap<>();
		groups.forEach(group -> known.put(group.name(), known.size() + 1));
		Set<Integer> ids = new java.util.TreeSet<>();
		for (Json.Value item : names) {
			Integer id = known.get(string(item, "world_voxels.lights.exclude"));
			if (id == null) {
				throw err(item, "world_voxels.lights.exclude: '" + string(item, "world_voxels.lights.exclude") + "' is not a block group of this pack");
			}
			ids.add(id);
		}
		return List.copyOf(ids);
	}

	/** Entity ids share the overlay coordinates of the game's vertices with the overlay itself: 22 bits, capped like block groups. */
	private static final int MAX_ENTITY_GROUPS = 65535;

	private static List<PackDefinition.EntityGroup> parseEntityGroups(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<PackDefinition.EntityGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		Set<String> names = new HashSet<>();
		Json.Arr items = array(value, "entity_groups");
		if (items.items().size() > MAX_ENTITY_GROUPS) {
			throw err(value, "at most " + MAX_ENTITY_GROUPS + " entity groups");
		}
		for (Json.Value item : items.items()) {
			Json.Obj o = object(item, "entity group");
			allowFields(o, "name", "types");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, "entity group name");
			if (!names.add(name)) {
				throw err(nameValue, "duplicate entity group '" + name + "'");
			}
			declare(constants, nameValue, "entity_" + name, "entity group '" + name + "'");
			List<String> types = new ArrayList<>();
			for (Json.Str entry : ids(required(o, "types"), "types")) {
				String id = entry.value();
				String bare = id.startsWith("#") ? id.substring(1) : id;
				if (!BLOCK_ID.matcher(bare).matches()) {
					throw err(entry, "'" + id + "' is not an entity or block entity type id (namespace:path) or an entity type tag (#namespace:path)");
				}
				types.add(id);
			}
			groups.add(new PackDefinition.EntityGroup(name, List.copyOf(types), null));
		}
		return groups;
	}

	/** The id of a particle's group shares 16 bits of its vertices with the block group of a crumb ({@code particle.ParticleIds}). */
	private static final int MAX_PARTICLE_GROUPS = 255;

	private static List<PackDefinition.ParticleGroup> parseParticleGroups(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<PackDefinition.ParticleGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		Set<String> names = new HashSet<>();
		Json.Arr items = array(value, "particle_groups");
		if (items.items().size() > MAX_PARTICLE_GROUPS) {
			throw err(value, "at most " + MAX_PARTICLE_GROUPS + " particle groups");
		}
		for (Json.Value item : items.items()) {
			Json.Obj o = object(item, "particle group");
			allowFields(o, "name", "particles");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, "particle group name");
			if (!names.add(name)) {
				throw err(nameValue, "duplicate particle group '" + name + "'");
			}
			declare(constants, nameValue, "particle_" + name, "particle group '" + name + "'");
			List<String> particles = new ArrayList<>();
			for (Json.Str entry : ids(required(o, "particles"), "particles")) {
				if (!BLOCK_ID.matcher(entry.value()).matches()) {
					throw err(entry, "'" + entry.value() + "' is not the id of a particle (namespace:path), like minecraft:flame");
				}
				particles.add(entry.value());
			}
			groups.add(new PackDefinition.ParticleGroup(name, List.copyOf(particles)));
		}
		return groups;
	}

	private static List<PackDefinition.BiomeGroup> parseBiomeGroups(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<PackDefinition.BiomeGroup> groups = new ArrayList<>();
		if (value == null) {
			return groups;
		}
		Set<String> names = new HashSet<>();
		Json.Arr items = array(value, "biome_groups");
		if (items.items().size() > FrameData.MAX_BIOME_GROUPS) {
			throw err(value, "at most " + FrameData.MAX_BIOME_GROUPS + " biome groups");
		}
		for (Json.Value item : items.items()) {
			Json.Obj o = object(item, "biome group");
			allowFields(o, "name", "biomes", "fade");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, "biome group name");
			if (!names.add(name)) {
				throw err(nameValue, "duplicate biome group '" + name + "'");
			}
			declare(constants, nameValue, "biome_" + name, "biome group '" + name + "'");
			List<String> biomes = new ArrayList<>();
			for (Json.Str entry : ids(required(o, "biomes"), "biomes")) {
				String id = entry.value();
				if (!BLOCK_ID.matcher(id.startsWith("#") ? id.substring(1) : id).matches()) {
					throw err(entry, "'" + id + "' is not a biome id (namespace:path) or a tag (#namespace:path)");
				}
				biomes.add(id);
			}
			double fade = o.fields().containsKey("fade") ? number(o.fields().get("fade"), "fade") : DEFAULT_BIOME_FADE;
			if (fade < 0.0 || fade > 3600.0) {
				throw err(o.fields().get("fade"), "'fade' is a number of seconds from 0 to 3600");
			}
			groups.add(new PackDefinition.BiomeGroup(name, List.copyOf(biomes), (float) fade));
		}
		return groups;
	}

	/** Ids in one string with spaces between them, or in a list of such strings; without a namespace they are the game's. */
	private static List<Json.Str> ids(Json.Value value, String what) throws PackError {
		List<Json.Str> out = new ArrayList<>();
		for (Json.Value item : value instanceof Json.Str ? List.of(value) : array(value, what).items()) {
			for (String id : string(item, what).strip().split("\\s+")) {
				int states = id.indexOf('[');
				boolean plain = !(states < 0 ? id : id.substring(0, states)).contains(":");
				String tag = id.startsWith("#") ? "#" : "";
				out.add(new Json.Str(plain ? tag + "minecraft:" + id.substring(tag.length()) : id, item.line()));
			}
		}
		return out;
	}

	private static List<PackDefinition.Page> parsePages(Json.@Nullable Value value, List<Option> options) throws PackError {
		List<PackDefinition.Page> pages = new ArrayList<>();
		if (value == null) {
			return pages;
		}
		Map<String, Json.Value> fields = object(value, "pages").fields();
		limit(value, "pages", fields.size());
		Set<String> optionIds = new HashSet<>();
		options.forEach(option -> optionIds.add(option.id()));
		for (Map.Entry<String, Json.Value> field : fields.entrySet()) {
			String id = field.getKey();
			checkName(field.getValue(), id, "page id");
			String name = null;
			String description = null;
			Json.Value list = field.getValue();
			if (list instanceof Json.Obj o) {
				allowFields(o, "name", "description", "options");
				name = o.fields().containsKey("name") ? string(o.fields().get("name"), "name") : null;
				description = o.fields().containsKey("description") ? string(o.fields().get("description"), "description") : null;
				list = required(o, "options");
			}
			Set<String> entries = new LinkedHashSet<>();
			for (Json.Value item : list instanceof Json.Str ? List.of(list) : array(list, id).items()) {
				for (String entry : string(item, id).strip().split("\\s+")) {
					String linked = PackDefinition.linkedPage(entry);
					if (linked != null ? !fields.containsKey(linked) || linked.equals(PackDefinition.MAIN_PAGE)
						: !optionIds.contains(entry)) {
						throw err(item, "page '" + id + "': there is no " + (linked != null ? "page '" + linked + "' to link to"
							: "option '" + entry + "'" + (fields.containsKey(entry) ? " (a link to the page is '[" + entry + "]')" : "")));
					}
					if (!entries.add(entry)) {
						throw err(item, "page '" + id + "': '" + entry + "' is listed twice");
					}
				}
			}
			pages.add(new PackDefinition.Page(id, name, description, List.copyOf(entries)));
		}
		// the first page links to every page that no other page links to: what cannot be reached from there links in a circle
		Map<String, List<String>> links = new HashMap<>();
		pages.forEach(page -> links.put(page.id(), page.entries().stream().map(PackDefinition::linkedPage).filter(Objects::nonNull).toList()));
		Set<String> linked = new HashSet<>();
		links.values().forEach(linked::addAll);
		Set<String> reached = new HashSet<>();
		List<String> open = new ArrayList<>(links.keySet().stream().filter(page -> page.equals(PackDefinition.MAIN_PAGE) || !linked.contains(page)).toList());
		while (!open.isEmpty()) {
			String page = open.removeLast();
			if (reached.add(page)) {
				open.addAll(links.get(page));
			}
		}
		for (PackDefinition.Page page : pages) {
			if (!reached.contains(page.id())) {
				throw err(fields.get(page.id()), "page '" + page.id() + "' is only reached through itself");
			}
		}
		return List.copyOf(pages);
	}

	/** {@code ["clouds"]}, or {@code {"clouds": "clouds != game"}} with a condition for each. */
	private static Set<String> parseHide(Json.@Nullable Value value, Conditions conditions, List<PackDefinition.ParticleGroup> particles) throws PackError {
		Set<String> hide = new HashSet<>();
		Set<String> known = new java.util.TreeSet<>(PackDefinition.HIDEABLE);
		particles.forEach(group -> known.add(PackDefinition.HIDE_PARTICLES + group.name()));
		if (value == null) {
			return hide;
		}
		if (value instanceof Json.Obj o) {
			for (Map.Entry<String, Json.Value> entry : o.fields().entrySet()) {
				String element = hideable(entry.getValue(), entry.getKey(), known);
				if (conditions.test(entry.getValue(), "hide." + element)) {
					hide.add(element);
				}
			}
			return hide;
		}
		if (!(value instanceof Json.Arr list)) {
			throw err(value, "'hide' must be an array of game elements, or an object with a condition for each: { \"clouds\": \"my_clouds\" }");
		}
		for (Json.Value entry : list.items()) {
			hide.add(hideable(entry, string(entry, "hide entry"), known));
		}
		return hide;
	}

	private static String hideable(Json.Value at, String element, Set<String> known) throws PackError {
		if (!known.contains(element)) {
			throw err(at, "cannot hide '" + element + "' (known: " + String.join(", ", known) + ", and 'particle_' with the name of a group in 'particle_groups')");
		}
		return element;
	}

	private static List<String> parseRequires(Json.@Nullable Value value) throws PackError {
		List<String> requires = new ArrayList<>();
		if (value == null) {
			return requires;
		}
		for (Json.Value entry : array(value, "requires").items()) {
			String id = string(entry, "requires entry");
			if (!GpuFeatures.known(id)) {
				throw err(entry, "unknown GPU feature '" + id + "' (known: " + String.join(", ", java.util.Arrays.stream(GpuFeatures.Feature.values())
					.map(GpuFeatures.Feature::id).toList()) + ")");
			}
			if (!requires.contains(id)) {
				requires.add(id);
			}
		}
		return List.copyOf(requires);
	}

	private static @Nullable String parseJitter(Json.@Nullable Value value, List<Option> options) throws PackError {
		if (value == null || value instanceof Json.Null) {
			return null;
		}
		if (value instanceof Json.Bool b) {
			return b.value() ? "" : null;
		}
		String id = string(value, "jitter");
		for (Option option : options) {
			if (option.id().equals(id)) {
				requireStatic(option, value, "jitter");
				if (option.type() != OptionType.BOOL) {
					throw err(value, "'jitter' names option '" + id + "', which is not a bool option");
				}
				return id;
			}
		}
		throw err(value, "'jitter' must be true, false or the id of a bool option; there is no option '" + id + "'");
	}

	private static void requireStatic(Option option, Json.Value value, String field) throws PackError {
		if (option.dynamic()) {
			throw err(value, "'" + field + "' cannot depend on dynamic option '" + option.id() + "'");
		}
	}

	private static List<Option> parseOptions(Json.@Nullable Value value, Map<String, String> constants) throws PackError {
		List<Option> options = new ArrayList<>();
		if (value == null) {
			return options;
		}
		Set<String> ids = new HashSet<>();
		Map<String, Json.Value> needs = new HashMap<>();
		for (Json.Value item : limitedArray(value, "options").items()) {
			Json.Obj o = object(item, "option");
			allowFields(o, "id", "type", "default", "min", "max", "values", "name", "description", "preprocessor", "dynamic", "needs");
			boolean preprocessor = o.fields().containsKey("preprocessor") && bool(o.fields().get("preprocessor"), "preprocessor");
			boolean dynamic = o.fields().containsKey("dynamic") && bool(o.fields().get("dynamic"), "dynamic");
			if (dynamic && preprocessor) {
				throw err(o, "a dynamic option cannot also be a preprocessor macro");
			}
			String displayName = o.fields().containsKey("name") ? string(o.fields().get("name"), "name") : null;
			String description = o.fields().containsKey("description") ? string(o.fields().get("description"), "description") : null;
			Json.Value idValue = required(o, "id");
			String id = string(idValue, "id");
			checkName(idValue, id, "option id");
			if (!ids.add(id)) {
				throw err(idValue, "duplicate option id '" + id + "'");
			}
			declare(constants, idValue, id, "option '" + id + "'");
			// without a default there is no type either, unless the pack gives one
			Json.Value def = required(o, "default");
			Json.Value typeValue = required(o, "type");
			String typeName = string(typeValue, "type");
			Double min = o.fields().containsKey("min") ? number(o.fields().get("min"), "min") : null;
			Double max = o.fields().containsKey("max") ? number(o.fields().get("max"), "max") : null;
			if (min != null && max != null && min > max) {
				throw err(o, "option '" + id + "': min is greater than max");
			}
			switch (typeName) {
				case "bool" -> {
					noRange(o, id, min, max);
					noValues(o, id);
					if (!(def instanceof Json.Bool b)) {
						throw err(def, "option '" + id + "': default must be true or false");
					}
					options.add(new Option(id, OptionType.BOOL, b.value(), null, null, List.of(), List.of(), displayName, description, preprocessor, dynamic, null));
				}
				case "int" -> {
					List<Double> steps = steps(o, id, min, max, true);
					int d = integer(def, "default");
					checkRange(def, id, min, max, d);
					checkStep(def, id, steps, d);
					options.add(new Option(id, OptionType.INT, d, min, max, List.of(), steps, displayName, description, preprocessor, dynamic, null));
				}
				case "float" -> {
					List<Double> steps = steps(o, id, min, max, false);
					double d = number(def, "default");
					checkRange(def, id, min, max, d);
					checkStep(def, id, steps, (float) d);
					options.add(new Option(id, OptionType.FLOAT, (float) d, min, max, List.of(), steps, displayName, description, preprocessor, dynamic, null));
				}
				case "enum" -> {
					noRange(o, id, min, max);
					Json.Value valuesValue = o.fields().get("values");
					if (valuesValue == null) {
						throw err(o, "option '" + id + "': enum options need 'values'");
					}
					List<String> values = new ArrayList<>();
					for (Json.Value v : limitedArray(valuesValue, "values").items()) {
						String s = string(v, "value");
						checkName(v, s, "enum value");
						if (values.contains(s)) {
							throw err(v, "option '" + id + "': duplicate value '" + s + "'");
						}
						declare(constants, v, id + "_" + s, "value '" + s + "' of option '" + id + "'");
						values.add(s);
					}
					if (values.isEmpty()) {
						throw err(valuesValue, "option '" + id + "': 'values' is empty");
					}
					String d = string(def, "default");
					int index = values.indexOf(d);
					if (index < 0) {
						throw err(def, "option '" + id + "': default '" + d + "' is not one of " + values);
					}
					options.add(new Option(id, OptionType.ENUM, index, null, null, List.copyOf(values), List.of(), displayName, description, preprocessor, dynamic, null));
				}
				default -> throw err(typeValue, "unknown option type '" + typeName + "' (expected bool, int, float or enum)");
			}
			if (o.fields().containsKey("needs")) {
				needs.put(id, o.fields().get("needs"));
			}
		}
		// they may name options further down
		for (int i = 0; i < options.size(); i++) {
			Json.Value condition = needs.get(options.get(i).id());
			if (condition != null) {
				options.set(i, options.get(i).withNeeds(Conditions.needs(condition, options.get(i).id(), options)));
			}
		}
		return options;
	}

	private static List<PackDefinition.Profile> parseProfiles(Json.@Nullable Value value, List<Option> options) throws PackError {
		List<PackDefinition.Profile> profiles = new ArrayList<>();
		if (value == null) {
			return profiles;
		}
		// what each profile sets itself or through 'inherits', in the listed order
		Map<String, Map<String, Object>> set = new LinkedHashMap<>();
		Set<String> named = new HashSet<>();
		List<Json.Obj> items = new ArrayList<>();
		for (Json.Value item : limitedArray(value, "profiles").items()) {
			Json.Obj o = object(item, "profile");
			allowFields(o, "id", "name", "description", "inherits", "options");
			Json.Value idValue = required(o, "id");
			String id = string(idValue, "id");
			checkName(idValue, id, "profile id");
			if (set.containsKey(id)) {
				throw err(idValue, "duplicate profile '" + id + "'");
			}
			Map<String, Object> values = new HashMap<>();
			Json.Value inherits = o.fields().get("inherits");
			if (inherits != null) {
				Map<String, Object> parent = set.get(string(inherits, "inherits"));
				if (parent == null) {
					throw err(inherits, "profile '" + id + "': 'inherits' must be the id of a profile listed before it, '" + string(inherits, "inherits") + "' is not");
				}
				values.putAll(parent);
			}
			Json.Value own = o.fields().get("options");
			if (own != null) {
				for (Map.Entry<String, Json.Value> entry : object(own, "options").fields().entrySet()) {
					Option option = options.stream().filter(candidate -> candidate.id().equals(entry.getKey())).findFirst().orElse(null);
					if (option == null) {
						throw err(entry.getValue(), "profile '" + id + "': there is no option '" + entry.getKey() + "'");
					}
					values.put(option.id(), profileValue(id, option, entry.getValue()));
				}
			}
			set.put(id, values);
			named.addAll(values.keySet());
			items.add(o);
		}
		if (named.isEmpty() && !set.isEmpty()) {
			throw err(value, "no profile sets an option");
		}
		// every profile covers the same options, so at most one of them matches the current values
		Map<Map<String, Object>, String> seen = new HashMap<>();
		int index = 0;
		for (Map.Entry<String, Map<String, Object>> entry : set.entrySet()) {
			Json.Obj o = items.get(index++);
			Map<String, Object> values = entry.getValue();
			for (Option option : options) {
				if (named.contains(option.id())) {
					values.putIfAbsent(option.id(), option.defaultValue());
				}
			}
			String same = seen.putIfAbsent(values, entry.getKey());
			if (same != null) {
				throw err(o, "profiles '" + same + "' and '" + entry.getKey() + "' set the same values");
			}
			profiles.add(new PackDefinition.Profile(entry.getKey(), o.fields().containsKey("name") ? string(o.fields().get("name"), "name") : null,
				o.fields().containsKey("description") ? string(o.fields().get("description"), "description") : null, Map.copyOf(values)));
		}
		return profiles;
	}

	private static Object profileValue(String profile, Option option, Json.Value value) throws PackError {
		String what = "profile '" + profile + "': '" + option.id() + "'";
		if (option.type() == OptionType.BOOL) {
			return bool(value, what);
		}
		if (option.type() == OptionType.ENUM) {
			int index = option.values().indexOf(string(value, what));
			if (index < 0) {
				throw err(value, what + " must be one of " + String.join(", ", option.values()));
			}
			return index;
		}
		double number = option.type() == OptionType.INT ? integer(value, what) : number(value, what);
		if (option.min() != null && number < option.min() || option.max() != null && number > option.max()) {
			throw err(value, what + " is outside the option's range");
		}
		if (!option.steps().isEmpty() && !option.steps().contains(option.type() == OptionType.INT ? number : (float) number)) {
			throw err(value, what + " must be one of " + option.steps().stream().map(PackParser::fmt).toList());
		}
		if (option.type() == OptionType.INT) {
			return (int) number;
		}
		return (float) number;
	}

	/** Images go to the returned list, storage buffers ({@code "buffer"}) to {@code buffers}. */
	private static List<Resource> parseResources(Json.@Nullable Value value, List<Option> options, PackSource source, List<PackDefinition.Buffer> buffers)
		throws PackError {
		List<Resource> resources = new ArrayList<>();
		if (value == null) {
			return resources;
		}
		Set<String> names = new HashSet<>();
		for (Json.Value item : limitedArray(value, "resources").items()) {
			Json.Obj o = object(item, "resource");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			checkName(nameValue, name, "resource name");
			if (reservedForLumaris(name)) {
				throw err(nameValue, "resource '" + name + "' cannot have this name: names that start with 'lumaris' are kept for Lumaris");
			}
			// the built-in resources of format version 1; one added later gives way to a pack's resource of the same name (FORMAT.md §2.2)
			if (PackDefinition.isGameResource(name) || PackDefinition.isWorldBuffer(name) || name.equals(PackDefinition.MOTION) || name.equals(PackDefinition.SHADOW_DEPTH) || name.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)
				|| name.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
				throw err(nameValue, "'" + name + "' is a built-in resource and cannot be declared");
			}
			if (!names.add(name)) {
				throw err(nameValue, "duplicate resource '" + name + "'");
			}
			if (o.fields().containsKey("buffer")) {
				allowFields(o, "name", "buffer", "clear");
				PackDefinition.Setting size = setting(o.fields().get("buffer"), "buffer", 0, 4, MAX_BUFFER_BYTES, true, options);
				boolean clear = o.fields().containsKey("clear") && bool(o.fields().get("clear"), "clear");
				buffers.add(new PackDefinition.Buffer(name, size, clear, o.line()));
				continue;
			}
			allowFields(o, "name", "format", "scale", "size", "clear", "history", "mipmaps", "file", "file_layout", "atlas");
			PackDefinition.FileTexture file = parseFile(o, name, source);
			Json.Value formatValue = file != null && file.kind() != PackDefinition.FileKind.RAW ? o.fields().get("format") : required(o, "format");
			TextureFormat format = TextureFormat.RGBA8;
			if (formatValue != null) {
				String formatName = string(formatValue, "format");
				format = TextureFormat.byId(formatName);
				if (format == null) {
					throw err(formatValue, "unknown format '" + formatName + "' (expected one of: " + TextureFormat.allIds() + ")");
				}
			}
			if (file != null) {
				checkFileFormat(o, name, file, format);
			}
			PackDefinition.Setting scale = PackDefinition.Setting.ONE;
			if (o.fields().containsKey("scale")) {
				Json.Value scaleValue = o.fields().get("scale");
				if (scaleValue instanceof Json.Str) {
					scale = setting(scaleValue, "scale", 1.0, MIN_SCALE, MAX_SCALE, false, options);
				} else {
					double number = number(scaleValue, "scale");
					if (!(number > 0.0 && number <= MAX_SCALE)) {
						throw err(scaleValue, "scale must be in (0, 4], got " + fmt(number));
					}
					scale = new PackDefinition.Setting(number, null);
				}
			}
			List<Double> clear = parseClear(o.fields().get("clear"), format);
			boolean history = o.fields().containsKey("history") && bool(o.fields().get("history"), "history");
			Json.Value mipValue = o.fields().get("mipmaps");
			Mipmaps mipmaps = Mipmaps.NONE;
			if (mipValue instanceof Json.Bool b) {
				mipmaps = b.value() ? Mipmaps.AUTO : Mipmaps.NONE;
			} else if (mipValue instanceof Json.Str s && s.value().equals("manual")) {
				if (file != null) {
					throw err(mipValue, "resource '" + name + "': a read-only texture cannot have manual mipmaps");
				}
				mipmaps = Mipmaps.MANUAL;
			} else if (mipValue != null) {
				throw err(mipValue, "'mipmaps' must be true, false or 'manual'");
			}
			if (mipmaps == Mipmaps.AUTO && format.integer()) {
				throw err(mipValue, "resource '" + name + "': integer formats need \"mipmaps\": \"manual\" to build a mip chain");
			}
			boolean shadowSize = false;
			List<PackDefinition.Setting> size = null;
			if (o.fields().containsKey("size")) {
				Json.Value sizeValue = o.fields().get("size");
				if (o.fields().containsKey("scale")) {
					throw err(o.fields().get("scale"), "resource '" + name + "': 'scale' does not go with 'size'");
				}
				if (sizeValue instanceof Json.Arr list) {
					if (list.items().size() != 2 && list.items().size() != 3) {
						throw err(sizeValue, "resource '" + name + "': 'size' is [width, height] or [width, height, depth] for a 3D resource");
					}
					size = new ArrayList<>();
					for (Json.Value v : list.items()) {
						size.add(setting(v, "size", 1, 1, MAX_FIXED_SIZE, true, options));
					}
					size = List.copyOf(size);
				} else if ("shadow".equals(string(sizeValue, "size"))) {
					for (String field : List.of("history", "clear", "mipmaps")) {
						if (o.fields().containsKey(field)) {
							throw err(o.fields().get(field), "resource '" + name + "': '" + field + "' does not go with \"size\": \"shadow\"");
						}
					}
					shadowSize = true;
				} else {
					throw err(sizeValue, "resource '" + name + "': 'size' is [width, height], [width, height, depth] or \"shadow\" (the shadow map's resolution and cascades)");
				}
			}
			if (file != null && file.kind() == PackDefinition.FileKind.RAW && (size == null || size.stream().anyMatch(v -> v.option() != null))) {
				throw err(o, "resource '" + name + "': a raw texture file needs its size as numbers: \"size\": [width, height] or [width, height, depth]");
			}
			resources.add(new Resource(name, format, scale, size, shadowSize, clear, history, mipmaps, file, o.line()));
		}
		return resources;
	}

	/** {@code "file"}: a PNG or raw texels; such a resource is read-only and has no scale, history or clear. */
	private static PackDefinition.@Nullable FileTexture parseFile(Json.Obj o, String name, PackSource source) throws PackError {
		if (o.fields().containsKey("atlas")) {
			allowFields(o, "name", "atlas", "mipmaps");
			Json.Value value = o.fields().get("atlas");
			String layer = string(value, "atlas");
			if (!layer.equals("normal") && !layer.equals("specular")) {
				throw err(value, "'atlas' must be 'normal' or 'specular'");
			}
			return new PackDefinition.FileTexture(layer, PackDefinition.FileKind.ATLAS, null);
		}
		Json.Value fileValue = o.fields().get("file");
		if (fileValue == null) {
			if (o.fields().containsKey("file_layout")) {
				throw err(o.fields().get("file_layout"), "resource '" + name + "': 'file_layout' needs 'file'");
			}
			return null;
		}
		String path;
		try {
			path = PackSource.normalize(string(fileValue, "file"));
		} catch (PackError e) {
			throw err(fileValue, "resource '" + name + "': " + e.getMessage());
		}
		if (!source.exists(path)) {
			throw err(fileValue, "resource '" + name + "': " + source.missing(path));
		}
		for (String field : List.of("scale", "history", "clear")) {
			if (o.fields().containsKey(field)) {
				throw err(o.fields().get(field), "resource '" + name + "': '" + field + "' does not go with 'file' (the file is the contents)");
			}
		}
		boolean png = path.toLowerCase(java.util.Locale.ROOT).endsWith(".png");
		String layout = null;
		if (o.fields().containsKey("file_layout")) {
			Json.Value layoutValue = o.fields().get("file_layout");
			layout = string(layoutValue, "file_layout");
			if (png) {
				throw err(layoutValue, "resource '" + name + "': 'file_layout' is for raw files, a PNG says its own");
			}
			if (!List.of("rgb8", "rgb16f", "rgb32f").contains(layout)) {
				throw err(layoutValue, "resource '" + name + "': 'file_layout' is rgb8, rgb16f or rgb32f (raw texels without alpha), not '" + layout + "'");
			}
		}
		if (png && o.fields().containsKey("size")) {
			throw err(o.fields().get("size"), "resource '" + name + "': a PNG has its own size");
		}
		return new PackDefinition.FileTexture(path, png ? PackDefinition.FileKind.PNG : PackDefinition.FileKind.RAW, layout);
	}

	private static void checkFileFormat(Json.Obj o, String name, PackDefinition.FileTexture file, TextureFormat format) throws PackError {
		Json.Value at = o.fields().getOrDefault("format", o);
		if (file.kind() == PackDefinition.FileKind.PNG && format != TextureFormat.RGBA8 && format != TextureFormat.RG8 && format != TextureFormat.R8) {
			throw err(at, "resource '" + name + "': a PNG is loaded as rgba8, rg8 or r8 (its first channels), not " + format.id());
		}
		if (file.layout() != null) {
			TextureFormat expanded = switch (file.layout()) {
				case "rgb8" -> TextureFormat.RGBA8;
				case "rgb16f" -> TextureFormat.RGBA16F;
				default -> TextureFormat.RGBA32F;
			};
			if (format != expanded) {
				throw err(at, "resource '" + name + "': texels in layout " + file.layout() + " are loaded into format " + expanded.id() + ", not " + format.id());
			}
		}
	}

	/**
	 * {@code "clear"}: true (zero) or a value per channel ([r, g, b, a], missing channels 0, alpha 1 for float formats); null if absent or
	 * false. Values an integer format cannot hold are an error: the GPU would keep some of their bits.
	 */
	private static @Nullable List<Double> parseClear(Json.@Nullable Value value, TextureFormat format) throws PackError {
		if (value == null) {
			return null;
		}
		if (!(value instanceof Json.Arr list)) {
			return bool(value, "clear") ? List.of(0.0, 0.0, 0.0, 0.0) : null;
		}
		if (list.items().isEmpty() || list.items().size() > 4) {
			throw err(value, "'clear' is true or a list of 1 to 4 values (one per channel)");
		}
		List<Double> out = new ArrayList<>(List.of(0.0, 0.0, 0.0, format.integer() ? 0.0 : 1.0));
		for (int i = 0; i < list.items().size(); i++) {
			Json.Value item = list.items().get(i);
			double number = number(item, "clear");
			if (format.integer() && !(item instanceof Json.Num n && n.integral() && number >= format.minInteger() && number <= format.maxInteger())) {
				throw err(item, "'clear' of a resource with the format " + format.id() + " takes whole numbers from " + format.minInteger() + " to " + format.maxInteger());
			}
			out.set(i, number);
		}
		return List.copyOf(out);
	}

	private static List<Pass> parsePasses(Json.Value value, List<Resource> resources, Set<String> resourceNames, List<PackDefinition.Buffer> buffers,
		List<Option> options, PackSource source, Conditions conditions, List<Pass> disabled, Map<String, Map<String, Json.Value>> bypasses) throws PackError {
		List<Pass> passes = new ArrayList<>();
		Set<String> passNames = new HashSet<>();
		boolean terrainSeen = false;
		boolean shadowSeen = false;
		Json.Value translucentType = null;
		Json.Value skyType = null;
		boolean upscaleSeen = false;
		for (Json.Value item : limitedArray(value, "passes").items()) {
			Json.Obj o = object(item, "pass");
			Json.Value nameValue = required(o, "name");
			String name = string(nameValue, "name");
			if (name.isBlank()) {
				throw err(nameValue, "pass name is empty");
			}
			if (!passNames.add(name)) {
				throw err(nameValue, "duplicate pass name '" + name + "'");
			}
			Json.Value typeValue = required(o, "type");
			String typeName = string(typeValue, "type");
			PassType type = switch (typeName) {
				case "fullscreen" -> PassType.FULLSCREEN;
				case "compute" -> PassType.COMPUTE;
				case "terrain" -> PassType.TERRAIN;
				case "shadow" -> PassType.SHADOW;
				case "translucent" -> PassType.TRANSLUCENT;
				case "sky" -> PassType.SKY;
				case "upscale" -> PassType.UPSCALE;
				default -> throw err(typeValue, "pass '" + name + "': unknown type '" + typeName
					+ "' (expected fullscreen, compute, terrain, shadow, translucent, sky or upscale)");
			};
			// a disabled pass is checked like the others, only the limits of one pass per type do not count it
			boolean enabled = (type == PassType.UPSCALE ? conditions.whileUpscaling() : conditions).test(o.fields().get("enabled"));
			Integer repeat = repeat(o.fields().get("repeat"), options, conditions);
			int count = repeat == null ? 1 : repeat;
			PackDefinition.Program program = null;
			PackDefinition.Draw draw = PackDefinition.Draw.TRIANGLE;
			String compute = null;
			List<String> colors = colorNames(o.fields().get("outputs"));
			PackDefinition.ShadowSettings shadow = null;
			List<PackDefinition.Setting> invocations = null;
			boolean workgroups = false;
			PackDefinition.Program entities = null;
			PackDefinition.Program hand = null;
			PackDefinition.Indirect indirect = null;
			PackDefinition.Generated generated = null;
			Map<PackDefinition.GameCategory, PackDefinition.Program> gamePrograms = new EnumMap<>(PackDefinition.GameCategory.class);
			if (type == PassType.FULLSCREEN) {
				allowFields(o, "name", "type", "enabled", "bypass", "vertex", "fragment", "blend", "inputs", "outputs", "storage", "repeat", "draw", "update");
				program = readProgram(o, name, colors, null, null, source);
				if (o.fields().containsKey("draw")) {
					Json.Value at = o.fields().get("draw");
					if (program.vertex() == null) {
						throw err(at, "pass '" + name + "': 'draw' needs a vertex shader");
					}
					if (at instanceof Json.Obj spec) {
						indirect = indirect(spec, "draw", name, 2, 1 << 24, buffers, options, conditions);
						draw = indirectDraw(spec, indirect);
					} else {
						draw = draw(at, options, conditions);
					}
				}
			} else if (type == PassType.TERRAIN) {
				allowFields(o, "name", "type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
					"entities", "hand", "generated", "inputs", "outputs", "storage");
				if (enabled && terrainSeen) {
					throw err(typeValue, "pass '" + name + "': only one terrain pass is allowed");
				}
				terrainSeen |= enabled;
				program = readProgram(o, name, colors, ShaderCompiler.BUILTIN_TERRAIN_VERTEX, null, source);
				entities = program(o.fields().get("entities"), "entities", name, colors, source, conditions);
				hand = program(o.fields().get("hand"), "hand", name, colors, source, conditions);
				generated = generated(o.fields().get("generated"), name, null, colors, source, conditions, buffers, options);
			} else if (type == PassType.TRANSLUCENT) {
				allowFields(o, "name", "type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
					"entities", "hand", "particles", "weather", "clouds", "generated", "inputs", "outputs", "storage");
				if (enabled) {
					if (translucentType != null) {
						throw err(typeValue, "pass '" + name + "': only one translucent pass is allowed");
					}
					translucentType = typeValue;
				}
				program = readProgram(o, name, colors, ShaderCompiler.BUILTIN_TERRAIN_VERTEX, null, source);
				entities = program(o.fields().get("entities"), "entities", name, colors, source, conditions);
				hand = program(o.fields().get("hand"), "hand", name, colors, source, conditions);
				generated = generated(o.fields().get("generated"), name, null, colors, source, conditions, buffers, options);
				for (PackDefinition.GameCategory category : PackDefinition.GameCategory.values()) {
					PackDefinition.Program game = program(o.fields().get(category.key), category.key, name, colors, source, conditions);
					if (game != null) {
						gamePrograms.put(category, game);
					}
				}
			} else if (type == PassType.SKY) {
				allowFields(o, "name", "type", "enabled", "bypass", "vertex", "geometry", "fragment", "writes", "blend", "inputs", "outputs");
				if (enabled) {
					if (skyType != null) {
						throw err(typeValue, "pass '" + name + "': only one sky pass is allowed");
					}
					skyType = typeValue;
				}
				program = readProgram(o, name, colors, ShaderCompiler.BUILTIN_GAME_VERTEX, null, source);
			} else if (type == PassType.SHADOW) {
				allowFields(o, "name", "type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
					"entities", "generated", "inputs", "outputs", "storage", "resolution", "distance", "light_step",
					"cascades", "cascade_fit", "cascade_distances", "cascade_split", "cascade_intervals", "entity_distance", "translucent");
				if (enabled && shadowSeen) {
					throw err(typeValue, "pass '" + name + "': only one shadow pass is allowed");
				}
				shadowSeen |= enabled;
				program = readProgram(o, name, colors, ShaderCompiler.BUILTIN_TERRAIN_VERTEX, ShaderCompiler.BUILTIN_TERRAIN_SHADOW, source);
				entities = program(o.fields().get("entities"), "shadow entities", name, colors, source, conditions);
				generated = generated(o.fields().get("generated"), name, ShaderCompiler.BUILTIN_GENERATED_SHADOW, colors, source, conditions, buffers, options);
				PackDefinition.Program translucent = program(o.fields().get("translucent"), "translucent", name, colors, source, conditions);
				Json.Value entityDistance = o.fields().get("entity_distance");
				if (entityDistance != null && !o.fields().containsKey("entities")) {
					throw err(entityDistance, "pass '" + name + "': 'entity_distance' needs an 'entities' program");
				}
				Json.Value cascadesValue = o.fields().get("cascades");
				if (cascadesValue == null) {
					for (String field : List.of("cascade_fit", "cascade_distances", "cascade_split", "cascade_intervals")) {
						if (o.fields().containsKey(field)) {
							throw err(o.fields().get(field), "pass '" + name + "': '" + field + "' needs 'cascades'");
						}
					}
				}
				List<PackDefinition.Setting> cascadeDistances = new ArrayList<>();
				if (o.fields().containsKey("cascade_distances")) {
					Json.Arr list = array(o.fields().get("cascade_distances"), "cascade_distances");
					if (list.items().isEmpty() || list.items().size() > MAX_SHADOW_CASCADES - 1) {
						throw err(list, "pass '" + name + "': 'cascade_distances' needs 1 to " + (MAX_SHADOW_CASCADES - 1)
							+ " entries (where each cascade but the last ends; the last one ends at 'distance')");
					}
					for (Json.Value v : list.items()) {
						cascadeDistances.add(setting(v, "cascade_distances", 0.0, 1.0, MAX_SHADOW_DISTANCE, false, options));
					}
				}
				List<PackDefinition.Setting> cascadeIntervals = new ArrayList<>();
				if (o.fields().containsKey("cascade_intervals")) {
					Json.Arr list = array(o.fields().get("cascade_intervals"), "cascade_intervals");
					if (list.items().isEmpty() || list.items().size() > MAX_SHADOW_CASCADES) {
						throw err(list, "pass '" + name + "': 'cascade_intervals' needs 1 to " + MAX_SHADOW_CASCADES
							+ " entries (every how many frames each cascade is drawn)");
					}
					for (Json.Value v : list.items()) {
						cascadeIntervals.add(setting(v, "cascade_intervals", 1, 1, MAX_CASCADE_INTERVAL, true, options));
					}
				}
				shadow = new PackDefinition.ShadowSettings(
					setting(o.fields().get("resolution"), "resolution", DEFAULT_SHADOW_RESOLUTION, MIN_SHADOW_RESOLUTION, MAX_SHADOW_RESOLUTION, true, options),
					setting(o.fields().get("distance"), "distance", DEFAULT_SHADOW_DISTANCE, MIN_SHADOW_DISTANCE, MAX_SHADOW_DISTANCE, false, options),
					setting(o.fields().get("light_step"), "light_step", DEFAULT_SHADOW_LIGHT_STEP, 0.0, MAX_SHADOW_LIGHT_STEP, false, options),
					cascadesValue != null ? setting(cascadesValue, "cascades", 1, 1, MAX_SHADOW_CASCADES, true, options) : null,
					choice(o.fields().get("cascade_fit"), "cascade_fit", PackDefinition.CASCADE_FIT_VIEW,
						List.of(PackDefinition.CASCADE_FIT_VIEW, PackDefinition.CASCADE_FIT_CAMERA), options),
					List.copyOf(cascadeDistances),
					setting(o.fields().get("cascade_split"), "cascade_split", DEFAULT_CASCADE_SPLIT, 0.0, 1.0, false, options),
					List.copyOf(cascadeIntervals),
					entityDistance != null ? setting(entityDistance, "entity_distance", 0.0, 0.0, MAX_SHADOW_DISTANCE, false, options) : null,
					translucent
				);
			} else if (type == PassType.UPSCALE) {
				allowFields(o, "name", "type", "enabled", "inputs", "outputs");
				if (enabled && upscaleSeen) {
					throw err(typeValue, "pass '" + name + "': only one upscale pass is allowed");
				}
				upscaleSeen |= enabled;
			} else {
				allowFields(o, "name", "type", "enabled", "bypass", "compute", "inputs", "outputs", "storage", "invocations", "workgroups", "repeat", "update");
				compute = shaderPath(required(o, "compute"), source);
				if (o.fields().containsKey("invocations") && o.fields().containsKey("workgroups")) {
					throw err(o.fields().get("workgroups"), "pass '" + name + "': give 'invocations' or 'workgroups', not both");
				}
				workgroups = o.fields().containsKey("workgroups");
				String sizeField = workgroups ? "workgroups" : "invocations";
				if (o.fields().get(sizeField) instanceof Json.Obj spec) {
					indirect = indirect(spec, sizeField, name, 3, MAX_INVOCATIONS, buffers, options, conditions);
					invocations = new ArrayList<>();
					for (int max : indirect.max()) {
						invocations.add(new PackDefinition.Setting(max, null));
					}
					while (invocations.size() < 3) {
						invocations.add(new PackDefinition.Setting(1, null));
					}
				} else if (o.fields().containsKey(sizeField)) {
					Json.Arr arr = array(o.fields().get(sizeField), sizeField);
					if (arr.items().isEmpty() || arr.items().size() > 3) {
						throw err(arr, "pass '" + name + "': '" + sizeField + "' is [x], [x, y] or [x, y, z], or {\"buffer\": ..., \"max\": [...]}");
					}
					invocations = new ArrayList<>();
					for (Json.Value v : arr.items()) {
						invocations.add(setting(v, sizeField, 1, 1, MAX_INVOCATIONS, true, options));
					}
					while (invocations.size() < 3) {
						invocations.add(new PackDefinition.Setting(1, null));
					}
				}
			}

			List<Input> inputs = new ArrayList<>();
			List<String> inputShaderNames = new ArrayList<>();
			if (o.fields().containsKey("inputs")) {
				for (Named entry : named(o.fields().get("inputs"), "inputs")) {
					Json.Value in = entry.value();
					Input input = parseInput(in, repeat, resources);
					inputShaderNames.add(entry.name() != null ? entry.name() : input.resource().replace(':', '_'));
					String base = input.baseName();
					boolean shadowDepth = base.equals(PackDefinition.SHADOW_DEPTH) || base.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
					boolean builtIn = PackDefinition.isGameResource(base) || base.equals(PackDefinition.MOTION) || shadowDepth || base.equals(PackDefinition.TRANSLUCENT_DEPTH);
					if (input.isPrevious()) {
						Resource r = resourceNames.contains(base) ? find(resources, base) : null;
						if (r == null) {
							throw err(in, "pass '" + name + "': '" + input.resource() + "' needs a pack resource named '" + base + "'");
						}
						if (!r.history()) {
							throw err(in, "pass '" + name + "': '" + input.resource() + "' needs \"history\": true on resource '" + base + "'");
						}
					} else if (!builtIn && !resourceNames.contains(base)) {
						throw err(in, "pass '" + name + "': " + (isBuffer(buffers, base) ? "'" + base + "' is a buffer: list it in 'storage', not in 'inputs'"
							: "unknown input resource '" + base + "'"));
					}
					if (type.world() && PackDefinition.isFrameResource(base)) {
						throw err(in, "pass '" + name + "': " + typeName + " passes run before the game draws the rest of the frame and cannot read " + base);
					}
					if (base.equals(PackDefinition.SCENE_DEPTH)) {
						input = input.asNearest();
					}
					if (base.equals(PackDefinition.HAND_DEPTH) || base.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
						input = input.asNearest();
					}
					if (input.compare() && !shadowDepth) {
						throw err(in, "pass '" + name + "': \"compare\" is only allowed for shadow_depth and shadow_depth_translucent");
					}
					if (shadowDepth && !input.compare()) {
						// depth is read as is: filtering depth values makes no sense
						input = input.asNearest();
					}
					if (!builtIn && find(resources, base).format().integer()) {
						// GPUs cannot filter integers
						input = input.asNearest();
					}
					if (inputs.contains(input)) {
						throw err(in, "pass '" + name + "': input '" + input.resource() + "' listed twice with the same filter, wrap, compare and mip");
					}
					inputs.add(input);
				}
			}

			if (type == PassType.COMPUTE && invocations == null && !o.fields().containsKey("outputs")) {
				throw err(o, "pass '" + name + "': a compute pass needs 'outputs', or 'invocations' if it writes only what is in its 'storage'");
			}
			// a compute pass with its own dispatch size may write only storage
			Json.Value outputsValue = invocations != null && !o.fields().containsKey("outputs") ? new Json.Arr(List.of(), o.line()) : required(o, "outputs");
			List<String> outputs = new ArrayList<>();
			Map<String, Mip> outputMips = new HashMap<>();
			List<String> outputShaderNames = new ArrayList<>();
			for (Named entry : named(outputsValue, "outputs")) {
				Json.Value out = entry.value();
				String outName;
				Mip level = Mip.BASE;
				if (out instanceof Json.Obj target) {
					allowFields(target, "resource", "mip", "as");
					outName = string(required(target, "resource"), "resource");
					if (target.fields().containsKey("mip")) {
						Json.Value at = target.fields().get("mip");
						if (type != PassType.FULLSCREEN && type != PassType.COMPUTE) {
							throw err(at, "pass '" + name + "': only fullscreen and compute outputs can choose a mip level");
						}
						level = mip(at, repeat);
						checkMip(at, resources, outName, level, count, true);
						outputMips.put(outName, level);
					}
				} else {
					outName = string(out, "output");
				}
				outputShaderNames.add(entry.name() != null ? entry.name() : outName);
				if (outName.startsWith(PackDefinition.PREV_PREFIX)) {
					throw err(out, "pass '" + name + "': cannot write history '" + outName + "'");
				}
				if (outName.equals(PackDefinition.SCENE_DEPTH) || outName.equals(PackDefinition.HAND_DEPTH)) {
					throw err(out, "pass '" + name + "': " + outName + " is read-only");
				}
				if (outName.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
					if (type != PassType.TRANSLUCENT) {
						throw err(out, "pass '" + name + "': only the translucent pass writes translucent_depth");
					}
				} else if (outName.equals(PackDefinition.SHADOW_DEPTH) || outName.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)) {
					if (type != PassType.SHADOW) {
						throw err(out, "pass '" + name + "': only a shadow pass writes " + outName);
					}
				} else if (type == PassType.SHADOW && !(resourceNames.contains(outName) && find(resources, outName).shadowSize())) {
					throw err(out, "pass '" + name + "': a shadow pass writes shadow_depth, shadow_depth_translucent and resources with \"size\": \"shadow\", not '"
						+ outName + "'");
				} else if (resourceNames.contains(outName) && find(resources, outName).shadowSize() && type != PassType.SHADOW && type != PassType.COMPUTE
					&& type != PassType.FULLSCREEN) {
					throw err(out, "pass '" + name + "': resources with \"size\": \"shadow\" are written by the shadow pass, compute or fullscreen passes, not by "
						+ typeName + " passes");
				} else if (outName.equals(PackDefinition.SCENE_COLOR)) {
					if (type == PassType.COMPUTE) {
						throw err(out, "pass '" + name + "': compute passes cannot write scene_color (use a resource and 'final')");
					}
					if (type == PassType.TERRAIN) {
						throw err(out, "pass '" + name + "': terrain passes write pack resources (a gbuffer), not scene_color");
					}
					if (type == PassType.TRANSLUCENT) {
						throw err(out, "pass '" + name + "': translucent passes write pack resources (a layer the pack composites), not scene_color");
					}
					if (type == PassType.SKY) {
						throw err(out, "pass '" + name + "': sky passes write pack resources, not scene_color");
					}
				} else if (!resourceNames.contains(outName)) {
					throw err(out, "pass '" + name + "': " + (isBuffer(buffers, outName) ? "'" + outName + "' is a buffer: list it in 'storage', not in 'outputs'"
						: "unknown output resource '" + outName + "'"));
				} else if ((type == PassType.TERRAIN || type == PassType.TRANSLUCENT) && (!find(resources, outName).scale().equals(PackDefinition.Setting.ONE)
					|| find(resources, outName).size() != null)) {
					throw err(out, "pass '" + name + "': " + typeName + " outputs must have the screen's size, scale 1.0 (they share the game's depth buffer)");
				} else if (find(resources, outName).file() != null) {
					throw err(out, "pass '" + name + "': '" + outName + "' is loaded from a file and cannot be written");
				} else if (find(resources, outName).volume() && type != PassType.COMPUTE) {
					throw err(out, "pass '" + name + "': 3D resources are written by compute passes, not by " + typeName + " passes");
				}
				if (outputs.contains(outName)) {
					throw err(out, "pass '" + name + "': output '" + outName + "' listed twice");
				}
				if (conflicts(inputs, resources, outName, level, count)) {
					throw err(out, "pass '" + name + "': '" + outName + "' is both an input and an output (use separate levels of a manual mip chain)");
				}
				outputs.add(outName);
			}
			if (outputs.isEmpty() && invocations == null) {
				throw err(outputsValue, "pass '" + name + "': needs at least one output" + (type == PassType.COMPUTE ? " (or 'invocations' and storage it writes)" : ""));
			}
			if (type == PassType.UPSCALE) {
				checkUpscale(o, name, resources, inputs, inputShaderNames, outputs);
			}
			if (type == PassType.SHADOW && !outputs.contains(PackDefinition.SHADOW_DEPTH)) {
				throw err(outputsValue, "pass '" + name + "': a shadow pass writes shadow_depth");
			}
			if (type == PassType.SHADOW && outputs.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT) && !o.fields().containsKey("translucent")) {
				throw err(outputsValue, "pass '" + name + "': shadow_depth_translucent needs a 'translucent' program");
			}
			if (type == PassType.TRANSLUCENT && outputs.equals(List.of(PackDefinition.TRANSLUCENT_DEPTH))) {
				throw err(outputsValue, "pass '" + name + "': needs at least one output resource besides translucent_depth");
			}
			if (type != PassType.COMPUTE && type != PassType.SHADOW) {
				List<String> colorOutputs = outputs.stream().filter(out -> !out.equals(PackDefinition.TRANSLUCENT_DEPTH)).toList();
				String first = colorOutputs.getFirst();
				for (String out : colorOutputs) {
					if (!outputMips.getOrDefault(first, Mip.BASE).equals(outputMips.getOrDefault(out, Mip.BASE))) {
						throw err(outputsValue, "pass '" + name + "': all fullscreen outputs must select the same mip level");
					}
					if (!outputSize(resources, out).equals(outputSize(resources, first))) {
						throw err(outputsValue, "pass '" + name + "': all outputs of a " + typeName + " pass must have the same size, but '" + first + "' has "
							+ outputSize(resources, first) + " and '" + out + "' has " + outputSize(resources, out));
					}
				}
			}
			List<String> storageShaderNames = new ArrayList<>();
			List<PackDefinition.Storage> storage = parseStorage(o.fields().get("storage"), name, resources, buffers, inputs, outputs, storageShaderNames, repeat);
			if (outputs.isEmpty() && storage.stream().noneMatch(PackDefinition.Storage::write)) {
				throw err(o, "pass '" + name + "': writes nothing: it has no outputs and no storage it may write");
			}
			PackDefinition.Update update = update(o.fields().get("update"), name, options);
			Pass pass = new Pass(name, type, program, compute, List.copyOf(inputs), List.copyOf(outputs), storage,
				invocations != null ? List.copyOf(invocations) : null, workgroups, shadow, entities, hand, Map.copyOf(gamePrograms),
				new PackDefinition.Names(List.copyOf(inputShaderNames), List.copyOf(outputShaderNames), List.copyOf(storageShaderNames)), draw, repeat, Map.copyOf(outputMips), o.line(),
				indirect, generated, update);
			for (PackDefinition.PassProgram p : pass.programs()) {
				for (String out : pass.colorOutputs()) {
					if (!out.equals(PackDefinition.SCENE_COLOR) && find(resources, out).format().integer() && p.blendsInto(out)) {
						throw err(o, "pass '" + name + "': " + (p.what().isEmpty() ? "it" : "its '" + p.what() + "' program") + " blends into '" + out
							+ "', and integers do not blend (give the program \"blend\": { \"" + out + "\": \"off\" }, or leave '" + out + "' out of its \"writes\")");
					}
				}
			}
			if (o.fields().containsKey("bypass")) {
				bypasses.put(name, parseBypass(o, pass, resources));
			} else if (type == PassType.UPSCALE) {
				bypasses.put(name, Map.of(outputs.getFirst(), new Json.Str(inputs.getFirst().resource(), o.line())));
			}
			(enabled ? passes : disabled).add(pass);
		}
		// a fullscreen pass draws one layer: with cascades, shadow-sized resources have one per cascade
		PackDefinition.Pass shadowPass = passes.stream().filter(p -> p.type() == PassType.SHADOW).findFirst()
			.orElse(disabled.stream().filter(p -> p.type() == PassType.SHADOW).findFirst().orElse(null));
		for (PackDefinition.Pass pass : passes) {
			if (pass.type() != PassType.FULLSCREEN) {
				continue;
			}
			for (String out : pass.outputs()) {
				Resource r = resourceNames.contains(out) ? find(resources, out) : null;
				if (r != null && r.shadowSize() && (shadowPass == null || shadowPass.shadow().layered())) {
					throw new PackError(PACK_JSON, pass.line(), "pass '" + pass.name() + "': '" + out + "' has a layer per shadow cascade; write it from a "
						+ "compute pass (one z slice per cascade)" + (shadowPass == null ? " (and the pack has no shadow pass)" : ""));
				}
			}
		}
		if (translucentType != null && !terrainSeen) {
			throw err(translucentType, "a translucent pass needs a terrain pass: it draws over the world the terrain pass drew");
		}
		if (skyType != null && !terrainSeen) {
			throw err(skyType, "a sky pass needs a terrain pass: without one the game draws its own sky into scene_color");
		}
		return passes;
	}

	/**
	 * An upscale pass turns one image of the screen's size into another; without upscaling the one stands in for the other. Puts
	 * {@code color} first among the inputs, before the optional {@code reactive} and {@code motion}.
	 */
	private static void checkUpscale(Json.Obj o, String name, List<Resource> resources, List<Input> inputs, List<String> inputNames, List<String> outputs)
		throws PackError {
		Json.Value in = required(o, "inputs");
		if (!(in instanceof Json.Obj) || !inputNames.contains("color") || !Set.of("color", "reactive", "motion").containsAll(inputNames)) {
			throw err(in, "pass '" + name + "': an upscale pass takes the picture to enlarge as \"inputs\": { \"color\": <resource> }, and optionally a mask, "
				+ "\"reactive\", and motion vectors, \"motion\"");
		}
		int color = inputNames.indexOf("color");
		Collections.swap(inputs, 0, color);
		Collections.swap(inputNames, 0, color);
		Json.Value out = o.fields().get("outputs");
		if (outputs.size() != 1) {
			throw err(out, "pass '" + name + "': an upscale pass has one output");
		}
		Resource to = resources.stream().filter(r -> r.name().equals(outputs.getFirst())).findFirst().orElse(null);
		for (int i = 0; i < inputs.size(); i++) {
			Input input = inputs.get(i);
			Resource from = resources.stream().filter(r -> r.name().equals(input.resource())).findFirst().orElse(null);
			if (from == null || from.file() != null || !screenImage(from) || !input.mip().equals(Mip.ALL)) {
				throw err(in, "pass '" + name + "': '" + inputNames.get(i) + "' must be an image of the pack with "
					+ (i == 0 ? "colours" : inputNames.get(i).equals("motion") ? "motion vectors" : "a number from 0 to 1 per pixel") + " and the screen's size (scale 1.0)");
			}
			if (inputNames.get(i).equals("motion") && from.format() != TextureFormat.RG16F && from.format() != TextureFormat.RGBA16F) {
				throw err(in, "pass '" + name + "': 'motion' must be rg16f or rgba16f: motion vectors are small numbers of either sign");
			}
		}
		if (to == null || !screenImage(to) || to.history() || to.clear() != null || to.mipmaps() != Mipmaps.NONE) {
			throw err(out, "pass '" + name + "': the output must be an image of the pack with colours and scale 1.0, without 'history', 'clear' and 'mipmaps' "
				+ "(with upscaling off its readers get 'color' instead)");
		}
	}

	private static boolean screenImage(Resource r) {
		return r.size() == null && !r.shadowSize() && !r.format().integer() && r.scale().equals(PackDefinition.Setting.ONE);
	}

	/** {@code "bypass"}: by output of the pass, the input its readers get while the pass is disabled. */
	private static Map<String, Json.Value> parseBypass(Json.Obj o, Pass pass, List<Resource> resources) throws PackError {
		Json.Value value = o.fields().get("bypass");
		if (!o.fields().containsKey("enabled")) {
			throw err(value, "pass '" + pass.name() + "': 'bypass' says what readers get while 'enabled' turns the pass off, and it has no 'enabled'");
		}
		Map<String, Json.Value> out = new HashMap<>();
		for (Map.Entry<String, Json.Value> entry : object(value, "bypass").fields().entrySet()) {
			String output = entry.getKey();
			String input = string(entry.getValue(), "bypass");
			if (!pass.outputs().contains(output) || resources.stream().noneMatch(r -> r.name().equals(output))) {
				throw err(entry.getValue(), "pass '" + pass.name() + "': 'bypass' names '" + output + "', which is not a pack resource among its outputs");
			}
			if (pass.inputs().stream().noneMatch(i -> i.resource().equals(input)) || input.startsWith(PackDefinition.PREV_PREFIX)) {
				throw err(entry.getValue(), "pass '" + pass.name() + "': 'bypass' must name one of its inputs (not prev:), '" + input + "' is not");
			}
			Resource from = find(resources, output);
			Resource to = resources.stream().filter(r -> r.name().equals(input)).findFirst().orElse(null);
			if (from.volume() || from.format().integer() || to != null && (to.volume() || to.shadowSize() != from.shadowSize())
				|| to != null && to.format().integer() || to == null && from.shadowSize()) {
				throw err(entry.getValue(), "pass '" + pass.name() + "': '" + input + "' cannot stand in for '" + output
					+ "': both must be ordinary 2D images with colours");
			}
			out.put(output, entry.getValue());
		}
		return out;
	}

	/**
	 * {@code "storage"}: images and buffers bound in set 3, by name or as {@code { "resource": ..., "access": "read" | "read_write" }}.
	 * Storage that the pass only reads makes it a reader in the graph, storage it may write a writer.
	 */
	private static List<PackDefinition.Storage> parseStorage(Json.@Nullable Value value, String pass, List<Resource> resources,
		List<PackDefinition.Buffer> buffers, List<Input> inputs, List<String> outputs, List<String> shaderNames, @Nullable Integer repeat) throws PackError {
		if (value == null) {
			return List.of();
		}
		List<PackDefinition.Storage> out = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (Named entry : named(value, "storage")) {
			Json.Value item = entry.value();
			String resource;
			boolean write;
			Mip level = Mip.BASE;
			if (item instanceof Json.Str s) {
				resource = s.value();
				write = !PackDefinition.isWorldBuffer(resource);
			} else {
				Json.Obj o = object(item, "storage");
				allowFields(o, "resource", "access", "mip", "as");
				resource = string(required(o, "resource"), "resource");
				write = !PackDefinition.isWorldBuffer(resource);
				if (o.fields().containsKey("access")) {
					Json.Value accessValue = o.fields().get("access");
					write = switch (string(accessValue, "access")) {
						case "read" -> false;
						case "read_write" -> true;
						default -> throw err(accessValue, "pass '" + pass + "': unknown access '" + string(accessValue, "access") + "' (expected read or read_write)");
					};
				}
				if (o.fields().containsKey("mip")) {
					Json.Value at = o.fields().get("mip");
					level = mip(at, repeat);
					checkMip(at, resources, resource, level, repeat == null ? 1 : repeat, write);
				}
			}
			Resource image = resources.stream().filter(r -> r.name().equals(resource)).findFirst().orElse(null);
			if (image == null && !isBuffer(buffers, resource)) {
				throw err(item, "pass '" + pass + "': storage '" + resource + "' " + (PackDefinition.isWorldBuffer(resource)
					? "is there only when pack.json has the field '" + resource + "'" : "is not a pack resource or buffer"));
			}
			boolean namedBuffer = PackDefinition.isWorldBuffer(resource);
			if (namedBuffer && write) {
				throw err(item, resource + " is read-only");
			}
			if (entry.name() != null && !entry.name().equals(resource) && (namedBuffer || PackDefinition.isWorldBuffer(entry.name()))) {
				throw err(item, (namedBuffer ? resource : entry.name()) + " must keep its name in storage");
			}
			if (image != null && (image.file() != null && write || image.shadowSize())) {
				throw err(item, "pass '" + pass + "': '" + resource + "' cannot be storage" + (image.shadowSize() ? " (it has the shadow map's size)"
					: " that is written: it is loaded from a file (use \"access\": \"read\")"));
			}
			if (!seen.add(resource) || conflicts(inputs, resources, resource, level, repeat == null ? 1 : repeat) || outputs.contains(resource)) {
				throw err(item, "pass '" + pass + "': '" + resource + "' is listed twice among its inputs, outputs and storage");
			}
			out.add(new PackDefinition.Storage(resource, write, level));
			shaderNames.add(entry.name() != null ? entry.name() : resource);
		}
		return List.copyOf(out);
	}

	/** What must agree between outputs that are drawn together. A "size": "shadow" resource has scale 1 too, but not the screen's size. */
	private static String outputSize(List<Resource> resources, String name) {
		Resource r = name.equals(PackDefinition.SCENE_COLOR) ? null : find(resources, name);
		if (r != null && r.size() != null) {
			return "size " + r.size().stream().map(v -> v.option() != null ? v.option() : fmt(v.value())).toList();
		}
		if (r != null && r.shadowSize()) {
			return "the shadow map's size";
		}
		PackDefinition.Setting scale = r == null ? PackDefinition.Setting.ONE : r.scale();
		return "scale " + (scale.option() != null ? scale.option() : fmt(scale.value()));
	}

	/**
	 * A number, or the id of an int/float option (int only when {@code integral}). Literal values must lie in [min, max];
	 * option values are clamped to it when the pack loads.
	 */
	private static PackDefinition.Setting setting(Json.@Nullable Value value, String field, double fallback, double min, double max, boolean integral,
		List<Option> options) throws PackError {
		if (value == null) {
			return new PackDefinition.Setting(fallback, null);
		}
		if (value instanceof Json.Str s) {
			for (Option option : options) {
				if (option.id().equals(s.value())) {
					requireStatic(option, value, field);
					boolean fits = option.type() == OptionType.INT || (!integral && option.type() == OptionType.FLOAT);
					if (!fits) {
						throw err(value, "'" + field + "' names option '" + s.value() + "', which is not " + (integral ? "an int" : "an int or float") + " option");
					}
					return new PackDefinition.Setting(fallback, s.value());
				}
			}
			if (s.value().chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_')) {
				throw err(value, "'" + field + "' must be a number, the id of an option or a calculation with them; there is no option '" + s.value() + "'");
			}
			try {
				Arithmetic.evaluate(s.value(), id -> {
					for (Option option : options) {
						if (option.id().equals(id)) {
							if (option.type() == OptionType.ENUM) {
								throw new IllegalArgumentException("'" + id + "' is an enum option, a calculation takes bool, int and float options");
							}
							if (option.dynamic()) {
								throw new IllegalArgumentException("'" + id + "' is a dynamic option");
							}
							return 1.0;
						}
					}
					if (id.startsWith(PackDefinition.Setting.FEATURE)) {
						if (!GpuFeatures.known(id.substring(PackDefinition.Setting.FEATURE.length()))) {
							throw new IllegalArgumentException("unknown GPU feature '" + id.substring(PackDefinition.Setting.FEATURE.length()) + "'");
						}
						return 1.0;
					}
					throw new IllegalArgumentException("there is no option '" + id + "'");
				});
			} catch (IllegalArgumentException e) {
				throw err(value, "'" + field + "': " + e.getMessage());
			}
			return new PackDefinition.Setting(fallback, s.value());
		}
		double number = integral ? integer(value, field) : number(value, field);
		if (number < min || number > max) {
			throw err(value, "'" + field + "' must be in [" + fmt(min) + ", " + fmt(max) + "], got " + fmt(number));
		}
		return new PackDefinition.Setting(number, null);
	}

	/** One of {@code allowed}, or the id of an enum option whose values are all among them. */
	private static PackDefinition.Choice choice(Json.@Nullable Value value, String field, String fallback, List<String> allowed, List<Option> options)
		throws PackError {
		if (value == null) {
			return new PackDefinition.Choice(fallback, null);
		}
		String word = string(value, field);
		if (allowed.contains(word)) {
			return new PackDefinition.Choice(word, null);
		}
		for (Option option : options) {
			if (option.id().equals(word)) {
				requireStatic(option, value, field);
				if (option.type() != OptionType.ENUM || !allowed.containsAll(option.values())) {
					throw err(value, "'" + field + "' names option '" + word + "', which is not an enum option with values among " + String.join(", ", allowed));
				}
				return new PackDefinition.Choice(fallback, word);
			}
		}
		throw err(value, "'" + field + "' must be one of " + String.join(", ", allowed) + " or the id of an enum option; got '" + word + "'");
	}

	private static String fmt(double v) {
		return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
	}

	private static @Nullable Integer repeat(Json.@Nullable Value value, List<Option> options, Conditions conditions) throws PackError {
		if (value == null) {
			return null;
		}
		return count(value, "repeat", MAX_REPEAT, options, conditions);
	}

	/** {@code {"buffer": ..., "offset": 0, "max": [...]}}: counts the pass reads from one of the pack's buffers when it runs. */
	private static PackDefinition.Indirect indirect(Json.Obj o, String field, String pass, int entries, int limit, List<PackDefinition.Buffer> buffers,
		List<Option> options, Conditions conditions) throws PackError {
		allowFields(o, "buffer", "offset", "max");
		if (!o.fields().containsKey("buffer") || !o.fields().containsKey("max")) {
			throw err(o, "pass '" + pass + "': '" + field + "' as an object takes its counts from a buffer: {\"buffer\": name, \"max\": [...]}");
		}
		Json.Value bufferValue = o.fields().get("buffer");
		String buffer = string(bufferValue, "buffer");
		if (!isBuffer(buffers, buffer)) {
			throw err(bufferValue, "pass '" + pass + "': '" + field + "' takes its counts from '" + buffer + "', which is not a buffer of the pack");
		}
		int offset = 0;
		if (o.fields().containsKey("offset")) {
			Json.Value at = o.fields().get("offset");
			offset = integer(at, "offset");
			if (offset < 0 || offset % 4 != 0 || offset > MAX_BUFFER_BYTES - 12) {
				throw err(at, "pass '" + pass + "': 'offset' is a byte offset into the buffer, a multiple of 4");
			}
		}
		Json.Arr maxValue = array(required(o, "max"), "max");
		if (maxValue.items().isEmpty() || maxValue.items().size() > entries) {
			throw err(maxValue, "pass '" + pass + "': '" + field + "' needs 'max' with 1 to " + entries + " entries, the largest count the buffer may give for each");
		}
		List<Integer> max = new ArrayList<>();
		for (Json.Value v : maxValue.items()) {
			max.add(count(v, field + " max", limit, options, conditions));
		}
		return new PackDefinition.Indirect(buffer, offset, List.copyOf(max));
	}

	/** The largest draw an indirect {@code draw} may make. */
	private static PackDefinition.Draw indirectDraw(Json.Obj at, PackDefinition.Indirect indirect) throws PackError {
		int vertices = indirect.max().getFirst();
		int instances = indirect.max().size() > 1 ? indirect.max().get(1) : 1;
		if (vertices < 3) {
			throw err(at, "the largest vertex count of 'draw' must be at least 3");
		}
		if ((long) vertices * instances > 1 << 24) {
			throw err(at, "'draw' may exceed " + (1 << 24) + " vertices across all instances");
		}
		return new PackDefinition.Draw(vertices - vertices % 3, instances);
	}

	/** {@code "generated"} of a terrain, translucent or shadow pass, or null if it has none or its {@code enabled} turns it off. */
	private static PackDefinition.@Nullable Generated generated(Json.@Nullable Value value, String pass, @Nullable String ownFragment, List<String> colors,
		PackSource source, Conditions conditions, List<PackDefinition.Buffer> buffers, List<Option> options) throws PackError {
		if (value == null || value instanceof Json.Null) {
			return null;
		}
		Json.Obj o = object(value, "generated");
		allowFields(o, "vertex", "geometry", "fragment", "writes", "blend", "enabled", "draw");
		if (!o.fields().containsKey("vertex")) {
			throw err(o, "pass '" + pass + "': 'generated' needs its own vertex shader, which makes the triangles");
		}
		Json.Value at = required(o, "draw");
		PackDefinition.Indirect indirect = null;
		PackDefinition.Draw draw;
		if (at instanceof Json.Obj spec) {
			indirect = indirect(spec, "draw", pass, 2, 1 << 24, buffers, options, conditions);
			draw = indirectDraw(spec, indirect);
		} else {
			draw = draw(at, options, conditions);
		}
		PackDefinition.Program program = readProgram(o, pass, colors, null, ownFragment, source);
		return conditions.test(o.fields().get("enabled")) ? new PackDefinition.Generated(program, draw, indirect) : null;
	}

	/** {@code "update"}: {@code "once"}, or when the pass runs again. */
	private static PackDefinition.@Nullable Update update(Json.@Nullable Value value, String pass, List<Option> options) throws PackError {
		if (value == null) {
			return null;
		}
		if (!SHADER_NAME.matcher(pass).matches() || GLSL_RESERVED.contains(pass) || pass.startsWith("gl_") || reservedForLumaris(pass)) {
			throw err(value, "pass '" + pass + "': a pass with 'update' needs a name shaders can use (letters, digits and _), its age is frame.age." + pass);
		}
		if (value instanceof Json.Str s) {
			if (!s.value().equals("once")) {
				throw err(value, "pass '" + pass + "': 'update' is \"once\" or an object with every, moved, turned, sun, weather and world");
			}
			return new PackDefinition.Update(null, null, null, null, null, false);
		}
		Json.Obj o = object(value, "update");
		allowFields(o, "every", "moved", "turned", "sun", "weather", "world");
		Map<String, Json.Value> f = o.fields();
		return new PackDefinition.Update(
			f.containsKey("every") ? setting(f.get("every"), "every", 1, 1, MAX_UPDATE_FRAMES, true, options) : null,
			f.containsKey("moved") ? setting(f.get("moved"), "moved", 1, 0, 4096, false, options) : null,
			f.containsKey("turned") ? setting(f.get("turned"), "turned", 1, 0, 180, false, options) : null,
			f.containsKey("sun") ? setting(f.get("sun"), "sun", 1, 0, 180, false, options) : null,
			f.containsKey("weather") ? setting(f.get("weather"), "weather", 0.1, 0, 1, false, options) : null,
			f.containsKey("world") && bool(f.get("world"), "world"));
	}

	/**
	 * What a pass with {@code update} writes must keep its contents while the pass does not run: nothing clears it, nothing else writes it,
	 * and it has no second image for history.
	 */
	private static void checkUpdates(List<Pass> passes, List<Resource> resources, List<PackDefinition.Buffer> buffers, PackDefinition.@Nullable VoxelVolume voxels,
		Json.Obj root) throws PackError {
		for (Pass pass : passes) {
			if (pass.update() == null) {
				continue;
			}
			String where = "pass '" + pass.name() + "' has 'update', so ";
			if (pass.update().world() && voxels == null) {
				throw new PackError(PACK_JSON, pass.line(), where + "its 'world' trigger needs 'world_voxels': the volume says how far it looks");
			}
			for (String out : pass.writes()) {
				if (out.equals(PackDefinition.SCENE_COLOR)) {
					throw new PackError(PACK_JSON, pass.line(), where + "it cannot write scene_color, which is new in every frame");
				}
				Resource r = resources.stream().filter(x -> x.name().equals(out)).findFirst().orElse(null);
				PackDefinition.Buffer b = buffers.stream().filter(x -> x.name().equals(out)).findFirst().orElse(null);
				if (r != null && (r.clear() != null || r.history())) {
					throw new PackError(PACK_JSON, pass.line(), where + "'" + out + "' must keep what it wrote: give it no " + (r.history() ? "history" : "clear"));
				}
				if (b != null && b.clear()) {
					throw new PackError(PACK_JSON, pass.line(), where + "buffer '" + out + "' must keep what it wrote: give it no clear");
				}
				for (Pass other : passes) {
					if (other != pass && other.writes().contains(out)) {
						throw new PackError(PACK_JSON, pass.line(), where + "it must be the only pass that writes '" + out + "', and '" + other.name() + "' writes it too");
					}
				}
			}
		}
	}

	private static PackDefinition.Draw draw(Json.Value value, List<Option> options, Conditions conditions) throws PackError {
		List<Json.Value> args = array(value, "draw").items();
		if (args.isEmpty() || args.size() > 2) {
			throw err(value, "'draw' needs [vertices] or [vertices, instances]");
		}
		int limit = 1 << 24;
		int vertices = count(args.getFirst(), "draw vertices", limit, options, conditions);
		int instances = args.size() == 2 ? count(args.get(1), "draw instances", limit, options, conditions) : 1;
		if (vertices % 3 != 0) {
			throw err(args.getFirst(), "draw vertices must be a multiple of 3");
		}
		if ((long) vertices * instances > limit) {
			throw err(value, "'draw' exceeds " + limit + " vertices across all instances");
		}
		return new PackDefinition.Draw(vertices, instances);
	}

	private static int count(Json.Value value, String field, int max, List<Option> options, Conditions conditions) throws PackError {
		PackDefinition.Setting count = setting(value, field, 1, 1, max, true, options);
		if (count.option() == null) {
			return (int) count.value();
		}
		return (int) Math.clamp(Math.round(conditions.value(count)), 1, max);
	}

	/** A whole number: given as it is, or worked out from the options and clamped to the range. */
	private static int whole(Json.Value value, String field, int min, int max, List<Option> options, Conditions conditions) throws PackError {
		PackDefinition.Setting number = setting(value, field, min, min, max, true, options);
		return number.option() == null ? (int) number.value() : (int) Math.clamp(Math.round(conditions.value(number)), min, max);
	}

	private static Mip mip(Json.Value at, @Nullable Integer repeat) throws PackError {
		if (at instanceof Json.Num) {
			return new Mip(integer(at, "mip"), 0);
		}
		var match = MIP.matcher(string(at, "mip"));
		if (!match.matches()) {
			throw err(at, "'mip' expects a level like 0, i, i+1, r or r+1");
		}
		try {
			if (match.group(3) != null) {
				return new Mip(Integer.parseInt(match.group(3)), 0);
			}
			if (repeat == null) {
				throw err(at, "mip '" + match.group() + "' needs 'repeat' on this pass");
			}
			int offset = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
			if (offset > 30) {
				throw err(at, "mip offset is too large");
			}
			if (repeat == 1) {
				return new Mip(offset, 0);
			}
			return match.group(1).equals("i") ? new Mip(offset, 1) : new Mip(offset + repeat - 1, -1);
		} catch (NumberFormatException e) {
			throw err(at, "mip level is too large");
		}
	}

	private static void checkMip(Json.Value at, List<Resource> resources, String name, Mip mip, int count, boolean write) throws PackError {
		Resource r = resources.stream().filter(resource -> resource.name().equals(name)).findFirst().orElse(null);
		if (r == null || r.mipmaps() == Mipmaps.NONE || write && r.mipmaps() != Mipmaps.MANUAL) {
			throw err(at, "'" + name + "': " + (write ? "writing a mip needs \"mipmaps\": \"manual\"" : "selecting a mip needs a resource with mipmaps"));
		}
		int max = 30;
		if (r.size() != null && r.size().stream().noneMatch(v -> v.option() != null)) {
			int largest = r.size().stream().mapToInt(v -> (int) v.value()).max().orElseThrow();
			max = 31 - Integer.numberOfLeadingZeros(largest);
		}
		if (mip.first() < 0 || mip.highest(count) > max) {
			throw err(at, "'" + name + "': mip levels must be between 0 and " + max + " on every iteration");
		}
	}

	private static boolean conflicts(List<Input> inputs, List<Resource> resources, String name, Mip target, int count) {
		for (Input input : inputs) {
			if (input.resource().equals(name) && (input.mip().overlaps(target, count) || find(resources, name).mipmaps() != Mipmaps.MANUAL)) {
				return true;
			}
		}
		return false;
	}

	private static Input parseInput(Json.Value value, @Nullable Integer repeat, List<Resource> resources) throws PackError {
		if (value instanceof Json.Str s) {
			return new Input(s.value(), false, false, PackDefinition.Wrap.CLAMP);
		}
		Json.Obj o = object(value, "input");
		allowFields(o, "resource", "filter", "compare", "wrap", "mip", "as");
		String resource = string(required(o, "resource"), "resource");
		boolean nearest = false;
		if (o.fields().containsKey("filter")) {
			Json.Value filterValue = o.fields().get("filter");
			String filter = string(filterValue, "filter");
			nearest = switch (filter) {
				case "nearest" -> true;
				case "linear" -> false;
				default -> throw err(filterValue, "unknown filter '" + filter + "' (expected linear or nearest)");
			};
		}
		boolean compare = o.fields().containsKey("compare") && bool(o.fields().get("compare"), "compare");
		PackDefinition.Wrap wrap = PackDefinition.Wrap.CLAMP;
		if (o.fields().containsKey("wrap")) {
			Json.Value wrapValue = o.fields().get("wrap");
			wrap = switch (string(wrapValue, "wrap")) {
				case "clamp" -> PackDefinition.Wrap.CLAMP;
				case "repeat" -> PackDefinition.Wrap.REPEAT;
				case "mirror" -> PackDefinition.Wrap.MIRROR;
				default -> throw err(wrapValue, "unknown wrap '" + string(wrapValue, "wrap") + "' (expected clamp, repeat or mirror)");
			};
		}
		Json.Value at = o.fields().get("mip");
		Input input = new Input(resource, nearest, compare, wrap, at == null ? Mip.ALL : mip(at, repeat));
		if (at != null) {
			checkMip(at, resources, input.baseName(), input.mip(), repeat == null ? 1 : repeat, false);
		}
		return input;
	}

	/** A program for one kind of geometry, or null if the pass has none or its {@code enabled} turns it off. */
	private static PackDefinition.@Nullable Program program(Json.@Nullable Value value, String what, String pass, List<String> colors, PackSource source,
		Conditions conditions) throws PackError {
		if (value == null || value instanceof Json.Null) {
			return null;
		}
		if (value instanceof Json.Bool b && !b.value()) {
			return null;
		}
		// the path of a fragment shader, or true for a program that is all Lumaris's own
		Json.Obj o = value instanceof Json.Str path ? new Json.Obj(Map.of("fragment", path), Map.of("fragment", path.line()), path.line())
			: value instanceof Json.Bool ? new Json.Obj(Map.of(), Map.of(), value.line()) : object(value, what);
		allowFields(o, "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend", "enabled");
		String vertex = switch (what) {
			case "entities", "shadow entities", "hand" -> ShaderCompiler.BUILTIN_ENTITY_VERTEX;
			case "translucent" -> ShaderCompiler.BUILTIN_TERRAIN_VERTEX;
			default -> ShaderCompiler.BUILTIN_GAME_VERTEX;
		};
		for (PackDefinition.GameCategory category : PackDefinition.GameCategory.values()) {
			if (what.equals(category.key) && (o.fields().containsKey("tess_control") || o.fields().containsKey("tess_evaluation"))) {
				throw err(value, "pass '" + pass + "': " + what + " cannot be tessellated");
			}
		}
		boolean enabled = conditions.test(o.fields().get("enabled"));
		PackDefinition.Program program = readProgram(o, pass, colors, vertex, what.equals("shadow entities") ? ShaderCompiler.BUILTIN_ENTITY_SHADOW : null, source);
		return enabled ? program : null;
	}

	/** The names in a pass's {@code outputs} that are colour attachments, before the outputs themselves are checked. */
	private record Named(@Nullable String name, Json.Value value) {}

	/**
	 * {@code ["lit", ...]}, or {@code {"scene": "lit", ...}} to say what the shaders call them. {@code "as"} does that for one entry of a
	 * list: {@code {"resource": "shadow_depth", "compare": true, "as": "shadow_map"}}.
	 */
	private static List<Named> named(Json.Value value, String what) throws PackError {
		List<Named> out = new ArrayList<>();
		if (value instanceof Json.Obj o) {
			limit(value, what, o.fields().size());
			for (Map.Entry<String, Json.Value> entry : o.fields().entrySet()) {
				if (entry.getValue() instanceof Json.Obj spec && spec.fields().containsKey("as")) {
					throw err(spec.fields().get("as"), "leave out 'as': the shaders already call this '" + entry.getKey() + "'");
				}
				out.add(new Named(shaderName(entry.getValue(), entry.getKey(), what), entry.getValue()));
			}
			return out;
		}
		if (!(value instanceof Json.Arr list)) {
			throw err(value, "'" + what + "' must be an array of resources, or an object with the shader's name for each");
		}
		limit(value, what, list.items().size());
		// the names of the entries without "as"
		Set<String> taken = new HashSet<>();
		for (Json.Value item : list.items()) {
			Json.Value resource = item instanceof Json.Obj spec ? spec.fields().containsKey("as") ? null : spec.fields().get("resource") : item;
			if (resource instanceof Json.Str s) {
				taken.add(s.value().replace(':', '_'));
			}
		}
		for (Json.Value item : list.items()) {
			if (item instanceof Json.Obj spec && spec.fields().containsKey("as")) {
				Json.Value as = spec.fields().get("as");
				if (!taken.add(string(as, "as"))) {
					throw err(as, "'" + what + "' has two entries called '" + string(as, "as") + "'");
				}
				Map<String, Json.Value> fields = new LinkedHashMap<>(spec.fields());
				Map<String, Integer> lines = new LinkedHashMap<>(spec.keyLines());
				fields.remove("as");
				lines.remove("as");
				out.add(new Named(shaderName(as, string(as, "as"), what), new Json.Obj(fields, lines, spec.line())));
			} else {
				out.add(new Named(null, item));
			}
		}
		return out;
	}

	private static String shaderName(Json.Value at, String name, String what) throws PackError {
		if (!SHADER_NAME.matcher(name).matches() || name.startsWith("gl_") || reservedForLumaris(name)) {
			throw err(at, "'" + what + "' names '" + name + "', which cannot be the name of a variable in a shader");
		}
		return name;
	}

	private static List<String> colorNames(Json.@Nullable Value outputs) {
		List<String> names = new ArrayList<>();
		if (outputs instanceof Json.Arr || outputs instanceof Json.Obj) {
			for (Json.Value out : outputs instanceof Json.Arr list ? list.items() : ((Json.Obj) outputs).fields().values()) {
				if (out instanceof Json.Obj target) {
					out = target.fields().get("resource");
				}
				if (out instanceof Json.Str s && !s.value().equals(PackDefinition.TRANSLUCENT_DEPTH) && !s.value().equals(PackDefinition.SHADOW_DEPTH)
					&& !s.value().equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)) {
					names.add(s.value());
				}
			}
		}
		return names;
	}

	/**
	 * The shaders, {@code writes} and {@code blend} of a pass or of a program inside one. {@code ownVertex}, {@code ownFragment}: Lumaris's
	 * shaders for what the pack leaves out; its fragment shaders write only depth.
	 */
	private static PackDefinition.Program readProgram(Json.Obj o, String pass, List<String> colors, @Nullable String ownVertex, @Nullable String ownFragment,
		PackSource source) throws PackError {
		String vertex = o.fields().containsKey("vertex") ? shaderPath(o.fields().get("vertex"), source) : ownVertex;
		boolean depthOnly = ownFragment != null && !o.fields().containsKey("fragment");
		String fragment = depthOnly ? ownFragment : shaderPath(required(o, "fragment"), source);
		String geometry = o.fields().containsKey("geometry") ? shaderPath(o.fields().get("geometry"), source) : null;
		String tessControl = o.fields().containsKey("tess_control") ? shaderPath(o.fields().get("tess_control"), source) : null;
		String tessEvaluation = o.fields().containsKey("tess_evaluation") ? shaderPath(o.fields().get("tess_evaluation"), source) : null;
		if ((tessControl == null) != (tessEvaluation == null)) {
			throw err(o.fields().get(tessControl != null ? "tess_control" : "tess_evaluation"), "pass '" + pass
				+ "': tessellation needs both 'tess_control' and 'tess_evaluation'");
		}
		List<String> writes = null;
		if (o.fields().containsKey("writes")) {
			writes = new ArrayList<>();
			for (Json.Value v : array(o.fields().get("writes"), "writes").items()) {
				writes.add(colorOutput(v, string(v, "writes"), "writes", pass, colors));
			}
			writes = List.copyOf(writes);
		}
		Map<String, PackDefinition.Blend> blend = new HashMap<>();
		Json.Value blendValue = o.fields().get("blend");
		if (blendValue instanceof Json.Obj perOutput) {
			for (Map.Entry<String, Json.Value> entry : perOutput.fields().entrySet()) {
				blend.put(colorOutput(entry.getValue(), entry.getKey(), "blend", pass, colors), blend(entry.getValue(), pass));
			}
		} else if (blendValue != null) {
			PackDefinition.Blend all = blend(blendValue, pass);
			for (String out : colors) {
				blend.put(out, all);
			}
		}
		return new PackDefinition.Program(vertex, tessControl, tessEvaluation, geometry, fragment, depthOnly ? List.of() : writes, Map.copyOf(blend));
	}

	private static String colorOutput(Json.Value at, String name, String field, String pass, List<String> colors) throws PackError {
		if (!colors.contains(name)) {
			throw err(at, "pass '" + pass + "': '" + field + "' names '" + name + "', which is not one of the pass's colour outputs (" + String.join(", ", colors) + ")");
		}
		return name;
	}

	/** A preset or {@code [srcColor, dstColor, srcAlpha, dstAlpha]}. */
	private static PackDefinition.Blend blend(Json.Value value, String pass) throws PackError {
		if (value instanceof Json.Arr list) {
			if (list.items().size() != 4) {
				throw err(value, "pass '" + pass + "': 'blend' factors are [source colour, destination colour, source alpha, destination alpha]");
			}
			List<PackDefinition.BlendFactor> factors = new ArrayList<>();
			for (Json.Value v : list.items()) {
				PackDefinition.BlendFactor factor = PackDefinition.BlendFactor.byId(string(v, "blend"));
				if (factor == null) {
					throw err(v, "pass '" + pass + "': unknown blend factor '" + string(v, "blend") + "' (known: " + String.join(", ",
						java.util.Arrays.stream(PackDefinition.BlendFactor.values()).map(x -> x.name().toLowerCase(java.util.Locale.ROOT)).toList()) + ")");
				}
				factors.add(factor);
			}
			return new PackDefinition.Blend(true, PackDefinition.BlendOp.ADD, factors.get(0), factors.get(1), factors.get(2), factors.get(3));
		}
		PackDefinition.Blend preset = PackDefinition.Blend.PRESETS.get(string(value, "blend"));
		if (preset == null) {
			throw err(value, "pass '" + pass + "': unknown blend '" + string(value, "blend") + "' (expected one of "
				+ String.join(", ", PackDefinition.Blend.PRESETS.keySet().stream().sorted().toList()) + ", or four factors)");
		}
		return preset;
	}

	private static String shaderPath(Json.Value value, PackSource source) throws PackError {
		String path = string(value, "shader path");
		String normalized;
		try {
			normalized = PackSource.normalize(path);
		} catch (PackError e) {
			throw err(value, e.detail());
		}
		if (!source.exists(normalized)) {
			throw err(value, "shader " + source.missing(normalized));
		}
		return normalized;
	}

	private static Resource find(List<Resource> resources, String name) {
		for (Resource r : resources) {
			if (r.name().equals(name)) {
				return r;
			}
		}
		throw new IllegalStateException("resource " + name);
	}

	private static boolean isBuffer(List<PackDefinition.Buffer> buffers, String name) {
		return buffers.stream().anyMatch(buffer -> buffer.name().equals(name));
	}

	private static void noRange(Json.Obj o, String id, @Nullable Double min, @Nullable Double max) throws PackError {
		if (min != null || max != null) {
			throw err(o, "option '" + id + "': min/max are only allowed for int and float options");
		}
	}

	private static void noValues(Json.Obj o, String id) throws PackError {
		if (o.fields().containsKey("values")) {
			throw err(o, "option '" + id + "': 'values' is only allowed for enum and number options");
		}
	}

	/** The numbers in 'values' of an int or float option: the only values it takes, cycled through on the options screen. */
	private static List<Double> steps(Json.Obj o, String id, @Nullable Double min, @Nullable Double max, boolean integral) throws PackError {
		Json.Value valuesValue = o.fields().get("values");
		if (valuesValue == null) {
			return List.of();
		}
		if (min != null || max != null) {
			throw err(o, "option '" + id + "': 'values' lists every value it can take, leave out min and max");
		}
		List<Double> steps = new ArrayList<>();
		for (Json.Value v : limitedArray(valuesValue, "values").items()) {
			double step = integral ? integer(v, "value") : (float) number(v, "value");
			if (steps.contains(step)) {
				throw err(v, "option '" + id + "': duplicate value " + fmt(step));
			}
			steps.add(step);
		}
		if (steps.isEmpty()) {
			throw err(valuesValue, "option '" + id + "': 'values' is empty");
		}
		return List.copyOf(steps);
	}

	private static void checkRange(Json.Value at, String id, @Nullable Double min, @Nullable Double max, double value) throws PackError {
		if (min != null && value < min || max != null && value > max) {
			throw err(at, "option '" + id + "': default " + fmt(value) + " is " + (min != null && value < min ? "less than min " + fmt(min) : "more than max " + fmt(max))
				+ " (as a list: [default, min, max])");
		}
	}

	private static void checkStep(Json.Value at, String id, List<Double> steps, double value) throws PackError {
		if (!steps.isEmpty() && !steps.contains(value)) {
			throw err(at, "option '" + id + "': " + fmt(value) + " is not one of its values " + steps.stream().map(PackParser::fmt).toList());
		}
	}

	/** Registers the name something gets in shaders, so that a clash is an error in pack.json and not a puzzling one in a shader. */
	private static void declare(Map<String, String> constants, Json.Value at, String constant, String what) throws PackError {
		if (GLSL_RESERVED.contains(constant) || constant.startsWith("gl_") || reservedForLumaris(constant)) {
			throw err(at, what + " cannot have this name: '" + constant + "' is reserved by GLSL or used by Lumaris's shader code");
		}
		String other = constants.putIfAbsent(constant, what);
		if (other != null) {
			throw err(at, what + " clashes with " + other + ": both would be '" + constant + "' in shaders");
		}
	}

	/** What Lumaris adds to shaders after version 1 of the format is named like this, so packs keep off it (FORMAT.md §2.2). */
	public static boolean reservedForLumaris(String name) {
		return name.regionMatches(true, 0, "lumaris", 0, "lumaris".length());
	}

	private static void checkName(Json.Value value, String name, String what) throws PackError {
		if (!NAME.matcher(name).matches()) {
			throw err(value, what + " '" + name + "' must match [a-z][a-z0-9_]*");
		}
	}

	private static void allowFields(Json.Obj o, String... allowed) throws PackError {
		Set<String> set = Set.of(allowed);
		for (Map.Entry<String, Integer> key : o.keyLines().entrySet()) {
			if (!set.contains(key.getKey())) {
				String newer = runtimeVersion != null ? "; if it is not a typo, the pack may need a newer Lumaris than " + runtimeVersion : "";
				throw new PackError(PACK_JSON, key.getValue(), "unknown field '" + key.getKey() + "' (allowed: " + String.join(", ", allowed) + ")" + newer);
			}
		}
	}

	private static void checkFormatVersion(Json.Value value) throws PackError {
		int version = integer(value, "format_version");
		if (version != FORMAT_VERSION) {
			throw err(value, "this pack is made for version " + version + " of the pack format, this Lumaris" + (runtimeVersion != null ? " (" + runtimeVersion + ")" : "")
				+ " reads version " + FORMAT_VERSION + ": " + (version > FORMAT_VERSION ? "update Lumaris" : "the pack needs an update"));
		}
	}

	/** {@code "min_lumaris": "0.6"}: the oldest Lumaris that has everything the pack uses. */
	private static void checkMinLumaris(Json.@Nullable Value value) throws PackError {
		if (value == null) {
			return;
		}
		String wanted = string(value, "min_lumaris");
		if (!wanted.matches("\\d+(\\.\\d+){0,2}")) {
			throw err(value, "'min_lumaris' is a version like \"0.6\" or \"1.2.0\", not '" + wanted + "'");
		}
		if (runtimeVersion != null && compareVersions(runtimeVersion, wanted) < 0) {
			throw err(value, "this pack needs Lumaris " + wanted + " or newer, this is " + runtimeVersion + ": update Lumaris");
		}
	}

	/** Compares dotted versions by their numbers; anything after '-' or '+' is ignored. */
	static int compareVersions(String a, String b) {
		String[] x = a.split("[-+]", 2)[0].split("\\.");
		String[] y = b.split("[-+]", 2)[0].split("\\.");
		for (int i = 0; i < Math.max(x.length, y.length); i++) {
			int p = i < x.length ? parseVersionPart(x[i]) : 0;
			int q = i < y.length ? parseVersionPart(y[i]) : 0;
			if (p != q) {
				return Integer.compare(p, q);
			}
		}
		return 0;
	}

	private static int parseVersionPart(String part) {
		try {
			return Integer.parseInt(part);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static Json.Value required(Json.Obj o, String field) throws PackError {
		Json.Value v = o.fields().get(field);
		if (v == null) {
			throw err(o, "missing required field '" + field + "'");
		}
		return v;
	}

	private static Json.Obj object(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Obj o) {
			return o;
		}
		throw err(v, what + " must be an object");
	}

	private static Json.Arr array(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Arr a) {
			return a;
		}
		throw err(v, "'" + what + "' must be an array");
	}

	private static Json.Arr limitedArray(Json.Value v, String what) throws PackError {
		Json.Arr a = array(v, what);
		limit(v, what, a.items().size());
		return a;
	}

	private static void limit(Json.Value at, String what, int entries) throws PackError {
		if (entries > MAX_ENTRIES) {
			throw err(at, "'" + what + "' has more than " + MAX_ENTRIES + " entries");
		}
	}

	private static String string(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Str s) {
			return s.value();
		}
		throw err(v, "'" + what + "' must be a string");
	}

	private static double number(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Num n) {
			return n.value();
		}
		throw err(v, "'" + what + "' must be a number");
	}

	private static int radius(Json.Value v, List<Option> options, Conditions conditions) throws PackError {
		int blocks = whole(v, "world_voxels.radius", 16, 128, options, conditions);
		if (v instanceof Json.Num && blocks % 16 != 0) {
			throw err(v, "world_voxels.radius must be multiples of 16 from 16 to 128");
		}
		// what comes out of an option goes to the nearest one
		return (blocks + 8) / 16 * 16;
	}

	private static int integer(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Num n && n.integral()) {
			return (int) n.value();
		}
		throw err(v, "'" + what + "' must be an integer");
	}

	private static boolean bool(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Bool b) {
			return b.value();
		}
		throw err(v, "'" + what + "' must be true or false");
	}

	private static PackError err(Json.Value at, String message) {
		return new PackError(PACK_JSON, at.line(), message);
	}
}
