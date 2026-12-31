package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.api.LumarisMaterials;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BiomeGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlockGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.DimensionGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Draw;
import io.github.sn4rmy.lumaris.pack.PackDefinition.EntityGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Names;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Page;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ItemGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ParticleGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Profile;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** Parses and validates pack.json against format version 0: the sections one after another, most of them in classes of their own. */
public final class PackParser {
	public static final String PACK_JSON = "pack.json";
	private static final int FORMAT_VERSION = 0;
	/** The version of the running mod, set when the client starts; null in tools that run without it (no version checks then). */
	public static volatile @Nullable String runtimeVersion;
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
	public static final double MIN_SHADOW_DISTANCE = 16.0;
	public static final double MAX_SHADOW_DISTANCE = 1024.0;
	public static final double MAX_SHADOW_LIGHT_STEP = 10.0;
	public static final int MAX_SHADOW_CASCADES = 4;
	public static final int MAX_CASCADE_INTERVAL = 8;
	public static final int MAX_UPDATE_FRAMES = 1024;
	public static final double MAX_SUN_TILT = 90.0;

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

	private final PackSource source;
	private final Environment environment;
	private final PackShorthand shorthand;
	private final PackNames names = new PackNames();
	/** pack.json with its short forms written out. */
	private final Json.Obj root;

	private PackParser(PackSource source, Environment environment) throws PackError {
		this.source = source;
		this.environment = environment;
		if (!source.exists(PACK_JSON)) {
			throw new PackError(PACK_JSON, "missing pack.json at the root of pack '" + source.id() + "'" + source.hint(PACK_JSON));
		}
		Json.Obj file = object(Json.parse(PACK_JSON, source.read(PACK_JSON)), "pack.json root");
		// versions before anything else: a pack for a newer Lumaris should say so, not fail on a field or a short form this one does not know
		checkMinLumaris(file.get("min_lumaris"));
		checkFormatVersion(required(file, "format_version"));
		this.shorthand = new PackShorthand(source);
		this.root = this.shorthand.expand(file);
		allowFields(this.root, "format_version", "min_lumaris", "name", "description", "options", "profiles", "resources", "passes", "final", "jitter", "block_groups", "entity_groups", "particle_groups", "item_groups", "hide",
			"requires", "dimensions", "biome_groups", "pages", "option_macros", "sun_tilt", "fog_culling", "directional_shade", "wetness_time", "hand_light", "world_voxels", "world_entities", "world_particles", "world_changes", "world_rays", "mod_materials");
	}

	public static PackDefinition parse(PackSource source) throws PackError {
		return parse(source, Environment.DEFAULT);
	}

	/** The pack as it runs in {@code environment}: passes and programs that are not enabled there are left out. */
	public static PackDefinition parse(PackSource source, Environment environment) throws PackError {
		PackDefinition pack = new PackParser(source, environment).read();
		if (environment.upscaler() != null && !pack.upscales()) {
			// nothing enlarges the picture, so the world is drawn at full size and "upscaling" is false
			return new PackParser(source, new Environment(environment.optionValues(), environment.dimension(), environment.features())).read();
		}
		return pack;
	}

