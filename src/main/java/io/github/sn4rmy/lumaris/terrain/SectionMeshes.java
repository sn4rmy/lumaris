package io.github.sn4rmy.lumaris.terrain;

import java.util.function.LongConsumer;

/**
 * Where the chunk renderer keeps the mesh of each section, for the ray tracing scene, which builds its own geometry from it. Sections are
 * named by {@code SectionPos.asLong}. Render thread only.
 */
public interface SectionMeshes {
	/** Solid, cutout, translucent: the numbers of {@link Sink#quads}. */
	int LAYERS = 3;

	/** Of the chunk renderer that is in use. */
	static SectionMeshes current() {
		ExternalTerrain external = ExternalTerrain.active();
		return external != null ? external.sectionMeshes() : GameSectionMeshes.INSTANCE;
	}

	/**
	 * GLSL for a compute shader: {@code MeshQuad readQuad(uint)}, which reads from {@code source} (what {@link Sink#quads} named, from its
	 * offset on) and may use {@code args.baked}, words from there to the baked quads, and {@code args.atlas}, the size of the block atlas.
	 */
	String reader();

	/** Begins to follow changes; every section with a mesh is reported as changed once. */
	void start();

	void stop();

	/** The sections whose mesh changed, came or went since the last call. */
	void changes(LongConsumer sink);

	/** True once after the renderer threw all its meshes away without a word about each: whoever follows it has to {@link #start} again. */
	default boolean lost() {
		return false;
	}

	/** Whether the section has a mesh. */
	boolean has(long section);

	/** Tells {@code sink} about each layer of a section that has quads. */
	Result find(long section, Sink sink);

	/** {@code LATER}: the section has a mesh, but it cannot be read now. */
	enum Result { FOUND, EMPTY, LATER }

	interface Sink {
		/** {@code bytes} from {@code offset} of {@code vkBuffer} hold {@code count} quads; {@code baked}: bytes from there to the baked quads, if the renderer has any. */
		void quads(int layer, long vkBuffer, long offset, long bytes, int count, long baked);
	}
}
