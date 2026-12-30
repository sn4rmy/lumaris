package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Buffer;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The {@code passes} of a pack (docs/FORMAT.md §4): what they ask of each other, and who reads what once some of them do not run. */
final class PassesParser {
	private final ResourcesParser resources;
	/** Those that run, in the order of pack.json. */
	final List<Pass> passes = new ArrayList<>();
	/** Those that their {@code enabled} turns off. */
	final List<Pass> disabled = new ArrayList<>();
	/** By pass, then by output: the input its readers get while the pass is off. */
	private final Map<String, Map<String, Json.Value>> bypasses = new HashMap<>();

	PassesParser(Json.Value value, ResourcesParser resources, Numbers numbers, Conditions conditions, PackSource source) throws PackError {
		this.resources = resources;
		Map<PassType, Json.Value> types = new EnumMap<>(PassType.class);
		for (Json.Value item : limitedArray(value, "passes").items()) {
			PassParser parser = new PassParser(object(item, "pass"), resources, numbers, conditions, source);
			Pass pass = parser.read(types);
			this.bypasses.put(pass.name(), parser.bypass(pass));
			(parser.enabled ? this.passes : this.disabled).add(pass);
		}
		checkShadowSized();
		boolean terrain = types.containsKey(PassType.TERRAIN);
		if (types.containsKey(PassType.TRANSLUCENT) && !terrain) {
			throw err(types.get(PassType.TRANSLUCENT), "a translucent pass needs a terrain pass: it draws over the world the terrain pass drew");
		}
		if (types.containsKey(PassType.SKY) && !terrain) {
			throw err(types.get(PassType.SKY), "a sky pass needs a terrain pass: without one the game draws its own sky into scene_color");
		}
		if (this.passes.stream().allMatch(pass -> pass.type() == PassType.UPSCALE)) {
			// an upscale pass alone has nothing to enlarge
			throw err(value, this.disabled.isEmpty() ? "'passes' must contain at least one pass" + (this.passes.isEmpty() ? "" : " besides the upscale pass")
				: "every pass is turned off by its 'enabled'");
		}
	}

	private static PackError error(Pass at, String message) {
		return new PackError(PackParser.PACK_JSON, at.line(), "pass '" + at.name() + "' " + message);
	}

	private @Nullable Pass first(PassType type) {
		return this.passes.stream().filter(pass -> pass.type() == type).findFirst().orElse(null);
	}

