package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.VoxelVolume;
import io.github.sn4rmy.lumaris.terrain.BlockColours;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.terrain.BlockShapes;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;


/** A toroidal cache of chunk sections. Only the page table moves when the camera crosses a section boundary. */
public final class WorldVoxels {
	private static final int UPLOADS_PER_FRAME = 8;
	private static final int HEADER = VoxelVolume.HEADER_BYTES;
	/** Where the origin of the last frame is in the header. */
	private static final int PREVIOUS = 32;
	/** A frame that met this many blocks of unknown shape leaves the other sections to the next ones. */
	private static final int SHAPES_PER_FRAME = 12;
	/** In a table entry: the section has only air, a ray crosses it at once (LUMARIS_SECTION_AIR in the header). */
	private static final int AIR = 1 << 31;
	/** No section: its y is far outside of any world. */
	private static final long NONE = SectionPos.asLong(0, -1 << 19, 0);
	private final long buffer;
	private final int nx, ny, nz;
	private final Offset[] order;
	private final boolean[] dirty;
	/** The section whose blocks a slot holds ({@link SectionPos#asLong}), or {@link #NONE}. */
	private final long[] held;
	/** Slots whose section has only air. */
	private final BitSet air = new BitSet();
	private final ByteBuffer table;
	private final @Nullable Lights lights;
	private @Nullable WorldChanges changes;
	/** Blocks changed in each slot since its upload, 4 bits per coordinate (min x, y, z, max x, y, z), or -1. */
	private final int[] box;
	/** Its sky or block light changed. */
	private final boolean[] relit;
	/** The chunks each slot's upload looked into for its light list and the biomes of its colours, by {@link #chunkBit}. */
	private final short[] asked;
	/** Words per section: 4096 voxels, then with "color" 4096 colours, then with "shape" 4096 shapes of 16 bits. */
	private final int pageWords;
	private final boolean colour;
	private int colourGeneration;
	private final @Nullable VoxelShapes shapes;
	private final int shapePlane;
	private final BlockPos.MutableBlockPos colourPos = new BlockPos.MutableBlockPos();
	private final ByteBuffer page;
	private final AirAhead airAhead = new AirAhead();
	/** Which blocks of {@link #page} fill their cell, for the light list. */
	private final BitSet closed = new BitSet(4096);
	/** Which of them are a liquid, not only wet: lava goes to the end of the light list. */
	private final BitSet liquid = new BitSet(4096);
	private WeakReference<ClientLevel> lastLevel = new WeakReference<>(null);
	private int x, y, z;
	/** The buffer still says that the volume was somewhere else in the last frame. */
	private boolean moved;
	private final ByteBuffer previous = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
	private int modelGeneration;
	private boolean pending;

	private record Offset(int x, int y, int z) {
		int distance() {
			return x * x + y * y + z * z;
		}
	}

	WorldVoxels(VoxelVolume volume, long buffer) {
		this.buffer = buffer;
		this.pageWords = volume.pageWords();
		this.colour = volume.colour();
		this.shapes = volume.shapes() ? new VoxelShapes(buffer, HEADER + 4L * volume.shapeTable()) : null;
		this.shapePlane = volume.shapePlane();
		this.page = ByteBuffer.allocateDirect(pageWords * 4).order(ByteOrder.nativeOrder());
		this.nx = volume.x() / 8;
		this.ny = volume.y() / 8;
		this.nz = volume.z() / 8;
		int count = nx * ny * nz;
		this.order = new Offset[count];
		this.dirty = new boolean[count];
		this.held = new long[count];
		Arrays.fill(this.held, NONE);
		this.box = new int[count];
		Arrays.fill(this.box, -1);
		this.relit = new boolean[count];
		this.asked = new short[count];
		this.lights = volume.lights() == 0 ? null : new Lights(count, volume.lights(), volume.lightMin(), volume.lightExclude());
		this.table = ByteBuffer.allocateDirect(HEADER + 4 * (count + volume.lights())).order(ByteOrder.nativeOrder());
		table.putInt(16, nx * 16).putInt(20, ny * 16).putInt(24, nz * 16);
		for (int i = 0; i < count; i++) {
			order[i] = new Offset(i % nx - nx / 2, i / (nx * nz) - ny / 2, i / nx % nz - nz / 2);
		}
		Arrays.sort(order, Comparator.comparingInt(Offset::distance));
	}

