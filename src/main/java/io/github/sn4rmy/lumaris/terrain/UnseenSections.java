package io.github.sn4rmy.lumaris.terrain;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

/**
 * The game builds the mesh of a chunk section only while the camera sees it, but what is behind the camera casts shadows too. For a pack
 * with a shadow map or rays this builds and rebuilds the others, whenever the game has nothing left to build. Sections entirely under the
 * ground are left out: the light ends above them, and drawing them would cost as much as the rest. Not with Sodium, which builds in all
 * directions itself. The game's thread only.
 */
public final class UnseenSections {
	private static final int SECTIONS_PER_FRAME = 32;
	private static final int COLUMNS_PER_FRAME = 64;
	/** Taking the copies of the blocks that the building threads work on is what costs time here. */
	private static final long NANOS_PER_FRAME = 300_000L;
	private static final int UNKNOWN = Integer.MIN_VALUE;

	/** How far from the camera something can cast a shadow, in blocks; 0 while nothing asks. */
	private static float reach;
	/** Chunks around the camera's, the nearest first, and which one is next. */
	private static List<ChunkPos> columns = List.of();
	private static int columnsRadius;
	private static float columnsReach;
	private static int next;
	/** By chunk: the lowest section that light from above gets into. */
	private static final Long2IntOpenHashMap LOWEST = new Long2IntOpenHashMap();
	private static @Nullable SectionUpdateTracker lastTracker;

	static {
		LOWEST.defaultReturnValue(UNKNOWN);
	}

	private UnseenSections() {
	}

	/** @param blocks how far from the camera sections matter, 0 to leave everything to the game */
	public static void install(float blocks) {
		reach = blocks;
		lastTracker = null;
		LOWEST.clear();
	}

	/** Blocks or light of a section changed. The game says so for the sections around it as well. */
	public static void changed(int sectionX, int sectionZ) {
		if (reach > 0.0F) {
			LOWEST.remove(ChunkPos.pack(sectionX, sectionZ));
		}
	}

	/** After the game has collected the sections it will build in this frame into {@code out}. */
	public static void schedule(ClientLevel level, @Nullable SectionUpdateTracker tracker, LevelRenderer renderer, SectionPos camera,
		List<SectionUpdateRenderState> out) {
		SectionRenderDispatcher dispatcher = renderer.sectionRenderDispatcher();
		ViewArea area = renderer.viewArea();
		if (reach == 0.0F || tracker == null || dispatcher == null || area == null || !dispatcher.isQueueEmpty()) {
			return;
		}
		if (tracker != lastTracker) {
			lastTracker = tracker;
			LOWEST.clear();
			next = 0;
		}
		if (columnsRadius != area.getViewDistance() || columnsReach != reach) {
			columnsRadius = area.getViewDistance();
			columnsReach = reach;
			columns = columns(columnsRadius, columnsReach);
			next = 0;
		}
		if (columns.isEmpty()) {
			return;  // Sodium leaves the game an area of distance 0
		}
		if (LOWEST.size() > 2 * columns.size()) {
			LOWEST.clear();
		}
		long end = System.nanoTime() + NANOS_PER_FRAME;
		int full = out.size() + SECTIONS_PER_FRAME;
		RenderRegionCache regions = new RenderRegionCache();
		for (int i = 0; i < COLUMNS_PER_FRAME && out.size() < full && System.nanoTime() < end; i++) {
			next = next < columns.size() ? next : 0;
			ChunkPos offset = columns.get(next++);
			column(level, tracker, area, camera.x() + offset.x(), camera.z() + offset.z(), regions, out);
		}
	}

	private static List<ChunkPos> columns(int radius, float reach) {
		List<ChunkPos> found = new ArrayList<>();
		for (int z = -radius; z <= radius; z++) {
			for (int x = -radius; x <= radius; x++) {
				if (ChunkTrackingView.isInViewDistance(0, 0, radius, x, z) && Math.hypot(x, z) * 16.0 < reach + 16.0) {
					found.add(new ChunkPos(x, z));
				}
			}
		}
		found.sort(Comparator.comparingInt(c -> c.x() * c.x() + c.z() * c.z()));
		return found;
	}

	private static void column(ClientLevel level, SectionUpdateTracker tracker, ViewArea area, int x, int z, RenderRegionCache regions,
		List<SectionUpdateRenderState> out) {
		LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
		if (chunk == null || !tracker.hasAllNeighbors(level, SectionPos.asLong(x, 0, z))) {
			return;
		}
		for (int y = area.maxSectionY(); y >= area.minSectionY(); y--) {
			long node = SectionPos.asLong(x, y, z);
			SectionUpdateTracker.SectionDirtyState state = tracker.getDirtyState(node);
			if (state == null || !state.isDirty()) {
				continue;
			}
			// what stands in the shadow map and has changed, or something new that light can fall on
			SectionRenderDispatcher.RenderSection section = area.getSections().getValue(node);
			if (section != null && section.getSectionMesh().hasRenderableLayers()
				|| !chunk.getSection(chunk.getSectionIndexFromSectionY(y)).hasOnlyAir() && y >= lowest(level, x, z)) {
				out.add(new SectionUpdateRenderState(node, false, regions.createRegion(level, node)));
				state.setNotDirty();
			}
		}
	}

	private static int lowest(ClientLevel level, int chunkX, int chunkZ) {
		long key = ChunkPos.pack(chunkX, chunkZ);
		int lowest = LOWEST.get(key);
		if (lowest == UNKNOWN) {
			// one block further than the chunk: light falls on the side of a cliff at its border too
			lowest = Integer.MAX_VALUE;
			for (int cz = -1; cz <= 1; cz++) {
				for (int cx = -1; cx <= 1; cx++) {
					LevelChunk chunk = level.getChunk(chunkX + cx, chunkZ + cz);
					for (int z = cz < 0 ? 15 : 0; z <= (cz > 0 ? 0 : 15); z++) {
						for (int x = cx < 0 ? 15 : 0; x <= (cx > 0 ? 0 : 15); x++) {
							lowest = Math.min(lowest, ground(chunk, x, z));
						}
					}
				}
			}
			lowest = SectionPos.blockToSectionCoord(lowest);
			LOWEST.put(key, lowest);
		}
		return lowest;
	}

	/** The y of the highest block that lets no light past, below leaves, glass and water. */
	private static int ground(LevelChunk chunk, int x, int z) {
		int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
		while (y > chunk.getMinY()) {
			LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
			if (section.hasOnlyAir()) {
				y = (y & ~15) - 1;
			} else if (section.getBlockState(x, y & 15, z).isSolidRender()) {
				return y;
			} else {
				y--;
			}
		}
		return chunk.getMinY();
	}
}
