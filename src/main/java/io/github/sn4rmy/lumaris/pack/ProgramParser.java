package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlendFactor;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlendOp;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.shader.OwnShaders;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The programs of one pass: its own and those for some kinds of geometry (docs/FORMAT.md §4.5 to §4.10). */
final class ProgramParser {
	private final String pass;
	private final PackSource source;
	private final Conditions conditions;
	/** The names in the pass's {@code outputs} that are colour attachments and not turned off, before the outputs themselves are checked. */
	private final List<String> colors = new ArrayList<>();

	ProgramParser(String pass, Json.@Nullable Value outputs, PackSource source, Conditions conditions) throws PackError {
		this.pass = pass;
		this.source = source;
		this.conditions = conditions;
		if (outputs instanceof Json.Arr list) {
			for (Json.Value output : list.items()) {
				color(output);
			}
		} else if (outputs instanceof Json.Obj named) {
			for (Json.Value output : named.fields().values()) {
				color(output);
			}
		}
	}

	private void color(Json.Value output) throws PackError {
		if (output instanceof Json.Obj target && !this.conditions.test(target.get("enabled"))) {
			return;
		}
		if ((output instanceof Json.Obj target ? target.get("resource") : output) instanceof Json.Str s && !s.value().equals(PackDefinition.TRANSLUCENT_DEPTH)
			&& !s.value().equals(PackDefinition.SHADOW_DEPTH) && !s.value().equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)) {
			this.colors.add(s.value());
		}
	}

	private PackError error(Json.Value at, String message) {
		return err(at, "pass '" + this.pass + "': " + message);
	}

	/**
	 * The shaders, {@code writes} and {@code blend} of a pass or of a program inside one. {@code ownVertex}, {@code ownFragment}: Lumaris's
	 * shaders for what the pack leaves out; its fragment shaders write only depth.
	 */
	Program read(Json.Obj o, @Nullable String ownVertex, @Nullable String ownFragment) throws PackError {
		String vertex = o.has("vertex") ? shaderPath(o.get("vertex")) : ownVertex;
		boolean depthOnly = ownFragment != null && !o.has("fragment");
		String fragment = depthOnly ? ownFragment : shaderPath(required(o, "fragment"));
		String geometry = o.has("geometry") ? shaderPath(o.get("geometry")) : null;
		String tessControl = o.has("tess_control") ? shaderPath(o.get("tess_control")) : null;
		String tessEvaluation = o.has("tess_evaluation") ? shaderPath(o.get("tess_evaluation")) : null;
		if ((tessControl == null) != (tessEvaluation == null)) {
			throw error(o.get(tessControl != null ? "tess_control" : "tess_evaluation"), "tessellation needs both 'tess_control' and 'tess_evaluation'");
		}
		List<String> writes = null;
		if (o.has("writes")) {
			writes = new ArrayList<>();
			for (Json.Value v : array(o.get("writes"), "writes").items()) {
				writes.add(color(v, string(v, "writes"), "writes"));
			}
			writes = List.copyOf(writes);
		}
		Map<String, Blend> blend = new HashMap<>();
		Json.Value blendValue = o.get("blend");
		if (blendValue instanceof Json.Obj perOutput) {
			for (Map.Entry<String, Json.Value> entry : perOutput.fields().entrySet()) {
				blend.put(color(entry.getValue(), entry.getKey(), "blend"), blend(entry.getValue()));
			}
		} else if (blendValue != null) {
			Blend all = blend(blendValue);
			this.colors.forEach(output -> blend.put(output, all));
		}
		return new Program(vertex, tessControl, tessEvaluation, geometry, fragment, depthOnly ? List.of() : writes, Map.copyOf(blend));
	}

	/** The program for one kind of geometry, or null if the pass has none or its {@code enabled} turns it off. */
	private @Nullable Program inside(Json.@Nullable Value value, String what, String ownVertex, @Nullable String ownFragment, boolean tessellated) throws PackError {
		if (value == null || value instanceof Json.Bool off && !off.value()) {
			return null;
		}
		// the path of a fragment shader, or true for a program that is all Lumaris's own
		Json.Obj o = value instanceof Json.Str path ? new Json.Obj(Map.of("fragment", path), Map.of("fragment", path.line()), path.line())
			: value instanceof Json.Bool ? new Json.Obj(Map.of(), Map.of(), value.line()) : object(value, what);
		allowFields(o, "vertex", "tess_control", "tess_evaluation", "geometry", "fragment", "writes", "blend", "enabled");
		if (!tessellated && (o.has("tess_control") || o.has("tess_evaluation"))) {
			throw error(value, what + " cannot be tessellated");
		}
		boolean enabled = this.conditions.test(o.get("enabled"));
		Program program = read(o, ownVertex, ownFragment);
		return enabled ? program : null;
	}

	/** {@code "entities"}, {@code "hand"} or a {@link PackDefinition.ModelPart}. */
	@Nullable Program models(Json.Obj pass, String field) throws PackError {
		return inside(pass.get(field), field, OwnShaders.ENTITY_VERTEX, null, true);
	}

	/** The program with {@code rule} for the outputs that the pack does not say anything about. */
	Program blending(Program program, Blend rule) {
		Map<String, Blend> blend = new HashMap<>(program.blend());
		this.colors.stream().filter(program::writes).forEach(output -> blend.putIfAbsent(output, rule));
		return new Program(program.vertex(), program.tessControl(), program.tessEvaluation(), program.geometry(), program.fragment(), program.writes(), Map.copyOf(blend));
	}

	/**
	 * {@code "far"}, the land beyond the chunks: {@code true} for the pass's own shaders once more ({@code own}), or shaders for it alone.
	 * Null as well for a player who has no mod with such land.
	 */
	@Nullable Program far(Json.Obj pass, Program own) throws PackError {
		Json.Value value = pass.get("far");
		boolean there = this.conditions.feature(PackDefinition.FAR_TERRAIN);
		Program program;
		if (value instanceof Json.Bool same && same.value()) {
			if (own.geometry() != null || own.tessControl() != null) {
				throw error(value, "the far land cannot use shaders with a geometry or tessellation stage: give 'far' a vertex and a fragment shader of its own");
			}
			// another object: the same files are compiled in another way
			program = new Program(own.vertex(), null, null, null, own.fragment(), own.writes(), own.blend());
		} else {
			program = inside(value, "far", OwnShaders.TERRAIN_VERTEX, null, false);
			if (program != null && program.geometry() != null) {
				throw error(value, "far cannot have a geometry shader");
			}
		}
		return there ? program : null;
	}

	/** {@code "entities"} of a shadow pass, which can do without a fragment shader. */
	@Nullable Program shadowEntities(Json.Obj pass) throws PackError {
		return inside(pass.get("entities"), "shadow entities", OwnShaders.ENTITY_VERTEX, OwnShaders.ENTITY_SHADOW, true);
	}

	/** {@code "translucent"} of a shadow pass. */
	@Nullable Program shadowTranslucent(Json.Obj pass) throws PackError {
		return inside(pass.get("translucent"), "translucent", OwnShaders.TERRAIN_VERTEX, null, true);
	}

	@Nullable Program game(Json.Obj pass, GameCategory category) throws PackError {
		return inside(pass.get(category.key), category.key, OwnShaders.GAME_VERTEX, null, false);
	}

	private String color(Json.Value at, String name, String field) throws PackError {
		if (!this.colors.contains(name)) {
			throw error(at, "'" + field + "' names '" + name + "', which is not one of the pass's colour outputs (" + String.join(", ", this.colors) + ")");
		}
		return name;
	}

	/** A preset or {@code [srcColor, dstColor, srcAlpha, dstAlpha]}. */
	private Blend blend(Json.Value value) throws PackError {
		if (value instanceof Json.Arr list) {
			if (list.items().size() != 4) {
				throw error(value, "'blend' factors are [source colour, destination colour, source alpha, destination alpha]");
			}
			List<BlendFactor> factors = new ArrayList<>();
			for (Json.Value v : list.items()) {
				BlendFactor factor = BlendFactor.byId(string(v, "blend"));
				if (factor == null) {
					throw error(v, "unknown blend factor '" + string(v, "blend") + "' (known: "
						+ String.join(", ", Arrays.stream(BlendFactor.values()).map(x -> x.name().toLowerCase(Locale.ROOT)).toList()) + ")");
				}
				factors.add(factor);
			}
			return new Blend(true, BlendOp.ADD, factors.get(0), factors.get(1), factors.get(2), factors.get(3));
		}
		Blend preset = Blend.PRESETS.get(string(value, "blend"));
		if (preset == null) {
			throw error(value, "unknown blend '" + string(value, "blend") + "' (expected one of "
				+ String.join(", ", Blend.PRESETS.keySet().stream().sorted().toList()) + ", or four factors)");
		}
		return preset;
	}

	String shaderPath(Json.Value value) throws PackError {
		String path;
		try {
			path = PackSource.normalize(string(value, "shader path"));
		} catch (PackError e) {
			throw err(value, e.detail());
		}
		if (!this.source.exists(path)) {
			throw err(value, "shader " + this.source.missing(path));
		}
		return path;
	}
}