	public void invalidate() {
		Arrays.fill(dirty, true);
		Arrays.fill(box, FULL);
		pending = true;
	}

	void changes(WorldChanges changes) {
		this.changes = changes;
	}

	private static final int FULL = 0xfff000;

	private boolean inside(int sx, int sy, int sz) {
		return sx >= x && sx < x + nx && sy >= y && sy < y + ny && sz >= z && sz < z + nz;
	}

	private int slot(int sx, int sy, int sz) {
		return Math.floorMod(sx, nx) + nx * (Math.floorMod(sz, nz) + nz * Math.floorMod(sy, ny));
	}

	/** Anything in the section may have changed: this chunk or one beside it loaded, or it unloaded. */
	public void dirty(int sx, int sy, int sz) {
		if (inside(sx, sy, sz)) {
			int slot = slot(sx, sy, sz);
			dirty[slot] = true;
			box[slot] = FULL;
			pending = true;
		}
	}

	/** The light in the section changed, its blocks did not. */
	public void relit(int sx, int sy, int sz) {
		if (inside(sx, sy, sz)) {
			relit[slot(sx, sy, sz)] = true;
			touch(sx, sy, sz);
		}
	}

	/** Uploads the section again without a change of its own blocks. */
	private void touch(int sx, int sy, int sz) {
		if (inside(sx, sy, sz)) {
			dirty[slot(sx, sy, sz)] = true;
			pending = true;
		}
	}

	/** A changed block. The light list of a neighbouring section depends on blocks along its faces. */
	public void block(int bx, int by, int bz) {
		int sx = bx >> 4, sy = by >> 4, sz = bz >> 4;
		int lx = bx & 15, ly = by & 15, lz = bz & 15;
		if (inside(sx, sy, sz)) {
			int slot = slot(sx, sy, sz);
			dirty[slot] = true;
			int b = box[slot];
			box[slot] = b == -1 ? lx | ly << 4 | lz << 8 | lx << 12 | ly << 16 | lz << 20
				: Math.min(b & 15, lx) | Math.min(b >> 4 & 15, ly) << 4 | Math.min(b >> 8 & 15, lz) << 8
					| Math.max(b >> 12 & 15, lx) << 12 | Math.max(b >> 16 & 15, ly) << 16 | Math.max(b >> 20 & 15, lz) << 20;
			pending = true;
		}
		if (lights != null) {
			if (lx == 0 || lx == 15) {
				touch(lx == 0 ? sx - 1 : sx + 1, sy, sz);
			}
			if (ly == 0 || ly == 15) {
				touch(sx, ly == 0 ? sy - 1 : sy + 1, sz);
			}
			if (lz == 0 || lz == 15) {
				touch(sx, sy, lz == 0 ? sz - 1 : sz + 1);
			}
		}
	}

	public void unloaded(int sx, int sz) {
		for (int sy = y; sy < y + ny; sy++) {
			dirty(sx, sy, sz);
		}
	}

