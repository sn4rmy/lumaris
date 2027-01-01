package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler.Stage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Writes the shaders of an old program as GLSL 460 for a pass of the runtime. The code of the pack stays as it is, its {@code main} is called
 * by ours: that one fills what used to be vertex attributes, and turns the depth of OpenGL into the game's.
 */
final class Translator {
	/** What a program draws, and so where its vertices come from. */
	enum Kind {
		FULLSCREEN(null), COMPUTE(null), TERRAIN("lumaris_terrain.glsl"), ENTITIES("lumaris_entity.glsl"), HAND("lumaris_entity.glsl"), GAME("lumaris_game.glsl"),
		SHADOW_TERRAIN("lumaris_terrain.glsl"), SHADOW_ENTITIES("lumaris_entity.glsl"),
		/** The land of Distant Horizons: a colour for each vertex and no texture, and a projection of its own. */
		FAR("lumaris_terrain.glsl");

		final @Nullable String header;

		Kind(@Nullable String header) {
			this.header = header;
		}

		boolean shadow() {
			return this == SHADOW_TERRAIN || this == SHADOW_ENTITIES;
		}

		boolean world() {
			return this.header != null;
		}

		boolean terrain() {
			return this == TERRAIN || this == SHADOW_TERRAIN;
		}

		boolean entities() {
			return this == ENTITIES || this == HAND || this == SHADOW_ENTITIES;
		}
	}

	/**
	 * @param locations where the numbers of a fragment shader's outputs go in the pass; the others are not written
	 * @param alphaTest which pixels are thrown away for their alpha; null for none
	 * @param renderStage GLSL for {@code renderStage}
	 * @param occlusion how much of the darkness in corners counts; negative: it goes into the alpha of the colour
	 * @param hidden GLSL that is true for what the pack does not want at all, null if it takes everything
	 * @param names other names for samplers, where another program of the pass uses the same name for something else
	 * @param noAlpha outputs that go to a buffer without alpha, which has to read as 1
	 * @param viewport "scale x y": the part of the target that is drawn, null for all of it
	 * @param holders the pack's numbers of {@link EntityTags#HOLDERS}, -1 for one without
	 */
	record Use(Kind kind, Map<Integer, Integer> locations, @Nullable AlphaTest alphaTest, String renderStage, double occlusion, Models models, @Nullable String hidden,
		Map<String, String> names, Set<Integer> noAlpha, @Nullable String viewport, List<Integer> holders) {}

	/**
	 * @param test GLSL that is true for a pixel to throw away, with {@code alpha()} for its alpha
	 * @param reference GLSL for {@code alphaTestRef}. A shader that reads it does the test itself: its first output may hold anything
	 */
	record AlphaTest(@Nullable String test, String reference) {}

	/** Which models a program for models draws; it gets those of all kinds and leaves the others out. */
	enum Models { ALL, ENTITIES, BLOCK_ENTITIES }

	private static final String P = ShaderText.PREFIX;
	private static final Pattern EXTENSION = Pattern.compile("GL_(KHR_shader_subgroup\\w*|EXT_shader_subgroup_extended_types\\w*|EXT_shader_explicit_arithmetic_types\\w*|EXT_control_flow_attributes|EXT_shader_16bit_storage)");
	/** Extensions of OpenGL for small types, all of which Vulkan has in one. */
	private static final Set<String> SMALL_TYPES = Set.of("GL_NV_gpu_shader5", "GL_AMD_gpu_shader_int16", "GL_AMD_gpu_shader_half_float", "GL_ARB_gpu_shader_int64");
	/** Names of the texture of what is drawn. */
	static final Set<String> BASE_TEXTURE = Set.of(P + "texture", "tex", "gtexture");
	/** What Lumaris calls the maps of a model's texture ... */
	static final Map<String, String> MATERIAL_MAPS = Map.of("normals", "entityNormalMap", "specular", "entitySpecularMap");
	/** ... stands in {@link Use#names} for a sampler that is one of them. */
	static final String MATERIAL = P + "material";
	/** What {@link Use#names} says of other samplers that read it. */
	static final String DRAWN = "";
	/** Uniforms that change from draw to draw, with their type. */
	private static final Map<String, String> PER_DRAW = Map.ofEntries(Map.entry("entityId", "int"), Map.entry("blockEntityId", "int"), Map.entry("currentRenderedItemId", "int"),
		Map.entry("entityColor", "vec4"), Map.entry("renderStage", "int"), Map.entry("atlasSize", "ivec2"), Map.entry("blendFunc", "ivec4"), Map.entry("alphaTestRef", "float"),
		Map.entry("chunkOffset", "vec3"), Map.entry("modelOffset", "vec3"), Map.entry("modelViewMatrix", "mat4"), Map.entry("modelViewMatrixInverse", "mat4"),
		Map.entry("projectionMatrix", "mat4"), Map.entry("projectionMatrixInverse", "mat4"), Map.entry("normalMatrix", "mat3"), Map.entry("textureMatrix", "mat4"),
		Map.entry("colorModulator", "vec4"), Map.entry("instanceId", "int"));
	/** Vertex attributes a pack declares itself: type and value from the ones our code fills. */
	private static final Map<String, String[]> ATTRIBUTES = Map.ofEntries(
		Map.entry("vaPosition", new String[] {"vec4", P + "Vertex"}), Map.entry("vaColor", new String[] {"vec4", P + "Color"}),
		Map.entry("vaUV0", new String[] {"vec4", P + "MultiTexCoord0"}), Map.entry("vaUV1", new String[] {"ivec2", P + "overlay"}),
		Map.entry("vaUV2", new String[] {"vec4", P + "MultiTexCoord1"}), Map.entry("vaNormal", new String[] {"vec3", P + "Normal"}),
		Map.entry("mc_Entity", new String[] {"vec4", P + "entity"}), Map.entry("mc_midTexCoord", new String[] {"vec4", P + "MultiTexCoord3"}),
		Map.entry("at_tangent", new String[] {"vec4", P + "tangent"}), Map.entry("at_midBlock", new String[] {"vec4", P + "midBlock"}),
		Map.entry("at_velocity", new String[] {"vec3", "vec3(0.0)"}), Map.entry("mc_chunkFade", new String[] {"float", P + "fade"}),
		Map.entry("dhMaterialId", new String[] {"int", P + "material"}));
	/** Those a pack may use without declaring them, with the type they have in the game. In order, so that a shader is the same text in every run. */
	private static final Map<String, String> ASSUMED = new TreeMap<>(Map.of("vaPosition", "vec3", "vaNormal", "vec3", "vaColor", "vec4", "vaUV0", "vec2", "vaUV1", "ivec2", "vaUV2", "ivec2",
		"mc_chunkFade", "float", "dhMaterialId", "int"));
	/** What our code fills before the pack's runs, with its type. */
	private static final Map<String, String> FILLED = new LinkedHashMap<>();

