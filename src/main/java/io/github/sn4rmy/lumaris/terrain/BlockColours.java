package io.github.sn4rmy.lumaris.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.SpriteContentsAccessor;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * The colour of a block for {@code world_voxels} with {@code "colour": true}: the textures of its model's faces averaged by area and
 * opacity, as texels of the block atlas (sRGB values, like the pack reads them), the tinted faces times the block's tint at its place
 * (grass, leaves and water by biome). Blocks drawn without a model (water, chests) use their fluid's or particle texture. Worked out once
 * per block state and set of models, on the render thread.
 */
public final class BlockColours {
	/** Sums divided by the weight: {@code r, g, b} of the faces without tint, {@code tr, tg, tb} of those with it, before the tint. */
	private record Base(float r, float g, float b, float tr, float tg, float tb, int tintIndex, @Nullable BlockTintSource fluidTint, float alpha) {
	}

	private static final Base EMPTY = new Base(0, 0, 0, 0, 0, 0, -1, null, 0);
	private static final Base GREY = new Base(0.5f, 0.5f, 0.5f, 0, 0, 0, -1, null, 1);
	private static final Direction[] SIDES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
	private static final int SAMPLES = 32;
	private static final Map<BlockState, Base> STATES = new IdentityHashMap<>();
	/** Per sprite: average r, g, b weighted by alpha, and the average alpha. */
	private static final Map<TextureAtlasSprite, float[]> SPRITES = new WeakHashMap<>();
	/** Weak, as the sprites are: without a pack nobody asks, and models that a resource reload replaced would stay in memory. */
	private static WeakReference<Object> models = new WeakReference<>(null);
	private static int biomeBlend;
	private static int generation;
	private static boolean warnedOfSprite;
	private static boolean warnedOfBlock;

	private BlockColours() {
	}

	/** Changes when colours worked out before are stale: new models (a resource reload), or biomes mixed over another distance. */
	public static int generation() {
		Minecraft minecraft = Minecraft.getInstance();
		Object current = minecraft.getModelManager().getBlockStateModelSet();
		int blend = minecraft.options.biomeBlendRadius().get();
		if (current != models.get() || blend != biomeBlend) {
			models = new WeakReference<>(current);
			biomeBlend = blend;
			STATES.clear();
			SPRITES.clear();
			generation++;
		}
		return generation;
	}

	/**
	 * The colours of one chunk section, filled block by block in the order of {@code index} (x + 16 z + 256 y). Keeps the last block's
	 * colour and the tints of 4 x 4 x 4 cells, the resolution of biomes: grass, leaves and water ask the level once per cell.
	 */
	public static final class Section {
		private final Map<BlockTintSource, int[]> tints = new IdentityHashMap<>();
		private @Nullable BlockState last;
		private Base lastBase = EMPTY;
		private @Nullable BlockTintSource lastSource;
		/** The tint depends on the place only (biome), not on the block's properties (redstone power, stem age). */
		private boolean placeOnly;
		private int lastColour;
		private boolean tinted;

		/** RGBA8 with red in the lowest byte, 0 for air. {@code pos} is the block's position, {@code index} its place in the section. */
		public int colour(BlockState state, BlockAndTintGetter level, BlockPos pos, int index) {
			try {
				return lookUp(state, level, pos, index);
			} catch (RuntimeException e) {
				// a model or a tint of another mod that fails: grey until the models change
				if (!warnedOfBlock) {
					warnedOfBlock = true;
					LumarisClient.LOGGER.warn("[Lumaris] Block colours for world_voxels: cannot work out the colour of {}, using grey", state, e);
				}
				STATES.put(state, GREY);
				last = null;
				return pack(GREY, -1);
			}
		}

		private int lookUp(BlockState state, BlockAndTintGetter level, BlockPos pos, int index) {
			if (state != last) {
				// runs of the same block are the rule: look it up once per run
				last = state;
				lastBase = state.isAir() ? EMPTY : STATES.computeIfAbsent(state, BlockColours::base);
				lastSource = lastBase.fluidTint;
				if (lastSource == null && lastBase.tintIndex >= 0) {
					lastSource = Minecraft.getInstance().getBlockColors().getTintSource(state, lastBase.tintIndex);
				}
				placeOnly = lastSource != null && lastSource.relevantProperties().isEmpty();
				lastColour = lastBase.alpha <= 0 ? 0 : pack(lastBase, -1);
			}
			BlockTintSource source = lastSource;
			if (source == null || lastColour == 0) {
				return lastColour;
			}
			tinted = true;
			int tint;
			if (placeOnly) {
				int[] cells = tints.computeIfAbsent(source, s -> new int[64]);
				int cell = ((index & 15) >> 2) | (((index >> 4) & 15) >> 2) << 2 | ((index >> 8) >> 2) << 4;
				tint = cells[cell];
				if (tint == 0) {
					tint = source.colorInWorld(state, level, pos) | 0xFF000000;
					cells[cell] = tint;
				}
			} else {
				tint = source.colorInWorld(state, level, pos);
			}
			return pack(lastBase, tint);
		}

