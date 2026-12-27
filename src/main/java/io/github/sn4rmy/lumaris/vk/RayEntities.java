package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.entity.EntityCapture.Draw;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Kind;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.RayShaders;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * The models of the frame as geometry for rays (docs/ARCHITECTURE_NOTES.md §50). The game poses them on the CPU every frame, so their
 * vertices are copied out of its buffers and one structure over all of them is built every frame, one more for the camera's own entity.
 */
final class RayEntities {
	/** More than any scene should have; what is over it stays out. */
	private static final int MAX_QUADS = 1 << 17;
	/** Translucent models count where they are mostly opaque, as in the depth of the terrain pass. */
	private static final float TRANSLUCENT_CUTOUT = 0.5F;
	private static final int STRUCTURE = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

	/** A structure with room for some quads, solid ones and ones with holes, and behind it 32 bytes for each. */
	private static final class Model {
		RayMemory.@Nullable Buffer buffer;
		long structure;
		long address;
		long quadsAt;
		int solidRoom, holesRoom;
		long scratchSize;
		/** Of this frame. */
		int solid, holes;

		int count() {
			return this.solid + this.holes;
		}
	}

	/** One of the game's draws and what is done with its quads. */
	private record Part(Draw draw, int model, int quads, int look) {}

	private final RayScene scene;
	private final RayMemory memory;
	private final VkDevice vk;
	private final long pipelineLayout;
	private final long pipeline;
	private final Model[] models = {new Model(), new Model()};
	private final RayMemory.Growing source, positions, scratch;
	/** Image views of the models' textures this frame, by their number in the shaders. */
	private final List<Long> textures = new ArrayList<>();

	RayEntities(RayScene scene, RayMemory memory, VkDevice vk, long pipelineLayout, List<Runnable> destroyers) throws PackError {
		this.scene = scene;
		this.memory = memory;
		this.vk = vk;
		this.pipelineLayout = pipelineLayout;
		this.source = memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
		this.positions = memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR);
		this.scratch = memory.new Growing(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
		this.pipeline = Pipelines.compute(vk, "<lumaris:ray_models.comp>", RayShaders.models(), pipelineLayout);
		destroyers.add(() -> vkDestroyPipeline(vk, this.pipeline, null));
		destroyers.add(() -> {
			for (Model model : this.models) {
				if (model.buffer != null) {
					destroy(model.structure, model.buffer);
				}
			}
			this.source.free();
			this.positions.free();
			this.scratch.free();
		});
	}

	private void destroy(long structure, RayMemory.Buffer buffer) {
		vkDestroyAccelerationStructureKHR(this.vk, structure, null);
		this.memory.free(buffer);
	}

	List<Long> textures() {
		return this.textures;
	}

	/** Structure of the models (0) or of the camera's own entity (1), 0 if there is nothing in it. */
	long address(int model) {
		return this.models[model].count() > 0 ? this.models[model].address : 0L;
	}

	long quads(int model) {
		Model m = this.models[model];
		return m.buffer != null ? m.buffer.address() + m.quadsAt : 0L;
	}

	int solid(int model) {
		return this.models[model].solid;
	}

	int count() {
		return this.models[0].count() + this.models[1].count();
	}

	/**
	 * Between full barriers: {@code all} are the models of the frame, {@code self} the camera's own entity in first person. False if there
	 * is no memory left for them: then the scene has none in this frame.
	 */
	boolean update(VkCommandBuffer cmd, List<Draw> all, List<Draw> self) {
		clear();
		List<Part> parts = new ArrayList<>();
		choose(parts, 0, all);
		choose(parts, 1, self);
		if (parts.isEmpty()) {
			return true;
		}
		long vertices = 0L;
		for (Part part : parts) {
			vertices += bytes(part);
		}
		if (!this.source.fit(vertices) || !this.positions.fit((long) count() * RayShaders.POSITION_BYTES) || !reserve(this.models[0]) || !reserve(this.models[1])
			|| !this.scratch.fit(scratchSize(this.models[0]) + scratchSize(this.models[1]) + this.scene.scratchAlignment())) {
			clear();
			return false;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
			long at = 0L;
			for (Part part : parts) {
				Draw draw = part.draw;
				region.srcOffset((long) draw.baseVertex() * EntityDraw.stride(draw.kind())).dstOffset(at).size(bytes(part));
				vkCmdCopyBuffer(cmd, draw.vertexBuffer(), this.source.handle(), region);
				at += bytes(part);
			}
			VkBridge.fullBarrier(cmd);
			convert(cmd, stack, parts);
			VkBridge.fullBarrier(cmd);
			build(cmd, stack);
		}
		return true;
	}

	private void clear() {
		this.textures.clear();
		for (Model model : this.models) {
			model.solid = 0;
			model.holes = 0;
		}
	}

	private static long bytes(Part part) {
		return part.quads * 4L * EntityDraw.stride(part.draw.kind());
	}

