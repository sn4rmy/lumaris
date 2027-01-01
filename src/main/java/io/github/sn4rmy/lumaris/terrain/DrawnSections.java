package io.github.sn4rmy.lumaris.terrain;

import io.github.sn4rmy.lumaris.mixin.LevelRendererAccessor;
import io.github.sn4rmy.lumaris.mixin.SectionOcclusionGraphAccessor;
import io.github.sn4rmy.lumaris.shadow.ShadowSections;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.IntBuffer;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Which chunk sections the chunk renderer draws when the camera looks at them, one bit each, so that the land beyond the chunks stays out of
 * them ({@code lumaris_chunkDrawn} in far_fragment.glsl) and shows wherever a chunk is still missing. A bit's place follows from the section's position modulo
 * {@link #width}, so nothing moves when the camera does. Render thread only.
 */
public final class DrawnSections {
	/** What knows about the sections, by chunk renderer. */
	public interface Source {
		/** Whether the renderer draws the section once it is in view: it has built it, or knows that it is empty. */
		boolean drawn(int x, int y, int z);

		/**
		 * How far from the camera sections are drawn: in blocks if only that counts (to the nearest point of the section with a block around it), 0
		 * for the game's own rule.
		 */
		float viewBlocks();

		/** A new frame begins: what {@link #complete} says is for it. */
		default void beginFrame() {
		}

		/**
		 * Whether nothing of this chunk within the renderer's reach is missing on the screen: a section it has not built is none the camera could see.
		 */
		boolean complete(int x, int z);
	}

	private static final Source GAME = new Source() {
		/** Chunks with a section that the camera sees and that has no mesh yet. */
		private final LongOpenHashSet waiting = new LongOpenHashSet();

		@Override
		public void beginFrame() {
			this.waiting.clear();
			for (SectionRenderDispatcher.RenderSection section : ((LevelRendererAccessor) Minecraft.getInstance().levelRenderer).lumaris$visibleSections()) {
				if (section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED) {
					this.waiting.add(ChunkPos.fromSectionNode(section.getSectionNode()));
				}
			}
		}

		@Override
		public boolean complete(int x, int z) {
			long chunk = ChunkPos.pack(x, z);
			return ((SectionOcclusionGraphAccessor) Minecraft.getInstance().levelRenderer.sectionOcclusionGraph()).lumaris$loadedChunks().contains(chunk)
				&& !this.waiting.contains(chunk);
		}

		@Override
		public boolean drawn(int x, int y, int z) {
			LevelRenderer renderer = Minecraft.getInstance().levelRenderer;
			ViewArea area = renderer.viewArea();
			if (area == null) {
				return false;
			}
			long node = SectionPos.asLong(x, y, z);
			SectionRenderDispatcher.RenderSection section = area.getSections().getValue(node);
			if (section == null || section.getSectionNode() != node) {
				return false;
			}
			return section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED
				|| ((SectionOcclusionGraphAccessor) renderer.sectionOcclusionGraph()).lumaris$emptySections().contains(node);
		}

		@Override
		public float viewBlocks() {
			return 0.0F;
		}
	};

	private static @Nullable Source external;
	private static boolean following;
	private static final LongOpenHashSet CHANGED = new LongOpenHashSet();

	private int width;
	private int minY;
	private int height;
	private int[] bits = new int[0];
	private int viewDistance;
	private int cameraX;
	private int cameraZ;
	private boolean dirty;

	/** The chunk renderer of another mod. */
	public static void source(Source source) {
		external = source;
	}

	private static Source current() {
		return external != null ? external : GAME;
	}

	/** Whether anyone wants to know; {@link #changed} costs nothing otherwise. */
	public static void follow(boolean follow) {
		following = follow;
		CHANGED.clear();
	}

	public static boolean followed() {
		return following;
	}

	/** Something about the sections of this chunk is not what it was. */
	public static void changed(int chunkX, int chunkZ) {
		if (following) {
			CHANGED.add(ChunkPos.pack(chunkX, chunkZ));
		}
	}

	public static void changed(LongSet sections) {
		if (following) {
			for (LongIterator i = sections.longIterator(); i.hasNext(); ) {
				long node = i.nextLong();
				changed(SectionPos.x(node), SectionPos.z(node));
			}
		}
	}

	/** Brings the bits up to date for a camera in this chunk. */
	public void update(int minSectionY, int sections, int viewDistance, int cameraX, int cameraZ) {
		ShadowSections.applyChanges();
		current().beginFrame();
		// two more than the chunks across, so that the ones on either side never share a bit
		int width = Math.max(32, Integer.highestOneBit(2 * viewDistance + 4) << 1);
		if (width != this.width || minSectionY != this.minY || sections != this.height) {
			this.width = width;
			this.minY = minSectionY;
			this.height = sections;
			this.bits = new int[(width * width * sections + 31) / 32];
			all(viewDistance, cameraX, cameraZ);
		} else if (viewDistance != this.viewDistance) {
			Arrays.fill(this.bits, 0);
			all(viewDistance, cameraX, cameraZ);
		}
		if (cameraX != this.cameraX || cameraZ != this.cameraZ) {
			// chunks that come within reach: nobody looked at them while they were out of it
			for (int z = cameraZ - viewDistance - 1; z <= cameraZ + viewDistance + 1; z++) {
				for (int x = cameraX - viewDistance - 1; x <= cameraX + viewDistance + 1; x++) {
					if (Math.abs(x - this.cameraX) > viewDistance + 1 || Math.abs(z - this.cameraZ) > viewDistance + 1) {
						CHANGED.add(ChunkPos.pack(x, z));
					}
				}
			}
			this.cameraX = cameraX;
			this.cameraZ = cameraZ;
		}
		this.viewDistance = viewDistance;
		if (CHANGED.isEmpty()) {
			return;
		}
		Source source = current();
		for (LongIterator i = CHANGED.iterator(); i.hasNext(); ) {
			long chunk = i.nextLong();
			int x = ChunkPos.getX(chunk);
			int z = ChunkPos.getZ(chunk);
			// a chunk out of reach shares its bits with one that may be near
			if (Math.abs(x - cameraX) <= viewDistance + 1 && Math.abs(z - cameraZ) <= viewDistance + 1) {
				column(source, x, z);
			}
		}
		CHANGED.clear();
	}

	private void all(int viewDistance, int cameraX, int cameraZ) {
		this.dirty = true;
		for (int z = -viewDistance - 1; z <= viewDistance + 1; z++) {
			for (int x = -viewDistance - 1; x <= viewDistance + 1; x++) {
				CHANGED.add(ChunkPos.pack(cameraX + x, cameraZ + z));
			}
		}
	}

	private void column(Source source, int x, int z) {
		int first = ((z & this.width - 1) * this.width + (x & this.width - 1)) * this.height;
		for (int y = 0; y < this.height; y++) {
			int bit = first + y;
			int word = this.bits[bit >> 5];
			int now = source.drawn(x, this.minY + y, z) ? word | 1 << (bit & 31) : word & ~(1 << (bit & 31));
			if (now != word) {
				this.bits[bit >> 5] = now;
				this.dirty = true;
			}
		}
	}

	/** Whether the chunk renderer draws all there is to see of this chunk, from the bottom of the world to its top. */
	public boolean covers(int x, int z, double cameraX, double cameraY, double cameraZ) {
		int cx = this.cameraX;
		int cz = this.cameraZ;
		int cy = SectionPos.blockToSectionCoord(cameraY);
		Source source = current();
		float blocks = source.viewBlocks();
		if (blocks > 0.0F) {
			// the whole chunk, with something to spare
			double dx = Math.max(Math.abs(x * 16 + 8 - cameraX) - 8.0, 0.0);
			double dz = Math.max(Math.abs(z * 16 + 8 - cameraZ) - 8.0, 0.0);
			double dy = Math.max(cameraY - this.minY * 16, (this.minY + this.height) * 16 - cameraY);
			if (dx * dx + dz * dz >= blocks * blocks || dy >= blocks) {
				return false;
			}
		} else if (!ChunkTrackingView.isInViewDistance(cx, cz, this.viewDistance, x, z)
			|| Math.max(cy - this.minY, this.minY + this.height - 1 - cy) > this.viewDistance) {
			return false;
		}
		return source.complete(x, z);
	}

	public int width() {
		return this.width;
	}

	public int viewDistance() {
		return this.viewDistance;
	}

	public float viewBlocks() {
		return current().viewBlocks();
	}

	public int minSectionY() {
		return this.minY;
	}

	public int height() {
		return this.height;
	}

	public int words() {
		return this.bits.length;
	}

	/** True once after the bits changed. */
	public boolean takeChange() {
		boolean was = this.dirty;
		this.dirty = false;
		return was;
	}

	public void write(IntBuffer to) {
		to.put(this.bits);
	}
}
