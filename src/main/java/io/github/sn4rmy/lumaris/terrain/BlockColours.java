package io.github.sn4rmy.lumaris.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.SpriteContentsAccessor;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
	private static final Direction[] SIDES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
	private static final int SAMPLES = 32;
	private static final Map<BlockState, Base> STATES = new IdentityHashMap<>();
	/** Per sprite: average r, g, b weighted by alpha, and the average alpha. */
	private static final Map<TextureAtlasSprite, float[]> SPRITES = new IdentityHashMap<>();
	private static @Nullable Object models;
	private static int generation;
	private static boolean warned;

	private BlockColours() {
	}

	/** Changes when the game's models change (a resource reload): colours worked out before are stale then. */
	public static int generation() {
		Object current = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
		if (current != models) {
			models = current;
			STATES.clear();
			SPRITES.clear();
			generation++;
		}
		return generation;
	}

	/** RGBA8 with red in the lowest byte, 0 for air. */
	public static int packed(BlockState state, BlockAndTintGetter level, BlockPos pos) {
		if (state.isAir()) {
			return 0;
		}
		Base base = STATES.computeIfAbsent(state, BlockColours::base);
		if (base.alpha <= 0) {
			return 0;
		}
		float r = base.r, g = base.g, b = base.b;
		BlockTintSource source = base.fluidTint;
		if (source == null && base.tintIndex >= 0) {
			source = Minecraft.getInstance().getBlockColors().getTintSource(state, base.tintIndex);
		}
		int tint = source != null ? source.colorInWorld(state, level, pos) : -1;
		r += base.tr * ((tint >> 16) & 255) / 255f;
		g += base.tg * ((tint >> 8) & 255) / 255f;
		b += base.tb * (tint & 255) / 255f;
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
				if (!warned) {
					warned = true;
					LumarisClient.LOGGER.warn("Block colours for world_voxels: cannot read sprite {} ({}), using grey", contents.name(), e.toString());
				}
				return new float[] {0.5f, 0.5f, 0.5f, 1f};
			}
		});
	}
}