	static {
		FILLED.put("Vertex", "vec4");
		FILLED.put("Normal", "vec3");
		FILLED.put("Color", "vec4");
		FILLED.put("SecondaryColor", "vec4");
		for (int i = 0; i < 8; i++) {
			FILLED.put("MultiTexCoord" + i, "vec4");
		}
		FILLED.put("overlay", "ivec2");
		FILLED.put("entity", "vec4");
		FILLED.put("tangent", "vec4");
		FILLED.put("midBlock", "vec4");
		FILLED.put("fade", "float");
		FILLED.put("material", "int");
	}

	private final UniformLayout uniforms;
	private final Use use;
	private final @Nullable ShaderText vertex;
	private final @Nullable ShaderText geometry;
	private final @Nullable ShaderText fragment;

	private Translator(UniformLayout uniforms, Use use, @Nullable ShaderText vertex, @Nullable ShaderText geometry, @Nullable ShaderText fragment) {
		this.uniforms = uniforms;
		this.use = use;
		this.vertex = vertex;
		this.geometry = geometry;
		this.fragment = fragment;
	}

	static String compute(ShaderText shader, UniformLayout uniforms, Map<String, String> names) {
		return new Translator(uniforms, new Use(Kind.COMPUTE, Map.of(), null, "0", 1.0, Models.ALL, null, names, Set.of(), null, List.of()), null, null, null).compute(shader);
	}

	/** The shaders of a program. */
	record Shaders(String vertex, @Nullable String geometry, String fragment) {}

	static Shaders graphics(ShaderText vertex, @Nullable ShaderText geometry, ShaderText fragment, UniformLayout uniforms, Use use) {
		Translator translator = new Translator(uniforms, use, vertex, geometry, fragment);
		return new Shaders(translator.vertex(), geometry == null ? null : translator.geometry(), translator.fragment());
	}

	/** The stage the fragment shader reads from. */
	private ShaderText last() {
		return this.geometry != null ? this.geometry : this.vertex;
	}

	private final StringBuilder out = new StringBuilder(1 << 16);
	/** What stands in the code in place of the declarations the pack had there, by name. */
	private final Map<String, String> places = new LinkedHashMap<>();
	/** Uniforms of ours, needed by what this file adds. */
	private final Map<String, String> needed = new LinkedHashMap<>();

	private String compute(ShaderText shader) {
		this.places.clear();
		return assemble(shader, "", "", "void main() {\n", "    " + P + "main();\n}\n");
	}

	// ---------------------------------------------------------------- vertex

	private String vertex() {
		ShaderText v = this.vertex;
		this.places.clear();
		StringBuilder before = new StringBuilder();
		StringBuilder declared = new StringBuilder();
		StringBuilder main = new StringBuilder();
		StringBuilder after = new StringBuilder();

		for (ShaderText.Variable in : v.inputs.values()) {
			String[] attribute = ATTRIBUTES.getOrDefault(in.name(), new String[] {"float", "0.0"});
			this.places.put(in.name(), in.type() + " " + in.name() + in.dimensions() + ";");
			if (in.dimensions().isEmpty()) {
				main.append("    ").append(in.name()).append(" = ").append(convert(attribute[1], attribute[0], in.type())).append(";\n");
			}
		}
		outputs(v, this.geometry != null ? this.geometry : this.fragment, declared, main);
		if (this.use.kind.entities() && (drawData(this.fragment) || this.geometry != null && drawData(this.geometry))) {
			before.append("flat out ivec3 ").append(P).append("outId;\nflat out vec4 ").append(P).append("outColor;\n");
			after.append("    ").append(P).append("outId = ").append(P).append("drawId;\n    ").append(P).append("outColor = ").append(P).append("drawColor;\n");
		}
		before.append(fill(v));
		main.append("    ").append(P).append("main();\n").append(after);
		if (this.geometry == null) {
			finish(v, declared, main);
			if (this.use.models != Models.ALL) {
				main.append("    if (").append(P).append("leftOut) {\n        gl_Position = vec4(0.0, 0.0, -1.0, 1.0);\n    }\n");
			}
		} else if (this.use.models != Models.ALL) {
			before.append("flat out int ").append(P).append("outLeft;\n");
			main.append("    ").append(P).append("outLeft = int(").append(P).append("leftOut);\n");
		}
		return assemble(v, before.toString(), declared.toString(), "void main() {\n    " + P + "fill();\n", main.append("}\n").toString());
	}

	/** What a stage hands on under this name. It may use what only the next one declares, which Iris lets it do. */
	private static ShaderText.@Nullable Variable output(ShaderText from, ShaderText.Variable in) {
		ShaderText.Variable out = from.outputs.get(in.name());
		return out == null && in.dimensions().isEmpty() && from.assumes(in.name()) ? in : out;
	}