	/** A chunk arrived, or another one in its place: sections around it that looked into it have to look again. */
	public void loaded(int sx, int sz) {
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				for (int sy = y; sy < y + ny; sy++) {
					if (dx == 0 && dz == 0 || (asked[slot(sx + dx, sy, sz + dz)] & chunkBit(-dx, -dz)) != 0) {
						dirty(sx + dx, sy, sz + dz);
					}
				}
			}
		}
	}

	/** The chunk itself is 0, 0. */
	private static int chunkBit(int dx, int dz) {
		return 1 << (dx + 1 + 3 * (dz + 1));
	}

	private static final int ALL_CHUNKS = 0x1ff;

	private int generation;

	void update(VkCommandBuffer cmd, FrameData frame) {
		ClientLevel level = Minecraft.getInstance().level;
		boolean entered = level == null || lastLevel.get() != level;
		if (entered) {
			lastLevel = new WeakReference<>(level);
			Arrays.fill(held, NONE);
			if (lights != null) {
				lights.clearAll();
			}
			if (changes != null) {
				changes.lose();
			}
			if (shapes != null) {
				shapes.clear();
			}
			invalidate();
		}
		if (colour && BlockColours.generation() != colourGeneration) {
			colourGeneration = BlockColours.generation();
			invalidate();
		}
		if (shapes != null && shapes.changed()) {
			invalidate();
		}
		if (BlockShapes.generation() != modelGeneration) {
			modelGeneration = BlockShapes.generation();
			invalidate();
		}
		int ox = ((frame.cameraBlock.x + 8) >> 4) - nx / 2;
		int oy = ((frame.cameraBlock.y + 8) >> 4) - ny / 2;
		int oz = ((frame.cameraBlock.z + 8) >> 4) - nz / 2;
		int px = entered ? ox : x, py = entered ? oy : y, pz = entered ? oz : z;
		previous.putInt(0, px * 16).putInt(4, py * 16).putInt(8, pz * 16);
		boolean moves = px != ox || py != oy || pz != oz;
		if (ox != x || oy != y || oz != z) {
			generation++;
			for (Offset d : order) {
				int sx = ox + nx / 2 + d.x, sy = oy + ny / 2 + d.y, sz = oz + nz / 2 + d.z;
				if (!inside(sx, sy, sz)) {
					int slot = slot(sx, sy, sz);
					dirty[slot] = true;
					box[slot] = FULL;
					if (held[slot] != NONE) {
						// the section it held is now outside the volume
						removed(slot, held[slot]);
						held[slot] = NONE;
					}
				}
			}
			x = ox;
			y = oy;
			z = oz;
			pending = true;
		}
		if (!pending) {
			if (moved) {
				moved = false;
				VkBridge.updateBuffer(cmd, buffer, PREVIOUS, previous);
			}
			if (changes != null) {
				changes.upload(cmd, x * 16, y * 16, z * 16);
			}
			return;
		}
		pending = false;
		moved = moves;
		table.putInt(0, x * 16).putInt(4, y * 16).putInt(8, z * 16);
		table.putInt(PREVIOUS, px * 16).putInt(PREVIOUS + 4, py * 16).putInt(PREVIOUS + 8, pz * 16);
		int pages = (table.capacity() - HEADER) / 4;
		table.clear().position(HEADER + 4 * order.length);
		int totalLights = 0;
		int budget = UPLOADS_PER_FRAME;
		int newShapes = 0;
		for (Offset d : order) {
			int sx = x + nx / 2 + d.x, sy = y + ny / 2 + d.y, sz = z + nz / 2 + d.z;
			int slot = slot(sx, sy, sz);
			int entry = HEADER + 4 * (sx - x + nx * (sz - z + nz * (sy - y)));
			int offset = pages + pageWords * slot;
			long section = SectionPos.asLong(sx, sy, sz);
			if (dirty[slot]) {
				if (budget == 0) {
					pending = true;
				} else {
					dirty[slot] = false;
					long old = held[slot];
					int changed = box[slot];
					box[slot] = -1;
					boolean light = relit[slot];
					relit[slot] = false;
					held[slot] = NONE;
					if (old != NONE && old != section) {
						removed(slot, old);
					}
					int[][] before = lights == null ? null : old == section ? lights.listed(slot) : new int[2][0];
					LevelChunk chunk = level != null && sy >= level.getMinSectionY() && sy <= level.getMaxSectionY()
						? level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false) : null;
					if (chunk != null) {
						LevelChunkSection blocks = chunk.getSection(sy - level.getMinSectionY());
						int chunks = fill(level, blocks, sx, sy, sz) ? ALL_CHUNKS : 0;
						air.set(slot, blocks.hasOnlyAir());
						if (lights != null) {
							Neighbours neighbours = new Neighbours(level, sx, sy, sz);
							lights.scan(slot, page, closed, liquid, neighbours);
							chunks |= neighbours.chunks;
						}
						if (!air.get(slot)) {
							airAhead.write(page);
						}
						asked[slot] = (short) chunks;
						if (shapes != null) {
							newShapes += shapes.upload(cmd);
						}
						VkBridge.updateBuffer(cmd, buffer, HEADER + 4L * offset, page);
						held[slot] = section;
						budget = newShapes < SHAPES_PER_FRAME ? budget - 1 : 0;
						generation++;
						if (changes != null) {
							if (old != section || changed != -1) {
								changes.section(WorldChanges.SECTION, sx, sy, sz, old != section ? FULL : changed);
							}
							if (light && old == section && changed != FULL) {
								changes.section(WorldChanges.RELIT, sx, sy, sz, FULL);
							}
							if (lights != null) {
								int[][] now = lights.listed(slot);
								diffLights(sx, sy, sz, before[0], now[0]);
								diffLights(sx, sy, sz, before[1], now[1]);
							}
						}
					} else if (old == section) {
						removed(slot, old);
						generation++;
					}
				}
			}
			// a section that waits for its turn shows what it was before; another one's blocks in its slot never show
			table.putInt(entry, held[slot] != section ? 0 : air.get(slot) ? offset | AIR : offset);
		}
		// a lake of lava has hundreds of sources: it takes what the lamps leave free
		for (int kind = 0; kind < 2 && lights != null; kind++) {
			for (Offset d : order) {
				int sx = d.x + nx / 2, sy = d.y + ny / 2, sz = d.z + nz / 2;
				int slot = slot(x + sx, y + sy, z + sz);
				if (held[slot] == SectionPos.asLong(x + sx, y + sy, z + sz)) {
					totalLights += lights.append(kind, slot, sx, sy, sz, table);
				}
			}
		}
		table.putInt(12, (table.position() - HEADER) / 4 - order.length).putInt(28, totalLights);
		VkBridge.updateBuffer(cmd, buffer, 0, table.flip());
		if (changes != null) {
			changes.upload(cmd, x * 16, y * 16, z * 16);
		}
	}

	/** A section left: records for its lights and itself, and its light list is gone. */
	private void removed(int slot, long section) {
		int sx = SectionPos.x(section), sy = SectionPos.y(section), sz = SectionPos.z(section);
		if (changes != null) {
			if (lights != null) {
				for (int[] kind : lights.listed(slot)) {
					for (int light : kind) {
						changes.light(WorldChanges.LIGHT_REMOVED, sx, sy, sz, light);
					}
				}
			}
			changes.section(WorldChanges.REMOVED, sx, sy, sz, FULL);
		}
		if (lights != null) {
			lights.clear(slot);
		}
	}

	/** Both lists are in the order of the blocks in the section. A light whose emission or group changed is removed and added again. */
	private void diffLights(int sx, int sy, int sz, int[] before, int[] after) {
		int i = 0, j = 0;
		while (i < before.length || j < after.length) {
			int a = i < before.length ? before[i] & 0xfff : Integer.MAX_VALUE;
			int b = j < after.length ? after[j] & 0xfff : Integer.MAX_VALUE;
			if (a == b && before[i] == after[j]) {
				i++;
				j++;
				continue;
			}
			if (a <= b) {
				changes.light(WorldChanges.LIGHT_REMOVED, sx, sy, sz, before[i++]);
			}
			if (b <= a) {
				changes.light(WorldChanges.LIGHT_ADDED, sx, sy, sz, after[j++]);
			}
		}
	}

	/** Changes whenever a section is uploaded or the volume moves. */
	int generation() {
		return generation;
	}

	/** Blocks next to a section: {@link #CLOSED} for one that fills its cell, and the emission in bits 24-27. */
	interface Border {
		/** One coordinate is -1 or 16, the others are inside the section. */
		int at(int x, int y, int z);
	}

	/** The six sections around one, looked up when first needed. Unloaded neighbours read as air. */
	private static final class Neighbours implements Border {
		private final ClientLevel level;
		private final int sx, sy, sz;
		private final LevelChunkSection[] sections = new LevelChunkSection[6];
		private final boolean[] looked = new boolean[6];
		/** Where it looked, by {@link #chunkBit}. */
		private int chunks;

		Neighbours(ClientLevel level, int sx, int sy, int sz) {
			this.level = level;
			this.sx = sx;
			this.sy = sy;
			this.sz = sz;
		}

		@Override
		public int at(int x, int y, int z) {
			int side = x < 0 ? 0 : x > 15 ? 1 : y < 0 ? 2 : y > 15 ? 3 : z < 0 ? 4 : 5;
			if (!looked[side]) {
				looked[side] = true;
				int nx = sx + (side == 0 ? -1 : side == 1 ? 1 : 0);
				int ny = sy + (side == 2 ? -1 : side == 3 ? 1 : 0);
				int nz = sz + (side == 4 ? -1 : side == 5 ? 1 : 0);
				chunks |= chunkBit(nx - sx, nz - sz);
				if (ny >= level.getMinSectionY() && ny <= level.getMaxSectionY()) {
					LevelChunk chunk = level.getChunkSource().getChunk(nx, nz, ChunkStatus.FULL, false);
					if (chunk != null) {
						sections[side] = chunk.getSection(ny - level.getMinSectionY());
					}
				}
			}
			LevelChunkSection section = sections[side];
			if (section == null || section.hasOnlyAir()) {
				return 0;
			}
			BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
			return (state.getLightEmission() << 24) | (closed(state) ? CLOSED : 0);
		}
	}

	private static final int CLOSED = 1 << 31;

	/**
	 * No light gets past the block on any side. Not {@code canOcclude}: that is also true for carpets, slabs, stairs and fences. Tinted
	 * glass stops light without being opaque.
	 */
	private static boolean closed(BlockState state) {
		return state.isSolidRender() || state.getLightDampening() >= 15;
	}

	/**
	 * Keep the same local indices as the uploaded pages, including while a replacement is pending. A source needs an open face: a
	 * neighbour that neither fills its cell nor emits at least as much light, so buried blocks and the inside of a lava lake stay out.
	 */
	static final class Lights {
		/** Lamps and liquids, per slot: block index in the section, emission << 12 and group << 16 of the first {@link #limit} sources. */
		private final int[][][] indices;
		private final int[][] counts;
		private final int limit;
		private final int min;
		private final BitSet excluded = new BitSet();

		Lights(int slots, int limit, int min, List<Integer> excluded) {
			this.indices = new int[2][slots][];
			this.counts = new int[2][slots];
			this.limit = limit;
			this.min = min;
			excluded.forEach(this.excluded::set);
		}

		/** @param closed the blocks of the page that fill their cell, by index; {@code liquid} those that are lava or the like */
		void scan(int slot, ByteBuffer page, BitSet closed, BitSet liquid, Border border) {
			// new arrays: the old ones are still compared with in WorldVoxels#diffLights
			clear(slot);
			for (int i = 0; i < 4096; i++) {
				int bits = page.getInt(4 * i);
				int emission = (bits >>> 24) & 15;
				if (emission < min || excluded.get(bits & 0xffff) || !open(page, closed, border, i, emission)) {
					continue;
				}
				int kind = liquid.get(i) ? 1 : 0;
				int count = counts[kind][slot]++;
				if (count < limit) {
					int[] found = indices[kind][slot];
					if (found == null) {
						found = indices[kind][slot] = new int[8];
					} else if (count == found.length) {
						found = indices[kind][slot] = Arrays.copyOf(found, 2 * count);
					}
					found[count] = i | emission << 12 | (bits & 0xffff) << 16;
				}
			}
		}

		private static boolean open(ByteBuffer page, BitSet closed, Border border, int i, int emission) {
			int x = i & 15, y = i >> 8, z = (i >> 4) & 15;
			return open(x > 0 ? at(page, closed, i - 1) : border.at(-1, y, z), emission)
				|| open(x < 15 ? at(page, closed, i + 1) : border.at(16, y, z), emission)
				|| open(y > 0 ? at(page, closed, i - 256) : border.at(x, -1, z), emission)
				|| open(y < 15 ? at(page, closed, i + 256) : border.at(x, 16, z), emission)
				|| open(z > 0 ? at(page, closed, i - 16) : border.at(x, y, -1), emission)
				|| open(z < 15 ? at(page, closed, i + 16) : border.at(x, y, 16), emission);
		}

		private static int at(ByteBuffer page, BitSet closed, int i) {
			return page.getInt(4 * i) & 0x0f000000 | (closed.get(i) ? CLOSED : 0);
		}

		private static boolean open(int neighbour, int emission) {
			return (neighbour & CLOSED) == 0 && ((neighbour >>> 24) & 15) < emission;
		}

		/** @param kind 0 for lamps, 1 for liquids */
		int append(int kind, int slot, int x, int y, int z, ByteBuffer table) {
			int base = x << 4 | y << 12 | z << 20;
			int count = counts[kind][slot];
			int n = Math.min(count, table.remaining() / 4);
			for (int i = 0; i < n; i++) {
				int p = indices[kind][slot][i] & 0xfff;
				table.putInt(base | (p & 15) | (p & 0xf00) | ((p & 0xf0) << 12));
			}
			return count;
		}

		/** The sources of a slot that can be in the list, at most {@link #limit} lamps and as many liquids. */
		int[][] listed(int slot) {
			int[][] listed = new int[2][0];
			for (int kind = 0; kind < 2; kind++) {
				if (indices[kind][slot] != null) {
					listed[kind] = Arrays.copyOf(indices[kind][slot], Math.min(counts[kind][slot], limit));
				}
			}
			return listed;
		}

		void clear(int slot) {
			for (int kind = 0; kind < 2; kind++) {
				indices[kind][slot] = null;
				counts[kind][slot] = 0;
			}
		}

		void clearAll() {
			for (int slot = 0; slot < counts[0].length; slot++) {
				clear(slot);
			}
		}
	}

	/** Returns whether a colour depends on the biomes around. */
	private boolean fill(ClientLevel level, LevelChunkSection section, int sx, int sy, int sz) {
		SectionPos sectionPos = SectionPos.of(sx, sy, sz);
		DataLayer blockLight = level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
		DataLayer skyLight = level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
		// without sky data of its own every block has the light of the section above, the same all the way down
		int[] skyColumns = skyLight == null ? skyColumns(level, sx, sy, sz) : null;
		BlockColours.Section colours = colour ? new BlockColours.Section() : null;
		page.clear();
		closed.clear();
		liquid.clear();
		BlockState last = null;
		int lastBits = 0, lastShape = 0;
		boolean lastClosed = false, lastLiquid = false;
		for (int i = 0; i < 4096; i++) {
			int bx = i & 15, by = i >> 8, bz = (i >> 4) & 15;
			BlockState state = section.getBlockState(bx, by, bz);
			if (state != last) {
				last = state;
				// a block is always loaded: its lowest bit says whether light shines through it (see VOXEL_TRANSLUCENT in the header)
				int flags = state.isAir() ? 1 : 2 | (BlockShapes.shinesThrough(state) ? 1 : 0) | (state.canOcclude() ? 4 : 0)
					| (state.getFluidState().isEmpty() ? 0 : 8);
				lastBits = BlockIds.idOf(state) | (state.getLightEmission() << 24) | (flags << 28);
				lastShape = shapes != null ? shapes.of(state) : 0;
				lastClosed = closed(state);
				lastLiquid = state.getBlock() instanceof LiquidBlock;
			}
			if (lastClosed) {
				closed.set(i);
			}
			if (lastLiquid) {
				liquid.set(i);
			}
			int block = blockLight != null ? blockLight.get(bx, by, bz) : 0;
			int sky = skyColumns != null ? skyColumns[i & 255] : skyLight.get(bx, by, bz);
			page.putInt(4 * i, lastBits | (block << 16) | (sky << 20));
			if (colours != null) {
				page.putInt(4 * (4096 + i), colours.colour(state, level, colourPos.set(16 * sx + bx, 16 * sy + by, 16 * sz + bz), i));
			}
			if (shapes != null) {
				page.putShort(4 * shapePlane + 2 * i, (short) lastShape);
			}
		}
		page.position(4 * pageWords).flip();
		return colours != null && colours.tinted();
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
