package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** The storage buffers that scheduled passes use, the pack's own and those the runtime fills with the world (docs/FORMAT.md §3.4). */
final class StorageBuffers {
	private final VulkanDevice device;
	private final GpuLimits limits;
	private final Bytes bytes;
	private final Map<String, StorageBuffer> buffers = new LinkedHashMap<>();
	/** Those whose size follows the picture: {@link #resize} makes them, never smaller than what a shader or a pass needs. */
	private final List<PackDefinition.Buffer> screenSized = new ArrayList<>();
	private final Map<String, Long> least = new HashMap<>();
	private final Map<String, Long> screenBytes = new HashMap<>();

	/** {@code buffer} is 0 as long as the size of the picture is not known. */
	record StorageBuffer(long buffer, long size, boolean clear, Barriers.State sync) {}

	/** What the size of a buffer comes to with the pack's options. */
	interface Bytes {
		double of(PackDefinition.Setting size, PackDefinition.@Nullable Screen screen);
	}

	StorageBuffers(VulkanDevice device, PackDefinition pack, GpuLimits limits, Bytes bytes, List<Runnable> destroyers) throws PackError {
		this.device = device;
		this.limits = limits;
		this.bytes = bytes;
		Set<String> used = new HashSet<>();
		for (Pass pass : pack.schedule()) {
			for (PackDefinition.Storage storage : pass.storage()) {
				used.add(storage.resource());
			}
			pass.indirectSources().forEach(source -> used.add(source.buffer()));
			if (pass.update() != null && pass.update().world()) {
				used.add(PackDefinition.WORLD_VOXELS);
			}
		}
		if (used.contains(PackDefinition.WORLD_CHANGES)) {
			// the voxels see the changes
			used.add(PackDefinition.WORLD_VOXELS);
		}
		for (PackDefinition.Buffer b : pack.buffers()) {
			if (!used.contains(b.name())) {
				continue;
			}
			if (b.size().followsScreen(pack.options())) {
				this.screenSized.add(b);
				this.buffers.put(b.name(), new StorageBuffer(0L, limits.storageBufferRange(), b.clear(), new Barriers.State()));
			} else {
				create(b, size(b, null), destroyers);
			}
		}
	}

	private void create(PackDefinition.Buffer b, long size, List<Runnable> destroyers) {
		long buffer = PackBuffer.gpu(this.device, size, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT).until(destroyers).handle();
		this.buffers.put(b.name(), new StorageBuffer(buffer, size, b.clear(), new Barriers.State()));
	}

	private long size(PackDefinition.Buffer b, PackDefinition.@Nullable Screen screen) throws PackError {
		double bytes = this.bytes.of(b.size(), screen);
		long size = Math.max(Math.clamp(Math.round(bytes), 4L, PackParser.MAX_BUFFER_BYTES), this.least.getOrDefault(b.name(), 0L)) + 3 & ~3L;
		if (size > this.limits.storageBufferRange()) {
			throw new PackError(PackParser.PACK_JSON, b.line(), "buffer '" + b.name() + "' has " + size + " bytes, this GPU allows " + this.limits.storageBufferRange());
		}
		return size;
	}

	/** Null if no pass uses it or it is not a buffer. */
	@Nullable StorageBuffer get(String name) {
		return this.buffers.get(name);
	}

	/** A shader or a pass needs this much of a buffer, if its size follows the picture. */
	void needs(String name, long bytes) {
		if (this.screenSized.stream().anyMatch(b -> b.name().equals(name))) {
			this.least.merge(name, bytes, Math::max);
		}
	}

	/** Works out and checks the sizes for a picture of this size, for the next {@link #resize}. */
	void resolve(PackDefinition.Screen screen) throws PackError {
		for (PackDefinition.Buffer b : this.screenSized) {
			this.screenBytes.put(b.name(), size(b, screen));
		}
	}

	void resize(List<Runnable> destroyers) {
		for (PackDefinition.Buffer b : this.screenSized) {
			create(b, this.screenBytes.get(b.name()), destroyers);
		}
	}

	/** Fills the pack's own with zeros. */
	void init(VkCommandBuffer cmd) {
		this.buffers.forEach((name, buffer) -> {
			if (!PackDefinition.isWorldBuffer(name)) {
				vkCmdFillBuffer(cmd, buffer.buffer(), 0, VK_WHOLE_SIZE, 0);
			}
		});
	}

	/** What starts every frame with zeros. */
	void clear(VkCommandBuffer cmd) {
		for (StorageBuffer buffer : this.buffers.values()) {
			if (buffer.clear()) {
				vkCmdFillBuffer(cmd, buffer.buffer(), 0, VK_WHOLE_SIZE, 0);
			}
		}
	}

	void resetSyncs() {
		for (StorageBuffer buffer : this.buffers.values()) {
			buffer.sync().reset();
		}
	}
}