	/** What a stage hands on: its declarations, and zeros to begin with. */
	private void outputs(ShaderText shader, ShaderText next, StringBuilder declared, StringBuilder main) {
		for (ShaderText.Variable in : next.inputs.values()) {
			if (output(shader, in) == in && !shader.outputs.containsKey(in.name())) {
				declared.append(interpolation(in)).append("out ").append(in.type()).append(' ').append(in.name()).append(";\n");
				main.append("    ").append(in.name()).append(" = ").append(in.type()).append("(0);\n");
			}
		}
		for (ShaderText.Variable o : shader.outputs.values()) {
			this.places.put(o.name(), (small(o.type()) ? "" : interpolation(o) + "out ") + o.type() + " " + o.name() + o.dimensions() + ";");
			if (o.dimensions().isEmpty() && components(o.type()) > 0) {
				main.append("    ").append(o.name()).append(" = ").append(o.type()).append("(0);\n");
			}
		}
		for (String varying : List.of("FrontColor", "BackColor", "FrontSecondaryColor", "BackSecondaryColor")) {
			if (shader.uses(P + varying)) {
				declared.append("out vec4 ").append(P).append(varying).append(";\n");
			}
		}
		if (shader.uses(P + "TexCoord")) {
			declared.append("out vec4 ").append(P).append("TexCoord[8];\n");
		}
		if (shader.uses(P + "FogFragCoord")) {
			declared.append("out float ").append(P).append("FogFragCoord;\n");
		}
	}

	/** What the last stage before the fragment shader does with each vertex. */
	private void finish(ShaderText shader, StringBuilder declared, StringBuilder body) {
		// what the fragment shader reads under another type than the one written here
		for (ShaderText.Variable in : this.fragment.inputs.values()) {
			ShaderText.Variable o = output(shader, in);
			if (o != null && !fits(o, in) && in.dimensions().isEmpty()) {
				String type = wide(in.type());
				declared.append(integer(type) ? "flat " : "").append("out ").append(type).append(' ').append(P).append("as_").append(in.name()).append(";\n");
				body.append("    ").append(P).append("as_").append(in.name()).append(" = ").append(convert(o.name(), o.type(), type)).append(";\n");
			}
		}
		if (this.use.viewport != null) {
			double[] part = part(this.use.viewport);
			body.append("    gl_Position.xy = ((gl_Position.xy + gl_Position.w) * ").append(part[0]).append(" + 2.0 * gl_Position.w * vec2(").append(part[1]).append(", ").append(part[2])
				.append(")) - gl_Position.w;\n");
		}
		boolean turned = this.use.kind.world() && !this.use.kind.shadow();
		body.append("    gl_Position.z = (gl_Position.w ").append(turned ? "-" : "+").append(" gl_Position.z").append(this.use.kind == Kind.HAND ? " / " + FramePlan.HAND_DEPTH : "")
			.append(") * ").append(this.use.kind == Kind.FAR ? "(0.5 * lumaris_farBehind)" : "0.5").append(";\n");
	}

	private static double[] part(String viewport) {
		double[] out = {1.0, 0.0, 0.0};
		String[] words = viewport.strip().split("\\s+");
		for (int i = 0; i < Math.min(3, words.length); i++) {
			try {
				out[i] = Double.parseDouble(words[i]);
			} catch (NumberFormatException e) {
				return new double[] {1.0, 0.0, 0.0};
			}
		}
		return out;
	}

	private static boolean drawData(ShaderText shader) {
		return shader.uses("entityId") || shader.uses("entityColor") || shader.uses("blockEntityId") || shader.uses("currentRenderedItemId");
	}

