package io.github.sn4rmy.lumaris.vk;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Tells rays how far they can go at once: every block of air in a page of {@link WorldVoxels} says how large a cube of air begins there, for
 * each of the eight ways a ray can go (lumarisAirAhead in lumaris_trace.glsl). The edges are 1, 2, 4 or 8 blocks, two bits each, in place of
 * the block group; what sticks out of the section counts as air, a ray stops at the border anyway.
 */
final class AirAhead {
	/** A loaded block of air (its flags) that has these bits (in place of its emission, which air does not have). */
	private static final int MARK = 0x11 << 24;
	private static final int FLAGS = 0xf0 << 24;
	private static final int GROUP = 0xffff;
	/** Rows of 16 blocks along x, by z + 16 * y: a set bit is air. Then where the cubes of 2, 4 and 8 blocks begin. */
	private final int[] air = new int[256];
	private final int[][] cubes = new int[3][256];
	private final int[] ahead = new int[4096];

	/** The page's voxels, as {@link WorldVoxels} uploads them. Air that belongs to a block group stays as it is. */
	void write(ByteBuffer page) {
		for (int r = 0; r < 256; r++) {
			int bits = 0;
			for (int x = 0; x < 16; x++) {
				int voxel = page.getInt(4 * (16 * r + x));
				if ((voxel & FLAGS) == (MARK & FLAGS)) {
					if ((voxel & GROUP) != 0) {
						return;
					}
					bits |= 1 << x;
				}
			}
			air[r] = bits;
		}
		Arrays.fill(ahead, 0);
		for (int way = 0; way < 8; way++) {
			int dx = (way & 1) == 0 ? -1 : 1, dy = (way & 2) == 0 ? -1 : 1, dz = (way & 4) == 0 ? -1 : 1;
			int[] from = air;
			for (int k = 0; k < 3; k++) {
				grow(from, cubes[k], dx << k, dy << k, dz << k);
				from = cubes[k];
			}
			for (int r = 0; r < 256; r++) {
				int two = cubes[0][r], four = cubes[1][r], eight = cubes[2][r];
				for (int left = two; left != 0; left &= left - 1) {
					int x = Integer.numberOfTrailingZeros(left);
					ahead[16 * r + x] |= 1 + (four >> x & 1) + (eight >> x & 1) << 2 * way;
				}
			}
		}
		for (int r = 0; r < 256; r++) {
			for (int left = air[r]; left != 0; left &= left - 1) {
				int i = 16 * r + Integer.numberOfTrailingZeros(left);
				page.putInt(4 * i, page.getInt(4 * i) | MARK | ahead[i]);
			}
		}
	}

	/** Cubes twice as large: where eight of the smaller ones lie side by side. */
	private static void grow(int[] from, int[] to, int dx, int dy, int dz) {
		for (int r = 0; r < 256; r++) {
			int z = r & 15, y = r >> 4;
			int bits = along(from[r], dx);
			boolean besideZ = z + dz >= 0 && z + dz < 16, besideY = y + dy >= 0 && y + dy < 16;
			if (besideZ) {
				bits &= along(from[r + dz], dx);
			}
			if (besideY) {
				bits &= along(from[r + 16 * dy], dx);
			}
			if (besideZ && besideY) {
				bits &= along(from[r + dz + 16 * dy], dx);
			}
			to[r] = bits;
		}
	}

	private static int along(int row, int dx) {
		return row & (dx > 0 ? row >> dx | 0xffff << 16 - dx : row << -dx | (1 << -dx) - 1) & 0xffff;
	}
}
