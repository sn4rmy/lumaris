package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Draw;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Generated;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Indirect;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassProgram;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ShadowSettings;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Storage;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Update;
import io.github.sn4rmy.lumaris.shader.OwnShaders;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** One entry of {@code passes} (docs/FORMAT.md §4). */
final class PassParser {
	private static final int MAX_REPEAT = 64;
	/** Of one draw, across all its instances. */
	private static final int MAX_VERTICES = 1 << 24;
	private static final int DEFAULT_SHADOW_RESOLUTION = 2048;
	private static final double DEFAULT_SHADOW_DISTANCE = 128.0;
	private static final double DEFAULT_SHADOW_LIGHT_STEP = 0.5;
	private static final double DEFAULT_CASCADE_SPLIT = 0.75;

	private final Json.Obj pass;
	private final ResourcesParser resources;
	private final Numbers numbers;
	private final Conditions conditions;
	private final String name;
	private final Json.Value typeValue;
	private final String typeName;
	private final PassType type;
	final boolean enabled;
	private final @Nullable Integer repeat;
	private final ProgramParser programs;
	private final PassAccess access;

	private @Nullable Program program;
	private @Nullable Program entities;
	private @Nullable Program hand;
	private @Nullable Program far;
	private final Map<ModelPart, Program> parts = new EnumMap<>(ModelPart.class);
	private final Map<GameCategory, Program> game = new EnumMap<>(GameCategory.class);
	private @Nullable Generated generated;
	private @Nullable String compute;
	private Draw draw = Draw.TRIANGLE;
	private @Nullable Indirect indirect;
	private @Nullable List<Setting> invocations;
	private boolean workgroups;
	private @Nullable ShadowSettings shadow;

	PassParser(Json.Obj pass, ResourcesParser resources, Numbers numbers, Conditions conditions, PackSource source) throws PackError {
		this.pass = pass;
		this.resources = resources;
		this.numbers = numbers;
		this.conditions = conditions;
		Json.Value nameValue = required(pass, "name");
		this.name = string(nameValue, "name");
		if (this.name.isBlank()) {
			throw err(nameValue, "pass name is empty");
		}
		this.typeValue = required(pass, "type");
		this.typeName = string(this.typeValue, "type");
		this.type = switch (this.typeName) {
			case "fullscreen" -> PassType.FULLSCREEN;
			case "compute" -> PassType.COMPUTE;
			case "terrain" -> PassType.TERRAIN;
			case "shadow" -> PassType.SHADOW;
			case "translucent" -> PassType.TRANSLUCENT;
			case "sky" -> PassType.SKY;
			case "upscale" -> PassType.UPSCALE;
			default -> throw error(this.typeValue, "unknown type '" + this.typeName + "' (expected fullscreen, compute, terrain, shadow, translucent, sky or upscale)");
		};
		this.enabled = (this.type == PassType.UPSCALE ? conditions.whileUpscaling() : conditions).test(pass.get("enabled"));
		this.repeat = pass.has("repeat") ? (Integer) numbers.whole(pass.get("repeat"), "repeat", 1, MAX_REPEAT) : null;
		this.programs = new ProgramParser(this.name, pass.get("outputs"), source, conditions);
		this.access = new PassAccess(this.name, this.type, this.typeName, this.repeat, resources, conditions);
	}

	private PackError error(Json.Value at, String message) {
		return err(at, "pass '" + this.name + "': " + message);
	}

