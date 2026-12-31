package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.server.packs.resources.Resource;
import org.jspecify.annotations.Nullable;

/**
 * The pixels of normal and specular maps, and their smaller copies for the distance. The channels are those of LabPBR
 * (https://shaderlabs.org/wiki/LabPBR_Material_Standard), the one format in use. A texel is an int with red in its lowest byte.
 */
final class SpriteMaps {
	/** From here on green is the number of a metal, not a reflectance. */
	private static final int METALS = 230;
	/** From here on blue is light that goes through the material, below it how much water it soaks up. */
	private static final int SCATTERING = 65;

	/** {@code width} x {@code height} texels. */
	record Pixels(int[] data, int width, int height) {
		Pixels cut(int x, int y, int w, int h) {
			if (w == this.width && h == this.height) {
				return this;
			}
			int[] out = new int[w * h];
			for (int row = 0; row < h; row++) {
				System.arraycopy(this.data, (y + row) * this.width + x, out, row * w, w);
			}
			return new Pixels(out, w, h);
		}

		/** With {@code pad} more texels on every side, copies of those at the edge: what filtering across the edge finds. */
		Pixels padded(int pad) {
			if (pad == 0) {
				return this;
			}
			int w = this.width + 2 * pad;
			int h = this.height + 2 * pad;
			int[] out = new int[w * h];
			for (int row = 0; row < h; row++) {
				int from = Math.clamp(row - pad, 0, this.height - 1) * this.width;
				for (int col = 0; col < w; col++) {
					out[row * w + col] = this.data[from + Math.clamp(col - pad, 0, this.width - 1)];
				}
			}
			return new Pixels(out, w, h);
		}

		Pixels nearest(int w, int h) {
			int[] out = new int[w * h];
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					out[y * w + x] = this.data[y * this.height / h * this.width + x * this.width / w];
				}
			}
			return new Pixels(out, w, h);
		}
	}

	private SpriteMaps() {
	}

	static Pixels read(Resource file) throws IOException {
		try (InputStream in = file.open(); NativeImage image = NativeImage.read(in)) {
			return new Pixels(image.getPixelsABGR(), image.getWidth(), image.getHeight());
		}
	}

	/** The map in the size of its texture: made smaller by the rules of {@link #halve}, or larger texel by texel. */
	static Pixels fit(Pixels map, int w, int h, boolean normals) {
		while (map.width >= 2 * w && map.height >= 2 * h) {
			map = halve(map, normals, null);
		}
		return map.width == w && map.height == h ? map : map.nearest(w, h);
	}

	/**
	 * Half the size. Normals, occlusion and height: the mean. For the specular map see {@link #specular}; {@code bumps}: the normals of
	 * the same size, if there are any.
	 */
	static Pixels halve(Pixels from, boolean normals, @Nullable Pixels bumps) {
		int w = Math.max(1, from.width / 2);
		int h = Math.max(1, from.height / 2);
		int[] out = new int[w * h];
		int right = from.width > 1 ? 1 : 0;
		int down = from.height > 1 ? from.width : 0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int at = 2 * y * from.width + 2 * x;
				int[] d = from.data;
				out[y * w + x] = normals ? mean(d[at], d[at + right], d[at + down], d[at + right + down])
					: specular(new int[] {d[at], d[at + right], d[at + down], d[at + right + down]}, bumps == null ? 0.0F : unevenness(bumps.data, at, right, down));
			}
		}
		return new Pixels(out, w, h);
	}

	private static int mean(int a, int b, int c, int d) {
		int out = 0;
		for (int shift = 0; shift < 32; shift += 8) {
			out |= ((a >>> shift & 255) + (b >>> shift & 255) + (c >>> shift & 255) + (d >>> shift & 255) + 2 >> 2) << shift;
		}
		return out;
	}

	/** How much four slopes differ from their mean, which is all that is left of them in the smaller copy. */
	private static float unevenness(int[] normals, int at, int right, int down) {
		float squares = 0.0F;
		float x = 0.0F;
		float y = 0.0F;
		for (int texel : new int[] {normals[at], normals[at + right], normals[at + down], normals[at + right + down]}) {
			float nx = (texel & 255) / 127.5F - 1.0F;
			float ny = (texel >>> 8 & 255) / 127.5F - 1.0F;
			squares += (nx * nx + ny * ny) * 0.25F;
			x += nx * 0.25F;
			y += ny * 0.25F;
		}
		return Math.max(squares - x * x - y * y, 0.0F);
	}

	/**
	 * One texel for four. Red: the mean width of the reflection, wider by the bumps that are lost, or far away a rough metal would glitter
	 * like a mirror. Green and blue mean two things each, so the kind most of the four have wins and only those count. Alpha: 255 is no glow.
	 */
	private static int specular(int[] texels, float unevenness) {
		if ((texels[0] | texels[1] | texels[2] | texels[3]) == 0) {
			return 0;
		}
		float width = unevenness;
		int metals = 0;
		int scattering = 0;
		int glow = 0;
		for (int texel : texels) {
			float rough = 1.0F - (texel & 255) / 255.0F;
			width += rough * rough * rough * rough * 0.25F;
			metals += (texel >>> 8 & 255) >= METALS ? 1 : 0;
			scattering += (texel >>> 16 & 255) >= SCATTERING ? 1 : 0;
			glow += (texel >>> 24) == 255 ? 0 : texel >>> 24;
		}
		int smooth = Math.round(255.0F * (1.0F - (float) Math.sqrt(Math.sqrt(Math.min(width, 1.0F)))));
		int reflectance = metals > 2 ? commonest(texels) : meanOf(texels, 8, 0, METALS);
		int blue = scattering > 2 ? meanOf(texels, 16, SCATTERING, 256) : meanOf(texels, 16, 0, SCATTERING);
		return smooth | reflectance << 8 | blue << 16 | (glow + 2 >> 2) << 24;
	}

	private static int commonest(int[] texels) {
		int best = 0;
		int most = 0;
		for (int texel : texels) {
			int metal = texel >>> 8 & 255;
			int count = 0;
			for (int other : texels) {
				count += (other >>> 8 & 255) == metal ? 1 : 0;
			}
			if (metal >= METALS && count > most) {
				best = metal;
				most = count;
			}
		}
		return best;
	}

	/** The mean of a channel over the texels where it is in {@code [from, to)}. */
	private static int meanOf(int[] texels, int shift, int from, int to) {
		int sum = 0;
		int count = 0;
		for (int texel : texels) {
			int value = texel >>> shift & 255;
			if (value >= from && value < to) {
				sum += value;
				count++;
			}
		}
		return count == 0 ? 0 : (sum + count / 2) / count;
	}
}
