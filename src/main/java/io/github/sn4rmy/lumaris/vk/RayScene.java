package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.entity.EntityCapture.Draw;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.RayShaders;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.terrain.SectionMeshes;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
 * ({@link RayEntities}), which move all the time.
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
	private static final int BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

	private static final class Section {
		final int x, y, z;
		/** The mesh is another one than what is in the scene. */
		boolean changed = true;
		/** The game has not got the mesh ready. */
		boolean later;
		@Nullable Mesh mesh;
		/** Square of the blocks to the camera, and where it stands among those to build. */
		double distance, order;

		Section(long place) {
			this.x = SectionPos.x(place);
			this.y = SectionPos.y(place);
			this.z = SectionPos.z(place);
		}
	}

	/** What the scene holds of a section; a structure is 0 if there is nothing for it. {@code solid}: quads before those with holes. */
	private record Mesh(RayMemory.Buffer buffer, long terrain, long terrainAddress, long translucent, long translucentAddress, long quadsAt, int solid, int blocks, int count) {
		long quads() {
			return this.buffer.address() + this.quadsAt;
		}

		int structures() {
			return (this.terrain != 0L ? 1 : 0) + (this.translucent != 0L ? 1 : 0);
		}
	}

	/** A section being built this frame, with where its parts are in the buffers that all of them share. */
	private static final class Build implements SectionMeshes.Sink {
		final Section section;
		final long[] buffer = new long[SectionMeshes.LAYERS], from = new long[SectionMeshes.LAYERS], bytes = new long[SectionMeshes.LAYERS],
			baked = new long[SectionMeshes.LAYERS], source = new long[SectionMeshes.LAYERS];
		final int[] count = new int[SectionMeshes.LAYERS];
		long positions;
		/** Of the terrain and of the translucent structure: what they take, 0 for none, and where their scratch memory starts. */
		final long[] size = new long[2], scratch = new long[2];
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

		int blocks() {
			return this.count[0] + this.count[1];
		}

		int total() {
			return blocks() + this.count[2];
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

	private final VkDevice vk;
	private final RayMemory memory;
	private final SectionMeshes meshes = SectionMeshes.current();
	private final RayVolume volume;
	/** The pack's buffer world_rays. */
	private final long table;
	private final long pipelineLayout;
	private final long pipeline;
	private final int scratchAlignment;
	private final MemoryStack structs = MemoryStack.create(256 * 1024);
	/** Null if the pack does not want models. */
	private final @Nullable RayEntities models;
	private boolean hadModels;
	private int instanceCount;

	/** The top level structure, with room for {@code room} instances, and what the GPU builds it from. */
	private record Top(int room, RayMemory.Buffer buffer, long structure, RayMemory.Buffer instances) {}

	/** Another one after it had to grow. */
	private Top top;
	private ByteBuffer instanceData;
	private ByteBuffer tableData;
	/** Shared by everything built in a frame; the next frame's work waits for it. */
	private final RayMemory.Growing source, positions, scratch;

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
		this.positions = this.memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | BUILD_INPUT);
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

			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreatePipelineLayout(this.vk, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
				.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(RayShaders.PUSH_BYTES)), null, out),
				"vkCreatePipelineLayout");
			this.pipelineLayout = out.get(0);
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, this.pipelineLayout, null));
			this.pipeline = createPipeline("<lumaris:rays.comp>", RayShaders.convert(this.meshes.reader()));
			destroyers.add(() -> vkDestroyPipeline(this.vk, this.pipeline, null));
		}
		this.models = volume.entities() > 0 ? new RayEntities(this, this.memory, this.vk, this.pipelineLayout, destroyers) : null;
		destroyers.add(() -> {
			this.meshes.stop();
			clear();
			this.batches.forEach(batch -> vkDestroyQueryPool(this.vk, batch.pool, null));
			this.freePools.forEach(pool -> vkDestroyQueryPool(this.vk, pool, null));
			this.source.free();
			this.positions.free();
		});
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

	long createPipeline(String name, String shader) throws PackError {
		ByteBuffer spirv = ShaderCompiler.compileInternal(name, shader, ShaderCompiler.Stage.COMPUTE);
		long module = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			module = Pipelines.module(this.vk, spirv);
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default().layout(this.pipelineLayout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
				.stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")));
			int result = Pipelines.compute(this.vk, info, out);
			if (result != VK_SUCCESS) {
				throw new PackError("pack.json", "the pipeline for the scene of world_rays failed (VkResult " + result + ")");
			}
			return out.get(0);
		} finally {
			if (module != 0L) {
				Pipelines.destroyModule(this.vk, module);
			}
			MemoryUtil.memFree(spirv);
		}
	}

	/** The top level structure: another one after an update in which the scene has outgrown it. */
	long handle() {
		return this.top.structure();
	}

	/** For tests: sections in the scene, their quads and their bytes on the GPU, how far from the camera nothing is missing, quads of models. */
	public record Stats(int sections, long quads, long bytes, int complete, boolean pending, int models) {}

	Stats stats() {
		return new Stats(this.built, this.quads, this.bytes, this.complete, this.pending, this.models != null ? this.models.count() : 0);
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
		return ((VulkanGpuTextureView) atlas()).vkImageView();
	}

	/** The game shows no world: lets go of the sections of the last one. */
	void leaveWorld() {
		if (this.started) {
			this.started = false;
			this.meshes.stop();
			clear();
		}
	}

	/** Between two full barriers: brings the scene up to date with the chunk meshes, the camera and the frame's models. */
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
			}
			this.pending = true;
			this.full = false;
		});
		if (this.limit < this.memoryLimit && System.nanoTime() - this.retryAt >= 0L) {
			this.limit = this.memoryLimit;
			this.full = false;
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
			List<Build> builds = choose();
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
		if (all || anyModels || this.hadModels) {
			if (this.models != null) {
				writeModels(cmd, frame);
			}
			buildTop(cmd);
		}
		this.hadModels = anyModels;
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
	private List<Build> choose() {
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
			if ((s.changed || s.mesh == null) && away < this.volume.distance()) {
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
					builds.add(build);
				}
			}
		}
		return builds;
	}

	private void put(Section section, Mesh mesh) {
		section.mesh = mesh;
		this.sceneChanged = true;
		this.built++;
		this.structures += mesh.structures();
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
			this.structures -= mesh.structures();
			this.quads -= mesh.count();
			this.bytes -= mesh.buffer().size();
			this.memory.later(() -> destroy(mesh));
		}
	}

	private void destroy(Mesh mesh) {
		if (mesh.terrain() != 0L) {
			vkDestroyAccelerationStructureKHR(this.vk, mesh.terrain(), null);
		}
		if (mesh.translucent() != 0L) {
			vkDestroyAccelerationStructureKHR(this.vk, mesh.translucent(), null);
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

	private static long meshBytes(long terrainSize, long translucentSize, int count) {
		return align(align(terrainSize, 256) + translucentSize, 256) + (long) count * RayShaders.QUAD_BYTES;
	}

	/** Room for structures of these sizes (0: none) and for the quads. Null if there is no memory left. */
	private @Nullable Mesh room(long terrainSize, long translucentSize, int solid, int blocks, int count) {
		long translucentAt = align(terrainSize, 256);
		long quadsAt = align(translucentAt + translucentSize, 256);
		RayMemory.Buffer buffer = this.memory.create(meshBytes(terrainSize, translucentSize, count), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
			| VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
		if (buffer == null) {
			return null;
		}
		long terrain = terrainSize > 0 ? structure(buffer, 0L, terrainSize, VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR) : 0L;
		long translucent = translucentSize > 0 ? structure(buffer, translucentAt, translucentSize, VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR) : 0L;
		return new Mesh(buffer, terrain, address(terrain), translucent, address(translucent), quadsAt, solid, blocks, count);
	}

	/** Has the GPU write down how much room the structures of these builds take. */
	private void measure(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds, int structures) {
		Batch batch = new Batch();
		LongBuffer handles = stack.mallocLong(structures);
		for (Build b : builds) {
			batch.sections.add(b.section);
			batch.meshes.add(b.mesh);
			for (long structure : new long[] {b.mesh.terrain(), b.mesh.translucent()}) {
				if (structure != 0L) {
					handles.put(structure);
				}
			}
		}
		if (this.freePools.isEmpty()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateQueryPool(this.vk, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
				.queryType(VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR).queryCount(2 * SECTIONS_PER_FRAME), null, out), "vkCreateQueryPool");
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
			LongBuffer sizes = stack.mallocLong(2 * SECTIONS_PER_FRAME);
			int count = 0;
			for (Mesh mesh : batch.meshes) {
				count += mesh.structures();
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
				long terrain = large.terrain() != 0L ? sizes.get(at++) : 0L, translucent = large.translucent() != 0L ? sizes.get(at++) : 0L;
				if (section.mesh != large || section.changed) {
					continue;
				}
				Mesh small = room(terrain, translucent, large.solid(), large.blocks(), large.count());
				if (small == null) {
					outOfMemory();
					return false;
				}
				if (terrain != 0L) {
					vkCmdCopyAccelerationStructureKHR(cmd, copy.src(large.terrain()).dst(small.terrain()));
				}
				if (translucent != 0L) {
					vkCmdCopyAccelerationStructureKHR(cmd, copy.src(large.translucent()).dst(small.translucent()));
				}
				region.srcOffset(large.quadsAt()).dstOffset(small.quadsAt()).size((long) large.count() * RayShaders.QUAD_BYTES);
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
			// one structure for blocks, one for what is translucent, each only if there is something for it
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(2 * builds.size(), stack);
			PointerBuffer ranges = stack.callocPointer(2 * builds.size());
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long source = 0L, positions = 0L, scratch = 0L;
			int structures = 0;
			for (Build b : builds) {
				for (int part = 0; part < 2; part++) {
					int from = part == 0 ? 0 : 2, to = part == 0 ? 2 : 3;
					int parts = 0;
					for (int l = from; l < to; l++) {
						parts += b.count[l] > 0 ? 1 : 0;
					}
					if (parts == 0) {
						continue;
					}
					VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(parts, stack);
					VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(parts, stack);
					IntBuffer most = stack.mallocInt(parts);
					int g = 0;
					for (int l = from; l < to; l++) {
						if (b.count[l] == 0) {
							continue;
						}
						// solid blocks have no holes to look at the texture for
						geometries.get(g).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
							.flags(l == 0 ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
						geometries.get(g).geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12)
							.maxVertex(b.count[l] * 6 - 1).indexType(VK_INDEX_TYPE_NONE_KHR);
						range.get(g).primitiveCount(b.count[l] * 2);
						most.put(g, b.count[l] * 2);
						g++;
					}
					VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(structures).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
						.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR | VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR)
						.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).geometryCount(parts).pGeometries(geometries);
					vkGetAccelerationStructureBuildSizesKHR(this.vk, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, most, sizes);
					b.size[part] = sizes.accelerationStructureSize();
					b.scratch[part] = scratch;
					scratch += align(sizes.buildScratchSize(), this.scratchAlignment);
					ranges.put(structures, range);
					structures++;
				}
				b.positions = positions;
				positions += (long) b.total() * RayShaders.POSITION_BYTES;
				for (int l = 0; l < SectionMeshes.LAYERS; l++) {
					b.source[l] = source;
					source += align(b.bytes[l], 16);
				}
			}
			if (!this.source.fit(source) || !this.positions.fit(positions) || !this.scratch.fit(scratch + this.scratchAlignment)) {
				outOfMemory();
				return;
			}
			int fitting = fit(builds);
			if (fitting == 0) {
				return;
			}
			builds = builds.subList(0, fitting);

			copy(cmd, stack, builds);
			VkBridge.fullBarrier(cmd);
			convert(cmd, stack, builds);
			VkBridge.fullBarrier(cmd);
			long scratchStart = align(this.scratch.address(), this.scratchAlignment);
			int at = 0;
			for (Build b : builds) {
				long vertices = this.positions.address() + b.positions;
				for (int part = 0; part < 2; part++) {
					long structure = part == 0 ? b.mesh.terrain() : b.mesh.translucent();
					if (structure == 0L) {
						continue;
					}
					VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(at++);
					info.dstAccelerationStructure(structure).scratchData().deviceAddress(scratchStart + b.scratch[part]);
					int g = 0;
					for (int l = part == 0 ? 0 : 2; l < (part == 0 ? 2 : 3); l++) {
						if (b.count[l] > 0) {
							info.pGeometries().get(g++).geometry().triangles().vertexData().deviceAddress(vertices);
							vertices += (long) b.count[l] * RayShaders.POSITION_BYTES;
						}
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
			long more = meshBytes(b.size[0], b.size[1], b.total()) - (s.mesh != null ? s.mesh.buffer().size() : 0L);
			if (!makeRoom(more, (b.size[0] > 0 ? 1 : 0) + (b.size[1] > 0 ? 1 : 0), s.distance)) {
				// nothing in the scene is further away. The next ones do not fit either, unless this one was there before: those come first
				release(s);
				this.full = s.order >= NEW && !this.unread;
				this.pending = true;
				reportFull();
				return i;
			}
			Mesh mesh = room(b.size[0], b.size[1], b.count[0], b.blocks(), b.total());
			if (mesh == null) {
				outOfMemory();
				return i;
			}
			release(s);
			put(s, mesh);
			s.changed = false;
			b.mesh = mesh;
		}
		return builds.size();
	}

	private void copy(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds) {
		VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
		for (Build b : builds) {
			for (int l = 0; l < SectionMeshes.LAYERS; l++) {
				if (b.count[l] > 0) {
					region.srcOffset(b.from[l]).dstOffset(b.source[l]).size(b.bytes[l]);
					vkCmdCopyBuffer(cmd, b.buffer[l], this.source.handle(), region);
				}
			}
		}
	}

	private void convert(VkCommandBuffer cmd, MemoryStack stack, List<Build> builds) {
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
		GpuTextureView atlas = atlas();
		ByteBuffer args = stack.calloc(8, RayShaders.PUSH_BYTES);
		args.putInt(32, atlas.getWidth(0)).putInt(36, atlas.getHeight(0));
		for (Build b : builds) {
			long quad = 0L;
			for (int l = 0; l < SectionMeshes.LAYERS; l++) {
				if (b.count[l] > 0) {
					args.putLong(0, this.source.address() + b.source[l]);
					args.putLong(8, this.positions.address() + b.positions + quad * RayShaders.POSITION_BYTES);
					args.putLong(16, b.mesh.quads() + quad * RayShaders.QUAD_BYTES);
					args.putInt(24, (int) (b.baked[l] / 4)).putInt(28, b.count[l]);
					vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, args);
					vkCmdDispatch(cmd, (b.count[l] + RayShaders.GROUP - 1) / RayShaders.GROUP, 1, 1);
					quad += b.count[l];
				}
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
			if (mesh.terrain() != 0L) {
				instance(this.instanceData, s, count++, KIND_TERRAIN, mesh.terrainAddress());
				this.tableData.putLong(mesh.quads()).putInt(mesh.solid()).putInt(KIND_TERRAIN);
			}
			if (mesh.translucent() != 0L) {
				instance(this.instanceData, s, count++, KIND_TRANSLUCENT, mesh.translucentAddress());
				this.tableData.putLong(mesh.quads() + (long) mesh.blocks() * RayShaders.QUAD_BYTES).putInt(0).putInt(KIND_TRANSLUCENT);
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