	/** {@code types}: the types of the enabled passes before this one that a pack has one pass of, and where. This one's is added. */
	Pass read(Map<PassType, Json.Value> types) throws PackError {
		allowFields(this.pass, switch (this.type) {
			case FULLSCREEN -> new String[] {"type", "enabled", "bypass", "vertex", "fragment", "blend", "inputs", "outputs", "storage", "repeat", "draw", "update"};
			case COMPUTE -> new String[] {"type", "enabled", "bypass", "compute", "inputs", "outputs", "storage", "invocations", "workgroups", "repeat", "update"};
			case TERRAIN -> new String[] {"type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
				"entities", "hand", "far", "end_portals", "beams", "cracks", "generated", "inputs", "outputs", "storage"};
			case TRANSLUCENT -> new String[] {"type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
				"entities", "hand", "far", "eyes", "beams", "cracks", "particles", "weather", "clouds", "outline", "generated", "inputs", "outputs", "storage"};
			case SKY -> new String[] {"type", "enabled", "bypass", "vertex", "geometry", "fragment", "writes", "blend", "inputs", "outputs", "storage"};
			case SHADOW -> new String[] {"type", "enabled", "bypass", "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend",
				"entities", "generated", "inputs", "outputs", "storage", "resolution", "distance", "light_step",
				"cascades", "cascade_fit", "cascade_distances", "cascade_split", "cascade_intervals", "entity_distance", "translucent"};
			case UPSCALE -> new String[] {"type", "enabled", "inputs", "outputs"};
		});
		// a disabled pass is checked like the others, only this limit does not count it
		if (this.type != PassType.FULLSCREEN && this.type != PassType.COMPUTE && this.enabled && types.putIfAbsent(this.type, this.typeValue) != null) {
			throw error(this.typeValue, "only one " + this.typeName + " pass is allowed");
		}
		switch (this.type) {
			case FULLSCREEN -> fullscreen();
			case COMPUTE -> compute();
			case TERRAIN, TRANSLUCENT -> world();
			case SKY -> this.program = this.programs.read(this.pass, OwnShaders.GAME_VERTEX, null);
			case SHADOW -> shadow();
			case UPSCALE -> {
			}
		}
		if (this.pass.has("inputs")) {
			this.access.readInputs(this.pass.get("inputs"));
		}
		if (this.type == PassType.COMPUTE && this.invocations == null && !this.pass.has("outputs")) {
			throw error(this.pass, "a compute pass needs 'outputs', or 'invocations' if it writes only what is in its 'storage'");
		}
		// a compute pass with its own dispatch size may write only storage
		Json.Value outputs = this.invocations != null && !this.pass.has("outputs") ? new Json.Arr(List.of(), this.pass.line()) : required(this.pass, "outputs");
		this.access.readOutputs(outputs);
		checkOutputs(outputs);
		if (this.pass.has("storage")) {
			this.access.readStorage(this.pass.get("storage"));
		}
		if (this.access.outputs.isEmpty() && this.access.storage.stream().noneMatch(Storage::write)) {
			throw error(this.pass, "writes nothing: it has no outputs and no storage it may write");
		}
		Pass pass = new Pass(this.name, this.type, this.program, this.compute, List.copyOf(this.access.inputs), List.copyOf(this.access.outputs),
			List.copyOf(this.access.storage), this.invocations != null ? List.copyOf(this.invocations) : null, this.workgroups, this.shadow, this.entities, this.hand, this.far,
			Map.copyOf(this.parts), Map.copyOf(this.game), this.access.names(), this.draw, this.repeat, Map.copyOf(this.access.outputMips), this.pass.line(), this.indirect, this.generated,
			update(this.pass.get("update")));
		checkBlending(pass);
		return pass;
	}

	private void fullscreen() throws PackError {
		this.program = this.programs.read(this.pass, null, null);
		Json.Value at = this.pass.get("draw");
		if (at == null) {
			return;
		}
		if (this.program.vertex() == null) {
			throw error(at, "'draw' needs a vertex shader");
		}
		if (at instanceof Json.Obj spec) {
			this.indirect = indirect(spec, "draw", 2, MAX_VERTICES);
		}
		this.draw = draw(at, this.indirect);
	}

	private void compute() throws PackError {
		this.compute = this.programs.shaderPath(required(this.pass, "compute"));
		if (this.pass.has("invocations") && this.pass.has("workgroups")) {
			throw error(this.pass.get("workgroups"), "give 'invocations' or 'workgroups', not both");
		}
		this.workgroups = this.pass.has("workgroups");
		String field = this.workgroups ? "workgroups" : "invocations";
		Json.Value size = this.pass.get(field);
		if (size == null) {
			return;
		}
		if (size instanceof Json.Obj spec) {
			this.indirect = indirect(spec, field, 3, PackParser.MAX_INVOCATIONS);
			this.invocations = new ArrayList<>(this.indirect.max());
		} else {
			List<Json.Value> items = array(size, field).items();
			if (items.isEmpty() || items.size() > 3) {
				throw error(size, "'" + field + "' is [x], [x, y] or [x, y, z], or {\"buffer\": ..., \"max\": [...]}");
			}
			this.invocations = new ArrayList<>();
			for (Json.Value v : items) {
				this.invocations.add(this.numbers.screenSetting(v, field, 1, 1, PackParser.MAX_INVOCATIONS));
			}
		}
		while (this.invocations.size() < 3) {
			this.invocations.add(Setting.ONE);
		}
	}

