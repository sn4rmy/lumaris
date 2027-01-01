package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.api.LumarisMaterials.Material;
import io.github.sn4rmy.lumaris.shader.OwnShaders;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * A validated pack.json (format version 0).
 *
 * @param passes passes as listed in pack.json
 * @param schedule the passes that run, in execution order (see {@link RenderGraph})
 * @param unusedPasses passes that contribute nothing to the image and are skipped
 * @param jitter jitter mode: {@code null} for off, {@code ""} for always, otherwise the id of the bool option that enables it
 * @param requires optional GPU features the pack cannot run without (docs/FORMAT.md §6.5)
 * @param buffers storage buffers, declared among the resources
 * @param directionalShade whether the game darkens block faces by the direction they look in when it builds chunk meshes
 * @param fogCulling chunks hidden by the game's fog may be left out (a chunk renderer such as Sodium does that)
 * @param wetnessTime seconds in which {@code frame.wetness} follows rain that starts, and rain that stops
 * @param sunTilt degrees by which the path of sun and moon is tilted, null for none
 * @param handLight the first-person hand gets the light of the blocks in it (docs/FORMAT.md §4.7)
 * @param dimensions named groups of dimensions (docs/FORMAT.md §2); every other dimension is {@code default}
 * @param dimension name of the group the pack was parsed for
 * @param disabled passes that {@code "enabled"} turned off: not among {@code passes}
 * @param unwritten resources that only disabled passes write: readers see their clear value
 * @param pages pages of the options screen (docs/FORMAT.md §5.3)
 * @param upscales an upscale pass reaches the screen, so the player may have the world drawn at a smaller size (docs/FORMAT.md §4.18)
 * @param upscaler what the upscale pass enlarges the picture with, null if it does not run
 * @param rays the scene for ray tracing (docs/FORMAT.md §3.9), null without one: the pack has none, turned it off, or the GPU cannot trace rays
 * @param displaySized resources written after the upscale pass, that pass's output included: their scale is relative to the display
 * @param foreign what a pack of another format brings along, null for one of our own
 */