	/** The function that fills what the pack calls attributes. */
	private String fill(ShaderText v) {
		StringBuilder globals = new StringBuilder();
		FILLED.forEach((name, type) -> globals.append(type).append(' ').append(P).append(name).append(" = ").append(type).append("(0);\n"));
		StringBuilder body = new StringBuilder("void " + P + "fill() {\n");
		String lamp = "vec4(v.light * 240.0, 0.0, 1.0)";
		switch (this.use.kind) {
			case FULLSCREEN -> body.append("""
				    const vec2 corners[6] = vec2[](vec2(0, 0), vec2(1, 0), vec2(1, 1), vec2(1, 1), vec2(0, 1), vec2(0, 0));
				    vec4 corner = vec4(corners[gl_VertexIndex % 6], 0.0, 1.0);
				    glold_Vertex = corner;
				    glold_MultiTexCoord0 = corner;
				    glold_MultiTexCoord1 = corner;
				    glold_Normal = vec3(0.0, 0.0, 1.0);
				    glold_Color = vec4(1.0);
				""");
			case TERRAIN, SHADOW_TERRAIN -> {
				body.append("    TerrainVertex v = terrainVertex();\n    glold_Vertex = vec4(v.position, 1.0);\n    glold_Normal = v.normal;\n");
				String shade = "mix(1.0, v.shade, " + Math.abs(this.use.occlusion) + ")";
				body.append(this.use.occlusion < 0.0 ? "    glold_Color = vec4(v.tint, " + shade + ");\n" : "    glold_Color = vec4(v.tint * " + shade + ", 1.0);\n");
				body.append("    glold_MultiTexCoord0 = vec4(v.uv, 0.0, 1.0);\n    glold_MultiTexCoord1 = ").append(lamp).append(";\n");
				body.append("    glold_MultiTexCoord3 = vec4(v.midUv, 0.0, 1.0);\n    glold_entity = vec4(v.blockId - 1, 0.0, 0.0, 0.0);\n    glold_fade = v.visibility;\n");
				if (v.uses("at_tangent")) {
					body.append("    glold_tangent = terrainTangent();\n");
				}
				if (v.uses("at_midBlock")) {
					body.append("    glold_midBlock = vec4((terrainBlockCenter() - v.position) * 64.0, terrainBlockLight());\n");
				}
			}
			case FAR -> body.append("""
				    TerrainVertex v = terrainVertex();
				    glold_Vertex = vec4(v.position, 1.0);
				    glold_Normal = v.normal;
				    glold_Color = vec4(v.tint, float(lumaris_farTile.z) / 255.0);
				    glold_MultiTexCoord0 = vec4(0.0, 0.0, 0.0, 1.0);
				    glold_MultiTexCoord1 = vec4((v.light * 15.0 + 0.5) / 16.0, 0.0, 1.0);
				    glold_material = lumaris_farMaterial();
				""");
			case ENTITIES, HAND, SHADOW_ENTITIES -> {
				globals.append("ivec3 ").append(P).append("drawId = ivec3(-1, -1, 0);\nvec4 ").append(P).append("drawColor = vec4(0.0);\n");
				body.append("    EntityVertex v = entityVertex();\n    glold_Vertex = vec4(v.position, 1.0);\n    glold_Normal = v.normal;\n    glold_Color = v.color;\n");
				body.append("    glold_MultiTexCoord0 = vec4(v.uv, 0.0, 1.0);\n    glold_MultiTexCoord1 = ").append(lamp).append(";\n");
				body.append("    if (glold_Normal == vec3(0.0)) glold_Normal = entityFaceNormal();\n    glold_overlay = v.overlay;\n    glold_entity = vec4(-1.0);\n");
				if (v.uses("mc_midTexCoord") || v.uses(P + "MultiTexCoord3")) {
					body.append("    glold_MultiTexCoord3 = vec4(entityMidUv(), 0.0, 1.0);\n");
				}
				String block = "(v.entityId & " + EntityTags.BLOCK_ENTITY + ") != 0";
				body.append("    if ((v.entityId & ").append(EntityTags.ITEM).append(") != 0) glold_drawId = ivec3(ivec4(-1, ").append(String.join(", ", this.use.holders.stream().map(String::valueOf).toList()))
					.append(")[(v.entityId >> ").append(EntityTags.HOLDER).append(") & 3], (v.entityId & ").append(EntityTags.BLOCK_ITEM)
					.append(") != 0 ? 1 : -1, (v.entityId & 65535) - 1);\n    else glold_drawId[").append(block).append(" ? 1 : 0] = (v.entityId & 65535) - 1;\n");
				if (this.use.models != Models.ALL) {
					globals.append("bool ").append(P).append("leftOut = false;\n");
					body.append("    glold_leftOut = ").append(this.use.models == Models.ENTITIES ? block : "!(" + block + ")").append(";\n");
				}
				body.append("    glold_drawColor = entityOverlayColor(v.overlay);\n    glold_drawColor.a = 1.0 - glold_drawColor.a;\n");
				if (v.uses("at_tangent")) {
					body.append("    glold_tangent = entityTangent();\n");
				}
			}
			case GAME -> {
				body.append("    GameVertex v = gameVertex();\n    glold_Vertex = vec4(v.position, 1.0);\n    glold_Normal = v.normal;\n");
				body.append("    glold_Color = v.color * gameDraw.colorModulator;\n    glold_MultiTexCoord0 = gameDraw.textureMatrix * vec4(v.uv, 0.0, 1.0);\n");
				body.append("    glold_MultiTexCoord1 = ").append(lamp).append(";\n    glold_MultiTexCoord3 = glold_MultiTexCoord0;\n    glold_entity = vec4(-1.0);\n");
				body.append(tangentFromNormal());
			}
			default -> {
			}
		}
		body.append("    glold_MultiTexCoord2 = glold_MultiTexCoord1;\n}\n");
		return globals.append(body).toString();
	}

	private static String tangentFromNormal() {
		return "    glold_tangent = vec4(normalize(cross(abs(v.normal.y) > 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0), v.normal + vec3(1e-6))), 1.0);\n";
	}

	// ---------------------------------------------------------------- geometry

	private String geometry() {
		ShaderText g = this.geometry;
		this.places.clear();
		StringBuilder before = new StringBuilder();
		StringBuilder declared = new StringBuilder();
		StringBuilder main = new StringBuilder();
		StringBuilder emit = new StringBuilder("void " + P + "emit() {\n    vec4 at = gl_Position;\n");

		for (ShaderText.Variable in : g.inputs.values()) {
			ShaderText.Variable o = output(this.vertex, in);
			boolean written = o != null && o.type().equals(in.type());
			this.places.put(in.name(), written ? interpolation(in) + "in " + in.type() + " " + in.name() + in.dimensions() + ";" : in.type() + " " + in.name() + "[3];");
		}
		outputs(g, this.fragment, declared, main);
		if (g.constants.containsKey("maxVerticesOut")) {
			// before GLSL 150 these were settings of the program
			declared.append("layout(triangles) in;\nlayout(triangle_strip, max_vertices = ").append(g.constants.get("maxVerticesOut")).append(") out;\n");
		}
		declared.append("void ").append(P).append("emit();\n");
		define(declared, "VerticesIn", "3");
		if (this.use.kind.entities() && (drawData(this.fragment) || drawData(g))) {
			before.append("flat in ivec3 ").append(P).append("outId[3];\nflat in vec4 ").append(P).append("outColor[3];\n");
		}
		if (this.use.kind.entities() && drawData(this.fragment)) {
			before.append("flat out ivec3 ").append(P).append("lastId;\nflat out vec4 ").append(P).append("lastColor;\n");
			emit.append("    ").append(P).append("lastId = ").append(P).append("outId[0];\n    ").append(P).append("lastColor = ").append(P).append("outColor[0];\n");
		}
		if (this.use.models != Models.ALL) {
			before.append("flat in int ").append(P).append("outLeft[3];\n");
			main.insert(0, "    if (" + P + "outLeft[0] != 0) {\n        return;\n    }\n");
		}
		finish(g, declared, emit);
		// many a pack sets what is the same for all vertices only once
		emit.append("    EmitVertex();\n    gl_Position = at;\n}\n");
		return assemble(g, before.toString(), declared.toString(), emit + "void main() {\n", main.append("    ").append(P).append("main();\n}\n").toString());
	}

	// ---------------------------------------------------------------- fragment