	/** A terrain or translucent pass. */
	private void world() throws PackError {
		this.program = this.programs.read(this.pass, OwnShaders.TERRAIN_VERTEX, null);
		this.entities = this.programs.models(this.pass, "entities");
		this.hand = this.programs.models(this.pass, "hand");
		this.far = this.programs.far(this.pass, this.program);
		for (ModelPart part : ModelPart.values()) {
			Program program = this.programs.models(this.pass, part.key);
			if (program != null) {
				this.parts.put(part, part == ModelPart.CRACKS && this.type == PassType.TERRAIN ? this.programs.blending(program, PackDefinition.Blend.CRACKS) : program);
			}
		}
		this.generated = generated(null);
		for (GameCategory category : GameCategory.values()) {
			Program program = this.programs.game(this.pass, category);
			if (program != null) {
				this.game.put(category, program);
			}
		}
	}

	private void shadow() throws PackError {
		this.program = this.programs.read(this.pass, OwnShaders.TERRAIN_VERTEX, OwnShaders.TERRAIN_SHADOW);
		this.entities = this.programs.shadowEntities(this.pass);
		this.generated = generated(OwnShaders.GENERATED_SHADOW);
		Program translucent = this.programs.shadowTranslucent(this.pass);
		boolean entityDistance = this.pass.has("entity_distance");
		if (entityDistance && !this.pass.has("entities")) {
			throw error(this.pass.get("entity_distance"), "'entity_distance' needs an 'entities' program");
		}
		boolean cascades = this.pass.has("cascades");
		for (String field : List.of("cascade_fit", "cascade_distances", "cascade_split", "cascade_intervals")) {
			if (!cascades && this.pass.has(field)) {
				throw error(this.pass.get(field), "'" + field + "' needs 'cascades'");
			}
		}
		int most = PackParser.MAX_SHADOW_CASCADES;
		List<Setting> distances = perCascade("cascade_distances", most - 1, "where each cascade but the last ends; the last one ends at 'distance'",
			0.0, PackParser.MAX_SHADOW_DISTANCE, false);
		List<Setting> intervals = perCascade("cascade_intervals", most, "every how many frames each cascade is drawn",
			1, PackParser.MAX_CASCADE_INTERVAL, true);
		this.shadow = new ShadowSettings(
			setting("resolution", DEFAULT_SHADOW_RESOLUTION, PackParser.MIN_SHADOW_RESOLUTION, PackParser.MAX_SHADOW_RESOLUTION, true),
			setting("distance", DEFAULT_SHADOW_DISTANCE, PackParser.MIN_SHADOW_DISTANCE, PackParser.MAX_SHADOW_DISTANCE, false),
			setting("light_step", DEFAULT_SHADOW_LIGHT_STEP, 0.0, PackParser.MAX_SHADOW_LIGHT_STEP, false),
			cascades ? setting("cascades", 1, 1, most, true) : null,
			this.numbers.choice(this.pass.get("cascade_fit"), "cascade_fit", PackDefinition.CASCADE_FIT_VIEW,
				List.of(PackDefinition.CASCADE_FIT_VIEW, PackDefinition.CASCADE_FIT_CAMERA)),
			distances,
			setting("cascade_split", DEFAULT_CASCADE_SPLIT, 0.0, 1.0, false),
			intervals,
			entityDistance ? setting("entity_distance", 0.0, 0.0, PackParser.MAX_SHADOW_DISTANCE, false) : null,
			translucent
		);
	}

	private Setting setting(String field, double fallback, double min, double max, boolean integral) throws PackError {
		return this.numbers.setting(this.pass.get(field), field, fallback, min, max, integral);
	}