public record PackDefinition(
	String id,
	String name,
	String description,
	List<Option> options,
	List<Profile> profiles,
	List<Resource> resources,
	List<Pass> passes,
	List<Pass> schedule,
	List<Pass> unusedPasses,
	@Nullable String finalResource,
	@Nullable String jitter,
	List<BlockGroup> blockGroups,
	List<EntityGroup> entityGroups,
	List<ParticleGroup> particleGroups,
	List<ItemGroup> itemGroups,
	Set<String> hide,
	Set<String> worldSlot,
	List<String> requires,
	List<Buffer> buffers,
	@Nullable VoxelVolume voxels,
	@Nullable RayVolume rays,
	boolean modMaterials,
	boolean directionalShade,
	boolean fogCulling,
	float[] wetnessTime,
	List<BiomeGroup> biomeGroups,
	@Nullable Setting sunTilt,
	boolean handLight,
	List<DimensionGroup> dimensions,
	String dimension,
	List<Pass> disabled,
	Set<String> unwritten,
	List<Page> pages,
	boolean upscales,
	@Nullable Upscaler upscaler,
	Set<String> displaySized,
	@Nullable Foreign foreign
) {
	/** Attach a diagnostic pass after the normal schedule, keeping every existing writer and history update. */
	public PackDefinition preview(Pass pass, Resource output) {
		List<Resource> images = new ArrayList<>(resources);
		images.add(output);
		List<Pass> steps = new ArrayList<>(schedule);
		steps.add(pass);
		Set<String> display = new HashSet<>(displaySized);
		display.add(output.name);
		return new PackDefinition(id, name, description, options, profiles, List.copyOf(images), passes, List.copyOf(steps), unusedPasses,
			output.name, jitter, blockGroups, entityGroups, particleGroups, itemGroups, hide, worldSlot, requires, buffers, voxels, rays, modMaterials, directionalShade, fogCulling, wetnessTime,
			biomeGroups, sunTilt, handLight, dimensions, dimension, disabled, unwritten, pages, upscales, upscaler, Set.copyOf(display), foreign);
	}

	/** Of a pack of another format only what the list of packs and the options screen need. */
	public static PackDefinition settings(String id, String name, List<Option> options, List<Profile> profiles, List<Page> pages) {
		return new PackDefinition(id, name, "", List.copyOf(options), List.copyOf(profiles), List.of(), List.of(), List.of(), List.of(), SCENE_COLOR, null, List.of(), List.of(), List.of(),
			List.of(), Set.of(), Set.of(), List.of(), List.of(), null, null, false, true, true, DEFAULT_WETNESS_TIME, List.of(), null, false, List.of(), DEFAULT_DIMENSION, List.of(), Set.of(),
			List.copyOf(pages), false, null, Set.of(), new Foreign(0, null, Map.of()));
	}

	/**
	 * For a pack that was translated from another format. The passes that draw the world leave what is in their targets: when a buffer is
	 * cleared is written down for each of them ({@link Resource#clear}).
	 *
	 * @param frameBytes room for data of its own behind the frame uniforms
	 * @param frame fills it, and decides from where the shadow map looks; null while the pack is only listed ({@link #settings})
	 * @param items the numbers it gives to items, with their names
	 */
	public record Foreign(int frameBytes, FrameData.@Nullable Extra frame, Map<Integer, List<String>> items) {}

	public static final float[] DEFAULT_WETNESS_TIME = {60.0F, 30.0F};

	/** The group of every dimension that the pack does not name. */
	public static final String DEFAULT_DIMENSION = "default";

	/** Game elements a pack can turn off with {@code hide}, besides its particle groups ({@link #HIDE_PARTICLES} and the name). */
	public static final Set<String> HIDEABLE = Set.of("entity_shadows", "clouds", "weather", "vignette", "water_overlay", "lightning");
	public static final String HIDE_PARTICLES = "particle_";

	/**
	 * How much of the range of the depth the land beyond the chunks gets in a pack with {@link #farApart()}: behind everything else, as if the two were
	 * drawn one after the other, and as exact as with all of it, because the depth is a float and reversed. {@code lumaris_farBehind} in the shaders.
	 */
	public static final double FAR_BEHIND = 1.0 / (1L << 40);

	/** The feature a player has with a mod that draws land beyond the chunks. */
	public static final String FAR_TERRAIN = "far_terrain";
	public static final String MOTION = "motion_vectors";
	public static final String MOTION_PASS = "<lumaris:motion>";
	public static final String SCENE_COLOR = "scene_color";
	public static final String SCENE_DEPTH = "scene_depth";
	/** Depth written by the shadow pass (§4.5). Not a declared resource: it exists when the pack has a shadow pass. */
	public static final String SHADOW_DEPTH = "shadow_depth";
	/** Depth of the translucent layer alone, for the shadow pass's translucent program (§4.4): exists when the shadow pass lists it. */
	public static final String SHADOW_DEPTH_TRANSLUCENT = "shadow_depth_translucent";
	/**
	 * Depth with the translucent geometry: a copy of scene_depth that the translucent pass's draws write into (§4.8). Not a declared
	 * resource: it exists when the pack has a translucent pass, which lists it as an output to make it readable.
	 */
	public static final String TRANSLUCENT_DEPTH = "translucent_depth";
	/** Depth of the first-person hand alone, before the game merges it into scene_depth; 0 where there is no hand. */
	public static final String HAND_DEPTH = "hand_depth";
	/** The game's sky alone (sun, moon, stars, sunset, fog colour), drawn by the game into a texture of Lumaris's when a pass reads it. */
	public static final String SKY_COLOR = "sky_color";
	/** The game's lightmap, 16 by 16: block light from left to right, sky light from top to bottom. */
	public static final String GAME_LIGHTMAP = "game_lightmap";
	public static final String PREV_PREFIX = "prev:";

	/** Built-in resources the game provides: readable by every pass, never written by the pack. */
	public static boolean isGameResource(String name) {
		return name.equals(SCENE_COLOR) || name.equals(SCENE_DEPTH) || name.equals(HAND_DEPTH) || name.equals(SKY_COLOR) || name.equals(GAME_LIGHTMAP);
	}

	/** Built-in resources that are complete only after the game has drawn the frame: passes of the world slot cannot read them. */
	public static boolean isFrameResource(String name) {
		return name.equals(SCENE_COLOR) || name.equals(SCENE_DEPTH) || name.equals(HAND_DEPTH) || name.equals(MOTION);
	}

	public enum OptionType { BOOL, INT, FLOAT, ENUM }

	/**
	 * A user option. {@code defaultValue} is Boolean, Integer (also the value index for enums) or Float.
	 * {@code name} and {@code description} are for the options screen; {@code name} falls back to {@link #title}.
	 *
	 * @param steps the only values an int or float option takes, in order (empty: any value in [min, max])
	 * @param needs without this the option changes nothing, and the options screen greys it out; null if it always counts
	 * @param slider the options screen shows a list of values as a slider, not as a button
	 */
	public record Option(String id, OptionType type, Object defaultValue, @Nullable Double min, @Nullable Double max, List<String> values,
		List<Double> steps, @Nullable String name, @Nullable String description, boolean preprocessor, boolean dynamic, @Nullable Condition needs,
		boolean slider) {
		Option withNeeds(Condition needs) {
			return new Option(this.id, this.type, this.defaultValue, this.min, this.max, this.values, this.steps, this.name, this.description, this.preprocessor,
				this.dynamic, needs, this.slider);
		}

		public String displayName() {
			return this.name != null ? this.name : title(this.id);
		}

		/** A number moved into the option's range, or to the closest of its steps. */
		public double fit(double v) {
			if (!this.steps.isEmpty()) {
				double best = this.steps.getFirst();
				for (double step : this.steps) {
					if (Math.abs(step - v) < Math.abs(best - v)) {
						best = step;
					}
				}
				return best;
			}
			if (this.min != null) {
				v = Math.max(this.min, v);
			}
			if (this.max != null) {
				v = Math.min(this.max, v);
			}
			return v;
		}
	}

	/** An id as a label: {@code bloom_strength} is "Bloom Strength". */
	public static String title(String id) {
		StringBuilder out = new StringBuilder();
		for (String word : id.split("_")) {
			if (!word.isEmpty()) {
				out.append(out.isEmpty() ? "" : " ").append(Character.toUpperCase(word.charAt(0))).append(word, 1, word.length());
			}
		}
		return out.toString();
	}

	public static final String MAIN_PAGE = "main";

	/**
	 * A page of the options screen: {@code entries} are option ids, and ids of other pages in brackets ({@code [clouds]}). The page
	 * {@link #MAIN_PAGE} is the first one.
	 */
	public record Page(String id, @Nullable String name, @Nullable String description, List<String> entries) {
		public String displayName() {
			return this.name != null ? this.name : title(this.id);
		}
	}

	/** The page an entry links to, or null if it is an option. */
	public static @Nullable String linkedPage(String entry) {
		return entry.startsWith("[") && entry.endsWith("]") ? entry.substring(1, entry.length() - 1) : null;
	}

	public @Nullable Page page(String id) {
		return this.pages.stream().filter(page -> page.id.equals(id)).findFirst().orElse(null);
	}

	/**
	 * What the first page of the options screen shows: the page "main" if the pack has one, then links to the pages no other page links
	 * to and the options that are on no page. In a pack of another format those are not for players.
	 */
	public List<String> mainEntries() {
		Page main = page(MAIN_PAGE);
		List<String> out = new ArrayList<>(main != null ? main.entries : List.of());
		Set<String> placed = new HashSet<>();
		this.pages.forEach(page -> placed.addAll(page.entries));
		for (Page page : this.pages) {
			if (page != main && !placed.contains("[" + page.id + "]")) {
				out.add("[" + page.id + "]");
			}
		}
		for (Option option : this.options) {
			if (this.foreign == null && !placed.contains(option.id)) {
				out.add(option.id);
			}
		}
		return out;
	}

	/**
	 * A preset of option values. {@code values} holds the value (as in {@link Option}) of every option that any profile of the pack names,
	 * by option id.
	 */
	public record Profile(String id, @Nullable String name, @Nullable String description, Map<String, Object> values) {
		public String displayName() {
			return this.name != null ? this.name : title(this.id);
		}
	}

	/** The profile whose values are all among {@code optionValues} (in the order of {@link #options}), or null: a custom mix. */
	public @Nullable Profile currentProfile(List<Object> optionValues) {
		for (Profile profile : this.profiles) {
			if (applyProfile(profile, optionValues).equals(optionValues)) {
				return profile;
			}
		}
		return null;
	}

	/** {@code optionValues} with those of {@code profile}; options the profile does not name stay as they are. */
	public List<Object> applyProfile(Profile profile, List<Object> optionValues) {
		List<Object> values = new ArrayList<>(optionValues);
		for (int i = 0; i < values.size(); i++) {
			Object value = profile.values().get(this.options.get(i).id());
			if (value != null) {
				values.set(i, value);
			}
		}
		return values;
	}

	/**
	 * @param size a fixed size instead of a scale of the screen: width and height, and depth for a 3D resource; null for none
	 * @param shadowSize {@code "size": "shadow"}, the shadow map's resolution and layers instead of a scale of the screen
	 * @param clear the value it is cleared to at the start of every frame (4 channels), null if it is not cleared
	 * @param mipmaps who fills the levels below the base image
	 * @param file a texture file of the pack the resource is loaded from (read-only), null for none
	 */
	public record Resource(String name, TextureFormat format, Setting scale, @Nullable List<Setting> size, boolean shadowSize, @Nullable List<Double> clear,
		boolean history, Mipmaps mipmaps, @Nullable FileTexture file, int line) {
		/** A 3D resource. */
		public boolean volume() {
			return this.size != null && this.size.size() == 3;
		}
	}

	public enum Mipmaps { NONE, AUTO, MANUAL }

	/** A single mip level, optionally moving one level per iteration. A sampler without a selector sees the whole chain. */
	public record Mip(int first, int step) {
		public static final Mip ALL = new Mip(-1, 0);
		public static final Mip BASE = new Mip(0, 0);

		public int at(int iteration) {
			return this.first + iteration * this.step;
		}

		public int highest(int count) {
			return Math.max(this.first, at(count - 1));
		}

		public boolean includesBase(int count) {
			return this.first == 0 || at(count - 1) == 0;
		}

		public boolean overlaps(Mip other, int count) {
			if (this.equals(ALL) || other.equals(ALL)) {
				return true;
			}
			for (int i = 0; i < count; i++) {
				if (at(i) == other.at(i)) {
					return true;
				}
			}
			return false;
		}
	}

	/** A storage buffer of {@code size} bytes (docs/FORMAT.md §3.4); {@code clear}: filled with zeros at the start of every frame. */
	public record Buffer(String name, Setting size, boolean clear, int line) {}

	public static final String WORLD_VOXELS = "world_voxels";
	public static final String WORLD_ENTITIES = "world_entities";
	public static final String WORLD_CHANGES = "world_changes";
	public static final String WORLD_PARTICLES = "world_particles";
	public static final String WORLD_RAYS = "world_rays";
	public static final int ENTITY_HEADER_BYTES = 16;
	public static final int ENTITY_STRIDE = 80;
	public static final int PARTICLE_HEADER_BYTES = 16;
	public static final int PARTICLE_STRIDE = 80;
	public static final int CHANGES_HEADER_BYTES = 32;

	public static boolean isWorldBuffer(String name) {
		return name.equals(WORLD_VOXELS) || name.equals(WORLD_ENTITIES) || name.equals(WORLD_CHANGES) || name.equals(WORLD_PARTICLES)
			|| name.equals(WORLD_RAYS);
	}

	/**
	 * Chunk sections up to {@code distance} blocks from the camera, as geometry for rays, and with {@code entities} > 0 the models of the
	 * frame, those out of view up to that many blocks away. The buffer says where the data of each mesh is. {@code moving}: null if all
	 * blocks stand still.
	 */
	public record RayVolume(int distance, int entities, @Nullable Moving moving) {
		/** Blocks of these groups (ids) go where the vertex shader of the terrain pass puts them, up to {@code distance} blocks from the camera. */
		public record Moving(int distance, List<Integer> blocks) {}

		/** The block the scene is relative to, then the alpha from which a texel of a block with holes counts. */
		public static final int HEADER_BYTES = 32;
		/** Address of the quads, then where those of each geometry start. */
		public static final int ENTRY_BYTES = 16;
		/** Different textures the models of one frame may have: {@code <lumaris_rays.glsl>} reads them from an array. */
		public static final int TEXTURES = 128;

		/** Meshes before those of the sections: the models, and the camera's own entity while the camera looks through its eyes. */
		public int models() {
			return this.entities > 0 ? 2 : 0;
		}

		/** The most meshes the scene holds: the sections in a ball around the camera, half of them with something translucent and something that moves too. */
		public int meshes() {
			double sections = this.distance / 16.0 + 3.0;
			return models() + (int) ((this.moving != null ? 2.0 : 1.5) * 4.0 / 3.0 * Math.PI * sections * sections * sections);
		}

		public int bytes() {
			return HEADER_BYTES + ENTRY_BYTES * meshes();
		}
	}

	/**
	 * Half extents in blocks. A header, page table and optional light list precede the 16 cubed sections. The list takes emitters of at
	 * least {@code lightMin} that are not in the block groups {@code lightExclude} (ids). With {@code colour} every section also holds a
	 * colour per block, after its 4096 voxel words, and with {@code shape} then 16 bits per block, its shape in the table that follows
	 * the sections. {@code shape} is null when the pack does not mention it.
	 */
	public record VoxelVolume(int x, int y, int z, int lights, int lightMin, List<Integer> lightExclude, boolean colour, @Nullable Boolean shape) {
		/** Origin and light count, size and light total, origin in the last frame. */
		public static final int HEADER_BYTES = 48;
		/** Entries in the table of shapes, the first two (empty and whole) included. */
		public static final int SHAPES = 4096;
		/** A shape is 16 x 16 x 16 bits. */
		public static final int SHAPE_WORDS = 128;

		public boolean shapes() {
			return shape != null && shape;
		}

		public int sections() {
			return (x / 8) * (y / 8) * (z / 8);
		}

		/** Where a section's shapes start, in words. */
		public int shapePlane() {
			return colour ? 2 * 4096 : 4096;
		}

		public int pageWords() {
			return shapePlane() + (shapes() ? 4096 / 2 : 0);
		}

		/** Where the table of shapes starts, in words after the header. */
		public int shapeTable() {
			return lights + sections() * (1 + pageWords());
		}

		public int bytes() {
			return HEADER_BYTES + 4 * (shapeTable() + (shapes() ? SHAPES * SHAPE_WORDS : 0));
		}

		public VoxelVolume excluding(List<Integer> groups) {
			return new VoxelVolume(x, y, z, lights, lightMin, groups, colour, shape);
		}
	}

	/** An image or buffer a pass binds as storage (set 3); {@code write}: it may write it, which makes the pass a writer in the graph. */
	public record Storage(String resource, boolean write, Mip mip) {}

	public enum PassType {
		FULLSCREEN, COMPUTE, TERRAIN, SHADOW, TRANSLUCENT, SKY, UPSCALE;

		/** Passes that run inside the game's frame, before its main pass (the world slot), rather than after it. */
		public boolean world() {
			return this == TERRAIN || this == SHADOW || this == SKY;
		}
	}

	/**
	 * Kinds of the game's own draws that a pack can draw with its programs (docs/FORMAT.md §4.9): the sky (a sky pass) and particles,
	 * weather, clouds and the outline of the block the player aims at (programs of the translucent pass).
	 */
	public enum GameCategory {
		SKY("sky"), PARTICLES("particles"), WEATHER("weather"), CLOUDS("clouds"), OUTLINE("outline");

		public final String key;

		GameCategory(String key) {
			this.key = key;
		}
	}

	/** Models that only a program of their own draws, a pass has one or it does not; without it they stay with the game (docs/FORMAT.md §4.5, §4.8). */
	public enum ModelPart {
		END_PORTALS("end_portals"),
		/** The glowing eyes of spiders and others. */
		EYES("eyes"),
		/** Of beacons and end gateways: the solid middle in the terrain pass, the glow around it in the translucent pass. */
		BEAMS("beams"),
		/** On blocks being broken: on opaque ones in the terrain pass, on translucent ones in the translucent pass. */
		CRACKS("cracks");

		public final String key;

		ModelPart(String key) {
			this.key = key;
		}
	}

	/** Biomes (ids or {@code #tags}) whose share of the camera's surroundings shaders read; {@code fade}: seconds a change takes. */
	public record BiomeGroup(String name, List<String> biomes, float fade) {}

	/** Dimensions ({@code minecraft:the_nether}) that share shaders and {@code enabled} conditions. */
	public record DimensionGroup(String name, List<String> ids) {}

	/** The pack list and title screen have no world yet. */
	public static String dimensionGroup(List<DimensionGroup> groups, @Nullable String id) {
		if (id == null) {
			return DEFAULT_DIMENSION;
		}
		for (DimensionGroup group : groups) {
			if (group.ids().contains(id)) {
				return group.name();
			}
		}
		return DEFAULT_DIMENSION;
	}

	/**
	 * A named set of blocks; terrain shaders see {@code index + 1} as the block id of these blocks (0 for all others), or {@code number}
	 * unless that is 0.
	 * Entries are block ids ({@code minecraft:stone}) or block tags ({@code #minecraft:leaves}).
	 */
	public record BlockGroup(String name, List<String> blocks, @Nullable Material material, int number) {
		public BlockGroup(String name, List<String> blocks, @Nullable Material material) {
			this(name, blocks, material, 0);
		}
	}

	/**
	 * A named set of entity types and block entity types; entity shaders see {@code index + 1} as the entity id (0 for all others), or
	 * {@code number} unless that is 0.
	 * Entries are type ids ({@code minecraft:zombie}, {@code minecraft:chest}) or entity type tags ({@code #minecraft:skeletons}).
	 */
	public record EntityGroup(String name, List<String> types, @Nullable Material material, int number) {
		public EntityGroup(String name, List<String> types, @Nullable Material material) {
			this(name, types, material, 0);
		}
	}

	/** A named set of kinds of particles, by their ids ({@code minecraft:flame}); shaders see {@code index + 1} (0 for all others). */
	public record ParticleGroup(String name, List<String> particles) {}

	/** A named set of items, by id or {@code #tag}; shaders see {@code index + 1} (0 for all others). */
	public record ItemGroup(String name, List<String> items) {}

	/**
	 * A program of a pass: the pass's own or one for a kind of geometry (entities, hand...).
	 *
	 * @param vertex null for the built-in full-screen triangle; programs that draw the world may name a built-in one (ShaderCompiler)
	 * @param geometry optional; {@code tessControl} and {@code tessEvaluation} too, both or none (docs/FORMAT.md §4.13)
	 * @param writes the colour outputs of the pass it writes, null for all of them
	 * @param blend how it blends into them by output, where the pack says so; the others follow the pass
	 * @param others programs that take its place for some of the draws, by what is drawn ({@code block_entities}, {@code celestial}...)
	 */
	public record Program(@Nullable String vertex, @Nullable String tessControl, @Nullable String tessEvaluation, @Nullable String geometry, String fragment,
		@Nullable List<String> writes, Map<String, Blend> blend, Map<String, Program> others) {
		/** In {@link #others}: block entities. Both programs get all models, each leaves out those of the other. */
		public static final String BLOCK_ENTITIES = "block_entities";

		public Program(@Nullable String vertex, @Nullable String tessControl, @Nullable String tessEvaluation, @Nullable String geometry, String fragment,
			@Nullable List<String> writes, Map<String, Blend> blend) {
			this(vertex, tessControl, tessEvaluation, geometry, fragment, writes, blend, Map.of());
		}

		/** The program for draws of this kind. */
		public Program of(String kind) {
			return this.others.getOrDefault(kind, this);
		}

		/** The path of the program's shader for a stage, null if it has none. */
		public @Nullable String shader(ShaderCompiler.Stage stage) {
			return switch (stage) {
				case VERTEX -> this.vertex != null ? this.vertex : OwnShaders.FULLSCREEN_VERTEX;
				case TESS_CONTROL -> this.tessControl;
				case TESS_EVALUATION -> this.tessEvaluation;
				case GEOMETRY -> this.geometry;
				case FRAGMENT -> this.fragment;
				case COMPUTE -> null;
			};
		}

		public boolean writes(String output) {
			return this.writes == null || this.writes.contains(output);
		}

		/** The blending for an output the program writes; {@code fallback}: the pass's own rule. */
		public Blend blend(String output, Blend fallback) {
			return this.blend.getOrDefault(output, fallback);
		}
	}

	/** How a program's colour goes into an output: {@code src * srcFactor op dst * dstFactor}, for colour and alpha. */
	public record Blend(boolean enabled, BlendOp op, BlendFactor srcColor, BlendFactor dstColor, BlendFactor srcAlpha, BlendFactor dstAlpha) {
		public static final Blend OFF = new Blend(false, BlendOp.ADD, BlendFactor.ONE, BlendFactor.ZERO, BlendFactor.ONE, BlendFactor.ZERO);
		/** Premultiplied colour over what is there. */
		public static final Blend OVER = new Blend(true, BlendOp.ADD, BlendFactor.ONE, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendFactor.ONE,
			BlendFactor.ONE_MINUS_SRC_ALPHA);

		/** As the game lays cracks over a block: twice the product of both colours, the alpha stays. */
		public static final Blend CRACKS = new Blend(true, BlendOp.ADD, BlendFactor.DST_COLOR, BlendFactor.SRC_COLOR, BlendFactor.ZERO, BlendFactor.ONE);

		/** The words pack.json has for common rules. */
		public static final Map<String, Blend> PRESETS = Map.of(
			"off", OFF,
			"over", OVER,
			"alpha", new Blend(true, BlendOp.ADD, BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendFactor.ONE, BlendFactor.ONE_MINUS_SRC_ALPHA),
			"add", new Blend(true, BlendOp.ADD, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE),
			"multiply", new Blend(true, BlendOp.ADD, BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendFactor.DST_ALPHA, BlendFactor.ZERO),
			"min", new Blend(true, BlendOp.MIN, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE),
			"max", new Blend(true, BlendOp.MAX, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ONE)
		);
	}

	public enum BlendOp { ADD, MIN, MAX }

	public enum BlendFactor {
		ZERO, ONE, SRC_COLOR, ONE_MINUS_SRC_COLOR, DST_COLOR, ONE_MINUS_DST_COLOR, SRC_ALPHA, ONE_MINUS_SRC_ALPHA, DST_ALPHA, ONE_MINUS_DST_ALPHA,
		SRC_ALPHA_SATURATE;

		public static @Nullable BlendFactor byId(String id) {
			for (BlendFactor factor : values()) {
				if (factor.name().toLowerCase(java.util.Locale.ROOT).equals(id)) {
					return factor;
				}
			}
			return null;
		}
	}

	public enum FileKind { PNG, RAW, ATLAS }

	/** A read-only pack file or block atlas layer. Only raw files can specify an RGB layout without alpha. */
	public record FileTexture(String path, FileKind kind, @Nullable String layout) {}

	/** How a sampler treats coordinates outside [0, 1]. */
	public enum Wrap {
		CLAMP, REPEAT, MIRROR
	}

	/**
	 * @param compare sample through a depth comparison sampler ({@code sampler2DShadow}), only for {@code shadow_depth}
	 */
	public record Input(String resource, boolean nearest, boolean compare, Wrap wrap, Mip mip) {
		public Input(String resource, boolean nearest, boolean compare, Wrap wrap) {
			this(resource, nearest, compare, wrap, Mip.ALL);
		}

		/** An input whose texels are read as they are. */
		public static Input unfiltered(String resource) {
			return new Input(resource, true, false, Wrap.CLAMP);
		}

		/** The same sampling of another resource. */
		public Input of(String other) {
			return new Input(other, this.nearest, this.compare, this.wrap, this.mip);
		}

		/** The same input with nearest filtering and no comparison. */
		public Input asNearest() {
			return new Input(this.resource, true, false, this.wrap, this.mip);
		}

		public boolean isPrevious() {
			return this.resource.startsWith(PREV_PREFIX);
		}

		/** The resource name without the {@code prev:} prefix. */
		public String baseName() {
			return isPrevious() ? this.resource.substring(PREV_PREFIX.length()) : this.resource;
		}
	}

	/** A number from pack.json; {@code option} is the id of a number option or an expression over options and GPU features ({@link Arithmetic}). */
	public record Setting(double value, @Nullable String option) {
		public static final Setting ONE = new Setting(1.0, null);

		/** Starts the name of a GPU feature, as in conditions. */
		static final String FEATURE = "feature.";

		/** Whether it changes with the size of the picture ({@link Screen}). */
		public boolean followsScreen(List<Option> options) {
			boolean[] found = {false};
			if (this.option != null) {
				Arithmetic.evaluate(this.option, id -> {
					found[0] |= Screen.NAMES.contains(id) && options.stream().noneMatch(option -> option.id().equals(id));
					return 1.0;
				});
			}
			return found[0];
		}

		/**
		 * The number with the given option values (in the order of {@code options}); {@code features} tells which GPU features are on.
		 * {@code screen} is only needed for a number that {@link #followsScreen}.
		 */
		public double resolve(List<Option> options, List<Object> values, Predicate<String> features, @Nullable Screen screen) {
			if (this.option == null) {
				return this.value;
			}
			return Arithmetic.evaluate(this.option, id -> {
				if (id.startsWith(FEATURE)) {
					return features.test(id.substring(FEATURE.length())) ? 1.0 : 0.0;
				}
				for (int i = 0; i < options.size(); i++) {
					if (options.get(i).id().equals(id)) {
						return values.get(i) instanceof Boolean on ? (on ? 1.0 : 0.0) : ((Number) values.get(i)).doubleValue();
					}
				}
				if (screen != null && Screen.NAMES.contains(id)) {
					return screen.value(id);
				}
				throw new IllegalArgumentException("unknown option '" + id + "'");
			});
		}
	}

	/**
	 * Sizes in pixels that some calculations may use (docs/FORMAT.md §5.4), called as in the frame uniforms: {@code screen} is what the world is
	 * drawn into, {@code display} the window. An option of the pack with one of these names comes first.
	 */
	public record Screen(int width, int height, int displayWidth, int displayHeight) {
		static final List<String> NAMES = List.of("screen_width", "screen_height", "display_width", "display_height");

		private double value(String name) {
			return switch (name) {
				case "screen_width" -> this.width;
				case "screen_height" -> this.height;
				case "display_width" -> this.displayWidth;
				default -> this.displayHeight;
			};
		}
	}

	/** A word in pack.json that may instead name an enum option, whose configured value is then used. */
	public record Choice(String value, @Nullable String option) {}

	/** How cascades are placed: around the camera's view (default) or as nested squares around the camera. */
	public static final String CASCADE_FIT_VIEW = "view";
	public static final String CASCADE_FIT_CAMERA = "camera";

	/**
	 * Shadow pass settings: map size in texels, how far from the camera (in blocks) shadows reach, and the step (in degrees) in which
	 * the light direction moves. {@code cascades} is null when the pass has no {@code cascades} field: then shadow_depth is a plain
	 * 2D image, otherwise a 2D array with one layer per cascade (docs/FORMAT.md §4, `shadow`, Cascades). {@code entityDistance}: how far entities outside
	 * the camera's view are added; null is as far as the map reaches.
	 * {@code cascadeIntervals}: every how many frames each cascade is drawn, 1 for cascades it does not list.
	 * {@code together}: shadow_depth_translucent holds the opaque world as well, and the translucent program draws over that, colour and depth
	 * in one go. {@code onlySeen}: a map around the camera leaves out what cannot shade anything the camera sees.
	 */
	public record ShadowSettings(Setting resolution, Setting distance, Setting lightStep, @Nullable Setting cascades, Choice cascadeFit,
		List<Setting> cascadeDistances, Setting cascadeSplit, List<Setting> cascadeIntervals, @Nullable Setting entityDistance, @Nullable Program translucent,
		boolean together, boolean onlySeen) {
		public ShadowSettings(Setting resolution, Setting distance, Setting lightStep, @Nullable Setting cascades, Choice cascadeFit, List<Setting> cascadeDistances,
			Setting cascadeSplit, List<Setting> cascadeIntervals, @Nullable Setting entityDistance, @Nullable Program translucent) {
			this(resolution, distance, lightStep, cascades, cascadeFit, cascadeDistances, cascadeSplit, cascadeIntervals, entityDistance, translucent, false, false);
		}

		public boolean layered() {
			return this.cascades != null;
		}
	}

	/**
	 * A program of a pass and what it is for, as in pack.json ("" for the pass's own); {@code blends}: it blends into its outputs unless the
	 * pack says otherwise.
	 */
	public record PassProgram(String what, Program program, boolean blends) {
		public boolean blendsInto(String output) {
			return this.program.writes(output) && this.program.blend(output, this.blends ? Blend.OVER : Blend.OFF).enabled();
		}
	}

	/** What the shaders of a pass call its inputs, outputs and storage, in the order of those lists (docs/FORMAT.md §6). */
	public record Names(List<String> inputs, List<String> outputs, List<String> storage) {}

	/** A triangle list with no vertex attributes. The vertex shader fetches its data from the pass's resources. */
	public record Draw(int vertices, int instances) {
		public static final Draw TRIANGLE = new Draw(3, 1);
	}

	/**
	 * Counts a pass reads from a buffer when it runs (docs/FORMAT.md §4.16): {@code max.size()} uints from byte {@code offset}, each clamped
	 * to its entry of {@code max} on the GPU. For a dispatch they are invocations in x, y and z, for a draw vertices and instances. An entry is a
	 * plain number unless it {@link Setting#followsScreen}.
	 */
	public record Indirect(String buffer, int offset, List<Setting> max) {}

	/** A program of a terrain, translucent or shadow pass that draws triangles a vertex shader makes from the pass's resources (§4.15). */
	public record Generated(Program program, Draw draw, @Nullable Indirect indirect) {}

	/**
	 * When a fullscreen or compute pass runs (docs/FORMAT.md §4.17); null fields are no trigger. {@code every}: frames, {@code moved}: blocks,
	 * {@code turned} and {@code sun}: degrees, {@code weather}: change of rain or thunder strength.
	 */
	public record Update(@Nullable Setting every, @Nullable Setting moved, @Nullable Setting turned, @Nullable Setting sun, @Nullable Setting weather,
		boolean world) {}

	/** {@code program} is null for compute and upscale passes. {@code invocations}: what a compute pass's dispatch covers, x, y and z, when it is not the size of its first output (docs/FORMAT.md §4). */
	public record Pass(
		String name,
		PassType type,
		@Nullable Program program,
		@Nullable String compute,
		List<Input> inputs,
		List<String> outputs,
		List<Storage> storage,
		@Nullable List<Setting> invocations,
		/** True when {@link #invocations} (or the counts from the GPU) are workgroups rather than invocations. */
		boolean workgroups,
		@Nullable ShadowSettings shadow,
		@Nullable Program entities,
		@Nullable Program hand,
		/** For the land beyond the chunks, from another mod; null when the pack has none or there is no such mod. */
		@Nullable Program far,
		Map<ModelPart, Program> parts,
		Map<GameCategory, Program> gamePrograms,
		Names names,
		Draw draw,
		@Nullable Integer repeat,
		Map<String, Mip> outputMips,
		int line,
		@Nullable Indirect indirect,
		@Nullable Generated generated,
		@Nullable Update update
	) {
		public int iterations() {
			return this.repeat == null ? 1 : this.repeat;
		}

		public Mip outputMip(String name) {
			return this.outputMips.getOrDefault(name, Mip.BASE);
		}

		public boolean varyingMips() {
			return this.inputs.stream().anyMatch(i -> i.mip.step != 0) || this.storage.stream().anyMatch(s -> s.mip.step != 0)
				|| this.outputMips.values().stream().anyMatch(m -> m.step != 0);
		}

		public Pass withInputs(List<Input> inputs) {
			return new Pass(this.name, this.type, this.program, this.compute, List.copyOf(inputs), this.outputs, this.storage, this.invocations, this.workgroups, this.shadow,
				this.entities, this.hand, this.far, this.parts, this.gamePrograms, this.names, this.draw, this.repeat, this.outputMips, this.line, this.indirect, this.generated, this.update);
		}

		/** The pass without the storage named {@code resource}. */
		public Pass withoutStorage(String resource) {
			List<Storage> kept = new ArrayList<>();
			List<String> shaderNames = new ArrayList<>();
			for (int i = 0; i < this.storage.size(); i++) {
				if (!this.storage.get(i).resource().equals(resource)) {
					kept.add(this.storage.get(i));
					shaderNames.add(this.names.storage().get(i));
				}
			}
			return kept.size() == this.storage.size() ? this : new Pass(this.name, this.type, this.program, this.compute, this.inputs, this.outputs, List.copyOf(kept),
				this.invocations, this.workgroups, this.shadow, this.entities, this.hand, this.far, this.parts, this.gamePrograms,
				new Names(this.names.inputs(), this.names.outputs(), List.copyOf(shaderNames)), this.draw, this.repeat, this.outputMips, this.line, this.indirect,
				this.generated, this.update);
		}

		/** An input of an upscale pass by its name, "color", "reactive" or "motion"; null if the pack does not give it. */
		public @Nullable Input upscaleInput(String name) {
			int i = this.names.inputs().indexOf(name);
			return i < 0 ? null : this.inputs.get(i);
		}

		/** The buffers whose counts the pass reads when it runs: its own dispatch or draw and its generated program's draw. */
		public List<Indirect> indirectSources() {
			List<Indirect> out = new ArrayList<>();
			if (this.indirect != null) {
				out.add(this.indirect);
			}
			if (this.generated != null && this.generated.indirect() != null) {
				out.add(this.generated.indirect());
			}
			return out;
		}

		public @Nullable String fragment() {
			return this.program != null ? this.program.fragment() : null;
		}

		/** The outputs that are colour attachments (all but the depth outputs). */
		public List<String> colorOutputs() {
			return this.outputs.stream().filter(out -> !out.equals(TRANSLUCENT_DEPTH) && !out.equals(SHADOW_DEPTH) && !out.equals(SHADOW_DEPTH_TRANSLUCENT)).toList();
		}

		/** Every program of a pass that draws (none for compute passes). */
		public List<PassProgram> programs() {
			boolean blends = this.type == PassType.TRANSLUCENT || this.type == PassType.SKY;
			List<PassProgram> out = new ArrayList<>();
			if (this.program != null) {
				out.add(new PassProgram("", this.program, blends));
			}
			if (this.entities != null) {
				out.add(new PassProgram("entities", this.entities, blends));
			}
			if (this.hand != null) {
				out.add(new PassProgram("hand", this.hand, blends));
			}
			if (this.far != null) {
				out.add(new PassProgram("far", this.far, blends));
			}
			this.parts.forEach((part, p) -> out.add(new PassProgram(part.key, p, blends)));
			this.gamePrograms.forEach((category, p) -> out.add(new PassProgram(category.key, p, blends)));
			if (this.shadow != null && this.shadow.translucent() != null) {
				out.add(new PassProgram("translucent", this.shadow.translucent(), false));
			}
			if (this.generated != null) {
				out.add(new PassProgram("generated", this.generated.program(), blends));
			}
			for (PassProgram program : List.copyOf(out)) {
				program.program().others().forEach((kind, other) -> out.add(new PassProgram((program.what() + " " + kind).strip(), other, blends)));
			}
			return out;
		}

		private boolean writesBase(String name) {
			if (this.outputs.contains(name) && outputMip(name).includesBase(iterations())) {
				return true;
			}
			return this.storage.stream().anyMatch(s -> s.write && s.resource.equals(name) && s.mip.includesBase(iterations()));
		}

		/** What the pass writes: its outputs and the storage it may write. */
		public List<String> writes() {
			List<String> out = new ArrayList<>(this.outputs);
			for (Storage s : this.storage) {
				if (s.write()) {
					out.add(s.resource());
				}
			}
			return out;
		}

		/** What the pass reads: its inputs, the storage it only reads and the buffers it takes counts from. */
		public List<Input> reads() {
			List<Input> out = new ArrayList<>(this.inputs);
			for (Storage s : this.storage) {
				if (!s.write()) {
					out.add(new Input(s.resource(), true, false, Wrap.CLAMP, s.mip));
				}
			}
			List<String> written = writes();
			for (Indirect source : indirectSources()) {
				if (!written.contains(source.buffer()) && out.stream().noneMatch(i -> i.resource().equals(source.buffer()))) {
					out.add(new Input(source.buffer(), true, false, Wrap.CLAMP, Mip.BASE));
				}
			}
			return out;
		}
	}

	/**
	 * Passes with {@code update} whose age shaders read as {@code frame.age.<name>} (docs/FORMAT.md §4.17), as pack.json lists them. Those
	 * {@code enabled} turned off are among them, at -1: the fields are in the text of every shader, and an option must not move them.
	 */
	public List<String> agedPasses() {
		return Stream.concat(this.passes.stream(), this.disabled.stream()).filter(pass -> pass.update != null).sorted(Comparator.comparingInt(Pass::line))
			.map(Pass::name).toList();
	}

	/** The entity program of the world pass of the given type, if the pack has that pass and the pass has one. */
	public @Nullable Program entityProgram(PassType type) {
		Pass pass = scheduled(type);
		return pass != null ? pass.entities() : null;
	}

	/** The hand program of the terrain pass (docs/FORMAT.md §4.7), if any. */
	public @Nullable Program handProgram() {
		Pass pass = scheduled(PassType.TERRAIN);
		return pass != null ? pass.hand() : null;
	}

	/**
	 * The program that draws the game's draws of this category, if the pack has one: the sky pass's own shaders for {@code SKY}, a
	 * program of the translucent pass otherwise.
	 */
	public @Nullable Program gameProgram(GameCategory category) {
		if (category == GameCategory.SKY) {
			Pass sky = scheduled(PassType.SKY);
			return sky != null && worldMode() ? sky.program() : null;
		}
		Pass translucent = translucentPass();
		return translucent != null ? translucent.gamePrograms().get(category) : null;
	}

	/** The scheduled translucent pass (docs/FORMAT.md §4.8), if any. */
	public @Nullable Pass translucentPass() {
		return scheduled(PassType.TRANSLUCENT);
	}

	/** The terrain pass has a hand program. */
	public boolean drawsHand() {
		return this.passes.stream().anyMatch(p -> p.type() == PassType.TERRAIN && p.hand() != null);
	}

	/** The translucent pass has an entity program. */
	public boolean drawsTranslucentEntities() {
		return entityProgram(PassType.TRANSLUCENT) != null;
	}

	/** True if the pack draws entities itself: world mode and an entity program in the terrain pass. */
	public boolean drawsEntities() {
		return worldMode() && entityProgram(PassType.TERRAIN) != null;
	}

	/** The shadow pass that {@code "enabled"} turned off, if that is why there is none: its readers get a map without shadows. */
	public @Nullable Pass disabledShadow() {
		for (Pass pass : this.disabled) {
			if (pass.type() == PassType.SHADOW) {
				return pass;
			}
		}
		return null;
	}

	public boolean hasTerrain() {
		return scheduled(PassType.TERRAIN) != null;
	}

	/** The pack draws the land beyond the chunks ({@code "far"} of its terrain pass). */
	public boolean drawsFar() {
		Pass pass = scheduled(PassType.TERRAIN);
		return pass != null && pass.far() != null;
	}

	/**
	 * The pack has a projection of its own for that land and says by itself where it begins. In the depth it is behind everything else then
	 * ({@link #FAR_BEHIND}), and the projection of the game stays what it is.
	 */
	public boolean farApart() {
		return this.foreign != null;
	}

	/**
	 * World mode: the pack draws the opaque world itself, before the game's main pass, and the game draws everything else on a
	 * transparent {@code scene_color} (docs/FORMAT.md §4.3).
	 */
	public boolean worldMode() {
		return hasTerrain();
	}

	/** True if {@code pass} is the first scheduled pass that writes level zero of {@code name}: a geometry pass clears it then. */
	public boolean firstWriter(Pass pass, String name) {
		for (Pass other : this.schedule) {
			if (other.writesBase(name)) {
				return other == pass;
			}
		}
		return false;
	}

	/**
	 * True if something reads {@code name} as {@code pass} leaves it: a later pass before the next writer, or the next frame
	 * ({@code prev:}) if no pass writes it after this one.
	 */
	public boolean readAfter(Pass pass, String name) {
		return readAfter(pass, name, input -> true);
	}

	private boolean readAfter(Pass pass, String name, Predicate<Input> counts) {
		for (int i = this.schedule.indexOf(pass) + 1; i < this.schedule.size(); i++) {
			Pass later = this.schedule.get(i);
			if (later.reads().stream().anyMatch(input -> input.resource().equals(name) && counts.test(input))) {
				return true;
			}
			if (later.writes().contains(name)) {
				return false;
			}
		}
		// the two images change places: what one of another format writes as prev: is next frame's own
		String next = name.startsWith(PREV_PREFIX) ? name.substring(PREV_PREFIX.length()) : PREV_PREFIX + name;
		return this.schedule.stream().anyMatch(later -> later.reads().stream().anyMatch(input -> input.resource().equals(next) && counts.test(input)));
	}

	/** The same for its smaller levels alone. */
	public boolean levelsReadAfter(Pass pass, String name) {
		return readAfter(pass, name, input -> !input.mip().equals(Mip.BASE));
	}

	/** True if some scheduled pass reads {@code name} (also as {@code prev:name}). */
	public boolean reads(String name) {
		for (Pass pass : this.schedule) {
			for (Input input : pass.inputs()) {
				if (input.baseName().equals(name)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * True if the pass runs in the world slot, before the game's main pass: terrain, shadow and sky passes, and every pass whose results
	 * one of them reads this frame (shadowcomp-style passes over the shadow targets, for example).
	 */
	public boolean inWorldSlot(Pass pass) {
		return this.worldSlot.contains(pass.name());
	}

	/** The scheduled pass of a type that occurs at most once (terrain, shadow, translucent), or null. */
	public @Nullable Pass scheduled(PassType type) {
		for (Pass pass : this.schedule) {
			if (pass.type == type) {
				return pass;
			}
		}
		return null;
	}

	public @Nullable Option option(String id) {
		for (Option option : this.options) {
			if (option.id.equals(id)) {
				return option;
			}
		}
		return null;
	}

	public @Nullable Buffer buffer(String name) {
		for (Buffer buffer : this.buffers) {
			if (buffer.name.equals(name)) {
				return buffer;
			}
		}
		return null;
	}

	/** Also by its name as {@code prev:x}. */
	public @Nullable Resource resource(String name) {
		if (name.startsWith(PREV_PREFIX)) {
			return resource(name.substring(PREV_PREFIX.length()));
		}
		for (Resource resource : this.resources) {
			if (resource.name.equals(name)) {
				return resource;
			}
		}
		return null;
	}
}