	private PackDefinition read() throws PackError {
		// carried out by PackShorthand
		bool(this.root, "option_macros", false);
		String name = string(required(this.root, "name"), "name");
		String description = text(this.root, "description");
		List<Option> options = section("options", value -> OptionsParser.options(value, this.names));
		List<Page> pages = section("pages", value -> OptionsParser.pages(value, options));
		List<DimensionGroup> dimensions = GroupsParser.dimensions(this.root.get("dimensions"), this.names);
		String dimension = PackDefinition.dimensionGroup(dimensions, this.environment.dimension());
		List<Profile> profiles = section("profiles", value -> OptionsParser.profiles(value, options));
		List<String> dimensionNames = new ArrayList<>(List.of(PackDefinition.DEFAULT_DIMENSION));
		dimensions.forEach(group -> dimensionNames.add(group.name()));
		Conditions conditions = new Conditions(options, this.environment.optionValues().apply(options, profiles), dimensionNames, dimension,
			this.environment.features(), this.environment.upscaler());
		Numbers numbers = new Numbers(options, conditions);
		ResourcesParser resources = new ResourcesParser(this.root.get("resources"), numbers, this.source);
		WorldParser world = new WorldParser(this.root, numbers, conditions, resources.buffers);
		Json.Value passesValue = required(this.root, "passes");
		PassesParser passes = new PassesParser(passesValue, resources, numbers, conditions, this.source);
		if (world.raysOff()) {
			// the passes go without, and their shaders see that LUMARIS_RAYS is missing
			passes.withoutStorage(PackDefinition.WORLD_RAYS);
			resources.buffers.remove(PackDefinition.WORLD_RAYS);
		}
		passes.checkUpdates(world.voxels() != null);
		String finalResource = finalResource(resources);

		String jitter = numbers.jitter(this.root.get("jitter"));
		List<BlockGroup> blockGroups = section("block_groups", value -> GroupsParser.blocks(value, this.names));
		List<EntityGroup> entityGroups = section("entity_groups", value -> GroupsParser.entities(value, this.names));
		List<ParticleGroup> particleGroups = section("particle_groups", value -> GroupsParser.particles(value, this.names));
		List<ItemGroup> itemGroups = section("item_groups", value -> GroupsParser.items(value, this.names));
		boolean modMaterials = bool(this.root, "mod_materials", false);
		if (modMaterials) {
			addModMaterials(blockGroups, entityGroups);
		}
		VoxelVolume voxels = world.voxels(blockGroups);
		PackDefinition.RayVolume rays = world.rays(blockGroups, passes.passes.stream().filter(p -> p.type() == PassType.TERRAIN).findFirst().orElse(null));
		List<BiomeGroup> biomeGroups = section("biome_groups", value -> GroupsParser.biomes(value, this.names));
		Setting sunTilt = this.root.has("sun_tilt") ? numbers.setting(this.root.get("sun_tilt"), "sun_tilt", 0.0, -MAX_SUN_TILT, MAX_SUN_TILT, false) : null;
		boolean handLight = this.root.has("hand_light") && conditions.test(this.root.get("hand_light"), "hand_light");
		Set<String> hide = hide(conditions, particleGroups);
		List<String> requires = requires();

		finalResource = passes.bypass(finalResource);
		Set<String> displaySized = passes.displaySized();
		boolean upscales = !displaySized.isEmpty() && (finalResource != null ? displaySized.contains(finalResource)
			: passes.passes.stream().anyMatch(p -> p.outputs().contains(PackDefinition.SCENE_COLOR) && PassesParser.readsAny(p, displaySized)));
		Upscaler upscaler = upscales ? this.environment.upscaler() : null;
		if (upscaler == null) {
			finalResource = passes.withoutUpscale(finalResource);
		} else {
			passes.upscaleWith(upscaler);
		}
		Set<String> unwritten = passes.unwritten();
		// what a pass can read before any pass has written it
		Set<String> ready = new HashSet<>(unwritten);
		resources.images.values().stream().filter(image -> image.file() != null).forEach(image -> ready.add(image.name()));
		resources.buffers.keySet().stream().filter(PackDefinition::isWorldBuffer).forEach(ready::add);
		List<Pass> all = new ArrayList<>(passes.passes);
		if (all.stream().anyMatch(p -> p.outputs().contains(PackDefinition.MOTION) || p.inputs().stream().anyMatch(i -> i.resource().equals(PackDefinition.MOTION)))) {
			resources.images.put(PackDefinition.MOTION, new Resource(PackDefinition.MOTION, TextureFormat.RG16F, Setting.ONE, null, false, null, false, Mipmaps.NONE, null, 1));
			// right before the pack's first pass that adds to it: whoever is listed earlier still reads the finished motion
			int writer = 0;
			while (writer < all.size() && !all.get(writer).outputs().contains(PackDefinition.MOTION)) {
				writer++;
			}
			all.add(writer < all.size() ? writer : 0, motionPass());
		}
		RenderGraph.Result graph = RenderGraph.build(all, finalResource, this.root.has("final") ? this.root.get("final") : passesValue, ready);
		return new PackDefinition(this.source.id(), name, description != null ? description : "", List.copyOf(options), List.copyOf(profiles),
			List.copyOf(resources.images.values()), List.copyOf(all), graph.schedule(), graph.unused(), finalResource, jitter, List.copyOf(blockGroups),
			List.copyOf(entityGroups), List.copyOf(particleGroups), List.copyOf(itemGroups), hide, graph.worldSlot(), requires, List.copyOf(resources.buffers.values()), voxels, rays,
			modMaterials, bool(this.root, "directional_shade", true), bool(this.root, "fog_culling", false), wetnessTime(this.root.get("wetness_time")),
			List.copyOf(biomeGroups), sunTilt, handLight, List.copyOf(dimensions), dimension, List.copyOf(passes.disabled), unwritten, pages, upscales, upscaler, displaySized, null);
	}

	private interface Section<T> {
		T parse(Json.@Nullable Value value) throws PackError;
	}

	/** Parses a section that may be in a file of its own. */
	private <T> T section(String name, Section<T> parser) throws PackError {
		return this.shorthand.in(name, () -> parser.parse(this.root.get(name)));
	}