	private List<Setting> perCascade(String field, int most, String meaning, double fallback, double max, boolean integral) throws PackError {
		if (!this.pass.has(field)) {
			return List.of();
		}
		List<Json.Value> items = array(this.pass.get(field), field).items();
		if (items.isEmpty() || items.size() > most) {
			throw error(this.pass.get(field), "'" + field + "' needs 1 to " + most + " entries (" + meaning + ")");
		}
		List<Setting> out = new ArrayList<>();
		for (Json.Value v : items) {
			out.add(this.numbers.setting(v, field, fallback, 1, max, integral));
		}
		return List.copyOf(out);
	}

	/** {@code "generated"} of a terrain, translucent or shadow pass, or null if it has none or its {@code enabled} turns it off. */
	private @Nullable Generated generated(@Nullable String ownFragment) throws PackError {
		if (!this.pass.has("generated")) {
			return null;
		}
		Json.Obj o = object(this.pass.get("generated"), "generated");
		allowFields(o, "vertex", "geometry", "fragment", "writes", "blend", "enabled", "draw");
		if (!o.has("vertex")) {
			throw error(o, "'generated' needs its own vertex shader, which makes the triangles");
		}
		Json.Value at = required(o, "draw");
		Indirect indirect = at instanceof Json.Obj spec ? indirect(spec, "draw", 2, MAX_VERTICES) : null;
		Draw draw = draw(at, indirect);
		Program program = this.programs.read(o, null, ownFragment);
		return this.conditions.test(o.get("enabled")) ? new Generated(program, draw, indirect) : null;
	}

	/** {@code {"buffer": ..., "offset": 0, "max": [...]}}: counts the pass reads from one of the pack's buffers when it runs. */
	private Indirect indirect(Json.Obj o, String field, int entries, int limit) throws PackError {
		allowFields(o, "buffer", "offset", "max");
		if (!o.has("buffer") || !o.has("max")) {
			throw error(o, "'" + field + "' as an object takes its counts from a buffer: {\"buffer\": name, \"max\": [...]}");
		}
		String buffer = string(o.get("buffer"), "buffer");
		if (!this.resources.buffers.containsKey(buffer)) {
			throw error(o.get("buffer"), "'" + field + "' takes its counts from '" + buffer + "', which is not a buffer of the pack");
		}
		int offset = o.has("offset") ? integer(o.get("offset"), "offset") : 0;
		if (offset < 0 || offset % 4 != 0 || offset > PackParser.MAX_BUFFER_BYTES - 12) {
			throw error(o.get("offset"), "'offset' is a byte offset into the buffer, a multiple of 4");
		}
		List<Json.Value> items = array(o.get("max"), "max").items();
		if (items.isEmpty() || items.size() > entries) {
			throw error(o.get("max"), "'" + field + "' needs 'max' with 1 to " + entries + " entries, the largest count the buffer may give for each");
		}
		List<Setting> max = new ArrayList<>();
		for (Json.Value v : items) {
			Setting count = this.numbers.screenSetting(v, field + " max", 1, 1, limit);
			max.add(this.numbers.followsScreen(count) ? count : new Setting(this.numbers.whole(v, field + " max", 1, limit), null));
		}
		return new Indirect(buffer, offset, List.copyOf(max));
	}

	/** {@code indirect}: the counts that {@code value} takes from a buffer; the draw is the largest one they may make then. */
	private Draw draw(Json.Value value, @Nullable Indirect indirect) throws PackError {
		if (indirect != null) {
			return largest(value, indirect);
		}
		List<Json.Value> args = array(value, "draw").items();
		if (args.isEmpty() || args.size() > 2) {
			throw err(value, "'draw' needs [vertices] or [vertices, instances]");
		}
		int vertices = this.numbers.whole(args.getFirst(), "draw vertices", 1, MAX_VERTICES);
		int instances = args.size() == 2 ? this.numbers.whole(args.get(1), "draw instances", 1, MAX_VERTICES) : 1;
		if (vertices % 3 != 0) {
			throw err(args.getFirst(), "draw vertices must be a multiple of 3");
		}
		if ((long) vertices * instances > MAX_VERTICES) {
			throw err(value, "'draw' exceeds " + MAX_VERTICES + " vertices across all instances");
		}
		return new Draw(vertices, instances);
	}

