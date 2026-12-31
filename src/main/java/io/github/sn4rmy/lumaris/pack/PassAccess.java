package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Names;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Storage;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Wrap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** What one pass reads and writes: its {@code inputs}, {@code outputs} and {@code storage}, and what its shaders call them. */
final class PassAccess {
	private static final Pattern MIP = Pattern.compile("([ir])(?:\\+([0-9]+))?|([0-9]+)");

	private final String pass;
	private final PassType type;
	/** As in pack.json. */
	private final String typeName;
	private final @Nullable Integer repeat;
	private final int count;
	private final ResourcesParser resources;
	private final Conditions conditions;

	final List<Input> inputs = new ArrayList<>();
	final List<String> outputs = new ArrayList<>();
	/** Levels of the outputs that choose one. */
	final Map<String, Mip> outputMips = new HashMap<>();
	final List<Storage> storage = new ArrayList<>();
	final List<String> inputNames = new ArrayList<>();
	private final List<String> outputNames = new ArrayList<>();
	private final List<String> storageNames = new ArrayList<>();

	PassAccess(String pass, PassType type, String typeName, @Nullable Integer repeat, ResourcesParser resources, Conditions conditions) {
		this.pass = pass;
		this.type = type;
		this.typeName = typeName;
		this.repeat = repeat;
		this.count = repeat == null ? 1 : repeat;
		this.resources = resources;
		this.conditions = conditions;
	}

	Names names() {
		return new Names(List.copyOf(this.inputNames), List.copyOf(this.outputNames), List.copyOf(this.storageNames));
	}

	private PackError error(Json.Value at, String message) {
		return err(at, "pass '" + this.pass + "': " + message);
	}

	void readInputs(Json.Value value) throws PackError {
		for (Named entry : named(value, "inputs")) {
			Json.Value at = entry.value();
			Input input = input(at);
			this.inputNames.add(entry.name() != null ? entry.name() : input.resource().replace(':', '_'));
			input = checked(at, input);
			if (at instanceof Json.Obj o && !this.conditions.test(o.get("enabled"))) {
				this.inputNames.removeLast();
				continue;
			}
			if (this.inputs.contains(input)) {
				throw error(at, "input '" + input.resource() + "' listed twice with the same filter, wrap, compare and mip");
			}
			this.inputs.add(input);
		}
	}

	private Input input(Json.Value value) throws PackError {
		if (value instanceof Json.Str s) {
			return new Input(s.value(), false, false, Wrap.CLAMP);
		}
		Json.Obj o = object(value, "input");
		allowFields(o, "resource", "filter", "compare", "wrap", "mip", "as", "enabled");
		String resource = string(required(o, "resource"), "resource");
		boolean nearest = false;
		if (o.has("filter")) {
			String filter = string(o.get("filter"), "filter");
			nearest = switch (filter) {
				case "nearest" -> true;
				case "linear" -> false;
				default -> throw err(o.get("filter"), "unknown filter '" + filter + "' (expected linear or nearest)");
			};
		}
		boolean compare = bool(o, "compare", false);
		Wrap wrap = Wrap.CLAMP;
		if (o.has("wrap")) {
			String word = string(o.get("wrap"), "wrap");
			wrap = switch (word) {
				case "clamp" -> Wrap.CLAMP;
				case "repeat" -> Wrap.REPEAT;
				case "mirror" -> Wrap.MIRROR;
				default -> throw err(o.get("wrap"), "unknown wrap '" + word + "' (expected clamp, repeat or mirror)");
			};
		}
		Json.Value at = o.get("mip");
		Input input = new Input(resource, nearest, compare, wrap, at == null ? Mip.ALL : mip(at));
		if (at != null) {
			this.resources.checkMip(at, input.baseName(), input.mip(), this.count, false);
		}
		return input;
	}

	/** The input as the pass can read it: some resources cannot be filtered. */
	private Input checked(Json.Value at, Input input) throws PackError {
		String base = input.baseName();
		Resource image = this.resources.images.get(base);
		boolean shadowDepth = base.equals(PackDefinition.SHADOW_DEPTH) || base.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
		boolean builtIn = PackDefinition.isGameResource(base) || base.equals(PackDefinition.MOTION) || shadowDepth || base.equals(PackDefinition.TRANSLUCENT_DEPTH);
		if (input.isPrevious()) {
			if (image == null) {
				throw error(at, "'" + input.resource() + "' needs a pack resource named '" + base + "'");
			}
			if (!image.history()) {
				throw error(at, "'" + input.resource() + "' needs \"history\": true on resource '" + base + "'");
			}
		} else if (!builtIn && image == null) {
			throw error(at, this.resources.buffers.containsKey(base) ? "'" + base + "' is a buffer: list it in 'storage', not in 'inputs'"
				: "unknown input resource '" + base + "'");
		}
		if (this.type.world() && PackDefinition.isFrameResource(base)) {
			throw error(at, this.typeName + " passes run before the game draws the rest of the frame and cannot read " + base);
		}
		if (base.equals(PackDefinition.SCENE_DEPTH) || base.equals(PackDefinition.HAND_DEPTH) || base.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
			return input.asNearest();
		}
		if (input.compare() && !shadowDepth) {
			throw error(at, "\"compare\" is only allowed for shadow_depth and shadow_depth_translucent");
		}
		// depth is read as is: filtering depth values makes no sense; and GPUs cannot filter integers
		return shadowDepth && !input.compare() || image != null && image.format().integer() ? input.asNearest() : input;
	}