	private String fragment() {
		ShaderText f = this.fragment;
		this.places.clear();
		StringBuilder before = new StringBuilder();
		StringBuilder declared = new StringBuilder();
		StringBuilder main = new StringBuilder();
		StringBuilder after = new StringBuilder();

		for (ShaderText.Variable in : f.inputs.values()) {
			ShaderText.Variable o = output(last(), in);
			String flat = integer(wide(in.type())) ? "flat " : interpolation(in);
			if (o != null && fits(o, in)) {
				this.places.put(in.name(), flat + "in " + in.type() + " " + in.name() + in.dimensions() + ";");
				continue;
			}
			this.places.put(in.name(), in.type() + " " + in.name() + in.dimensions() + ";");
			if (in.dimensions().isEmpty()) {
				if (o != null) {
					declared.append(flat).append("in ").append(wide(in.type())).append(' ').append(P).append("as_").append(in.name()).append(";\n");
				}
				main.append("    ").append(in.name()).append(" = ").append(in.type()).append('(').append(o != null ? P + "as_" + in.name() : "0").append(");\n");
			}
		}
		if (f.uses(P + "Color")) {
			declared.append(last().uses(P + "FrontColor") ? "in vec4 " + P + "FrontColor;\n#define " + P + "Color " + P + "FrontColor\n" : "const vec4 " + P + "Color = vec4(1.0);\n");
		}
		if (f.uses(P + "TexCoord")) {
			declared.append(last().uses(P + "TexCoord") ? "in " : "").append("vec4 ").append(P).append("TexCoord[8];\n");
		}
		if (f.uses(P + "FogFragCoord")) {
			declared.append(last().uses(P + "FogFragCoord") ? "in " : "").append("float ").append(P).append("FogFragCoord;\n");
		}
		if (f.uses(P + "FragCoord")) {
			if (this.use.kind.world()) {
				// at once: globals of the pack may be worked out from it
				declared.append("vec4 ").append(P).append("FragCoord = vec4(gl_FragCoord.xy, ").append(depth()).append(", gl_FragCoord.w);\n");
			} else {
				declared.append("#define ").append(P).append("FragCoord gl_FragCoord\n");
			}
		}
		if (this.use.kind.entities() && drawData(f)) {
			String side = this.geometry != null ? "last" : "out";
			before.append("flat in ivec3 ").append(P).append(side).append("Id;\nflat in vec4 ").append(P).append(side).append("Color;\n");
		}

		String first = null;
		for (Map.Entry<Integer, ShaderText.Variable> color : f.colors.entrySet()) {
			ShaderText.Variable o = color.getValue();
			Integer location = this.use.locations.get(color.getKey());
			String place = location != null && f.uses(o.name()) ? "layout(location = " + location + ") out " : "";
			if (!place.isEmpty() && small(o.type())) {
				declared.append(place).append(wide(o.type())).append(' ').append(P).append("wide_").append(o.name()).append(";\n");
				after.append("    ").append(P).append("wide_").append(o.name()).append(" = ").append(wide(o.type())).append('(').append(o.name()).append(");\n");
				if (components(o.type()) == 4 && this.use.noAlpha.contains(color.getKey())) {
					after.append("    ").append(P).append("wide_").append(o.name()).append(".a = 1.0;\n");
				}
				place = "";
			}
			this.places.put(o.name(), place + o.type() + " " + o.name() + o.dimensions() + ";");
			if (o.dimensions().isEmpty()) {
				main.append("    ").append(o.name()).append(" = ").append(o.type()).append("(0);\n");
			}
			if (location != null && o.type().equals("vec4") && o.dimensions().isEmpty() && f.uses(o.name()) && this.use.noAlpha.contains(color.getKey())) {
				after.append("    ").append(o.name()).append(".a = 1.0;\n");
			}
			if (color.getKey() == 0 && (o.type().equals("vec4") || o.type().equals("f16vec4")) && f.uses(o.name())) {
				first = o.name();
			}
		}
		if (!f.fragData.isEmpty()) {
			declared.append("vec4 ").append(P).append("FragData[8];\n#define ").append(P).append("FragColor ").append(P).append("FragData[0]\n");
			main.append("    for (int i = 0; i < 8; i++) {\n        ").append(P).append("FragData[i] = vec4(0.0);\n    }\n");
			for (int i : f.fragData) {
				Integer location = this.use.locations.get(i);
				if (location != null && !f.colors.containsKey(i)) {
					declared.append("layout(location = ").append(location).append(") out vec4 ").append(P).append("out").append(i).append(";\n");
					after.append("    ").append(P).append("out").append(i).append(" = ").append(P).append("FragData[").append(i).append("];\n");
					if (this.use.noAlpha.contains(i)) {
						after.append("    ").append(P).append("out").append(i).append(".a = 1.0;\n");
					}
				}
			}
			first = first == null && f.fragData.contains(0) ? P + "FragData[0]" : first;
		}
		if (this.use.kind == Kind.FAR && f.uses("dh_hasTexture")) {
			declared.append("bool dh_hasTexture() {\n    return lumaris_farTile.x != 0u;\n}\n");
		}
		if (this.use.kind == Kind.FAR && f.uses("dh_sampleTexture")) {
			declared.append("vec4 dh_sampleTexture() {\n    return lumaris_farTexel(lumaris_farUv);\n}\n");
		}
		if (f.uses(P + "FragDepth")) {
			declared.append("float ").append(P).append("FragDepth;\n");
			String written = P + "FragDepth";
			main.append("    ").append(written).append(" = ").append(depth()).append(";\n");
			after.append("    gl_FragDepth = ").append(this.use.kind == Kind.HAND ? "0.5 - (" + written + " - 0.5) / " + FramePlan.HAND_DEPTH
				: this.use.kind == Kind.FAR ? "(1.0 - " + written + ") * lumaris_farBehind"
				: this.use.kind.world() && !this.use.kind.shadow() ? "1.0 - " + written : written).append(";\n");
		}
		if (this.use.hidden != null) {
			main.append("    if (").append(this.use.hidden).append(") {\n        discard;\n    }\n");
		}
		main.append("    ").append(P).append("main();\n");
		if (this.use.alphaTest != null && this.use.alphaTest.test != null && first != null && !f.uses("alphaTestRef")) {
			main.append("    if (").append(this.use.alphaTest.test.replace("alpha()", first + ".a")).append(") {\n        discard;\n    }\n");
		}
		return assemble(f, before.toString(), declared.toString(), "void main() {\n", main.append(after).append("}\n").toString());
	}