	private @Nullable String finalResource(ResourcesParser resources) throws PackError {
		Json.Value value = this.root.get("final");
		if (value == null) {
			return null;
		}
		String name = string(value, "final");
		Resource image = resources.images.get(name);
		if (image == null) {
			throw err(value, "'final' must name a pack resource, '" + name + "' is not one");
		}
		if (image.file() != null) {
			throw err(value, "'final' cannot be a resource loaded from a file");
		}
		if (image.format().integer()) {
			throw err(value, "'final' cannot be an integer resource ('" + name + "' is " + image.format().id() + ")");
		}
		return name;
	}

	/** Groups without a name for the blocks and entities that mods give a material ({@link LumarisMaterials}). */
	private void addModMaterials(List<BlockGroup> blocks, List<EntityGroup> entities) throws PackError {
		materials(false).forEach((material, ids) -> blocks.add(new BlockGroup("", List.copyOf(ids), material)));
		materials(true).forEach((material, ids) -> entities.add(new EntityGroup("", List.copyOf(ids), material)));
		if (blocks.size() > GroupsParser.MAX_BLOCK_GROUPS || entities.size() > GroupsParser.MAX_ENTITY_GROUPS) {
			throw err(this.root.get("mod_materials"), "too many groups including mod materials (maximum 65535 of each kind)");
		}
	}

	private static Map<LumarisMaterials.Material, List<String>> materials(boolean entity) {
		Map<LumarisMaterials.Material, List<String>> groups = new LinkedHashMap<>();
		LumarisMaterials.snapshot(entity).forEach((id, m) -> groups.computeIfAbsent(m, key -> new ArrayList<>()).add(id));
		return groups;
	}

	/** Lumaris's own pass, for packs that read {@code motion_vectors}. */
	private static Pass motionPass() {
		Program program = new Program(null, null, null, null, PackDefinition.MOTION_PASS, null, Map.of());
		return new Pass(PackDefinition.MOTION_PASS, PassType.FULLSCREEN, program, null,
			List.of(Input.unfiltered(PackDefinition.SCENE_DEPTH), Input.unfiltered(PackDefinition.HAND_DEPTH)), List.of(PackDefinition.MOTION), List.of(), null, false,
			null, null, null, null, Map.of(), Map.of(), new Names(List.of(PackDefinition.SCENE_DEPTH, PackDefinition.HAND_DEPTH), List.of(PackDefinition.MOTION), List.of()),
			Draw.TRIANGLE, null, Map.of(), 1, null, null, null);
	}

	private static float[] wetnessTime(Json.@Nullable Value v) throws PackError {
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

	/** {@code "hide"}: {@code ["clouds"]}, or {@code {"clouds": "clouds != game"}} with a condition for each. */
	private Set<String> hide(Conditions conditions, List<ParticleGroup> particles) throws PackError {
		Json.Value value = this.root.get("hide");
		Set<String> known = new TreeSet<>(PackDefinition.HIDEABLE);
		particles.forEach(group -> known.add(PackDefinition.HIDE_PARTICLES + group.name()));
		Set<String> hide = new HashSet<>();
		if (value instanceof Json.Obj o) {
			for (Map.Entry<String, Json.Value> entry : o.fields().entrySet()) {
				String element = hideable(entry.getValue(), entry.getKey(), known);
				if (conditions.test(entry.getValue(), "hide." + element)) {
					hide.add(element);
				}
			}
		} else if (value instanceof Json.Arr list) {
			for (Json.Value entry : list.items()) {
				hide.add(hideable(entry, string(entry, "hide entry"), known));
			}
		} else if (value != null) {
			throw err(value, "'hide' must be an array of game elements, or an object with a condition for each: { \"clouds\": \"my_clouds\" }");
		}
		return Set.copyOf(hide);
	}

	private static String hideable(Json.Value at, String element, Set<String> known) throws PackError {
		if (!known.contains(element)) {
			throw err(at, "cannot hide '" + element + "' (known: " + String.join(", ", known) + ", and 'particle_' with the name of a group in 'particle_groups')");
		}
		return element;
	}

	private List<String> requires() throws PackError {
		List<String> requires = new ArrayList<>();
		if (!this.root.has("requires")) {
			return requires;
		}
		for (Json.Value entry : array(this.root.get("requires"), "requires").items()) {
			String id = string(entry, "requires entry");
			if (!GpuFeatures.known(id)) {
				throw err(entry, "unknown GPU feature '" + id + "' (known: " + String.join(", ", Environment.DEFAULT.features()) + ")");
			}
			if (id.equals(PackDefinition.FAR_TERRAIN)) {
				throw err(entry, "'" + id + "' depends on the player's mods, a pack cannot require it: test 'feature." + id + "' in a condition");
			}
			if (id.endsWith("_maps")) {
				throw err(entry, "'" + id + "' depends on the player's resource packs, a pack cannot require it: test 'feature." + id + "' in a condition");
			}
			if (!requires.contains(id)) {
				requires.add(id);
			}
		}
		return List.copyOf(requires);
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
}
