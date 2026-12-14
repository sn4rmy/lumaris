package io.github.sn4rmy.refract.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Collects the synchronisation a pass needs from the accesses it declares and emits it as one pipeline barrier.
 *
 * <p>All images stay in {@code VK_IMAGE_LAYOUT_GENERAL}, the layout Mojang's backend keeps every image in, so no layout transitions
 * are needed and a global memory barrier is enough. What this class decides is <em>whether</em> a barrier is needed and with which
 * stages: read after write and write after write make the earlier write available; write after read only waits for the readers.
 * Independent passes get no barrier between them.
 */
final class Barriers {
	/** What has happened to one image (or buffer) since the last barrier that covered everything. */
	static final class State {
		int writeStages;
		int writeAccess;
		/** Stages the last write has already been made visible to. */
		int visibleStages;
		/** Stages that read the resource since its last write. */
		int readStages;

		/** After a full barrier everything is available and visible. */
		void reset() {
			this.writeStages = 0;
			this.writeAccess = 0;
			this.visibleStages = 0;
			this.readStages = 0;
		}
	}

	private int srcStages;
	private int dstStages;
	private int srcAccess;
	private int dstAccess;
	private int emitted;

	void read(State state, int stages, int access) {
		if (state.writeStages != 0 && (state.visibleStages & stages) != stages) {
			this.srcStages |= state.writeStages;
			this.srcAccess |= state.writeAccess;
			this.dstStages |= stages;
			this.dstAccess |= access;
			state.visibleStages |= stages;
		}
		state.readStages |= stages;
	}

	void write(State state, int stages, int access) {
		if (state.readStages != 0) {
			// the readers already waited for the previous write, so an execution dependency on them is enough
			this.srcStages |= state.readStages;
			this.dstStages |= stages;
		} else if (state.writeStages != 0) {
			this.srcStages |= state.writeStages;
			this.srcAccess |= state.writeAccess;
			this.dstStages |= stages;
			this.dstAccess |= access;
		}
		state.writeStages = stages;
		state.writeAccess = access;
		state.visibleStages = 0;
		state.readStages = 0;
	}

	/** Records the collected barrier, if any. */
	void flush(VkCommandBuffer cmd, MemoryStack stack) {
		if (this.srcStages == 0) {
			return;
		}
		VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(this.srcAccess).dstAccessMask(this.dstAccess);
		vkCmdPipelineBarrier(cmd, this.srcStages, this.dstStages, 0, barrier, null, null);
		this.srcStages = 0;
		this.dstStages = 0;
		this.srcAccess = 0;
		this.dstAccess = 0;
		this.emitted++;
	}

	/** Barriers recorded since the last call. */
	int takeEmittedCount() {
		int count = this.emitted;
		this.emitted = 0;
		return count;
	}
}
