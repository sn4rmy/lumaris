package io.github.sn4rmy.lumaris.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.SpriteContentsAccessor;
import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * The shape of a block for {@code world_voxels} with {@code "shape": true}: which sixteenths of its cell are solid. They come from the
 * faces of its model where the game draws them opaque (so a door has its window and leaves have holes), and the inside of closed bodies.
 * Blocks drawn without a model (chests, signs) use the game's outline. For the render thread.
 */
public final class BlockShapes {
	/** 4 x 4 x 4 bricks of 4 x 4 x 4 bits, two words each; bricks and bits both run along x, then z, then y. */
	private static final int WORDS = VoxelVolume.SHAPE_WORDS;
	/** Nothing in the cell stops light: air, water, stained glass. */
	public static final int[] EMPTY = new int[WORDS];
	public static final int[] WHOLE = new int[WORDS];

	static {
		Arrays.fill(WHOLE, -1);
	}

	private static final int CELLS = 4096;
	private static final byte OUTSIDE = 2;
	private static final Direction[] SIDES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
	private static final Map<TextureAtlasSprite, Alpha> SPRITES = new WeakHashMap<>();
	private static final Reference2BooleanOpenHashMap<BlockState> SHINES_THROUGH = new Reference2BooleanOpenHashMap<>();
	/** Weak, as the sprites are: without a pack nobody asks, and models that a resource reload replaced would stay in memory. */
	private static WeakReference<Object> models = new WeakReference<>(null);
	private static boolean cutoutLeaves;
	private static int generation;
	private static boolean warned;

	private BlockShapes() {
	}

	/** Changes when shapes worked out before are stale: new models (a resource reload), or leaves switched between solid and see-through. */
	public static int generation() {
		Minecraft minecraft = Minecraft.getInstance();
		Object current = minecraft.getModelManager().getBlockStateModelSet();
		boolean cutout = minecraft.options.cutoutLeaves().get();
		if (current != models.get() || cutout != cutoutLeaves) {
			models = new WeakReference<>(current);
			cutoutLeaves = cutout;
			SPRITES.clear();
			SHINES_THROUGH.clear();
			generation++;
		}
		return generation;
	}

	/**
	 * Light passes the block and may take its colour: the game blends its model, and some of it is half transparent (stained glass, ice,
	 * slime). Not plain glass and redstone dust, which are blended too but made of opaque texels and holes, and not tinted glass, which stops the light.
	 */
	public static boolean shinesThrough(BlockState state) {
		if (state.isSolidRender() || state.getLightDampening() >= 15 || state.getRenderShape() == RenderShape.INVISIBLE) {
			return false;
		}
		if (!SHINES_THROUGH.containsKey(state)) {
			boolean shines = false;
			try {
				for (BakedQuad quad : quads(state)) {
					shines |= quad.materialInfo().layer() == ChunkSectionLayer.TRANSLUCENT
						&& SPRITES.computeIfAbsent(quad.materialInfo().sprite(), BlockShapes::alpha).halfTransparent();
				}
			} catch (RuntimeException e) {
				// a model of another mod that needs a real level
			}
			SHINES_THROUGH.put(state, shines);
		}
		return SHINES_THROUGH.getBoolean(state);
	}

	private static List<BakedQuad> quads(BlockState state) {
		BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		List<BakedQuad> quads = new ArrayList<>();
		for (BlockStateModelPart part : parts) {
			for (Direction side : SIDES) {
				quads.addAll(part.getQuads(side));
			}
		}
		return quads;
	}

	/** Works out the shape: {@link #EMPTY}, {@link #WHOLE} or an array of its own. */
	public static int[] of(BlockState state) {
		try {
			return shape(state);
		} catch (RuntimeException e) {
			// a model or an outline of another mod that needs a real level
			if (!warned) {
				warned = true;
				LumarisClient.LOGGER.warn("[Lumaris] Block shapes for world_voxels: cannot work out the shape of {}, using a whole block", state, e);
			}
			return WHOLE;
		}
	}