	/** An image with the shadow map's size needs a shadow pass. A fullscreen pass draws one layer: with cascades such an image has one per cascade. */
	private void checkShadowSized() throws PackError {
		List<Pass> all = Stream.concat(this.passes.stream(), this.disabled.stream()).toList();
		Pass shadow = all.stream().filter(pass -> pass.type() == PassType.SHADOW).findFirst().orElse(null);
		for (Pass pass : shadow == null ? all : List.<Pass>of()) {
			for (String out : pass.outputs()) {
				if (this.resources.isShadowSized(out)) {
					throw new PackError(PackParser.PACK_JSON, this.resources.images.get(out).line(), "resource '" + out + "' has the size of the shadow map "
						+ "(\"size\": \"shadow\"), and the pack has no shadow pass");
				}
			}
		}
		for (Pass pass : this.passes) {
			for (String out : pass.type() == PassType.FULLSCREEN ? pass.outputs() : List.<String>of()) {
				if (this.resources.isShadowSized(out) && shadow.shadow().layered()) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': '" + out + "' has a layer per shadow cascade; write it from a "
						+ "compute pass (one z slice per cascade)");
				}
			}
		}
	}

	/** Takes the buffer away from every pass. */
	void withoutStorage(String buffer) {
		this.passes.replaceAll(pass -> pass.withoutStorage(buffer));
		this.disabled.replaceAll(pass -> pass.withoutStorage(buffer));
	}

	/**
	 * What a pass with {@code update} writes must keep its contents while the pass does not run: nothing clears it, nothing else writes it,
	 * and it has no second image for history.
	 */
	void checkUpdates(boolean worldVoxels) throws PackError {
		for (Pass pass : this.passes) {
			if (pass.update() == null) {
				continue;
			}
			if (pass.update().world() && !worldVoxels) {
				throw error(pass, "has 'update', so its 'world' trigger needs 'world_voxels': the volume says how far it looks");
			}
			for (String out : pass.writes()) {
				if (out.equals(PackDefinition.SCENE_COLOR) || out.equals(PackDefinition.MOTION)) {
					throw error(pass, "has 'update', so it cannot write " + out + ", which is new in every frame");
				}
				Resource image = this.resources.images.get(out);
				if (image != null && (image.clear() != null || image.history())) {
					throw error(pass, "has 'update', so '" + out + "' must keep what it wrote: give it no " + (image.history() ? "history" : "clear"));
				}
				Buffer buffer = this.resources.buffers.get(out);
				if (buffer != null && buffer.clear()) {
					throw error(pass, "has 'update', so buffer '" + out + "' must keep what it wrote: give it no clear");
				}
				for (Pass other : this.passes) {
					if (other != pass && other.writes().contains(out)) {
						throw error(pass, "has 'update', so it must be the only pass that writes '" + out + "', and '" + other.name() + "' writes it too");
					}
				}
			}
		}
	}

	/** Readers of what a disabled pass writes get its {@code bypass}. Returns the resource that {@code final} means then. */
	@Nullable String bypass(@Nullable String finalResource) throws PackError {
		Map<String, Json.Value> replaced = new HashMap<>();
		for (Pass pass : this.disabled) {
			this.bypasses.get(pass.name()).forEach((output, input) -> {
				// if another pass writes it as well, readers get what that one leaves
				if (this.passes.stream().noneMatch(p -> p.writes().contains(output))) {
					replaced.put(output, input);
				}
			});
		}
		return replaced.isEmpty() ? finalResource : replace(replaced, "'bypass'", finalResource);
	}

	/** Without upscaling its pass does not run: whoever reads what it writes reads its colour input, which has the display's size then. */
	@Nullable String withoutUpscale(@Nullable String finalResource) throws PackError {
		Pass upscale = first(PassType.UPSCALE);
		if (upscale == null) {
			return finalResource;
		}
		this.passes.remove(upscale);
		return replace(this.bypasses.get(upscale.name()), "the upscale pass", finalResource);
	}

	/** Gives the upscale pass the inputs that {@code upscaler} reads. */
	void upscaleWith(Upscaler upscaler) {
		this.passes.replaceAll(pass -> pass.type() != PassType.UPSCALE ? pass
			: upscaler == Upscaler.FSR ? withWorldInputs(pass) : pass.withInputs(pass.inputs().subList(0, 1)));
	}

	/** An upscale pass that runs FSR also reads the depth of the world and the hand, and their motion if the pack gives no motion of its own. */
	private static Pass withWorldInputs(Pass upscale) {
		List<Input> inputs = new ArrayList<>(upscale.inputs());
		if (upscale.upscaleInput("motion") == null) {
			inputs.add(Input.unfiltered(PackDefinition.MOTION));
		}
		inputs.add(Input.unfiltered(PackDefinition.SCENE_DEPTH));
		inputs.add(Input.unfiltered(PackDefinition.HAND_DEPTH));
		return upscale.withInputs(inputs);
	}

	/** Gives readers of a resource the one it is {@code replaced} with, because of what {@code reason} names. */
	private @Nullable String replace(Map<String, Json.Value> replaced, String reason, @Nullable String finalResource) throws PackError {
		for (int i = 0; i < this.passes.size(); i++) {
			Pass pass = this.passes.get(i);
			List<Input> inputs = new ArrayList<>();
			for (Input input : pass.inputs()) {
				Json.Value at = replaced.get(input.baseName());
				inputs.add(at == null ? input : replacement(pass, input, follow(replaced, input.baseName()), at, reason));
			}
			this.passes.set(i, pass.withInputs(inputs));
		}
		return finalResource != null ? follow(replaced, finalResource) : null;
	}

	private Input replacement(Pass pass, Input input, String target, Json.Value at, String reason) throws PackError {
		String base = input.baseName();
		if (pass.writes().contains(target)) {
			throw err(at, "pass '" + pass.name() + "' reads '" + base + "', which " + reason + " replaces with '" + target + "', but the pass writes '" + target + "'");
		}
		if (!input.mip().equals(Mip.ALL)) {
			this.resources.checkMip(at, target, input.mip(), pass.iterations(), false);
		}
		if (pass.type().world() && PackDefinition.isFrameResource(target)) {
			throw err(at, "pass '" + pass.name() + "' reads '" + base + "', which " + reason + " replaces with '" + target
				+ "', but it runs before the game draws the frame and cannot read that");
		}
		Resource image = this.resources.images.get(target);
		if (input.isPrevious() && (image == null || !image.history())) {
			throw err(at, "pass '" + pass.name() + "' reads 'prev:" + base + "', so " + reason + " needs \"history\": true on '" + target + "' too");
		}
		boolean nearest = target.equals(PackDefinition.SCENE_DEPTH) || target.equals(PackDefinition.HAND_DEPTH);
		Input other = input.of(input.isPrevious() ? PackDefinition.PREV_PREFIX + target : target);
		return nearest ? other.asNearest() : other;
	}

	/** Where a chain of bypassed passes ends. A pass reads its input from another pass, so a loop would be one in the graph, but is cut here. */
	private static String follow(Map<String, Json.Value> replaced, String name) {
		Set<String> seen = new HashSet<>();
		while (replaced.get(name) instanceof Json.Str s && seen.add(name)) {
			name = s.value();
		}
		return name;
	}

	static boolean readsAny(Pass pass, Set<String> names) {
		return pass.reads().stream().anyMatch(input -> !input.isPrevious() && names.contains(input.resource()));
	}

	/**
	 * What is written once the picture has the display's size: the output of the upscale pass and everything made from it in the same frame
	 * (docs/FORMAT.md §4.18). Empty without an upscale pass.
	 */
	Set<String> displaySized() throws PackError {
		Pass upscale = first(PassType.UPSCALE);
		if (upscale == null) {
			return Set.of();
		}
		Set<Pass> after = new HashSet<>(Set.of(upscale));
		Set<String> names = new HashSet<>(Set.of(upscale.outputs().getFirst()));
		boolean grew = true;
		while (grew) {
			grew = false;
			for (int i = 0; i < this.passes.size(); i++) {
				Pass pass = this.passes.get(i);
				// or it goes on with an image such a pass, listed before it, wrote
				if (after.contains(pass) || !readsAny(pass, names) && this.passes.subList(0, i).stream()
					.noneMatch(p -> after.contains(p) && p.writes().stream().anyMatch(name -> names.contains(name) && pass.writes().contains(name)))) {
					continue;
				}
				if (pass.type().world() || pass.type() == PassType.TRANSLUCENT) {
					throw error(pass, "draws the world, which has the size before upscaling, and cannot "
						+ "use what the upscale pass or a later pass writes (last frame's image is there as 'prev:' of a resource with history)");
				}
				if (pass.writes().contains(PackDefinition.MOTION)) {
					throw error(pass, "writes motion_vectors, which have the size before upscaling, and cannot use what the upscale pass or a later pass writes");
				}
				after.add(pass);
				pass.writes().stream().filter(this.resources.images::containsKey).forEach(names::add);
				grew = true;
			}
		}
		for (Pass pass : this.passes) {
			for (String name : pass.writes()) {
				if (after.contains(pass) || !names.contains(name)) {
					continue;
				}
				Resource image = this.resources.images.get(name);
				if (image.size() == null && !image.shadowSize()) {
					throw error(pass, "writes '" + name + "' before the upscale pass and another pass writes it "
						+ "after it, where resources have the display's size: use two resources");
				}
			}
		}
		return Set.copyOf(names);
	}

	/** What only disabled passes write: it keeps the value it is cleared to. */
	Set<String> unwritten() {
		Set<String> unwritten = new HashSet<>();
		this.disabled.forEach(pass -> unwritten.addAll(pass.writes()));
		this.passes.forEach(pass -> unwritten.removeAll(pass.writes()));
		unwritten.removeAll(List.of(PackDefinition.TRANSLUCENT_DEPTH, PackDefinition.SCENE_COLOR, PackDefinition.MOTION));
		return Set.copyOf(unwritten);
	}
}
