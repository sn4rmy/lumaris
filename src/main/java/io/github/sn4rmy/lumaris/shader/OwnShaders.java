package io.github.sn4rmy.lumaris.shader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Lumaris's own GLSL, the files of {@code assets/lumaris/shaders}: the headers packs include and shaders for what a pack leaves out. */
public final class OwnShaders {
	private static final String FOLDER = "/assets/lumaris/shaders/";
	/** The path of a shader that is not one of the pack's files: {@code <lumaris:name.vert>}. */
	static final String PREFIX = "<lumaris:";

	public static final String FULLSCREEN_VERTEX = "<lumaris:fullscreen.vert>";
	/** Vertex shaders for programs that have none of their own: every field of the header's vertex struct under its name. */
	public static final String TERRAIN_VERTEX = "<lumaris:terrain.vert>";
	public static final String ENTITY_VERTEX = "<lumaris:entity.vert>";
	public static final String GAME_VERTEX = "<lumaris:game.vert>";
	/** Fragment shaders of a shadow pass without its own: the depth of what is not see-through, no colours. */
	public static final String TERRAIN_SHADOW = "<lumaris:terrain_shadow.frag>";
	public static final String ENTITY_SHADOW = "<lumaris:entity_shadow.frag>";
	/** Fragment shader of a shadow pass's generated program without its own: depth only. */
	public static final String GENERATED_SHADOW = "<lumaris:generated_shadow.frag>";

	/** The header that depends on who draws the terrain ({@link #terrainHeader}). */
	static final String TERRAIN_HEADER = "lumaris_terrain.glsl";
	/** By the name packs include them with. */
	private static final Map<String, String> HEADERS = new HashMap<>();
	private static final Map<String, String> SHADERS = new HashMap<>();

	static {
		for (String name : new String[] {
			"lumaris.glsl",
			"lumaris_player.glsl",
			"lumaris_voxels.glsl",
			"lumaris_trace.glsl",
			"lumaris_rays.glsl",
			"lumaris_world_entities.glsl",
			"lumaris_particles.glsl",
			"lumaris_changes.glsl",
			// finding a point in the shadow cascades (docs/FORMAT.md §4, `shadow`, Cascades); sampling stays with the pack
			"lumaris_shadow.glsl",
			// what the material maps of resource packs mean (docs/FORMAT.md §6.6)
			"lumaris_labpbr.glsl",
			// the game's entity vertices (its ENTITY layout; formats without a normal or overlay get zeros from a constant binding) and the
			// textures of the draw; the entity id rides in the overlay coordinates above their low 4 bits
			"lumaris_entity.glsl",
			// the game's sky, particle, weather and cloud draws (docs/FORMAT.md §6.4). Vertex attributes a draw's format lacks read zeros from
			// a constant binding; the push constant says which ones are real. Clouds have no vertices: their faces are decoded from the game's
			// CloudFaces buffer as the game's cloud shader does
			"lumaris_game.glsl"
		}) {
			HEADERS.put(name, file(name));
		}
		for (String path : new String[] {FULLSCREEN_VERTEX, TERRAIN_VERTEX, ENTITY_VERTEX, GAME_VERTEX, TERRAIN_SHADOW, ENTITY_SHADOW, GENERATED_SHADOW}) {
			SHADERS.put(path, file(path.substring(PREFIX.length(), path.length() - 1)));
		}
	}

	private OwnShaders() {
	}

	private static String file(String name) {
		try (InputStream in = OwnShaders.class.getResourceAsStream(FOLDER + name)) {
			return new String(Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Null if there is no such header. */
	static @Nullable String header(String name) {
		return HEADERS.get(name);
	}

	/** Null if it is not one of the shaders above. */
	static @Nullable String shader(String path) {
		return SHADERS.get(path);
	}

	/**
	 * Decoding of the game's terrain vertex data. The game draws terrain by vertex pulling: per quad ("face") a few packed words in a
	 * texel buffer, plus the model's quad corners ("baked quads") shared by all faces of a section. The layout is the game's
	 * (SectionBufferBuilder, TerrainRenderPipelineVariant); this header keeps packs independent of it.
	 */
	public static String terrainHeader(int faceTexels, int bakedFaceTexels, int bakedCornerTexels) {
		return terrainHeader("""
			#define LUMARIS_FACE_TEXELS %d
			#define LUMARIS_BAKED_FACE_TEXELS %d
			#define LUMARIS_BAKED_CORNER_TEXELS %d
			""".formatted(faceTexels, bakedFaceTexels, bakedCornerTexels), file("terrain_vertex.glsl"));
	}

	/**
	 * The parts of {@code <lumaris_terrain.glsl>} every terrain renderer shares: bindings 1..3 of set 2, {@code TerrainVertex}, the clip
	 * transform and the atlas and lightmap helpers. {@code vertexPart} declares the renderer's vertex inputs and {@code terrainVertex()}.
	 * The file has a {@code %s} where each of the two goes, and between and after them for the land beyond the chunks.
	 */
	public static String terrainHeader(String defines, String vertexPart) {
		return file(TERRAIN_HEADER).formatted(defines, file("far_vertex.glsl"), vertexPart, file("far_fragment.glsl"));
	}
}