	private static int[] shape(BlockState state) {
		if (state.getRenderShape() == RenderShape.INVISIBLE) {
			return EMPTY;
		}
		// tinted glass stops light without being opaque
		if (state.isSolidRender() || state.getLightDampening() >= 15 || !cutoutLeaves && state.getBlock() instanceof LeavesBlock) {
			return WHOLE;
		}
		List<Face> faces = new ArrayList<>();
		for (BakedQuad quad : quads(state)) {
			Face face = Face.of(quad);
			if (face != null) {
				faces.add(face);
			}
		}
		// 0 empty, 1 solid
		byte[] cells = new byte[CELLS];
		if (faces.isEmpty()) {
			state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).forAllBoxes((x1, y1, z1, x2, y2, z2) -> addBox(cells, x1, y1, z1, x2, y2, z2));
		} else {
			Samples samples = new Samples();
			for (Face face : faces) {
				// a flat part has two faces back to back: one layer of cells is enough
				if (!face.negative() || faces.stream().noneMatch(face::backOf)) {
					addFace(cells, face, samples);
				}
			}
			fillInside(cells);
		}
		return pack(cells);
	}

	private static int[] pack(byte[] cells) {
		int[] words = new int[WORDS];
		int count = 0;
		for (int i = 0; i < CELLS; i++) {
			if (cells[i] != 0) {
				int x = i & 15, z = i >> 4 & 15, y = i >> 8;
				int brick = x >> 2 | z >> 2 << 2 | y >> 2 << 4;
				int bit = x & 3 | (z & 3) << 2 | (y & 3) << 4;
				words[2 * brick + (bit >> 5)] |= 1 << (bit & 31);
				count++;
			}
		}
		return count == 0 ? EMPTY : count == CELLS ? WHOLE : words;
	}

	/** A quad with its middle and the direction it looks in. */
	private record Face(BakedQuad quad, Vector3f middle, Vector3f normal) {
		static @Nullable Face of(BakedQuad quad) {
			Vector3fc p0 = quad.position0(), p2 = quad.position2();
			Vector3f normal = quad.position1().sub(p0, new Vector3f()).cross(quad.position3().sub(p0, new Vector3f()));
			if (normal.lengthSquared() < 1e-12f) {
				return null;
			}
			normal.normalize();
			if (normal.dot(quad.direction().getUnitVec3f()) < 0) {
				normal.negate();
			}
			return new Face(quad, p0.add(p2, new Vector3f()).mul(0.5f), normal);
		}

		/** One of the two directions of every axis and diagonal: west, down, north and what leans that way. */
		boolean negative() {
			return normal.x + 2 * normal.y + 1.5f * normal.z < 0;
		}

		boolean backOf(Face other) {
			return middle.distanceSquared(other.middle) < 1e-6f && normal.dot(other.normal) < -0.999f;
		}
	}

	/** How many samples of a face fell into each cell, and how many of them were opaque. */
	private static final class Samples {
		private final short[] all = new short[CELLS];
		private final short[] opaque = new short[CELLS];
		private final int[] touched = new int[CELLS];
		private int count;
	}

	/**
	 * Samples the face twice per sixteenth and sets the cells where at least half of its samples are opaque. A face lies on the border of
	 * two cells more often than not: the one behind it is meant.
	 */
	private static void addFace(byte[] cells, Face face, Samples samples) {
		BakedQuad quad = face.quad;
		Vector3fc p0 = quad.position0(), p1 = quad.position1(), p2 = quad.position2(), p3 = quad.position3();
		int ns = samples(p0, p1, p3, p2), nt = samples(p0, p3, p1, p2);
		float ox = face.normal.x / 256, oy = face.normal.y / 256, oz = face.normal.z / 256;
		TextureAtlasSprite sprite = quad.materialInfo().sprite();
		ChunkSectionLayer layer = quad.materialInfo().layer();
		Alpha alpha = layer == ChunkSectionLayer.SOLID ? null : SPRITES.computeIfAbsent(sprite, BlockShapes::alpha);
		// what the game blends lets light through, except for texels that are opaque all the same
		int least = layer == ChunkSectionLayer.TRANSLUCENT ? 243 : 128;
		float u0 = sprite.getU0(), v0 = sprite.getV0(), du = sprite.getU1() - u0, dv = sprite.getV1() - v0;
		float[] u = new float[4], v = new float[4];
		for (int i = 0; i < 4; i++) {
			u[i] = (UVPair.unpackU(quad.packedUV(i)) - u0) / du;
			v[i] = (UVPair.unpackV(quad.packedUV(i)) - v0) / dv;
		}
		samples.count = 0;
		for (int i = 0; i < ns; i++) {
			float s = (i + 0.5f) / ns;
			for (int j = 0; j < nt; j++) {
				float t = (j + 0.5f) / nt;
				float w0 = (1 - s) * (1 - t), w1 = s * (1 - t), w2 = s * t, w3 = (1 - s) * t;
				int x = Mth.floor(16 * (w0 * p0.x() + w1 * p1.x() + w2 * p2.x() + w3 * p3.x() - ox));
				int y = Mth.floor(16 * (w0 * p0.y() + w1 * p1.y() + w2 * p2.y() + w3 * p3.y() - oy));
				int z = Mth.floor(16 * (w0 * p0.z() + w1 * p1.z() + w2 * p2.z() + w3 * p3.z() - oz));
				if (((x | y | z) & ~15) != 0) {
					// models may reach out of their cell
					continue;
				}
				int cell = x | z << 4 | y << 8;
				if (samples.all[cell]++ == 0) {
					samples.touched[samples.count++] = cell;
				}
				if (alpha == null || alpha.at(w0 * u[0] + w1 * u[1] + w2 * u[2] + w3 * u[3], w0 * v[0] + w1 * v[1] + w2 * v[2] + w3 * v[3]) >= least) {
					samples.opaque[cell]++;
				}
			}
		}
		for (int i = 0; i < samples.count; i++) {
			int cell = samples.touched[i];
			if (2 * samples.opaque[cell] >= samples.all[cell]) {
				cells[cell] = 1;
			}
			samples.all[cell] = 0;
			samples.opaque[cell] = 0;
		}
	}

	private static int samples(Vector3fc a, Vector3fc b, Vector3fc c, Vector3fc d) {
		return Math.clamp((int) Math.ceil(32 * Math.max(a.distance(b), c.distance(d)) - 1e-3), 1, 96);
	}

	private static void addBox(byte[] cells, double x1, double y1, double z1, double x2, double y2, double z2) {
		for (int y = low(y1); y < high(y2); y++) {
			for (int z = low(z1); z < high(z2); z++) {
				for (int x = low(x1); x < high(x2); x++) {
					cells[x | z << 4 | y << 8] = 1;
				}
			}
		}
	}

	private static int low(double v) {
		return Math.max(0, (int) Math.floor(16 * v + 1e-3));
	}

	private static int high(double v) {
		return Math.min(16, (int) Math.ceil(16 * v - 1e-3));
	}

	/** Models are only faces: whatever cannot be reached from the sides of the cell is the inside of a body. */
	private static void fillInside(byte[] cells) {
		int[] stack = new int[CELLS];
		int size = 0;
		for (int i = 0; i < CELLS; i++) {
			int x = i & 15, z = i >> 4 & 15, y = i >> 8;
			if ((x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) && cells[i] == 0) {
				cells[i] = OUTSIDE;
				stack[size++] = i;
			}
		}
		while (size > 0) {
			int i = stack[--size];
			for (int axis = 0; axis < 12; axis += 4) {
				int at = i >> axis & 15;
				if (at > 0 && cells[i - (1 << axis)] == 0) {
					cells[i - (1 << axis)] = OUTSIDE;
					stack[size++] = i - (1 << axis);
				}
				if (at < 15 && cells[i + (1 << axis)] == 0) {
					cells[i + (1 << axis)] = OUTSIDE;
					stack[size++] = i + (1 << axis);
				}
			}
		}
		for (int i = 0; i < CELLS; i++) {
			cells[i] = (byte) (cells[i] == OUTSIDE ? 0 : 1);
		}
	}

	/** Alpha of the first frame, 0 to 255, by texel. */
	private record Alpha(byte[] texels, int width, int height) {
		int at(float u, float v) {
			int x = Math.clamp((int) (u * width), 0, width - 1), y = Math.clamp((int) (v * height), 0, height - 1);
			return texels[x + width * y] & 255;
		}

		boolean halfTransparent() {
			for (byte texel : texels) {
				if ((texel & 255) > 12 && (texel & 255) < 243) {
					return true;
				}
			}
			return false;
		}
	}

	private static Alpha alpha(TextureAtlasSprite sprite) {
		SpriteContents contents = sprite.contents();
		int width = contents.width(), height = contents.height();
		byte[] texels = new byte[width * height];
		try {
			NativeImage image = ((SpriteContentsAccessor) contents).lumaris$originalImage();
			for (int y = 0; y < height; y++) {
				for (int x = 0; x < width; x++) {
					texels[x + width * y] = (byte) (image.getPixel(x, y) >>> 24);
				}
			}
		} catch (RuntimeException e) {
			// the image was let go (a mod may free sprite memory)
			Arrays.fill(texels, (byte) -1);
		}
		return new Alpha(texels, width, height);
	}
}
