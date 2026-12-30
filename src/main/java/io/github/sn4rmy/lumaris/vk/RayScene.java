package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.entity.EntityCapture.Draw;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.RayShaders;
import io.github.sn4rmy.lumaris.terrain.SectionMeshes;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.pipeline.variant.TerrainRenderPipelineVariant;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;
import static org.lwjgl.vulkan.VK10.*;

/**
 * The chunk sections around the camera as geometry the GPU traces rays through (docs/ARCHITECTURE_NOTES.md §50): for each section a
 * bottom level acceleration structure and 32 bytes for each quad, and one top level structure over all of them. A section is built when
 * its mesh changes, the top level when a section does: a camera that stands still costs nothing, unless the pack wants models too
 * ({@link RayEntities}) or moves blocks ({@link RayMover}), which happens all the time. Blocks that move have a structure of their own in
 * each section, which the GPU adapts to where they are in the frame.
 */
public final class RayScene {
	/** How much is built in one frame, so that loading a world does not stop the game. The first section always is. */
	private static final int SECTIONS_PER_FRAME = 48;
	private static final int QUADS_PER_FRAME = 40_000;
	/** How much further away than the scene reaches a section is let go of. */
	private static final double KEEP = 16.0;
	/** Added to the order of sections that are not in the scene yet: changed ones come first. */
	private static final double NEW = 1e9;
	/** How long the scene makes do with less after the GPU had no memory left. */
	private static final long RETRY_NANOS = 5_000_000_000L;
	/** Blocks the camera may be away from what the scene is relative to: beyond, positions along a ray lose precision. */
	private static final int FAR = 256;
	private static final int KIND_TERRAIN = 1;
	private static final int KIND_TRANSLUCENT = 2;
	/** Of the models before the sections: all of them, and the camera's own entity. */
	private static final int[] KIND_MODELS = {4, 8};
	private static final int INSTANCE_BYTES = 64;
	/** Instances the top level structure has room for at first. */
	private static final int FIRST_ROOM = 1024;
	/** Of the quads of a section in its buffer: solid blocks, blocks with holes, the same of blocks that move, then what is translucent. */
	private static final int RUNS = 5;
	private static final int MOVING_RUN = 2;
	/** The structures of a section, by the runs they are made of. */
	private static final int[][] PARTS = {{0, 1}, {MOVING_RUN, MOVING_RUN + 1}, {4}};
	private static final int MOVING = 1;
	/** Structures adapted in one command. */
	private static final int MOVES_PER_COMMAND = 256;
	private static final int BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

	private static final class Section {
		final int x, y, z;
		/** The mesh is another one than what is in the scene. */
		boolean changed = true;
		/** The game has not got the mesh ready. */
		boolean later;
		@Nullable Mesh mesh;
		/** Quads that move, of solid blocks and of those with holes; null while nobody has counted them. */
		int @Nullable [] moving;
		/** The GPU is counting them. */
		boolean counting;
		/** Goes up with every new mesh. */
		int version;
		/** The mesh changed while it was counted: it is built as if nothing moved, and counted again. */
		boolean again;
		/** The structure of what moves is not as the mesh is. */
		boolean displaced;
		/** Square of the blocks to the camera, and where it stands among those to build. */
		double distance, order;

		Section(long place) {
			this.x = SectionPos.x(place);
			this.y = SectionPos.y(place);
			this.z = SectionPos.z(place);
		}
	}

	/** What the scene holds of a section. {@code structures}: one for each of {@link #PARTS}, 0 if there is nothing for it. {@code runs}: quads in each. */
	private record Mesh(RayMemory.Buffer buffer, long[] structures, long[] addresses, long quadsAt, int[] runs, long updateScratch) {
		/** Of a run. */
		long quads(int run) {
			return this.buffer.address() + this.quadsAt + (long) first(run) * RayShaders.QUAD_BYTES;
		}

		/** Of the runs that move: their {@link RayShaders#REST_BYTES}. */
		long rest() {
			return quads(RUNS);
		}

		/** Quads before a run. */
		int first(int run) {
			return RayScene.first(this.runs, run);
		}

		int count() {
			return first(RUNS);
		}

		int moving() {
			return this.runs[MOVING_RUN] + this.runs[MOVING_RUN + 1];
		}

		int used() {
			int used = 0;
			for (long structure : this.structures) {
				used += structure != 0L ? 1 : 0;
			}
			return used;
		}
	}

	private static int first(int[] runs, int run) {
		int quads = 0;
		for (int i = 0; i < run; i++) {
			quads += runs[i];
		}
		return quads;
	}

	/** A section being built this frame, with where its parts are in the buffers that all of them share. */
	private static final class Build implements SectionMeshes.Sink {
		final Section section;
		final long[] buffer = new long[SectionMeshes.LAYERS], from = new long[SectionMeshes.LAYERS], bytes = new long[SectionMeshes.LAYERS],
			baked = new long[SectionMeshes.LAYERS], source = new long[SectionMeshes.LAYERS];
		final int[] count = new int[SectionMeshes.LAYERS];
		final int[] runs = new int[RUNS];
		long positions;
		/** Of each structure: what it takes, 0 for none, and where its scratch memory starts. */
		final long[] size = new long[PARTS.length], scratch = new long[PARTS.length];
		/** What adapting the structure of what moves takes. */
		long updateScratch;
		/** Where the counters of the first two layers are. */
		int counters;
		Mesh mesh;

		Build(Section section) {
			this.section = section;
		}

		@Override
		public void quads(int layer, long vkBuffer, long offset, long bytes, int count, long baked) {
			this.buffer[layer] = vkBuffer;
			this.from[layer] = offset;
			this.bytes[layer] = bytes;
			this.count[layer] = count;
			this.baked[layer] = baked;
		}

		int total() {
			return this.count[0] + this.count[1] + this.count[2];
		}

		/** Sorts the quads into runs. */
		void split(int @Nullable [] moving) {
			for (int l = 0; l < 2; l++) {
				int moves = moving != null ? Math.min(moving[l], this.count[l]) : 0;
				this.runs[l] = this.count[l] - moves;
				this.runs[MOVING_RUN + l] = moves;
			}
			this.runs[RUNS - 1] = this.count[2];
		}

