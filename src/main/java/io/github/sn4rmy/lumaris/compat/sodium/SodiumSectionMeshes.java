package io.github.sn4rmy.lumaris.compat.sodium;

import io.github.sn4rmy.lumaris.terrain.DrawnSections;
import io.github.sn4rmy.lumaris.terrain.SectionMeshes;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Iterator;
import java.util.function.LongConsumer;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionFlags;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;

/** Meshes in Sodium's region buffers, in {@link ExtendedChunkVertex}: four vertices for each quad, all facings of a layer in one run. */
public final class SodiumSectionMeshes implements SectionMeshes {
	static final SodiumSectionMeshes INSTANCE = new SodiumSectionMeshes();
	private static final int WORDS = ExtendedChunkVertex.STRIDE / 4;

	/**
	 * Sections built lately, with the time. Farther away than 64 blocks Sodium shows one only after its search for what the camera sees has come by,
	 * and that ends at sections that are not built yet. So these count as drawn while they are in Sodium's lists and not before, or there would be a hole
	 * in the land beyond the chunks. One leaves when it is seen after {@link #SETTLED}. What the camera never sees stays: the far land in it is
	 * behind the chunks anyway.
	 */
	private static final Long2LongOpenHashMap RECENT = new Long2LongOpenHashMap();
	/** Nanoseconds after which Sodium's search knows of a section for sure. */
	private static final long SETTLED = 3_000_000_000L;
	/** Those of them in Sodium's lists, in this frame and in the last one. */
	private static LongOpenHashSet shown = new LongOpenHashSet();
	private static LongOpenHashSet shownBefore = new LongOpenHashSet();

	private final LongArrayList changed = new LongArrayList();
	private boolean following;
	private boolean lost;

	private SodiumSectionMeshes() {
	}

	/** Sodium has put another mesh into a section, or taken it out. */
	public static void changed(RenderRegion region, int index) {
		if (DrawnSections.followed()) {
			DrawnSections.changed(region.getChunkX() + LocalSectionIndex.unpackX(index), region.getChunkZ() + LocalSectionIndex.unpackZ(index));
			if ((region.getSectionFlags(index) & RenderSectionFlags.MASK_HAS_BLOCK_GEOMETRY) != 0) {
				RECENT.put(place(region, index), System.nanoTime());
			} else {
				RECENT.remove(place(region, index));
			}
		} else {
			RECENT.clear();
		}
		if (INSTANCE.following) {
			INSTANCE.changed.add(place(region, index));
		}
	}

	/** Sodium has made a new renderer: the meshes of the old one are gone. */
	static void restart() {
		INSTANCE.lost = true;
		RECENT.clear();
	}

	@Override
	public boolean lost() {
		boolean was = this.lost;
		this.lost = false;
		return was;
	}

	private static long place(RenderRegion region, int index) {
		return SectionPos.asLong(region.getChunkX() + LocalSectionIndex.unpackX(index), region.getChunkY() + LocalSectionIndex.unpackY(index),
			region.getChunkZ() + LocalSectionIndex.unpackZ(index));
	}

	@Override
	public void start() {
		stop();
		this.lost = false;
		this.following = true;
		RenderSectionManager manager = SodiumTerrain.manager();
		if (manager == null) {
			return;
		}
		for (RenderRegion region : manager.regions.getLoadedRegions()) {
			for (int index = 0; index < RenderRegion.REGION_SIZE; index++) {
				if ((region.getSectionFlags(index) & RenderSectionFlags.MASK_HAS_BLOCK_GEOMETRY) != 0) {
					this.changed.add(place(region, index));
				}
			}
		}
	}

	@Override
	public void stop() {
		this.following = false;
		this.changed.clear();
	}

	@Override
	public void changes(LongConsumer sink) {
		this.changed.forEach(sink);
		this.changed.clear();
	}

	@Override
	public boolean has(long section) {
		RenderSectionManager manager = SodiumTerrain.manager();
		int x = SectionPos.x(section), y = SectionPos.y(section), z = SectionPos.z(section);
		RenderRegion region = manager != null ? manager.regions.getForChunk(x, y, z) : null;
		return region != null && (region.getSectionFlags(index(x, y, z)) & RenderSectionFlags.MASK_HAS_BLOCK_GEOMETRY) != 0;
	}