	/** The depth of a pixel as OpenGL had it. That of the hand is squeezed around the middle, and packs count on it. */
	private String depth() {
		return this.use.kind == Kind.HAND ? "0.5 + " + FramePlan.HAND_DEPTH + " * (0.5 - gl_FragCoord.z)"
			: this.use.kind == Kind.FAR ? "1.0 - gl_FragCoord.z / lumaris_farBehind"
			: this.use.kind.world() && !this.use.kind.shadow() ? "1.0 - gl_FragCoord.z" : "gl_FragCoord.z";
	}

	// ---------------------------------------------------------------- both

	private String assemble(ShaderText shader, String before, String declared, String start, String main) {
		StringBuilder out = this.out;
		out.setLength(0);
		this.needed.clear();
		StringBuilder values = new StringBuilder();
		String macros = macros(shader) + perDraw(shader, values) + shader.forwards();
		if ((values + main).contains("moonPosition")) {
			need("moonPosition", "vec3");
		}
		out.append("#version 460\n");
		shader.source.extensions().stream().map(e -> SMALL_TYPES.contains(e) ? "GL_EXT_shader_explicit_arithmetic_types" : e).distinct().filter(e -> EXTENSION.matcher(e).matches()).forEach(e -> out.append("#extension ").append(e).append(" : enable\n"));
		if (this.use.kind == Kind.FAR) {
			out.append("#define LUMARIS_FAR_APART 1\n");
		}
		if (this.use.kind.header != null) {
			out.append("#include <").append(this.use.kind.header).append(">\n");
		}
		uniforms(shader);
		out.append(before).append(macros);
		for (ShaderText.Variable o : shader.opaque.values()) {
			opaque(shader, o);
		}
		for (ShaderText.Block block : shader.buffers) {
			this.places.put(block.name(), "layout(std430) " + String.join(" ", block.qualifiers().stream().sorted().toList()) + " " + P + "buffer_" + block.binding() + " {"
				+ ShaderText.text(block.body()) + "} " + (block.instance() != null ? block.instance() : "") + ShaderText.text(block.dimensions()) + ";");
		}
		out.append(declared);
		code(shader.code);
		out.append("\n#line 1 \"<lumaris>\"\n").append(start).append(values).append(main);
		return out.toString();
	}

	private void uniforms(ShaderText shader) {
		StringBuilder block = new StringBuilder();
		for (ShaderText.Variable uniform : shader.uniforms.values()) {
			if (uniform.name().equals("centerDepthSmooth") && shader.uses(uniform.name())) {
				this.out.append("uniform sampler2D ").append(P).append("centerDepth;\n#define centerDepthSmooth texelFetch(").append(P).append("centerDepth, ivec2(0), 0).r\n");
			} else if (!PER_DRAW.containsKey(uniform.name()) && shader.uses(uniform.name())) {
				this.needed.remove(uniform.name());
				member(block, uniform.name(), uniform.type(), uniform.dimensions());
			}
		}
		this.needed.forEach((name, type) -> member(block, name, type, ""));
		if (!block.isEmpty()) {
			this.out.append("layout(set = 0, binding = 0, std140) uniform LumarisOldUniforms {\n").append(block).append("};\n");
		}
	}

	private void member(StringBuilder block, String name, String type, String dimensions) {
		int count = dimensions.isEmpty() ? 0 : Integer.parseInt(dimensions.replaceAll("\\D", "").isEmpty() ? "1" : dimensions.replaceAll("\\D", ""));
		UniformLayout.Entry entry = this.uniforms.place(name, type, count);
		if (entry != null) {
			block.append("    layout(offset = ").append(entry.offset()).append(") ").append(type).append(' ').append(name).append(dimensions).append(";\n");
		}
	}

	private void opaque(ShaderText shader, ShaderText.Variable o) {
		if (!shader.uses(o.name())) {
			return;
		}
		if (this.use.kind == Kind.FAR && o.name().equals("lightmap") && o.type().equals("sampler2D")) {
			this.out.append("#define lightmap terrainLightmap\n");
			return;
		}
		if (this.use.kind.world() && this.use.kind != Kind.FAR && o.type().equals("sampler2D")) {
			String base = this.use.kind.terrain() ? "terrain" : this.use.kind.entities() ? "entity" : "game";
			String ours = BASE_TEXTURE.contains(o.name()) || DRAWN.equals(this.use.names.get(o.name())) ? base + (this.use.kind.terrain() ? "Atlas" : "Texture") : o.name().equals("lightmap") ? base + "Lightmap"
				: MATERIAL.equals(this.use.names.get(o.name())) ? MATERIAL_MAPS.get(o.name()) : null;
			if (ours != null) {
				this.out.append("#define ").append(o.name()).append(' ').append(ours).append('\n');
				return;
			}
		}
		this.out.append("uniform ");
		for (String memory : List.of("coherent", "volatile", "restrict", "readonly", "writeonly")) {
			this.out.append(o.qualifiers().contains(memory) ? memory + " " : "");
		}
		String name = this.use.names.getOrDefault(o.name(), o.name());
		this.out.append(o.type()).append(' ').append(name).append(o.dimensions()).append(";\n");
		if (!name.equals(o.name())) {
			this.out.append("#define ").append(o.name()).append(' ').append(name).append('\n');
		}
	}

	private String need(String name, String type) {
		this.needed.put(name, type);
		return name;
	}