	void readOutputs(Json.Value value) throws PackError {
		for (Named entry : named(value, "outputs")) {
			Json.Value at = entry.value();
			String name;
			Mip level = Mip.BASE;
			if (at instanceof Json.Obj target) {
				allowFields(target, "resource", "mip", "as", "enabled");
				name = string(required(target, "resource"), "resource");
				if (target.has("mip")) {
					Json.Value mip = target.get("mip");
					if (this.type != PassType.FULLSCREEN && this.type != PassType.COMPUTE) {
						throw error(mip, "only fullscreen and compute outputs can choose a mip level");
					}
					level = mip(mip);
					this.resources.checkMip(mip, name, level, this.count, true);
					this.outputMips.put(name, level);
				}
				if (!this.conditions.test(target.get("enabled"))) {
					checkOutput(at, name);
					continue;
				}
			} else {
				name = string(at, "output");
			}
			this.outputNames.add(entry.name() != null ? entry.name() : name);
			checkOutput(at, name);
			if (this.outputs.contains(name)) {
				throw error(at, "output '" + name + "' listed twice");
			}
			if (reads(name, level)) {
				throw error(at, "'" + name + "' is both an input and an output (use separate levels of a manual mip chain)");
			}
			this.outputs.add(name);
		}
	}

	private void checkOutput(Json.Value at, String name) throws PackError {
		if (name.startsWith(PackDefinition.PREV_PREFIX)) {
			throw error(at, "cannot write history '" + name + "'");
		}
		Resource image = this.resources.images.get(name);
		boolean drawsWorld = this.type == PassType.TERRAIN || this.type == PassType.TRANSLUCENT;
		switch (name) {
			case PackDefinition.SCENE_DEPTH, PackDefinition.HAND_DEPTH -> throw error(at, name + " is read-only");
			case PackDefinition.TRANSLUCENT_DEPTH -> {
				if (this.type != PassType.TRANSLUCENT) {
					throw error(at, "only the translucent pass writes translucent_depth");
				}
				return;
			}
			case PackDefinition.MOTION -> {
				if (this.type != PassType.FULLSCREEN) {
					throw error(at, "only fullscreen passes write motion_vectors, usually with \"blend\": \"add\"");
				}
				return;
			}
			case PackDefinition.SHADOW_DEPTH, PackDefinition.SHADOW_DEPTH_TRANSLUCENT -> {
				if (this.type != PassType.SHADOW) {
					throw error(at, "only a shadow pass writes " + name);
				}
				return;
			}
			default -> {
			}
		}
		if (this.type == PassType.SHADOW && !this.resources.isShadowSized(name)) {
			throw error(at, "a shadow pass writes shadow_depth, shadow_depth_translucent and resources with \"size\": \"shadow\", not '" + name + "'");
		}
		if (this.resources.isShadowSized(name) && this.type != PassType.SHADOW && this.type != PassType.COMPUTE && this.type != PassType.FULLSCREEN) {
			throw error(at, "resources with \"size\": \"shadow\" are written by the shadow pass, compute or fullscreen passes, not by " + this.typeName + " passes");
		}
		if (name.equals(PackDefinition.SCENE_COLOR)) {
			switch (this.type) {
				case COMPUTE -> throw error(at, "compute passes cannot write scene_color (use a resource and 'final')");
				case TERRAIN -> throw error(at, "terrain passes write pack resources (a gbuffer), not scene_color");
				case TRANSLUCENT -> throw error(at, "translucent passes write pack resources (a layer the pack composites), not scene_color");
				case SKY -> throw error(at, "sky passes write pack resources, not scene_color");
				default -> {
				}
			}
		} else if (image == null) {
			throw error(at, this.resources.buffers.containsKey(name) ? "'" + name + "' is a buffer: list it in 'storage', not in 'outputs'"
				: "unknown output resource '" + name + "'");
		} else if (drawsWorld && (!image.scale().equals(Setting.ONE) || image.size() != null)) {
			throw error(at, this.typeName + " outputs must have the screen's size, scale 1.0 (they share the game's depth buffer)");
		} else if (image.file() != null) {
			throw error(at, "'" + name + "' is loaded from a file and cannot be written");
		} else if (image.volume() && this.type != PassType.COMPUTE) {
			throw error(at, "3D resources are written by compute passes, not by " + this.typeName + " passes");
		}
	}