	/** For the land beyond the chunks. Sodium builds sections in all directions, so a chunk is complete when all of it is built. */
	static final DrawnSections.Source DRAWN = new DrawnSections.Source() {
		@Override
		public void beginFrame() {
			RenderSectionManager manager = SodiumTerrain.manager();
			if (RECENT.isEmpty() && shown.isEmpty() || manager == null) {
				return;
			}
			LongOpenHashSet before = shown;
			shown = shownBefore;
			shownBefore = before;
			shown.clear();
			long now = System.nanoTime();
			for (Iterator<ChunkRenderList> lists = manager.getRenderLists().iterator(false); lists.hasNext(); ) {
				ChunkRenderList list = lists.next();
				ByteIterator sections = list.sectionsWithGeometryIterator(false);
				while (sections != null && sections.hasNext()) {
					long place = place(list.getRegion(), sections.nextByteAsInt());
					if (!RECENT.containsKey(place)) {
						continue;
					}
					if (now - RECENT.get(place) > SETTLED) {
						RECENT.remove(place);
					} else {
						shown.add(place);
					}
					if (!before.remove(place)) {
						DrawnSections.changed(SectionPos.x(place), SectionPos.z(place));
					}
				}
			}
			// what is left was in the lists and is not any more
			for (LongIterator i = before.iterator(); i.hasNext(); ) {
				long place = i.nextLong();
				DrawnSections.changed(SectionPos.x(place), SectionPos.z(place));
			}
		}

		@Override
		public boolean drawn(int x, int y, int z) {
			long place = SectionPos.asLong(x, y, z);
			return built(x, y, z) && (!RECENT.containsKey(place) || shown.contains(place));
		}

		private boolean built(int x, int y, int z) {
			RenderSectionManager manager = SodiumTerrain.manager();
			RenderRegion region = manager != null ? manager.regions.getForChunk(x, y, z) : null;
			return region != null && (region.getSectionFlags(index(x, y, z)) & RenderSectionFlags.MASK_IS_BUILT) != 0;
		}

		@Override
		public float viewBlocks() {
			return Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F;
		}

		@Override
		public boolean complete(int x, int z) {
			ClientLevel level = Minecraft.getInstance().level;
			long now = System.nanoTime();
			for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
				long place = SectionPos.asLong(x, y, z);
				if (!built(x, y, z) || RECENT.containsKey(place) && now - RECENT.get(place) < SETTLED) {
					return false;
				}
			}
			return true;
		}
	};

	private static int index(int x, int y, int z) {
		return LocalSectionIndex.pack(x & RenderRegion.REGION_WIDTH - 1, y & RenderRegion.REGION_HEIGHT - 1, z & RenderRegion.REGION_LENGTH - 1);
	}

	@Override
	public Result find(long place, Sink sink) {
		RenderSectionManager manager = SodiumTerrain.manager();
		if (manager == null || !SodiumTerrain.extendedLatched()) {
			return Result.EMPTY;
		}
		int x = SectionPos.x(place), y = SectionPos.y(place), z = SectionPos.z(place);
		RenderRegion region = manager.regions.getForChunk(x, y, z);
		RenderRegion.DeviceResources resources = region != null ? region.getResources() : null;
		if (resources == null || resources.getGeometryBuffer() == null) {
			return Result.EMPTY;
		}
		int index = index(x, y, z);
		long buffer = VkBridge.vkBuffer(resources.getGeometryBuffer());
		Result result = Result.EMPTY;
		for (int l = 0; l < LAYERS; l++) {
			SectionRenderDataStorage storage = region.getStorage(SodiumTerrain.LAYERS[l]);
			if (storage == null) {
				continue;
			}
			long data = storage.getDataPointer(index);
			long vertices = 0;
			if (SectionRenderDataUnsafe.getSliceMask(data) != 0) {
				for (int slice = 0; slice < ModelQuadFacing.COUNT; slice++) {
					vertices += SectionRenderDataUnsafe.getVertexCount(data, slice);
				}
			}
			if (vertices > 0) {
				sink.quads(l, buffer, SectionRenderDataUnsafe.getBaseVertex(data) * ExtendedChunkVertex.STRIDE, vertices * ExtendedChunkVertex.STRIDE,
					(int) (vertices / 4), 0L);
				result = Result.FOUND;
			}
		}
		return result;
	}

	/** The same decoding as {@link SodiumTerrain#terrainHeader}. */
	@Override
	public String reader() {
		return """
			MeshQuad readQuad(uint quad) {
			    MeshQuad q;
			    for (uint i = 0u; i < 4u; i++) {
			        uint at = (quad * 4u + i) * %du;
			        uvec3 hi = (uvec3(source.words[at]) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
			        uvec3 lo = (uvec3(source.words[at + 1u]) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
			        q.position[i] = vec3((hi << 10u) | lo) * (32.0 / 1048576.0) - 8.0;
			        uvec2 uv = (uvec2(source.words[at + 3u]) >> uvec2(0u, 16u)) & 0xFFFFu;
			        vec2 shrink = 1.0 / 32768.0 - 1.0 / (vec2(args.atlas) * 256.0);
			        q.uv[i] = vec2(uv & 0x7FFFu) / 32768.0 + mix(vec2(-1.0), vec2(1.0), bvec2(uv >> 15u)) * shrink;
			        uint light = source.words[at + 4u];
			        q.light[i] = clamp((vec2(light & 0xFFu, light >> 8u & 0xFFu) - 8.0) / 240.0, 0.0, 1.0);
			        q.shade[i] = float(source.words[at + 5u] >> 24u) / 255.0;
			        q.tint = unpackUnorm4x8(source.words[at + 6u]).rgb;
			        q.blockId = source.words[at + 7u] & 0xFFFFu;
			        q.glow = light >> 20u & 15u;
			    }
			    return q;
			}
			""".formatted(WORDS);
	}
}