	/** The matrices and other state OpenGL had for every shader. */
	private String macros(ShaderText shader) {
		StringBuilder out = new StringBuilder();
		boolean flat = !this.use.kind.world();
		String[] names = switch (this.use.kind) {
			case SHADOW_TERRAIN, SHADOW_ENTITIES -> new String[] {"shadowModelView", "shadowProjection"};
			case HAND -> new String[] {P + "handModelView", P + "handProjection"};
			case FAR -> new String[] {"gbufferModelView", "dhProjection"};
			default -> new String[] {"gbufferModelView", "gbufferProjection"};
		};
		String screen = "mat4(2, 0, 0, 0, 0, 2, 0, 0, 0, 0, -1, 0, -1, -1, 0, 1)";
		String screenInverse = "mat4(0.5, 0, 0, 0, 0, 0.5, 0, 0, 0, 0, -1, 0, 0.5, 0.5, 0, 1)";
		boolean transform = shader.uses(P + "ftransform");
		boolean both = shader.uses(P + "ModelViewProjectionMatrix") || shader.uses(P + "ModelViewProjectionMatrixInverse") || transform;
		if (both || shader.uses(P + "ModelViewMatrix") || shader.uses(P + "NormalMatrix") || shader.uses("modelViewMatrix") || shader.uses("normalMatrix")) {
			define(out, "ModelViewMatrix", flat ? "mat4(1.0)" : need(names[0], "mat4"));
			define(out, "NormalMatrix", "mat3(" + P + "ModelViewMatrix)");
		}
		if (both || shader.uses(P + "ProjectionMatrix") || shader.uses("projectionMatrix")) {
			define(out, "ProjectionMatrix", flat ? screen : need(names[1], "mat4"));
		}
		if (both || shader.uses(P + "ModelViewMatrixInverse") || shader.uses("modelViewMatrixInverse")) {
			define(out, "ModelViewMatrixInverse", flat ? "mat4(1.0)" : need(names[0] + "Inverse", "mat4"));
		}
		if (both || shader.uses(P + "ProjectionMatrixInverse") || shader.uses("projectionMatrixInverse")) {
			define(out, "ProjectionMatrixInverse", flat ? screenInverse : need(names[1] + "Inverse", "mat4"));
		}
		if (both) {
			define(out, "ModelViewProjectionMatrix", "(" + P + "ProjectionMatrix * " + P + "ModelViewMatrix)");
			define(out, "ModelViewProjectionMatrixInverse", "(" + P + "ModelViewMatrixInverse * " + P + "ProjectionMatrixInverse)");
		}
		if (transform) {
			out.append("vec4 ").append(P).append("ftransform() {\n    return ").append(P).append("ProjectionMatrix * (").append(P).append("ModelViewMatrix * ").append(P).append("Vertex);\n}\n");
		}
		if (shader.uses(P + "TextureMatrix")) {
			// the second one takes light from 0..240 to the middles of the texels
			out.append("mat4 ").append(P).append("TextureMatrix(int i) {\n    return ")
				.append(flat || this.use.kind == Kind.FAR ? "mat4(1.0)" : "i == 1 || i == 2 ? mat4(0.00390625, 0, 0, 0, 0, 0.00390625, 0, 0, 0, 0, 0.00390625, 0, 0.03125, 0.03125, 0.03125, 1) : mat4(1.0)").append(";\n}\n");
		}
		if (shader.uses(P + "Fog")) {
			out.append("struct LumarisFog {\n    vec4 color;\n    float density;\n    float start;\n    float end;\n    float scale;\n};\n");
			define(out, "Fog", "LumarisFog(vec4(" + need("fogColor", "vec3") + ", 1.0), " + need("fogDensity", "float") + ", " + need("fogStart", "float") + ", " + need("fogEnd", "float")
				+ ", 1.0 / max(fogEnd - fogStart, 1e-4))");
		}
		if (shader.uses(P + "shadow2D")) {
			out.append("vec4 ").append(P).append("shadow2D(sampler2DShadow map, vec3 at) {\n    return vec4(texture(map, at));\n}\n");
		}
		if (shader.uses(P + "shadow2DLod")) {
			out.append("vec4 ").append(P).append("shadow2DLod(sampler2DShadow map, vec3 at, float level) {\n    return vec4(textureLod(map, at, level));\n}\n");
		}
		if (shader.uses(P + "shadow2DProj")) {
			out.append("vec4 ").append(P).append("shadow2DProj(sampler2DShadow map, vec4 at) {\n    return vec4(textureProj(map, at));\n}\n");
		}
		if (shader.uses(P + "textureLodOffset")) {
			out.append("float ").append(P)
				.append("textureLodOffset(sampler2DShadow map, vec3 at, float level, ivec2 offset) {\n    return textureLod(map, vec3(at.xy + vec2(offset) / vec2(textureSize(map, int(level))), at.z), level);\n}\n");
		}
		if (shader.uses(P + "textureOffset")) {
			out.append("float ").append(P)
				.append("textureOffset(sampler2DShadow map, vec3 at, ivec2 offset) {\n    return texture(map, vec3(at.xy + vec2(offset) / vec2(textureSize(map, 0)), at.z));\n}\n");
		}
		for (String type : List.of("", "i", "u")) {
			String head = type + "vec4 " + P;
			String sampler = "(" + type + "sampler2D map, ";
			if (shader.uses(P + "textureOffset")) {
				out.append(head).append("textureOffset").append(sampler).append("vec2 at, ivec2 offset) {\n    return texture(map, at + vec2(offset) / vec2(textureSize(map, 0)));\n}\n");
			}
			if (shader.uses(P + "textureLodOffset")) {
				out.append(head).append("textureLodOffset").append(sampler)
					.append("vec2 at, float level, ivec2 offset) {\n    return textureLod(map, at + vec2(offset) / vec2(textureSize(map, int(level))), level);\n}\n");
			}
			if (shader.uses(P + "texelFetchOffset")) {
				out.append(head).append("texelFetchOffset").append(sampler).append("ivec2 at, int level, ivec2 offset) {\n    return texelFetch(map, at + offset, level);\n}\n");
			}
		}
		define(out, "VertexID", "gl_VertexIndex");
		define(out, "InstanceID", "0");
		return out.toString();
	}

	private static void define(StringBuilder out, String name, String text) {
		out.append("#define ").append(P).append(name).append(' ').append(text).append('\n');
	}

