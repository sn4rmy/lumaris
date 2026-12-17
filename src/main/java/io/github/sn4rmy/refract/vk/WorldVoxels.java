package io.github.sn4rmy.refract.vk;

import io.github.sn4rmy.refract.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.refract.terrain.BlockIds;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.vkCmdUpdateBuffer;

/** A toroidal cache of chunk sections. Only the page table moves when the camera crosses a section boundary. */
public final class WorldVoxels {
	private static final int UPLOADS_PER_FRAME = 8;
	private final long buffer;
	private final int nx, ny, nz;
	private final Offset[] order;
	private final boolean[] dirty, resident;
	private final ByteBuffer table;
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
		this.resident = new boolean[count];
		this.table = ByteBuffer.allocateDirect(32 + 4 * count).order(ByteOrder.nativeOrder());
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
		int budget = UPLOADS_PER_FRAME;
		for (Offset d : order) {
			int sx = x + nx / 2 + d.x, sy = y + ny / 2 + d.y, sz = z + nz / 2 + d.z;
			int slot = slot(sx, sy, sz);
			int entry = 32 + 4 * (sx - x + nx * (sz - z + nz * (sy - y)));
			int offset = order.length + 4096 * slot;
			// A pending or absent section must never expose the previous occupant of this slot.
			if (dirty[slot]) {
				resident[slot] = false;
				if (budget == 0) {
					pending = true;
				} else {
					dirty[slot] = false;
					if (level != null && sy >= level.getMinSectionY() && sy <= level.getMaxSectionY()) {
						LevelChunk chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
						if (chunk != null) {
							fill(level, chunk.getSection(sy - level.getMinSectionY()), sx, sy, sz);
							vkCmdUpdateBuffer(cmd, buffer, 32L + 4L * offset, page);
							resident[slot] = true;
							budget--;
						}
					}
				}
			}
			table.putInt(entry, resident[slot] ? offset : 0);
		}
		vkCmdUpdateBuffer(cmd, buffer, 0, table);
	}

	private void fill(ClientLevel level, LevelChunkSection section, int sx, int sy, int sz) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		page.clear();
		for (int i = 0; i < 4096; i++) {
			int bx = i & 15, by = i >> 8, bz = (i >> 4) & 15;
			pos.set(16 * sx + bx, 16 * sy + by, 16 * sz + bz);
			var state = section.getBlockState(bx, by, bz);
			int flags = 1 | (state.isAir() ? 0 : 2) | (state.canOcclude() ? 4 : 0) | (state.getFluidState().isEmpty() ? 0 : 8);
			page.putInt(BlockIds.idOf(state) | (level.getBrightness(LightLayer.BLOCK, pos) << 16)
				| (level.getBrightness(LightLayer.SKY, pos) << 20) | (state.getLightEmission() << 24) | (flags << 28));
		}
		page.flip();
	}
}
