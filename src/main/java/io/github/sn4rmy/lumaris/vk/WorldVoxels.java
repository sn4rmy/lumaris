package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.vkCmdUpdateBuffer;

/** A toroidal cache of chunk sections. Only the page table moves when the camera crosses a section boundary. */
public final class WorldVoxels {
	private static final int UPLOADS_PER_FRAME = 8;
	/** No section: its y is far outside of any world. */
	private static final long NONE = SectionPos.asLong(0, -1 << 19, 0);
	private final long buffer;
	private final int nx, ny, nz;
	private final Offset[] order;
	private final boolean[] dirty;
	/** The section whose blocks a slot holds ({@link SectionPos#asLong}), or {@link #NONE}. */
	private final long[] held;
	private final ByteBuffer table;
	private final @Nullable Lights lights;
	private final ByteBuffer page = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.nativeOrder());
	private WeakReference<ClientLevel> lastLevel = new WeakReference<>(null);
	private int x, y, z;
	private boolean pending;

	private record Offset(int x, int y, int z) {
		int distance() {
			return x * x + y * y + z * z;
		}
	}

	WorldVoxels(VoxelVolume volume, long buffer) {
		this.buffer = buffer;
		this.nx = volume.x() / 8;
		this.ny = volume.y() / 8;
		this.nz = volume.z() / 8;
		int count = nx * ny * nz;
		this.order = new Offset[count];
		this.dirty = new boolean[count];
		this.held = new long[count];
		Arrays.fill(this.held, NONE);
		this.lights = volume.lights() == 0 ? null : new Lights(count, volume.lights());
		this.table = ByteBuffer.allocateDirect(32 + 4 * (count + volume.lights())).order(ByteOrder.nativeOrder());
		table.putInt(16, nx * 16).putInt(20, ny * 16).putInt(24, nz * 16);
		for (int i = 0; i < count; i++) {
			order[i] = new Offset(i % nx - nx / 2, i / (nx * nz) - ny / 2, i / nx % nz - nz / 2);
		}
		Arrays.sort(order, Comparator.comparingInt(Offset::distance));
	}

	public void invalidate() {
		Arrays.fill(dirty, true);
		pending = true;
	}

	private boolean inside(int sx, int sy, int sz) {
		return sx >= x && sx < x + nx && sy >= y && sy < y + ny && sz >= z && sz < z + nz;
	}

	private int slot(int sx, int sy, int sz) {
		return Math.floorMod(sx, nx) + nx * (Math.floorMod(sz, nz) + nz * Math.floorMod(sy, ny));
	}

	public void dirty(int sx, int sy, int sz) {
		if (inside(sx, sy, sz)) {
			dirty[slot(sx, sy, sz)] = true;
			pending = true;
		}
	}

	public void column(int sx, int sz) {
		for (int sy = y; sy < y + ny; sy++) {
			dirty(sx, sy, sz);
		}
	}

	void update(VkCommandBuffer cmd, FrameData frame) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || lastLevel.get() != level) {
			lastLevel = new WeakReference<>(level);
			Arrays.fill(held, NONE);
			invalidate();
		}
		int ox = ((frame.cameraBlock.x + 8) >> 4) - nx / 2;
		int oy = ((frame.cameraBlock.y + 8) >> 4) - ny / 2;
		int oz = ((frame.cameraBlock.z + 8) >> 4) - nz / 2;
		if (ox != x || oy != y || oz != z) {
			for (Offset d : order) {
				int sx = ox + nx / 2 + d.x, sy = oy + ny / 2 + d.y, sz = oz + nz / 2 + d.z;
				if (!inside(sx, sy, sz)) {
					dirty[slot(sx, sy, sz)] = true;
				}
			}
			x = ox;
			y = oy;
			z = oz;
			pending = true;
		}
		if (!pending) {
			return;
		}
		pending = false;
		table.putInt(0, x * 16).putInt(4, y * 16).putInt(8, z * 16);
		int pages = (table.capacity() - 32) / 4;
		table.clear().position(32 + 4 * order.length);
		int totalLights = 0;
		int budget = UPLOADS_PER_FRAME;
		for (Offset d : order) {
			int sx = x + nx / 2 + d.x, sy = y + ny / 2 + d.y, sz = z + nz / 2 + d.z;
			int slot = slot(sx, sy, sz);
			int entry = 32 + 4 * (sx - x + nx * (sz - z + nz * (sy - y)));
			int offset = pages + 4096 * slot;
			long section = SectionPos.asLong(sx, sy, sz);
			if (dirty[slot]) {
				if (budget == 0) {
					pending = true;
				} else {
					dirty[slot] = false;
					held[slot] = NONE;
					if (level != null && sy >= level.getMinSectionY() && sy <= level.getMaxSectionY()) {
						LevelChunk chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
						if (chunk != null) {
							fill(level, chunk.getSection(sy - level.getMinSectionY()), sx, sy, sz);
							if (lights != null) {
								lights.scan(slot, page);
							}
							vkCmdUpdateBuffer(cmd, buffer, 32L + 4L * offset, page);
							held[slot] = section;
							budget--;
						}
					}
				}
			}
			// a section that waits for its turn shows what it was before; another one's blocks in its slot never show
			table.putInt(entry, held[slot] == section ? offset : 0);
			if (lights != null && held[slot] == section) {
				totalLights += lights.append(slot, sx - x, sy - y, sz - z, table);
			}
		}
		table.putInt(12, (table.position() - 32) / 4 - order.length).putInt(28, totalLights);
		vkCmdUpdateBuffer(cmd, buffer, 0, table.flip());
	}

	/** Keep the same local indices as the uploaded pages, including while a replacement is pending. */
	static final class Lights {
		private final short[][] indices;
		private final int[] counts;
		private final int limit;

		Lights(int slots, int limit) {
			this.indices = new short[slots][];
			this.counts = new int[slots];
			this.limit = limit;
		}

		void scan(int slot, ByteBuffer page) {
			int count = 0;
			short[] found = indices[slot];
			for (int i = 0; i < 4096; i++) {
				if ((page.getInt(4 * i) & 0x0f000000) == 0) {
					continue;
				}
				if (count < limit) {
					if (found == null) {
						found = new short[8];
					} else if (count == found.length) {
						found = Arrays.copyOf(found, 2 * count);
					}
					found[count] = (short) i;
				}
				count++;
			}
			indices[slot] = found;
			counts[slot] = count;
		}

		int append(int slot, int x, int y, int z, ByteBuffer table) {
			int base = x << 4 | y << 12 | z << 20;
			int n = Math.min(counts[slot], table.remaining() / 4);
			for (int i = 0; i < n; i++) {
				int p = indices[slot][i];
				table.putInt(base | (p & 15) | (p & 0xf00) | ((p & 0xf0) << 12));
			}
			return counts[slot];
		}
	}

	private void fill(ClientLevel level, LevelChunkSection section, int sx, int sy, int sz) {
		SectionPos sectionPos = SectionPos.of(sx, sy, sz);
		DataLayer blockLight = level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
		DataLayer skyLight = level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
		// without sky data of its own every block has the light of the section above, the same all the way down
		int[] skyColumns = skyLight == null ? skyColumns(level, sx, sy, sz) : null;
		page.clear();
		BlockState last = null;
		int lastBits = 0;
		for (int i = 0; i < 4096; i++) {
			int bx = i & 15, by = i >> 8, bz = (i >> 4) & 15;
			BlockState state = section.getBlockState(bx, by, bz);
			if (state != last) {
				last = state;
				int flags = 1 | (state.isAir() ? 0 : 2) | (state.canOcclude() ? 4 : 0) | (state.getFluidState().isEmpty() ? 0 : 8);
				lastBits = BlockIds.idOf(state) | (state.getLightEmission() << 24) | (flags << 28);
			}
			int block = blockLight != null ? blockLight.get(bx, by, bz) : 0;
			int sky = skyColumns != null ? skyColumns[i & 255] : skyLight.get(bx, by, bz);
			page.putInt(lastBits | (block << 16) | (sky << 20));
		}
		page.flip();
	}

	private static int[] skyColumns(ClientLevel level, int sx, int sy, int sz) {
		int[] light = new int[256];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < 256; i++) {
			light[i] = level.getBrightness(LightLayer.SKY, pos.set(16 * sx + (i & 15), 16 * sy, 16 * sz + (i >> 4)));
		}
		return light;
	}
}