	/** Uniforms that change within a pass become globals that get their value from the draw. A macro would also change locals of that name. */
	private String perDraw(ShaderText shader, StringBuilder values) {
		StringBuilder out = new StringBuilder();
		for (ShaderText.Variable uniform : shader.uniforms.values()) {
			String type = PER_DRAW.get(uniform.name());
			if (type != null && shader.uses(uniform.name())) {
				out.append(uniform.type()).append(' ').append(uniform.name()).append(";\n");
				values.append("    ").append(uniform.name()).append(" = ").append(convert(value(shader, uniform.name()), type, uniform.type())).append(";\n");
			}
		}
		for (String name : List.of("entityId", "blockEntityId", "currentRenderedItemId", "modelViewMatrix", "projectionMatrix", "modelViewMatrixInverse", "projectionMatrixInverse", "normalMatrix")) {
			if (shader.assumes(name)) {
				out.append(PER_DRAW.get(name)).append(' ').append(name).append(";\n");
				values.append("    ").append(name).append(" = ").append(value(shader, name)).append(";\n");
			}
		}
		if (shader.stage == Stage.VERTEX) {
			ASSUMED.forEach((name, type) -> {
				if (shader.assumes(name)) {
					String[] attribute = ATTRIBUTES.get(name);
					out.append(type).append(' ').append(name).append(";\n");
					values.append("    ").append(name).append(" = ").append(convert(attribute[1], attribute[0], type)).append(";\n");
				}
			});
		}
		return out.toString();
	}

	private String value(ShaderText shader, String uniform) {
		String side = shader.stage == Stage.VERTEX ? "draw" : shader.stage == Stage.FRAGMENT && this.geometry != null ? "last" : "out";
		String vertex = shader.stage == Stage.GEOMETRY ? "[0]" : "";
		boolean entities = this.use.kind.entities();
		return switch (uniform) {
			case "entityId" -> entities ? P + side + "Id" + vertex + ".x" : "-1";
			case "blockEntityId" -> entities ? P + side + "Id" + vertex + ".y" : "-1";
			case "currentRenderedItemId" -> entities ? P + side + "Id" + vertex + ".z" : "0";
			case "entityColor" -> entities ? P + side + "Color" + vertex : "vec4(0.0)";
			case "renderStage" -> this.use.renderStage;
			case "atlasSize" -> this.use.kind.terrain() ? "textureSize(terrainAtlas, 0)" : "ivec2(0)";
			case "blendFunc" -> "ivec4(770, 771, 1, 771)";
			case "alphaTestRef" -> this.use.alphaTest != null ? this.use.alphaTest.reference : "0.0";
			case "modelViewMatrix" -> P + "ModelViewMatrix";
			case "modelViewMatrixInverse" -> P + "ModelViewMatrixInverse";
			case "projectionMatrix" -> P + "ProjectionMatrix";
			case "projectionMatrixInverse" -> P + "ProjectionMatrixInverse";
			case "normalMatrix" -> P + "NormalMatrix";
			case "textureMatrix" -> "mat4(1.0)";
			case "colorModulator" -> "vec4(1.0)";
			case "instanceId" -> "0";
			default -> "vec3(0.0)";
		};
	}

	/** The code with its line breaks, and a note for the compiler wherever it jumps to another file or place. */
	private void code(List<Token> tokens) {
		String file = null;
		int line = 0;
		Token last = null;
		for (Token token : tokens) {
			if (!token.file().equals(file) || token.line() < line || token.line() > line + 8) {
				file = token.file();
				line = token.line();
				this.out.append("\n#line ").append(line).append(" \"").append(file).append("\"\n");
			} else if (token.line() > line) {
				while (line < token.line()) {
					this.out.append('\n');
					line++;
				}
			} else if (last != null && (token.space() || last.kind() != Token.Kind.SIGN && token.kind() != Token.Kind.SIGN || last.kind() == Token.Kind.SIGN && token.kind() == Token.Kind.SIGN)) {
				this.out.append(' ');
			}
			if (token.text().charAt(0) == ShaderText.MARK) {
				this.out.append(this.places.getOrDefault(token.text().substring(1), "")).append(' ');
			} else {
				this.out.append(token.text());
			}
			last = token;
		}
	}

	// ---------------------------------------------------------------- types

	private static String interpolation(ShaderText.Variable variable) {
		return variable.qualifiers().contains("flat") || integer(variable.type()) ? "flat " : variable.qualifiers().contains("noperspective") ? "noperspective " : "";
	}

	private static boolean integer(String type) {
		return type.startsWith("i") || type.startsWith("u") || type.equals("bool") || type.startsWith("bvec");
	}

	private static boolean fits(ShaderText.Variable out, ShaderText.Variable in) {
		return out.type().equals(in.type()) && !small(in.type()) && out.dimensions().replace(" ", "").equals(in.dimensions().replace(" ", ""));
	}

	private static final Pattern SMALL = Pattern.compile("(?:(float|int|uint)(?:8|16)_t|(f|i|u)(?:8|16)(vec[234]))");

	/** Numbers of 8 and 16 bits: few graphics cards can hand them from stage to stage. */
	private static boolean small(String type) {
		return SMALL.matcher(type).matches();
	}

	/** The type of 32 bits for a small one. */
	private static String wide(String type) {
		Matcher small = SMALL.matcher(type);
		if (!small.matches()) {
			return type;
		}
		return small.group(1) != null ? small.group(1) : (small.group(2).equals("f") ? "" : small.group(2)) + small.group(3);
	}

	/** 0 for anything but numbers and vectors. */
	private static int components(String type) {
		return switch (wide(type)) {
			case "float", "int", "uint", "bool" -> 1;
			case "vec2", "ivec2", "uvec2", "bvec2" -> 2;
			case "vec3", "ivec3", "uvec3", "bvec3" -> 3;
			case "vec4", "ivec4", "uvec4", "bvec4" -> 4;
			default -> 0;
		};
	}

	static String convert(String value, String from, String to) {
		int have = components(from);
		int want = components(to);
		if (from.equals(to) || have == 0 || want == 0) {
			return from.equals(to) || have == want ? value : to + "(0)";
		}
		List<String> parts = new ArrayList<>(List.of(value));
		for (int i = have; i < want && have > 1; i++) {
			parts.add(i == 3 ? "1" : "0");
		}
		return to + "(" + String.join(", ", parts) + ")";
	}
}
