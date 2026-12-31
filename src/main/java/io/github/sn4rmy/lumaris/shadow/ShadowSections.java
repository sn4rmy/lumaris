package io.github.sn4rmy.lumaris.shadow;

import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.IndexType;
import io.github.sn4rmy.lumaris.mixin.LevelRendererAccessor;
import io.github.sn4rmy.lumaris.mixin.SectionRenderDispatcherAccessor;
import io.github.sn4rmy.lumaris.mixin.SectionUberBuffersAccessor;
import io.github.sn4rmy.lumaris.terrain.DrawnSections;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

/**
 * The opaque terrain sections inside the shadow frustum, as draw commands for the game's own chunk buffers. Same data the game
 * builds for its camera view (LevelRenderer.extractSectionDrawGroups), but for another set of sections: every section with a built mesh
 * that the shadow box touches, including sections behind the camera that cast shadows into view. The game builds meshes only for what
 * the camera sees; UnseenSections has the rest built.
 */
public final class ShadowSections {
	/** Per section instance: ivec3 render origin, float visibility, ivec2 texel offsets (the game's ChunkSectionInfo). */
	public static final int INFO_INTS = 6;
	/** VkDrawIndexedIndirectCommand. */
	public static final int COMMAND_INTS = 5;
	public static final ChunkSectionLayer[] LAYERS = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT};
	/** With the translucent layer: for a shadow pass with a translucent program. Group.layer indexes the array that was collected. */
	public static final ChunkSectionLayer[] LAYERS_TRANSLUCENT = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT, ChunkSectionLayer.TRANSLUCENT};

	/** Draws that share buffers; their commands are {@code commands[firstCommand .. firstCommand + count)}. */
	public record Group(int layer, GpuBuffer vertexBuffer, @Nullable GpuBuffer indexBuffer, @Nullable IndexType indexType, int firstCommand, int count) {}

	private record Key(int layer, GpuBuffer vertexBuffer, @Nullable GpuBuffer indexBuffer, @Nullable IndexType indexType) {}

	/**
	 * The sections whose mesh has something to draw, with their render origins next to each other. Every cascade goes through all of
	 * them every frame, while the chunk building threads keep the memory bus busy: following references to thousands of section objects
	 * took up to several milliseconds. Render thread only; {@link #CHANGED} is what the other threads write to.
	 */
	private static final Reference2IntOpenHashMap<SectionRenderDispatcher.RenderSection> SLOTS = new Reference2IntOpenHashMap<>();
	private static final List<SectionRenderDispatcher.RenderSection> SECTIONS = new ArrayList<>();
	private static final IntArrayList ORIGINS = new IntArrayList();
	private static final Queue<SectionRenderDispatcher.RenderSection> CHANGED = new ConcurrentLinkedQueue<>();

	static {
		SLOTS.defaultReturnValue(-1);
	}

	/** Follows the changes of {@link #applyChanges}. */
	public interface Listener {
		void changed(SectionRenderDispatcher.RenderSection section, boolean hasMesh);
	}

	private static @Nullable Listener listener;

	/** Render thread. The sections that have a mesh now are reported first. */
	public static void listen(@Nullable Listener to) {
		listener = to;
		if (to != null) {
			SECTIONS.forEach(section -> to.changed(section, true));
		}
	}

	/** Ints per draw in {@link #draws}: key, index count, first index, texel offset of the faces, texel offset of the baked quads. */
	private static final int DRAW_INTS = 5;

	public final IntArrayList infos = new IntArrayList();
	public final IntArrayList commands = new IntArrayList();
	public final List<Group> groups = new ArrayList<>();
	public int sections;
	/** Largest index count of a section drawn with the game's shared quad index buffer. */
	public int largestSequentialIndexCount;

	/** This frame's draws of the sections that some cascade wanted so far; {@code firstDraw} is -1 for sections not looked up yet. */
	private final IntArrayList draws = new IntArrayList();
	private int[] firstDraw = new int[0];
	private int[] drawCount = new int[0];
	/** A handful: one for each layer and buffer. */
	private final List<Key> keys = new ArrayList<>();
	/** The commands of the cascade being collected, per key. The lists stay from frame to frame. */
	private final List<IntArrayList> commandsByKey = new ArrayList<>();

	/** A section got another mesh or lost it. Called from the game's chunk building threads too. */
	public static void meshChanged(SectionRenderDispatcher.RenderSection section) {
		CHANGED.add(section);
	}

	/** Once per frame while a world is rendered, with or without a pack: brings the list up to date and lets go of sections the game dropped. */
	public static void applyChanges() {
		SectionRenderDispatcher.RenderSection section;
		// taken out before looking at the mesh: a later change puts the section in again
		while ((section = CHANGED.poll()) != null) {
			long node = section.getSectionNode();
			DrawnSections.changed(SectionPos.x(node), SectionPos.z(node));
			int slot = SLOTS.getInt(section);
			boolean hasMesh = section.getSectionMesh().hasRenderableLayers();
			if (listener != null) {
				listener.changed(section, hasMesh);
			}
			if (hasMesh) {
				if (slot < 0) {
					slot = SECTIONS.size();
					SLOTS.put(section, slot);
					SECTIONS.add(section);
					ORIGINS.size(ORIGINS.size() + 3);
				}
				BlockPos origin = section.getRenderOrigin();
				ORIGINS.set(slot * 3, origin.getX());
				ORIGINS.set(slot * 3 + 1, origin.getY());
				ORIGINS.set(slot * 3 + 2, origin.getZ());
			} else if (slot >= 0) {
				// the last one takes its place
				int last = SECTIONS.size() - 1;
				SectionRenderDispatcher.RenderSection moved = SECTIONS.remove(last);
				SLOTS.removeInt(section);
				if (slot != last) {
					SECTIONS.set(slot, moved);
					SLOTS.put(moved, slot);
					for (int i = 0; i < 3; i++) {
						ORIGINS.set(slot * 3 + i, ORIGINS.getInt(last * 3 + i));
					}
				}
				ORIGINS.size(last * 3);
			}
		}
	}

	/** Before the first {@link #collect} of a frame: where the meshes are in the game's buffers is looked up again. */
	public void beginFrame() {
		applyChanges();
		int count = SECTIONS.size();
		if (this.firstDraw.length < count) {
			this.firstDraw = new int[count + count / 2];
			this.drawCount = new int[this.firstDraw.length];
		}
		Arrays.fill(this.firstDraw, 0, count, -1);
		this.draws.clear();
		this.keys.clear();
	}

	/**
	 * Collects the sections whose bounds intersect {@code volume}.
	 * Returns false when the game has no terrain to draw from (no world, or another renderer such as Sodium owns the chunks).
	 */
	public boolean collect(ShadowVolume volume, double cameraX, double cameraY, double cameraZ, ChunkSectionLayer[] layers) {
		this.infos.clear();
		this.commands.clear();
		this.groups.clear();
		this.sections = 0;
		this.largestSequentialIndexCount = 0;
		this.commandsByKey.forEach(IntArrayList::clear);

		LevelRendererAccessor level = (LevelRendererAccessor) Minecraft.getInstance().levelRenderer;
		SectionRenderDispatcher dispatcher = level.lumaris$sectionRenderDispatcher();
		if (level.lumaris$viewArea() == null || dispatcher == null) {
			return false;
		}

		int[] origins = ORIGINS.elements();
		int count = SECTIONS.size();
		dispatcher.lock();
		try {
			for (int slot = 0; slot < count; slot++) {
				int x = origins[slot * 3];
				int y = origins[slot * 3 + 1];
				int z = origins[slot * 3 + 2];
				if (volume.intersects((float) (x - cameraX), (float) (y - cameraY), (float) (z - cameraZ), 16.0F, 16.0F, 16.0F)) {
					if (this.firstDraw[slot] < 0) {
						lookUp(slot, dispatcher, layers);
					}
					addSection(slot, x, y, z);
				}
			}
		} finally {
			dispatcher.unlock();
		}

		for (int k = 0; k < this.keys.size(); k++) {
			IntArrayList keyCommands = this.commandsByKey.get(k);
			if (!keyCommands.isEmpty()) {
				Key key = this.keys.get(k);
				this.groups.add(new Group(key.layer, key.vertexBuffer, key.indexBuffer, key.indexType, this.commands.size() / COMMAND_INTS,
					keyCommands.size() / COMMAND_INTS));
				this.commands.addAll(keyCommands);
			}
		}
		return true;
	}

	private void lookUp(int slot, SectionRenderDispatcher dispatcher, ChunkSectionLayer[] layers) {
		this.firstDraw[slot] = this.draws.size();
		this.drawCount[slot] = 0;
		SectionMesh mesh = SECTIONS.get(slot).getSectionMesh();
		Map<ChunkSectionLayer, ?> buffers = ((SectionRenderDispatcherAccessor) dispatcher).lumaris$chunkUberBuffers();
		int texelSize = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
		for (int l = 0; l < layers.length; l++) {
			ChunkSectionLayer layer = layers[l];
			SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
			if (draw == null) {
				continue;
			}
			// not dispatcher.getRenderSectionSlice, which makes an object for each of the thousands of draws in every frame
			SectionUberBuffersAccessor layerBuffers = (SectionUberBuffersAccessor) buffers.get(layer);
			TlsfAllocator.Allocation vertices = layerBuffers.lumaris$vertexBuffer().getAllocation(mesh);
			TlsfAllocator.Allocation indices = draw.hasCustomIndexBuffer() ? layerBuffers.lumaris$indexBuffer().getAllocation(mesh) : null;
			if (vertices == null || draw.hasCustomIndexBuffer() && indices == null) {
				continue;
			}
			GpuBuffer indexBuffer = null;
			IndexType indexType = null;
			int firstIndex = 0;
			if (indices != null) {
				indexBuffer = layerBuffers.lumaris$indexBuffer().getGpuBuffer(indices);
				indexType = draw.indexType();
				firstIndex = (int) (indices.getOffsetFromHeap() / indexType.bytes);
			}
			long vertexOffset = vertices.getOffsetFromHeap();
			// same offsets as LevelRenderer.extractSectionDrawGroups: faces first, then the baked quads they point to
			long faceCount = Long.divideUnsigned(draw.indexCount(), 6L);
			long bakedStart = vertexOffset + faceCount * layer.vertexBufferFaceSize();
			this.draws.add(keyOf(l, layerBuffers.lumaris$vertexBuffer().getGpuBuffer(vertices), indexBuffer, indexType));
			this.draws.add(draw.indexCount());
			this.draws.add(firstIndex);
			this.draws.add((int) Long.divideUnsigned(vertexOffset, texelSize));
			this.draws.add((int) Long.divideUnsigned(bakedStart, texelSize));
			this.drawCount[slot]++;
		}
	}

	private int keyOf(int layer, GpuBuffer vertexBuffer, @Nullable GpuBuffer indexBuffer, @Nullable IndexType indexType) {
		for (int i = 0; i < this.keys.size(); i++) {
			Key key = this.keys.get(i);
			if (key.layer == layer && key.vertexBuffer == vertexBuffer && key.indexBuffer == indexBuffer && key.indexType == indexType) {
				return i;
			}
		}
		this.keys.add(new Key(layer, vertexBuffer, indexBuffer, indexType));
		if (this.commandsByKey.size() < this.keys.size()) {
			this.commandsByKey.add(new IntArrayList());
		}
		return this.keys.size() - 1;
	}

	private void addSection(int slot, int x, int y, int z) {
		int[] d = this.draws.elements();
		int first = this.firstDraw[slot];
		int end = first + this.drawCount[slot] * DRAW_INTS;
		for (int i = first; i < end; i += DRAW_INTS) {
			int key = d[i];
			int indexCount = d[i + 1];
			if (this.keys.get(key).indexBuffer == null) {
				this.largestSequentialIndexCount = Math.max(this.largestSequentialIndexCount, indexCount);
			}
			int instance = this.infos.size() / INFO_INTS;
			this.infos.add(x);
			this.infos.add(y);
			this.infos.add(z);
			this.infos.add(Float.floatToRawIntBits(1.0F));
			this.infos.add(d[i + 3]);
			this.infos.add(d[i + 4]);

			IntArrayList keyCommands = this.commandsByKey.get(key);
			keyCommands.add(indexCount);
			keyCommands.add(1);
			keyCommands.add(d[i + 2]);
			keyCommands.add(0);
			keyCommands.add(instance);
		}
		if (end > first) {
			this.sections++;
		}
	}
}
