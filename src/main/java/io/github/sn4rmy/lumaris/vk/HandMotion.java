package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.MotionShaders;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * How the first-person hand moves on the screen, for motion_vectors (docs/FORMAT.md §3.7). The game poses the hand's vertices on the CPU
 * (steps, swings, eating, the map), so where a vertex was is kept simply as a copy of last frame's vertices.
 */
final class HandMotion {
	private static final long INITIAL_BYTES = 64 * 1024;

	/** The hand's draws of a frame and where the copy of each one's vertices starts. */
	private record Copy(List<EntityCapture.Draw> draws, long[] offsets, long buffer) {}

	private final VulkanDevice device;
	private final EntityDraw draw;
	/** Written in turns. */
	private final long[] buffers = new long[2];
	private final long[] allocations = new long[2];
	private final long[] sizes = new long[2];
	private int turn;
	private @Nullable Copy last;
	private @Nullable Copy current;

	HandMotion(VulkanDevice device, List<Runnable> destroyers, Pass pass, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, long frameSetLayout,
		long inputSetLayout, ByteBuffer specData, int optionCount, Consumer<Long> register) throws PackError {
		this.device = device;
		this.draw = new EntityDraw(device, destroyers, EntityDraw.Mode.HAND_MOTION, frameSetLayout, inputSetLayout, 0L);
		this.draw.createPipelines(pass, new PackDefinition.Program(MotionShaders.HAND_VERTEX, null, null, null, MotionShaders.HAND_FRAGMENT, null, Map.of()),
			compiler, shaders, renderPass, specData, optionCount, register);
		destroyers.add(() -> {
			for (int i = 0; i < 2; i++) {
				if (this.buffers[i] != 0L) {
					vmaDestroyBuffer(device.vma(), this.buffers[i], this.allocations[i]);
				}
			}
		});
	}

	/** Without {@link #remember} in a frame the next one starts over. */
	void beginFrame() {
		this.last = this.current;
		this.current = null;
	}

	/** Copies the vertices of this frame's hand. Outside a render pass, between full barriers. */
	void remember(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws) {
		if (draws.isEmpty() || !draws.stream().allMatch(EntityCapture.Draw::copyable)) {
			return;
		}
		this.turn ^= 1;
		long[] offsets = new long[draws.size()];
		long total = 0;
		for (int i = 0; i < offsets.length; i++) {
			offsets[i] = total;
			total += bytes(draws.get(i));
		}
		reserve(total);
		for (int i = 0; i < offsets.length; i++) {
			EntityCapture.Draw draw = draws.get(i);
			try (MemoryStack inner = stack.push()) {
				vkCmdCopyBuffer(cmd, draw.vertexBuffer(), this.buffers[this.turn], VkBufferCopy.calloc(1, inner)
					.srcOffset((long) draw.baseVertex() * EntityDraw.stride(draw.kind())).dstOffset(offsets[i]).size(bytes(draw)));
			}
		}
		this.current = new Copy(draws, offsets, this.buffers[this.turn]);
	}

	/** All captured draws are quads: four vertices for six indices. */
	private static long bytes(EntityCapture.Draw draw) {
		return draw.indexCount() / 6 * 4L * EntityDraw.stride(draw.kind());
	}

	private void reserve(long bytes) {
		int i = this.turn;
		if (this.sizes[i] >= bytes) {
			return;
		}
		if (this.buffers[i] != 0L) {
			VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
			long buffer = this.buffers[i];
			long allocation = this.allocations[i];
			encoder.queueForDestroy(() -> vmaDestroyBuffer(this.device.vma(), buffer, allocation));
		}
		this.sizes[i] = Math.max(INITIAL_BYTES, Long.highestOneBit(bytes) * 2);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(this.sizes[i])
				.usage(VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			this.buffers[i] = 0L;
			VkBridge.check(vmaCreateBuffer(this.device.vma(), info, alloc, buffer, allocation, null), "vmaCreateBuffer");
			this.buffers[i] = buffer.get(0);
			this.allocations[i] = allocation.get(0);
		}
	}

	/** Writes the motion of the hand's pixels, inside the motion pass. Another item in the hand than last frame stands still for a frame. */
	void record(VkCommandBuffer cmd, MemoryStack stack, long frameSet, long inputSet, long handUniform, long linearSampler, long nearestSampler) {
		Copy last = this.last;
		Copy current = this.current;
		if (last == null || current == null || last.draws.size() != current.draws.size()) {
			return;
		}
		for (int i = 0; i < last.offsets.length; i++) {
			EntityCapture.Draw a = last.draws.get(i);
			EntityCapture.Draw b = current.draws.get(i);
			if (a.kind() != b.kind() || a.indexCount() != b.indexCount() || a.textureView() != b.textureView()) {
				return;
			}
		}
		this.draw.draw(cmd, stack, current.draws, frameSet, inputSet, handUniform, 0L, TerrainDraw.UNIFORM_SIZE, linearSampler, nearestSampler,
			last.buffer, last.offsets);
	}
}