		boolean moves() {
			return this.runs[MOVING_RUN] + this.runs[MOVING_RUN + 1] > 0;
		}
	}

	/**
	 * What was built in one frame. The GPU tells how much of the room it was given each structure really takes, mostly about half: then
	 * they move into buffers that fit.
	 */
	private static final class Batch {
		final List<Section> sections = new ArrayList<>();
		/** What they had been given: one that has got another mesh meanwhile stays out. */
		final List<Mesh> meshes = new ArrayList<>();
		long pool;
		boolean ready;
	}

	/** Sections whose moving quads the GPU has counted, two numbers each: what is built from them has to be measured first. */
	private static final class Counting {
		final List<Section> sections = new ArrayList<>();
		final List<Integer> versions = new ArrayList<>();
		RayMemory.Buffer counters;
		RayMemory.Readback result;
		boolean ready;
	}

	private final VkDevice vk;
	private final RayMemory memory;
	private final SectionMeshes meshes = SectionMeshes.current();
	private final RayVolume volume;
	/** The pack's buffer world_rays. */
	private final long table;
	private final long pipelineLayout;
	private final long pipeline;
	/** With blocks that move: for layers that have some, and for counting them. Otherwise 0. */
	private final long splitPipeline, countPipeline;
	/** Null if no blocks move. */
	private @Nullable RayMover mover;
	private final List<Counting> countings = new ArrayList<>();
	private final int scratchAlignment;
	private final MemoryStack structs = MemoryStack.create(256 * 1024);
	/** Null if the pack does not want models. */
	private final @Nullable RayEntities models;
	private boolean hadModels;
	/** The top level structure has to be built in this frame. */
	private boolean topChanged;
	private int instanceCount;

	/** The top level structure, with room for {@code room} instances, and what the GPU builds it from. */
	private record Top(int room, RayMemory.Buffer buffer, long structure, RayMemory.Buffer instances) {}

	/** Another one after it had to grow. */
	private Top top;
	private ByteBuffer instanceData;
	private ByteBuffer tableData;
	/** Shared by everything built in a frame; the next frame's work waits for it. */
	private final RayMemory.Growing source, positions, scratch;
	/** Where what moves is in this frame, and the counters for sorting it out of a mesh. */
	private final RayMemory.Growing moved, counters;

	private final List<Batch> batches = new ArrayList<>();
	private final ArrayDeque<Long> freePools = new ArrayDeque<>();
	private final Long2ReferenceOpenHashMap<Section> sections = new Long2ReferenceOpenHashMap<>();
	private WeakReference<ClientLevel> level = new WeakReference<>(null);
	private boolean started;
	/** There is, or may be, something to build. */
	private boolean pending;
	private boolean sceneChanged = true;
	private int cameraX, cameraY, cameraZ;
	private int originX, originY, originZ;
	/** The most the sections may take together: the pack's images and the game need the rest. */
	private final long memoryLimit;
	/** The same for now: less after the GPU had no memory left, until {@link #retryAt}. */
	private long limit;
	private long retryAt;
	/** What was let go of when there was no memory left is not free yet: the GPU may still read it. */
	private boolean waiting;
	/** The mesh of a section cannot be read yet: it is asked for again in the next frame. */
	private boolean unread;
	/** There is no room for what is missing, unless something changes. */
	private boolean full;
	private boolean reportedFull;
	/** The sections in the scene, the nearest first; made when a frame needs it. */
	private @Nullable List<Section> byDistance;
	private long quads;
	private long bytes;
	private int built;
	/** Of the sections in the scene: one or two each. */
	private int structures;
	/** How far from the camera nothing is missing, in blocks, and what the shaders were last told. */
	private int complete;
	private int toldComplete = -1;