	/** As far as it is known before the size of the picture is. */
	private static Draw largest(Json.Value at, Indirect indirect) throws PackError {
		if (indirect.max().stream().anyMatch(max -> max.option() != null)) {
			return Draw.TRIANGLE;
		}
		int vertices = (int) indirect.max().getFirst().value();
		int instances = indirect.max().size() > 1 ? (int) indirect.max().get(1).value() : 1;
		if (vertices < 3) {
			throw err(at, "the largest vertex count of 'draw' must be at least 3");
		}
		if ((long) vertices * instances > MAX_VERTICES) {
			throw err(at, "'draw' may exceed " + MAX_VERTICES + " vertices across all instances");
		}
		return new Draw(vertices - vertices % 3, instances);
	}

	private void checkOutputs(Json.Value at) throws PackError {
		List<String> outputs = this.access.outputs;
		if (outputs.isEmpty() && this.invocations == null) {
			throw error(at, "needs at least one output" + (this.type == PassType.COMPUTE ? " (or 'invocations' and storage it writes)" : ""));
		}
		if (this.type == PassType.UPSCALE) {
			checkUpscale(at);
		}
		if (this.type == PassType.SHADOW && !outputs.contains(PackDefinition.SHADOW_DEPTH)) {
			throw error(at, "a shadow pass writes shadow_depth");
		}
		if (this.type == PassType.SHADOW && outputs.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT) && !this.pass.has("translucent")) {
			throw error(at, "shadow_depth_translucent needs a 'translucent' program");
		}
		if (this.type == PassType.TRANSLUCENT && outputs.equals(List.of(PackDefinition.TRANSLUCENT_DEPTH))) {
			throw error(at, "needs at least one output resource besides translucent_depth");
		}
		if (this.type == PassType.COMPUTE || this.type == PassType.SHADOW) {
			return;
		}
		List<String> colors = outputs.stream().filter(out -> !out.equals(PackDefinition.TRANSLUCENT_DEPTH)).toList();
		String first = colors.getFirst();
		String size = this.resources.outputSize(first);
		for (String out : colors) {
			if (!this.access.outputMips.getOrDefault(first, Mip.BASE).equals(this.access.outputMips.getOrDefault(out, Mip.BASE))) {
				throw error(at, "all fullscreen outputs must select the same mip level");
			}
			if (!this.resources.outputSize(out).equals(size)) {
				throw error(at, "all outputs of a " + this.typeName + " pass must have the same size, but '" + first + "' has " + size + " and '" + out + "' has "
					+ this.resources.outputSize(out));
			}
		}
	}

	/**
	 * An upscale pass turns one image of the screen's size into another; without upscaling the one stands in for the other. Puts
	 * {@code color} first among the inputs, before the optional {@code reactive} and {@code motion}.
	 */
	private void checkUpscale(Json.Value out) throws PackError {
		Json.Value in = required(this.pass, "inputs");
		List<String> names = this.access.inputNames;
		if (!(in instanceof Json.Obj) || !names.contains("color") || !Set.of("color", "reactive", "motion").containsAll(names)) {
			throw error(in, "an upscale pass takes the picture to enlarge as \"inputs\": { \"color\": <resource> }, and optionally a mask, "
				+ "\"reactive\", and motion vectors, \"motion\"");
		}
		this.access.moveToFront(names.indexOf("color"));
		if (this.access.outputs.size() != 1) {
			throw error(out, "an upscale pass has one output");
		}
		for (int i = 0; i < names.size(); i++) {
			Input input = this.access.inputs.get(i);
			boolean motion = names.get(i).equals("motion");
			Resource from = this.resources.images.get(input.resource());
			if (from == null || from.file() != null || !screenImage(from) || !input.mip().equals(Mip.ALL)) {
				throw error(in, "'" + names.get(i) + "' must be an image of the pack with "
					+ (i == 0 ? "colours" : motion ? "motion vectors" : "a number from 0 to 1 per pixel") + " and the screen's size (scale 1.0)");
			}
			if (motion && from.format() != TextureFormat.RG16F && from.format() != TextureFormat.RGBA16F) {
				throw error(in, "'motion' must be rg16f or rgba16f: motion vectors are small numbers of either sign");
			}
		}
		Resource to = this.resources.images.get(this.access.outputs.getFirst());
		if (to == null || !screenImage(to) || to.history() || to.clear() != null || to.mipmaps() != Mipmaps.NONE) {
			throw error(out, "the output must be an image of the pack with colours and scale 1.0, without 'history', 'clear' and 'mipmaps' "
				+ "(with upscaling off its readers get 'color' instead)");
		}
	}

	private static boolean screenImage(Resource r) {
		return r.size() == null && !r.shadowSize() && !r.format().integer() && r.scale().equals(Setting.ONE);
	}

	/** {@code "update"}: {@code "once"}, or when the pass runs again. */
	private @Nullable Update update(Json.@Nullable Value value) throws PackError {
		if (value == null) {
			return null;
		}
		if (!PackNames.isVariable(this.name) || PackNames.isReserved(this.name)) {
			throw error(value, "a pass with 'update' needs a name shaders can use (letters, digits and _), its age is frame.age." + this.name);
		}
		if (value instanceof Json.Str s) {
			if (!s.value().equals("once")) {
				throw error(value, "'update' is \"once\" or an object with every, moved, turned, sun, weather and world");
			}
			return new Update(null, null, null, null, null, false);
		}
		Json.Obj o = object(value, "update");
		allowFields(o, "every", "moved", "turned", "sun", "weather", "world");
		return new Update(trigger(o, "every", 1, PackParser.MAX_UPDATE_FRAMES), trigger(o, "moved", 0, 4096), trigger(o, "turned", 0, 180), trigger(o, "sun", 0, 180),
			trigger(o, "weather", 0, 1), bool(o, "world", false));
	}

	private @Nullable Setting trigger(Json.Obj update, String field, int min, int max) throws PackError {
		return update.has(field) ? this.numbers.setting(update.get(field), field, field.equals("weather") ? 0.1 : 1, min, max, field.equals("every")) : null;
	}

	private void checkBlending(Pass pass) throws PackError {
		for (PassProgram program : pass.programs()) {
			for (String out : pass.colorOutputs()) {
				Resource image = this.resources.images.get(out);
				if (image != null && image.format().integer() && program.blendsInto(out)) {
					throw error(this.pass, (program.what().isEmpty() ? "it" : "its '" + program.what() + "' program") + " blends into '" + out
						+ "', and integers do not blend (give the program \"blend\": { \"" + out + "\": \"off\" }, or leave '" + out + "' out of its \"writes\")");
				}
			}
		}
	}

	/** By output of the pass, the input its readers get while the pass is disabled: {@code "bypass"}, or what is enlarged. */
	Map<String, Json.Value> bypass(Pass pass) throws PackError {
		if (this.type == PassType.UPSCALE) {
			return Map.of(pass.outputs().getFirst(), new Json.Str(pass.inputs().getFirst().resource(), this.pass.line()));
		}
		Json.Value value = this.pass.get("bypass");
		if (value == null) {
			return Map.of();
		}
		if (!this.pass.has("enabled")) {
			throw error(value, "'bypass' says what readers get while 'enabled' turns the pass off, and it has no 'enabled'");
		}
		Map<String, Json.Value> out = new HashMap<>();
		for (Map.Entry<String, Json.Value> entry : object(value, "bypass").fields().entrySet()) {
			String output = entry.getKey();
			String input = string(entry.getValue(), "bypass");
			Resource from = this.resources.images.get(output);
			if (!pass.outputs().contains(output) || from == null) {
				throw error(entry.getValue(), "'bypass' names '" + output + "', which is not a pack resource among its outputs");
			}
			if (pass.inputs().stream().noneMatch(i -> i.resource().equals(input)) || input.startsWith(PackDefinition.PREV_PREFIX)) {
				throw error(entry.getValue(), "'bypass' must name one of its inputs (not prev:), '" + input + "' is not");
			}
			Resource to = this.resources.images.get(input);
			if (from.volume() || from.format().integer() || (to == null ? from.shadowSize()
				: to.volume() || to.format().integer() || to.shadowSize() != from.shadowSize())) {
				throw error(entry.getValue(), "'" + input + "' cannot stand in for '" + output + "': both must be ordinary 2D images with colours");
			}
			out.put(output, entry.getValue());
		}
		return out;
	}
}