	/**
	 * {@code "storage"}: images and buffers bound in set 3, by name or as {@code { "resource": ..., "access": "read" | "read_write" }}.
	 * Storage that the pass only reads makes it a reader in the graph, storage it may write a writer.
	 */
	void readStorage(Json.Value value) throws PackError {
		Set<String> seen = new HashSet<>();
		for (Named entry : named(value, "storage")) {
			Json.Value item = entry.value();
			// what Lumaris fills is there to be read
			String name = item instanceof Json.Str s ? s.value() : null;
			boolean write = !PackDefinition.isWorldBuffer(name != null ? name : "");
			boolean on = true;
			Mip level = Mip.BASE;
			if (name == null) {
				Json.Obj o = object(item, "storage");
				allowFields(o, "resource", "access", "mip", "as", "enabled");
				on = this.conditions.test(o.get("enabled"));
				name = string(required(o, "resource"), "resource");
				write = !PackDefinition.isWorldBuffer(name);
				if (o.has("access")) {
					String access = string(o.get("access"), "access");
					write = switch (access) {
						case "read" -> false;
						case "read_write" -> true;
						default -> throw error(o.get("access"), "unknown access '" + access + "' (expected read or read_write)");
					};
				}
				if (o.has("mip")) {
					level = mip(o.get("mip"));
					this.resources.checkMip(o.get("mip"), name, level, this.count, write);
				}
			}
			checkStorage(item, name, entry.name(), write);
			if (!on) {
				continue;
			}
			if (!seen.add(name) || reads(name, level) || this.outputs.contains(name)) {
				throw error(item, "'" + name + "' is listed twice among its inputs, outputs and storage");
			}
			this.storage.add(new Storage(name, write, level));
			this.storageNames.add(entry.name() != null ? entry.name() : name);
		}
	}

	private void checkStorage(Json.Value at, String name, @Nullable String shaderName, boolean write) throws PackError {
		Resource image = this.resources.images.get(name);
		boolean worldBuffer = PackDefinition.isWorldBuffer(name);
		if (image == null && !this.resources.buffers.containsKey(name)) {
			throw error(at, "storage '" + name + "' " + (worldBuffer ? "is there only when pack.json has the field '" + name + "'" : "is not a pack resource or buffer"));
		}
		if (worldBuffer && write) {
			throw err(at, name + " is read-only");
		}
		if (shaderName != null && !shaderName.equals(name) && (worldBuffer || PackDefinition.isWorldBuffer(shaderName))) {
			throw err(at, (worldBuffer ? name : shaderName) + " must keep its name in storage");
		}
		if (image != null && (image.file() != null && write || image.shadowSize())) {
			throw error(at, "'" + name + "' cannot be storage" + (image.shadowSize() ? " (it has the shadow map's size)"
				: " that is written: it is loaded from a file (use \"access\": \"read\")"));
		}
	}

	/** Whether an input reads this level, or the resource cannot be read and written at once. */
	private boolean reads(String name, Mip level) {
		return this.inputs.stream().anyMatch(input -> input.resource().equals(name)
			&& (input.mip().overlaps(level, this.count) || !this.resources.images.containsKey(name) || this.resources.images.get(name).mipmaps() != Mipmaps.MANUAL));
	}

	/** A level: a number, or one that moves with the iteration, i up and r down. */
	private Mip mip(Json.Value at) throws PackError {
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
			if (this.repeat == null) {
				throw err(at, "mip '" + match.group() + "' needs 'repeat' on this pass");
			}
			int offset = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
			if (offset > 30) {
				throw err(at, "mip offset is too large");
			}
			if (this.repeat == 1) {
				return new Mip(offset, 0);
			}
			return match.group(1).equals("i") ? new Mip(offset, 1) : new Mip(offset + this.repeat - 1, -1);
		} catch (NumberFormatException e) {
			throw err(at, "mip level is too large");
		}
	}

	/** Puts an input in front of the others. */
	void moveToFront(int input) {
		Collections.swap(this.inputs, 0, input);
		Collections.swap(this.inputNames, 0, input);
	}

	/** An entry of a list of resources; {@code name}: what the shaders call it, null if pack.json does not say. */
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
				if (entry.getValue() instanceof Json.Obj spec && spec.has("as")) {
					throw err(spec.get("as"), "leave out 'as': the shaders already call this '" + entry.getKey() + "'");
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
			Json.Value resource = item instanceof Json.Obj spec ? spec.has("as") ? null : spec.get("resource") : item;
			if (resource instanceof Json.Str s) {
				taken.add(s.value().replace(':', '_'));
			}
		}
		for (Json.Value item : list.items()) {
			if (item instanceof Json.Obj spec && spec.has("as")) {
				Json.Value as = spec.get("as");
				String name = string(as, "as");
				if (!taken.add(name)) {
					throw err(as, "'" + what + "' has two entries called '" + name + "'");
				}
				Map<String, Json.Value> fields = new LinkedHashMap<>(spec.fields());
				Map<String, Integer> lines = new LinkedHashMap<>(spec.keyLines());
				fields.remove("as");
				lines.remove("as");
				out.add(new Named(shaderName(as, name, what), new Json.Obj(fields, lines, spec.line())));
			} else {
				out.add(new Named(null, item));
			}
		}
		return out;
	}

	private static String shaderName(Json.Value at, String name, String what) throws PackError {
		if (!PackNames.isVariable(name)) {
			throw err(at, "'" + what + "' names '" + name + "', which cannot be the name of a variable in a shader");
		}
		return name;
	}
}