	RayScene(VulkanDevice device, RayVolume volume, long table, List<Runnable> destroyers) throws PackError {
		this.vk = device.vkDevice();
		this.volume = volume;
		this.table = table;
		this.memory = new RayMemory(device);
		destroyers.add(this.memory::destroy);
		this.memoryLimit = this.memory.videoMemory() / 4;
		this.limit = this.memoryLimit;
		this.source = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
		this.positions = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | BUILD_INPUT);
		this.moved = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | BUILD_INPUT);
		this.counters = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
		this.scratch = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var structures = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
			vkGetPhysicalDeviceProperties2(this.vk.getPhysicalDevice(), VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(structures));
			this.scratchAlignment = Math.max(1, structures.minAccelerationStructureScratchOffsetAlignment());

			destroyers.add(() -> {
				this.scratch.free();
				if (this.top != null) {
					destroy(this.top);
				}
				MemoryUtil.memFree(this.instanceData);
				MemoryUtil.memFree(this.tableData);
			});
			if (!growTop(Math.min(FIRST_ROOM, volume.meshes()))) {
				throw new PackError("pack.json", "not enough video memory for ray tracing: turn it off in the pack's settings");
			}

			this.pipelineLayout = Descriptors.pipelineLayout(this.vk, destroyers, VK_SHADER_STAGE_COMPUTE_BIT, RayShaders.PUSH_BYTES);
			this.pipeline = pipeline("<lumaris:rays.comp>", RayShaders.convert(this.meshes.reader()), destroyers);
			RayVolume.Moving moving = volume.moving();
			this.splitPipeline = moving != null ? pipeline("<lumaris:rays_split.comp>", RayShaders.split(this.meshes.reader(), moving.blocks()), destroyers) : 0L;
			this.countPipeline = moving != null ? pipeline("<lumaris:rays_count.comp>", RayShaders.count(this.meshes.reader(), moving.blocks()), destroyers) : 0L;
		}
		this.models = volume.entities() > 0 ? new RayEntities(this, this.memory, this.vk, this.pipelineLayout, destroyers) : null;
		destroyers.add(() -> {
			this.meshes.stop();
			clear();
			this.batches.forEach(batch -> vkDestroyQueryPool(this.vk, batch.pool, null));
			this.freePools.forEach(pool -> vkDestroyQueryPool(this.vk, pool, null));
			this.source.free();
			this.positions.free();
			this.moved.free();
			this.counters.free();
			this.countings.forEach(this::free);
		});
	}

	private long pipeline(String name, String source, List<Runnable> destroyers) throws PackError {
		long pipeline = Pipelines.compute(this.vk, name, source, this.pipelineLayout);
		destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null));
		return pipeline;
	}

	/** What says where the blocks that move are. */
	void mover(RayMover mover) {
		this.mover = mover;
	}

	private void free(Counting counting) {
		this.memory.free(counting.counters);
		this.memory.free(counting.result);
	}

	/** A top level structure with room for {@code room} instances in place of the one there is. False if there is no memory for it. */
	private boolean growTop(int room) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(this.vk, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
				topInfo(VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack), stack).get(0), stack.ints(room), sizes);
			if (!this.scratch.fit(sizes.buildScratchSize() + this.scratchAlignment)) {
				return false;
			}
			RayMemory.Buffer instances = this.memory.create((long) room * INSTANCE_BYTES, BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
			RayMemory.Buffer buffer = instances != null ? this.memory.create(sizes.accelerationStructureSize(), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR) : null;
			if (buffer == null) {
				if (instances != null) {
					this.memory.free(instances);
				}
				return false;
			}
			Top old = this.top;
			this.top = new Top(room, buffer, structure(buffer, 0L, sizes.accelerationStructureSize(), VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR), instances);
			if (old != null) {
				this.memory.later(() -> destroy(old));
			}
			this.instanceData = MemoryUtil.memRealloc(this.instanceData, room * INSTANCE_BYTES);
			this.tableData = MemoryUtil.memRealloc(this.tableData, RayVolume.HEADER_BYTES + room * RayVolume.ENTRY_BYTES);
			return true;
		}
	}

	private void destroy(Top top) {
		vkDestroyAccelerationStructureKHR(this.vk, top.structure(), null);
		this.memory.free(top.buffer());
		this.memory.free(top.instances());
	}

	/** The top level structure: another one after an update in which the scene has outgrown it. */
	long handle() {
		return this.top.structure();
	}

	/** For tests: sections in the scene, their quads and their bytes on the GPU, how far from the camera nothing is missing, quads of models, quads that move. */
	public record Stats(int sections, long quads, long bytes, int complete, boolean pending, int models, long moving) {}

	Stats stats() {
		return new Stats(this.built, this.quads, this.bytes, this.complete, this.pending || !this.countings.isEmpty(), this.models != null ? this.models.count() : 0,
			this.sections.values().stream().mapToLong(s -> s.mesh != null ? s.mesh.moving() : 0).sum());
	}

	int scratchAlignment() {
		return this.scratchAlignment;
	}

	/** Image views of the textures of this frame's models, by their number in the shaders. */
	List<Long> modelTextures() {
		return this.models != null ? this.models.textures() : List.of();
	}

	/** Runs {@code action} when the GPU is done with everything recorded so far. */
	void later(Runnable action) {
		this.memory.later(action);
	}

	static GpuTextureView atlas() {
		return Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
	}

	static long atlasView() {
		return VkBridge.vkView(atlas());
	}

	/** The game shows no world: lets go of the sections of the last one. */
	void leaveWorld() {
		if (this.started) {
			this.started = false;
			this.meshes.stop();
			clear();
		}
	}

	/** Between two full barriers: brings the scene up to date with the chunk meshes, the camera and the frame's models. {@link #build} follows. */
	void update(VkCommandBuffer cmd, FrameData frame, List<Draw> models, List<Draw> self) {
		this.byDistance = null;
		ClientLevel now = Minecraft.getInstance().level;
		if (this.meshes.lost() | !this.started | this.level.get() != now) {
			this.started = true;
			this.level = new WeakReference<>(now);
			clear();
			this.meshes.start();
		}
		this.meshes.changes(place -> {
			Section section = this.sections.get(place);
			if (!this.meshes.has(place)) {
				if (section != null) {
					release(section);
					this.sections.remove(place);
				}
				return;
			}
			if (section == null) {
				this.sections.put(place, new Section(place));
			} else {
				section.changed = true;
				section.version++;
				section.moving = null;
			}
			this.pending = true;
			this.full = false;
		});
		if (this.limit < this.memoryLimit && System.nanoTime() - this.retryAt >= 0L) {
			this.limit = this.memoryLimit;
			this.full = false;
		}
		while (!this.countings.isEmpty() && this.countings.getFirst().ready) {
			counted(this.countings.removeFirst());
		}
		while (!this.waiting && !this.batches.isEmpty() && this.batches.getFirst().ready && shrink(cmd, this.batches.getFirst())) {
			this.batches.removeFirst();
		}
		int x = frame.cameraBlock.x, y = frame.cameraBlock.y, z = frame.cameraBlock.z;
		boolean moved = x >> 4 != this.cameraX >> 4 || y >> 4 != this.cameraY >> 4 || z >> 4 != this.cameraZ >> 4;
		boolean choosing = !this.waiting && (moved || this.pending && !this.full);
		if (choosing) {
			this.full = false;
			this.cameraX = x;
			this.cameraY = y;
			this.cameraZ = z;
			List<Build> builds = choose(cmd);
			if (!builds.isEmpty()) {
				build(cmd, builds);
			}
		}
		boolean anyModels = false;
		if (this.models != null) {
			if (!this.models.update(cmd, models, self)) {
				outOfMemory();
			}
			anyModels = this.models.count() > 0;
		}
		if (this.volume.models() + this.structures > this.top.room() && !growTop(Math.min(2 * this.top.room(), this.volume.meshes()))) {
			outOfMemory();
			this.byDistance = null;
			boolean more = true;
			while (more && this.volume.models() + this.structures > this.top.room()) {
				more = releaseFurthest(-1.0);
			}
		}
		if (choosing || this.sceneChanged) {
			this.complete = complete();
		}
		boolean all = this.sceneChanged || Math.max(Math.abs(x - this.originX), Math.max(Math.abs(y - this.originY), Math.abs(z - this.originZ))) > FAR;
		if (all) {
			writeSections(cmd, x & ~15, y & ~15, z & ~15);
			this.sceneChanged = false;
		} else if (this.complete != this.toldComplete) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBridge.updateBuffer(cmd, this.table, 12L, stack.malloc(4).putInt(0, this.complete));
			}
		}
		this.toldComplete = this.complete;
		this.topChanged = all || anyModels || this.hadModels;
		if (this.topChanged && this.models != null) {
			writeModels(cmd, frame);
		}
		this.hadModels = anyModels;
	}

	/** After {@link #update}, between two full barriers, with this frame's uniforms on the GPU. {@code sets}: of the mover's pipeline layout, from 0 on. */
	void build(VkCommandBuffer cmd, FrameData frame, long[] sets) {
		if (move(cmd, frame, sets) | this.topChanged) {
			buildTop(cmd);
		}
	}

	/** Has the blocks near the camera that move go to their places. False if there are none. */
	private boolean move(VkCommandBuffer cmd, FrameData frame, long[] sets) {
		if (this.mover == null) {
			return false;
		}
		int reach = this.volume.moving().distance();
		List<Section> sections = new ArrayList<>();
		long positions = 0L, scratch = 0L;
		for (Section s : this.sections.values()) {
			if (s.mesh == null || s.mesh.moving() == 0) {
				continue;
			}
			// blocks may reach a little out of their section
			boolean near = away(s.x, frame.cameraX) + away(s.y, frame.cameraY) + away(s.z, frame.cameraZ) < (reach + 2.0) * (reach + 2.0);
			if (near || s.displaced) {
				s.displaced = near;
				sections.add(s);
				positions += (long) s.mesh.moving() * RayShaders.POSITION_BYTES;
				scratch += align(s.mesh.updateScratch(), this.scratchAlignment);
			}
		}
		if (sections.isEmpty()) {
			return false;
		}
		if (!this.moved.fit(positions) || !this.scratch.fit(scratch + this.scratchAlignment)) {
			outOfMemory();
			return true;
		}
		// what is kept of them may have been copied a moment ago
		VkBridge.fullBarrier(cmd);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			this.mover.begin(cmd, stack, sets, reach);
			long to = this.moved.address();
			for (Section s : sections) {
				this.mover.move(cmd, s.mesh.quads(MOVING_RUN), s.mesh.rest(), to, s.mesh.moving(), s.x * 16 - frame.cameraBlock.x, s.y * 16 - frame.cameraBlock.y,
					s.z * 16 - frame.cameraBlock.z);
				to += (long) s.mesh.moving() * RayShaders.POSITION_BYTES;
			}
			this.mover.end(cmd);
		}
		VkBridge.fullBarrier(cmd);
		long vertices = this.moved.address(), free = align(this.scratch.address(), this.scratchAlignment);
		for (int from = 0; from < sections.size(); from += MOVES_PER_COMMAND) {
			List<Section> some = sections.subList(from, Math.min(from + MOVES_PER_COMMAND, sections.size()));
			this.structs.push();
			try {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(some.size(), this.structs);
				PointerBuffer ranges = this.structs.mallocPointer(some.size());
				for (int i = 0; i < some.size(); i++) {
					Mesh mesh = some.get(i).mesh;
					ranges.put(i, describe(infos.get(i), MOVING, mesh.runs(), vertices));
					infos.get(i).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR).srcAccelerationStructure(mesh.structures()[MOVING])
						.dstAccelerationStructure(mesh.structures()[MOVING]).scratchData().deviceAddress(free);
					vertices += (long) mesh.moving() * RayShaders.POSITION_BYTES;
					free += align(mesh.updateScratch(), this.scratchAlignment);
				}
				vkCmdBuildAccelerationStructuresKHR(cmd, infos, ranges);
			} finally {
				this.structs.pop();
			}
		}
		return true;
	}

	/** Square of the blocks between the camera and a section, along one axis. */
	private static double away(int section, double camera) {
		double away = Math.max(0.0, Math.max(section * 16 - camera, camera - (section * 16 + 16)));
		return away * away;
	}

	/** What a structure is made of; {@code vertices}: address of its first position. The result says how many triangles there are, for each geometry. */
	private VkAccelerationStructureBuildRangeInfoKHR.Buffer describe(VkAccelerationStructureBuildGeometryInfoKHR info, int part, int[] runs, long vertices) {
		int parts = 0;
		for (int run : PARTS[part]) {
			parts += runs[run] > 0 ? 1 : 0;
		}
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(parts, this.structs);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(parts, this.structs);
		int g = 0;
		for (int i = 0; i < PARTS[part].length; i++) {
			int quads = runs[PARTS[part][i]];
			if (quads == 0) {
				continue;
			}
			// solid blocks have no holes to look at the texture for
			geometries.get(g).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
				.flags(PARTS[part].length == 2 && i == 0 ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
			geometries.get(g).geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12)
				.maxVertex(quads * 6 - 1).indexType(VK_INDEX_TYPE_NONE_KHR).vertexData().deviceAddress(vertices);
			range.get(g).primitiveCount(quads * 2);
			vertices += (long) quads * RayShaders.POSITION_BYTES;
			g++;
		}
		info.sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
				| VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR | (part == MOVING ? VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR : 0))
			.geometryCount(parts).pGeometries(geometries);
		return range;
	}

	/** Has the GPU count the quads that move in these sections, which are built when it is done. */
	private void count(VkCommandBuffer cmd, List<Build> builds) {
		Counting counting = new Counting();
		int bytes = builds.size() * 2 * Integer.BYTES;
		long source = 0L;
		for (Build b : builds) {
			for (int l = 0; l < 2; l++) {
				b.source[l] = source;
				source += align(b.bytes[l], 16);
			}
		}
		counting.counters = this.source.fit(source) ? this.memory.create(bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT) : null;
		if (counting.counters == null) {
			outOfMemory();
			return;
		}
		counting.result = this.memory.readback(bytes);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkCmdFillBuffer(cmd, counting.counters.handle(), 0L, bytes, 0);
			copy(cmd, stack, builds, 2);
			VkBridge.fullBarrier(cmd);
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.countPipeline);
			ByteBuffer args = args(stack);
			for (int i = 0; i < builds.size(); i++) {
				Build b = builds.get(i);
				for (int l = 0; l < 2; l++) {
					if (b.count[l] > 0) {
						args.putLong(0, this.source.address() + b.source[l]).putLong(72, counting.counters.address() + (2L * i + l) * Integer.BYTES);
						dispatch(cmd, args, b, l);
					}
				}
				b.section.counting = true;
				counting.sections.add(b.section);
				counting.versions.add(b.section.version);
			}
			// the next frame's meshes and what is built in this one use the same buffers
			VkBridge.fullBarrier(cmd);
			vkCmdCopyBuffer(cmd, counting.counters.handle(), counting.result.handle(), VkBufferCopy.calloc(1, stack).size(bytes));
			vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
				.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
		}
		this.countings.add(counting);
		this.memory.later(() -> counting.ready = true);
	}

	private void counted(Counting counting) {
		IntBuffer counts = this.memory.read(counting.result);
		for (int i = 0; i < counting.sections.size(); i++) {
			Section s = counting.sections.get(i);
			s.counting = false;
			s.again = s.version != counting.versions.get(i);
			s.moving = s.again ? new int[2] : new int[] {counts.get(2 * i), counts.get(2 * i + 1)};
		}
		free(counting);
		this.pending = true;
	}

	private int complete() {
		double nearest = this.volume.distance();
		for (Section s : this.sections.values()) {
			if (s.mesh == null && !s.later) {
				nearest = Math.min(nearest, away(s));
			}
		}
		return (int) nearest;
	}

	/** Blocks between a section and the one the camera is in: what is chosen by this holds until the camera is in another one. */
	private double away(Section s) {
		int dx = Math.max(0, Math.abs(s.x - (this.cameraX >> 4)) - 1), dy = Math.max(0, Math.abs(s.y - (this.cameraY >> 4)) - 1),
			dz = Math.max(0, Math.abs(s.z - (this.cameraZ >> 4)) - 1);
		return 16.0 * Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Lets go of sections that are too far away and picks those to build now: first the changed ones in the scene, then the nearest. */
	private List<Build> choose(VkCommandBuffer cmd) {
		PriorityQueue<Section> last = new PriorityQueue<>(SECTIONS_PER_FRAME + 1, Comparator.comparingDouble((Section s) -> s.order).reversed());
		this.pending = false;
		this.unread = false;
		for (Section s : this.sections.values()) {
			double away = away(s);
			if (s.mesh != null && away >= this.volume.distance() + KEEP) {
				release(s);
			}
			double dx = s.x * 16 + 8 - this.cameraX, dy = s.y * 16 + 8 - this.cameraY, dz = s.z * 16 + 8 - this.cameraZ;
			s.distance = dx * dx + dy * dy + dz * dz;
			if ((s.changed || s.mesh == null) && !s.counting && away < this.volume.distance()) {
				s.order = s.mesh != null ? s.distance : s.distance + NEW;
				last.add(s);
				if (last.size() > SECTIONS_PER_FRAME) {
					last.poll();
					this.pending = true;
				}
			}
		}
		List<Section> chosen = new ArrayList<>(last);
		chosen.sort(Comparator.comparingDouble(s -> s.order));
		List<Build> builds = new ArrayList<>();
		List<Build> uncounted = new ArrayList<>();
		int quads = 0;
		for (Section s : chosen) {
			if (quads >= QUADS_PER_FRAME) {
				this.pending = true;
				break;
			}
			Build build = new Build(s);
			s.later = false;
			switch (this.meshes.find(SectionPos.asLong(s.x, s.y, s.z), build)) {
				case LATER -> {
					s.later = true;
					this.unread = true;
					this.pending = true;
				}
				case EMPTY -> {
					release(s);
					this.sections.remove(SectionPos.asLong(s.x, s.y, s.z));
				}
				case FOUND -> {
					quads += build.total();
					if (this.mover != null && s.moving == null && build.count[0] + build.count[1] > 0) {
						uncounted.add(build);
					} else {
						build.split(s.moving);
						builds.add(build);
					}
				}
			}
		}
		if (!uncounted.isEmpty()) {
			count(cmd, uncounted);
		}
		return builds;
	}

	private void put(Section section, Mesh mesh) {
		section.mesh = mesh;
		this.sceneChanged = true;
		this.built++;
		this.structures += mesh.used();
		this.quads += mesh.count();
		this.bytes += mesh.buffer().size();
	}

	private void release(Section section) {
		Mesh mesh = section.mesh;
		if (mesh != null) {
			section.mesh = null;
			this.sceneChanged = true;
			this.full = false;
			this.built--;
			this.structures -= mesh.used();
			this.quads -= mesh.count();
			this.bytes -= mesh.buffer().size();
			this.memory.later(() -> destroy(mesh));
		}
	}

	private void destroy(Mesh mesh) {
		for (long structure : mesh.structures()) {
			if (structure != 0L) {
				vkDestroyAccelerationStructureKHR(this.vk, structure, null);
			}
		}
		this.memory.free(mesh.buffer());
	}

	/** Lets go of the section furthest away, if it is further than {@code beyond}. */
	private boolean releaseFurthest(double beyond) {
		if (this.byDistance == null) {
			this.byDistance = new ArrayList<>(this.built);
			for (Section s : this.sections.values()) {
				if (s.mesh != null) {
					this.byDistance.add(s);
				}
			}
			this.byDistance.sort(Comparator.comparingDouble(s -> s.distance));
		}
		while (!this.byDistance.isEmpty() && this.byDistance.getLast().mesh == null) {
			this.byDistance.removeLast();
		}
		if (this.byDistance.isEmpty() || this.byDistance.getLast().distance <= beyond) {
			return false;
		}
		release(this.byDistance.removeLast());
		return true;
	}

	/** Has sections further away than {@code beyond} make way for {@code more} bytes and as many structures. False if that is not enough. */
	private boolean makeRoom(long more, int structures, double beyond) {
		while (this.bytes + more > this.limit || this.volume.models() + this.structures + structures > this.volume.meshes()) {
			if (!releaseFurthest(beyond)) {
				return false;
			}
		}
		return true;
	}

	/** The GPU has no memory left. The scene makes do with less for a while: what is let go of now is there for the frames after this. */
	private void outOfMemory() {
		if (this.waiting) {
			return;
		}
		this.limit = Math.max(this.bytes / 2, this.bytes - RayMemory.BLOCK);
		this.retryAt = System.nanoTime() + RETRY_NANOS;
		this.byDistance = null;
		makeRoom(0L, 0, -1.0);
		this.pending = true;
		this.full = false;
		this.waiting = true;
		this.memory.later(() -> this.waiting = false);
		reportFull();
	}

	private void reportFull() {
		if (!this.reportedFull) {
			this.reportedFull = true;
			LumarisClient.LOGGER.warn("[Lumaris] The ray tracing scene has all the video memory it may take ({} sections, {} MB): rays do not see what is further away. "
				+ "A smaller distance of world_rays in the pack, if it has an option for that, needs less.", this.built, this.bytes >> 20);
		}
	}

	private void clear() {
		this.sections.values().forEach(this::release);
		this.sections.clear();
		this.sceneChanged = true;
	}

	static long align(long value, long to) {
		return (value + to - 1) / to * to;
	}

	/** {@code sizes}: of the structures, 0 for none. */
	private static long meshBytes(long[] sizes, int[] runs) {
		return quadsAt(sizes) + (long) first(runs, RUNS) * RayShaders.QUAD_BYTES + (long) (runs[MOVING_RUN] + runs[MOVING_RUN + 1]) * RayShaders.REST_BYTES;
	}

	private static long quadsAt(long[] sizes) {
		long at = 0L;
		for (long size : sizes) {
			at = align(at + size, 256);
		}
		return at;
	}

	/** Room for structures of these sizes (0: none) and for the quads. Null if there is no memory left. */
	private @Nullable Mesh room(long[] sizes, int[] runs, long updateScratch) {
		RayMemory.Buffer buffer = this.memory.create(meshBytes(sizes, runs), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
			| VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
		if (buffer == null) {
			return null;
		}
		long[] structures = new long[PARTS.length], addresses = new long[PARTS.length];
		long at = 0L;
		for (int part = 0; part < PARTS.length; part++) {
			if (sizes[part] > 0L) {
				structures[part] = structure(buffer, at, sizes[part], VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);
				addresses[part] = address(structures[part]);
			}
			at = align(at + sizes[part], 256);
		}
		return new Mesh(buffer, structures, addresses, at, runs, updateScratch);
	}

	/** Has the GPU write down how much room the structures of these builds take. */
	private void measure(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds, int structures) {
		Batch batch = new Batch();
		LongBuffer handles = stack.mallocLong(structures);
		for (Build b : builds) {
			batch.sections.add(b.section);
			batch.meshes.add(b.mesh);
			for (long structure : b.mesh.structures()) {
				if (structure != 0L) {
					handles.put(structure);
				}
			}
		}
		if (this.freePools.isEmpty()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateQueryPool(this.vk, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
				.queryType(VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR).queryCount(PARTS.length * SECTIONS_PER_FRAME), null, out), "vkCreateQueryPool");
			batch.pool = out.get(0);
		} else {
			batch.pool = this.freePools.pop();
		}
		vkCmdResetQueryPool(cmd, batch.pool, 0, structures);
		vkCmdWriteAccelerationStructuresPropertiesKHR(cmd, handles.flip(), VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR, batch.pool, 0);
		this.batches.add(batch);
		this.memory.later(() -> batch.ready = true);
	}

	/** False if there is no memory for it: the batch has to come again. */
	private boolean shrink(VkCommandBuffer cmd, Batch batch) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer sizes = stack.mallocLong(PARTS.length * SECTIONS_PER_FRAME);
			int count = 0;
			for (Mesh mesh : batch.meshes) {
				count += mesh.used();
			}
			int result = vkGetQueryPoolResults(this.vk, batch.pool, 0, count, sizes, Long.BYTES, VK_QUERY_RESULT_64_BIT);
			if (result != VK_SUCCESS) {
				this.freePools.push(batch.pool);
				return true;
			}
			VkCopyAccelerationStructureInfoKHR copy = VkCopyAccelerationStructureInfoKHR.calloc(stack).sType$Default().mode(VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);
			VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
			int at = 0;
			for (int i = 0; i < batch.meshes.size(); i++) {
				Mesh large = batch.meshes.get(i);
				Section section = batch.sections.get(i);
				long[] needed = new long[PARTS.length];
				for (int part = 0; part < PARTS.length; part++) {
					needed[part] = large.structures()[part] != 0L ? sizes.get(at++) : 0L;
				}
				if (section.mesh != large || section.changed) {
					continue;
				}
				Mesh small = room(needed, large.runs(), large.updateScratch());
				if (small == null) {
					outOfMemory();
					return false;
				}
				for (int part = 0; part < PARTS.length; part++) {
					if (needed[part] != 0L) {
						vkCmdCopyAccelerationStructureKHR(cmd, copy.src(large.structures()[part]).dst(small.structures()[part]));
					}
				}
				region.srcOffset(large.quadsAt()).dstOffset(small.quadsAt()).size((long) large.count() * RayShaders.QUAD_BYTES + (long) large.moving() * RayShaders.REST_BYTES);
				vkCmdCopyBuffer(cmd, large.buffer().handle(), small.buffer().handle(), region);
				release(section);
				put(section, small);
			}
		}
		this.freePools.push(batch.pool);
		return true;
	}

	private void build(VkCommandBuffer cmd, List<Build> builds) {
		this.structs.push();
		try {
			MemoryStack stack = this.structs;
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(PARTS.length * builds.size(), stack);
			PointerBuffer ranges = stack.callocPointer(PARTS.length * builds.size());
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long source = 0L, positions = 0L, scratch = 0L;
			int structures = 0;
			int counters = 0;
			for (Build b : builds) {
				for (int part = 0; part < PARTS.length; part++) {
					if (first(b.runs, PARTS[part][0]) == first(b.runs, PARTS[part][0] + PARTS[part].length)) {
						continue;
					}
					VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(structures);
					VkAccelerationStructureBuildRangeInfoKHR.Buffer range = describe(info, part, b.runs, 0L);
					info.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR);
					IntBuffer most = stack.mallocInt(range.remaining());
					for (int g = 0; g < range.remaining(); g++) {
						most.put(g, range.get(g).primitiveCount());
					}
					vkGetAccelerationStructureBuildSizesKHR(this.vk, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, most, sizes);
					b.size[part] = sizes.accelerationStructureSize();
					b.scratch[part] = scratch;
					if (part == MOVING) {
						b.updateScratch = sizes.updateScratchSize();
					}
					scratch += align(sizes.buildScratchSize(), this.scratchAlignment);
					ranges.put(structures, range);
					structures++;
				}
				b.positions = positions;
				positions += (long) b.total() * RayShaders.POSITION_BYTES;
				if (b.moves()) {
					b.counters = counters;
					counters += 4;
				}
				for (int l = 0; l < SectionMeshes.LAYERS; l++) {
					b.source[l] = source;
					source += align(b.bytes[l], 16);
				}
			}
			if (!this.source.fit(source) || !this.positions.fit(positions) || !this.scratch.fit(scratch + this.scratchAlignment)
				|| counters > 0 && !this.counters.fit((long) counters * Integer.BYTES)) {
				outOfMemory();
				return;
			}
			int fitting = fit(builds);
			if (fitting == 0) {
				return;
			}
			builds = builds.subList(0, fitting);

			copy(cmd, stack, builds, SectionMeshes.LAYERS);
			if (counters > 0) {
				vkCmdFillBuffer(cmd, this.counters.handle(), 0L, (long) counters * Integer.BYTES, 0);
				// a place that nothing is written to holds no triangle
				vkCmdFillBuffer(cmd, this.positions.handle(), 0L, positions, 0);
			}
			VkBridge.fullBarrier(cmd);
			convert(cmd, stack, builds);
			VkBridge.fullBarrier(cmd);
			long scratchStart = align(this.scratch.address(), this.scratchAlignment);
			int at = 0;
			for (Build b : builds) {
				for (int part = 0; part < PARTS.length; part++) {
					if (b.mesh.structures()[part] == 0L) {
						continue;
					}
					VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(at++);
					info.dstAccelerationStructure(b.mesh.structures()[part]).scratchData().deviceAddress(scratchStart + b.scratch[part]);
					long vertices = this.positions.address() + b.positions + (long) b.mesh.first(PARTS[part][0]) * RayShaders.POSITION_BYTES;
					for (VkAccelerationStructureGeometryKHR geometry : info.pGeometries()) {
						geometry.geometry().triangles().vertexData().deviceAddress(vertices);
						vertices += (geometry.geometry().triangles().maxVertex() + 1L) * 12L;
					}
				}
			}
			infos.limit(at);
			ranges.limit(at);
			vkCmdBuildAccelerationStructuresKHR(cmd, infos, ranges);
			VkBridge.fullBarrier(cmd);
			measure(cmd, stack, builds, at);
		} finally {
			this.structs.pop();
		}
	}

	/** Puts as many of these into the scene as there is room for, and says how many. A section keeps what it has until there is something new. */
	private int fit(List<Build> builds) {
		for (int i = 0; i < builds.size(); i++) {
			Build b = builds.get(i);
			Section s = b.section;
			long more = meshBytes(b.size, b.runs) - (s.mesh != null ? s.mesh.buffer().size() : 0L);
			if (!makeRoom(more, (int) Arrays.stream(b.size).filter(size -> size > 0L).count(), s.distance)) {
				// nothing in the scene is further away. The next ones do not fit either, unless this one was there before: those come first
				release(s);
				this.full = s.order >= NEW && !this.unread;
				this.pending = true;
				reportFull();
				return i;
			}
			Mesh mesh = room(b.size, b.runs, b.updateScratch);
			if (mesh == null) {
				outOfMemory();
				return i;
			}
			release(s);
			put(s, mesh);
			s.changed = s.again;
			if (s.again) {
				s.again = false;
				s.moving = null;
				this.pending = true;
			}
			b.mesh = mesh;
		}
		return builds.size();
	}

	private void copy(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds, int layers) {
		VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
		for (Build b : builds) {
			for (int l = 0; l < layers; l++) {
				if (b.count[l] > 0) {
					region.srcOffset(b.from[l]).dstOffset(b.source[l]).size(b.bytes[l]);
					vkCmdCopyBuffer(cmd, b.buffer[l], this.source.handle(), region);
				}
			}
		}
	}

	/** {@link RayShaders#PUSH_BYTES} with what is the same for all meshes. */
	private static ByteBuffer args(MemoryStack stack) {
		GpuTextureView atlas = atlas();
		return stack.calloc(8, RayShaders.PUSH_BYTES).putInt(32, atlas.getWidth(0)).putInt(36, atlas.getHeight(0));
	}

	/** One of the shaders over a layer. */
	private void dispatch(VkCommandBuffer cmd, ByteBuffer args, Build b, int layer) {
		args.putInt(24, (int) (b.baked[layer] / 4)).putInt(28, b.count[layer]);
		vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, args);
		vkCmdDispatch(cmd, (b.count[layer] + RayShaders.GROUP - 1) / RayShaders.GROUP, 1, 1);
	}

	private void convert(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds) {
		ByteBuffer args = args(stack);
		long bound = 0L;
		for (Build b : builds) {
			for (int l = 0; l < SectionMeshes.LAYERS; l++) {
				if (b.count[l] == 0) {
					continue;
				}
				int run = l < 2 ? l : RUNS - 1;
				int moving = l < 2 ? b.runs[MOVING_RUN + l] : 0;
				long positions = this.positions.address() + b.positions;
				args.putLong(0, this.source.address() + b.source[l]);
				args.putLong(8, positions + (long) b.mesh.first(run) * RayShaders.POSITION_BYTES).putLong(16, b.mesh.quads(run));
				if (moving > 0) {
					int first = b.mesh.first(MOVING_RUN + l);
					args.putInt(40, moving).putLong(48, positions + (long) first * RayShaders.POSITION_BYTES).putLong(56, b.mesh.quads(MOVING_RUN + l));
					args.putLong(64, b.mesh.rest() + (long) (first - b.mesh.first(MOVING_RUN)) * RayShaders.REST_BYTES);
					args.putLong(72, this.counters.address() + (b.counters + 2L * l) * Integer.BYTES);
				}
				long pipeline = moving > 0 ? this.splitPipeline : this.pipeline;
				if (pipeline != bound) {
					vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
					bound = pipeline;
				}
				dispatch(cmd, args, b, l);
			}
		}
	}

	private void writeSections(VkCommandBuffer cmd, int x, int y, int z) {
		this.originX = x;
		this.originY = y;
		this.originZ = z;
		this.instanceData.clear();
		this.tableData.clear();
		this.tableData.putInt(x).putInt(y).putInt(z).putInt(this.complete);
		this.tableData.putFloat(TerrainRenderPipelineVariant.CUTOUT.alphaCutoutThreshold()).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F);
		int first = this.volume.models();
		int count = first;
		for (Section s : this.sections.values()) {
			Mesh mesh = s.mesh;
			if (mesh == null) {
				continue;
			}
			for (int part = 0; part < PARTS.length; part++) {
				if (mesh.structures()[part] != 0L) {
					int kind = PARTS[part].length == 2 ? KIND_TERRAIN : KIND_TRANSLUCENT;
					instance(this.instanceData, s, count++, kind, mesh.addresses()[part]);
					this.tableData.putLong(mesh.quads(PARTS[part][0])).putInt(kind == KIND_TERRAIN ? mesh.runs()[PARTS[part][0]] : 0).putInt(kind);
				}
			}
		}
		VkBridge.updateBuffer(cmd, this.table, 0L, this.tableData.limit(RayVolume.HEADER_BYTES).position(0));
		if (count > first) {
			VkBridge.updateBuffer(cmd, this.table, RayVolume.HEADER_BYTES + (long) first * RayVolume.ENTRY_BYTES,
				this.tableData.limit(RayVolume.HEADER_BYTES + (count - first) * RayVolume.ENTRY_BYTES).position(RayVolume.HEADER_BYTES));
			VkBridge.updateBuffer(cmd, this.top.instances().handle(), (long) first * INSTANCE_BYTES, this.instanceData.flip());
		}
		this.instanceCount = count;
	}

	/** The models' instances and entries come first, so that they can change alone. One without anything in it is skipped by rays. */
	private void writeModels(VkCommandBuffer cmd, FrameData frame) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer instances = stack.malloc(16, KIND_MODELS.length * INSTANCE_BYTES), entries = stack.malloc(16, KIND_MODELS.length * RayVolume.ENTRY_BYTES);
			for (int i = 0; i < KIND_MODELS.length; i++) {
				instance(instances, (float) (frame.cameraX - this.originX), (float) (frame.cameraY - this.originY), (float) (frame.cameraZ - this.originZ), i,
					KIND_MODELS[i], this.models.address(i));
				entries.putLong(this.models.quads(i)).putInt(this.models.solid(i)).putInt(KIND_MODELS[i]);
			}
			VkBridge.updateBuffer(cmd, this.top.instances().handle(), 0L, instances.flip());
			VkBridge.updateBuffer(cmd, this.table, RayVolume.HEADER_BYTES, entries.flip());
		}
	}

	private void buildTop(VkCommandBuffer cmd) {
		VkBridge.fullBarrier(cmd);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer info = topInfo(VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack), stack);
			info.get(0).pGeometries().get(0).geometry().instances().data().deviceAddress(this.top.instances().address());
			info.get(0).dstAccelerationStructure(this.top.structure()).scratchData().deviceAddress(align(this.scratch.address(), this.scratchAlignment));
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(this.instanceCount);
			vkCmdBuildAccelerationStructuresKHR(cmd, info, stack.pointers(range));
		}
	}

	private void instance(ByteBuffer out, Section s, int index, int kind, long structure) {
		instance(out, s.x * 16 - this.originX, s.y * 16 - this.originY, s.z * 16 - this.originZ, index, kind, structure);
	}

	/** VkAccelerationStructureInstanceKHR: moved, never turned. */
	private static void instance(ByteBuffer out, float x, float y, float z, int index, int kind, long structure) {
		out.putFloat(1.0F).putFloat(0.0F).putFloat(0.0F).putFloat(x)
			.putFloat(0.0F).putFloat(1.0F).putFloat(0.0F).putFloat(y)
			.putFloat(0.0F).putFloat(0.0F).putFloat(1.0F).putFloat(z)
			.putInt(index | kind << 24).putInt(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR << 24).putLong(structure);
	}

	private static VkAccelerationStructureBuildGeometryInfoKHR.Buffer topInfo(VkAccelerationStructureBuildGeometryInfoKHR.Buffer info, MemoryStack stack) {
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack);
		geometry.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geometry.get(0).geometry().instances().sType$Default();
		info.get(0).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
			.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).geometryCount(1).pGeometries(geometry);
		return info;
	}

	long structure(RayMemory.Buffer buffer, long offset, long size, int type) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateAccelerationStructureKHR(this.vk, VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default().buffer(buffer.handle())
				.offset(offset).size(size).type(type), null, out), "vkCreateAccelerationStructureKHR");
			return out.get(0);
		}
	}

	long address(long structure) {
		if (structure == 0L) {
			return 0L;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			return vkGetAccelerationStructureDeviceAddressKHR(this.vk,
				VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default().accelerationStructure(structure));
		}
	}
}