	/** Solid quads first: they are a geometry of their own, which needs no look at the texture. */
	private void choose(List<Part> parts, int index, List<Draw> draws) {
		Model model = this.models[index];
		for (boolean solid : new boolean[] {true, false}) {
			for (Draw draw : draws) {
				Kind kind = draw.kind();
				// all captured draws are quads: four vertices for six indices
				int quads = draw.indexCount() / 6;
				// patterns lie in the plane of their cloth, and a ray would meet one or the other at random
				if (kind == Kind.PATTERN || (kind.alphaCutout == 0.0F) != solid || quads == 0 || !draw.copyable() || count() + quads > MAX_QUADS) {
					continue;
				}
				int texture = this.textures.indexOf(draw.textureView());
				if (texture < 0) {
					if (this.textures.size() == RayVolume.TEXTURES) {
						continue;
					}
					texture = this.textures.size();
					this.textures.add(draw.textureView());
				}
				float cutout = kind.translucent ? TRANSLUCENT_CUTOUT : kind.alphaCutout;
				parts.add(new Part(draw, index, quads, texture | (int) Math.ceil(cutout * 255.0F) << 16));
				if (solid) {
					model.solid += quads;
				} else {
					model.holes += quads;
				}
			}
		}
	}

	/**
	 * Makes room for this frame's quads, false if there is no memory for that. The structure is built anew each frame, in the same place as
	 * long as it fits.
	 */
	private boolean reserve(Model model) {
		if (model.count() == 0 || model.buffer != null && model.solid <= model.solidRoom && model.holes <= model.holesRoom) {
			return true;
		}
		int solidRoom = Math.max(model.solidRoom, room(model.solid)), holesRoom = Math.max(model.holesRoom, room(model.holes));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(this.vk, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
				info(VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack), stack, solidRoom, holesRoom), stack.ints(2 * solidRoom, 2 * holesRoom), sizes);
			long quadsAt = RayScene.align(sizes.accelerationStructureSize(), 256);
			RayMemory.Buffer buffer = this.memory.create(quadsAt + (long) (solidRoom + holesRoom) * RayShaders.QUAD_BYTES, STRUCTURE);
			if (buffer == null) {
				return false;
			}
			long structure = this.scene.structure(buffer, 0L, sizes.accelerationStructureSize(), VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);
			if (model.buffer != null) {
				long oldStructure = model.structure;
				RayMemory.Buffer old = model.buffer;
				this.memory.later(() -> destroy(oldStructure, old));
			}
			model.solidRoom = solidRoom;
			model.holesRoom = holesRoom;
			model.buffer = buffer;
			model.quadsAt = quadsAt;
			model.scratchSize = sizes.buildScratchSize();
			model.structure = structure;
			model.address = this.scene.address(model.structure);
		}
		return true;
	}

	private long scratchSize(Model model) {
		return RayScene.align(model.count() > 0 ? model.scratchSize : 0L, this.scene.scratchAlignment());
	}

	private static int room(int quads) {
		return Math.max(256, Integer.highestOneBit(Math.max(1, quads - 1)) << 1);
	}

	/** Always both geometries, so that a structure with room for more fits every frame. */
	private static VkAccelerationStructureBuildGeometryInfoKHR info(VkAccelerationStructureBuildGeometryInfoKHR info, MemoryStack stack, int solidRoom, int holesRoom) {
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(2, stack);
		for (int g = 0; g < 2; g++) {
			geometries.get(g).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
				.flags(g == 0 ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
			geometries.get(g).geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12)
				.maxVertex(6 * (g == 0 ? solidRoom : holesRoom) - 1).indexType(VK_INDEX_TYPE_NONE_KHR);
		}
		return info.sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
			.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).geometryCount(2).pGeometries(geometries);
	}

	/** {@code parts} are in the order of the quads: the first model's solid ones, its others, then the second's. */
	private void convert(VkCommandBuffer cmd, MemoryStack stack, List<Part> parts) {
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
		ByteBuffer args = stack.calloc(8, RayShaders.MODEL_PUSH_BYTES);
		long source = this.source.address();
		long[] quad = new long[2];
		for (Part part : parts) {
			long positions = (part.model == 0 ? 0L : this.models[0].count()) + quad[part.model];
			args.putLong(0, source).putLong(8, this.positions.address() + positions * RayShaders.POSITION_BYTES)
				.putLong(16, quads(part.model) + quad[part.model] * RayShaders.QUAD_BYTES).putInt(24, part.quads)
				.putInt(28, EntityDraw.wordLayout(part.draw.kind())).putInt(32, part.look);
			vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, args);
			vkCmdDispatch(cmd, (part.quads + RayShaders.GROUP - 1) / RayShaders.GROUP, 1, 1);
			source += bytes(part);
			quad[part.model] += part.quads;
		}
	}

	private void build(VkCommandBuffer cmd, MemoryStack stack) {
		long scratchAt = RayScene.align(this.scratch.address(), this.scene.scratchAlignment());
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(2, stack);
		var ranges = stack.callocPointer(2);
		long vertices = this.positions.address();
		int built = 0;
		for (Model model : this.models) {
			if (model.count() == 0) {
				continue;
			}
			VkAccelerationStructureBuildGeometryInfoKHR info = info(infos.get(built), stack, model.solidRoom, model.holesRoom);
			info.dstAccelerationStructure(model.structure).scratchData().deviceAddress(scratchAt);
			scratchAt += scratchSize(model);
			info.pGeometries().get(0).geometry().triangles().vertexData().deviceAddress(vertices);
			vertices += (long) model.solid * RayShaders.POSITION_BYTES;
			info.pGeometries().get(1).geometry().triangles().vertexData().deviceAddress(vertices);
			vertices += (long) model.holes * RayShaders.POSITION_BYTES;
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(2, stack);
			range.get(0).primitiveCount(2 * model.solid);
			range.get(1).primitiveCount(2 * model.holes);
			ranges.put(built++, range);
		}
		infos.limit(built);
		ranges.limit(built);
		vkCmdBuildAccelerationStructuresKHR(cmd, infos, ranges);
	}
}