		/** Whether a colour came from the level, which mixes the biomes of the blocks around, those of the next chunks too. */
		public boolean tinted() {
			return tinted;
		}
	}

	private static int pack(Base base, int tint) {
		float r = base.r + base.tr * ((tint >> 16) & 255) / 255f;
		float g = base.g + base.tg * ((tint >> 8) & 255) / 255f;
		float b = base.b + base.tb * (tint & 255) / 255f;
		return unorm(r) | unorm(g) << 8 | unorm(b) << 16 | unorm(base.alpha) << 24;
	}

	private static int unorm(float v) {
		return Math.round(Math.clamp(v, 0f, 1f) * 255f);
	}

	private static Base base(BlockState state) {
		ModelManager manager = Minecraft.getInstance().getModelManager();
		BlockStateModel model = manager.getBlockStateModelSet().get(state);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		float[] plain = new float[3], tinted = new float[3];
		float weight = 0, area = 0;
		int tintIndex = -1;
		Vector3f u = new Vector3f(), v = new Vector3f();
		for (BlockStateModelPart part : parts) {
			for (Direction side : SIDES) {
				for (BakedQuad quad : part.getQuads(side)) {
					Vector3fc p0 = quad.position0();
					float size = quad.position1().sub(p0, u).cross(quad.position3().sub(p0, v)).length();
					float[] colour = sprite(quad.materialInfo().sprite());
					float w = size * colour[3];
					float[] sum = plain;
					if (quad.materialInfo().isTinted()) {
						sum = tinted;
						if (tintIndex < 0) {
							tintIndex = quad.materialInfo().tintIndex();
						}
					}
					for (int c = 0; c < 3; c++) {
						sum[c] += w * colour[c];
					}
					weight += w;
					area += size;
				}
			}
		}
		BlockTintSource fluidTint = null;
		if (area == 0) {
			// no faces of its own: the fluid's still texture, or the particle texture (chests, signs, beds)
			TextureAtlasSprite sprite;
			if (!state.getFluidState().isEmpty()) {
				FluidModel fluid = manager.getFluidStateModelSet().get(state.getFluidState());
				sprite = fluid.stillMaterial().sprite();
				fluidTint = fluid.tintSource();
			} else {
				sprite = model.particleMaterial().sprite();
			}
			float[] colour = sprite(sprite);
			float[] sum = fluidTint != null ? tinted : plain;
			for (int c = 0; c < 3; c++) {
				sum[c] = colour[c] * colour[3];
			}
			weight = colour[3];
			area = 1;
		}
		if (weight <= 0) {
			return EMPTY;
		}
		return new Base(plain[0] / weight, plain[1] / weight, plain[2] / weight, tinted[0] / weight, tinted[1] / weight, tinted[2] / weight,
			tintIndex, fluidTint, weight / area);
	}

	/** The first frame of the sprite, on a grid of at most 32 x 32 texels. */
	private static float[] sprite(TextureAtlasSprite sprite) {
		return SPRITES.computeIfAbsent(sprite, s -> {
			SpriteContents contents = s.contents();
			try {
				NativeImage image = ((SpriteContentsAccessor) contents).lumaris$originalImage();
				int step = Math.max(1, Math.max(contents.width(), contents.height()) / SAMPLES);
				float r = 0, g = 0, b = 0, a = 0;
				int count = 0;
				for (int y = 0; y < contents.height(); y += step) {
					for (int x = 0; x < contents.width(); x += step) {
						int argb = image.getPixel(x, y);
						float alpha = (argb >>> 24) / 255f;
						r += alpha * ((argb >> 16) & 255) / 255f;
						g += alpha * ((argb >> 8) & 255) / 255f;
						b += alpha * (argb & 255) / 255f;
						a += alpha;
						count++;
					}
				}
				return a > 0 ? new float[] {r / a, g / a, b / a, a / count} : new float[4];
			} catch (RuntimeException e) {
				// the image was let go (a mod may free sprite memory): grey, and say it once
				if (!warnedOfSprite) {
					warnedOfSprite = true;
					LumarisClient.LOGGER.warn("[Lumaris] Block colours for world_voxels: cannot read sprite {} ({}), using grey", contents.name(), e.toString());
				}
				return new float[] {0.5f, 0.5f, 0.5f, 1f};
			}
		});
	}
}
