package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/** The Vulkan objects of one pass of a pack. */
final class PassObjects {
	final Pass def;
	long inputSetLayout;
	long outputSetLayout;
	long storageSetLayout;
	long pipelineLayout;
	long pipeline;
	long renderPass;
	int[] localSize = {1, 1, 1};
	/** What one workgroup covers of {@link #invocations} and of counts from the GPU: local_size, or 1 with {@code workgroups}. */
	int[] perGroup = {1, 1, 1};
	/** {@code update}; null when the pass runs every frame. */
	PassUpdates.@Nullable Cache cache;
	/** A compute pass's {@code invocations}, resolved; null when its dispatch covers its first output. */
	int @Nullable [] invocations;
	/** Slots in the runtime's {@link IndirectCommands} of the pass's own dispatch or draw and of its generated program's draw, -1 for none, and their limits. */
	int indirectSlot = -1;
	int generatedSlot = -1;
	int[] indirectMax = {};
	int[] generatedMax = {};
	final Bindings[] bindings;

	PassObjects(Pass def) {
		this.def = def;
		this.bindings = new Bindings[def.varyingMips() ? def.iterations() : 1];
		Arrays.setAll(this.bindings, i -> new Bindings());
	}

	Bindings bindings(int iteration) {
		return this.bindings[this.bindings.length == 1 ? 0 : iteration];
	}

	/** Fixed for the window size. Repetitions share these unless a mip changes, and always share their pipeline. */
	static final class Bindings {
		/** The shadow pass has its own, in {@link ShadowMap}. */
		final long[] framebuffer = new long[2];
		final long[] inputSet = new long[2];
		final long[] outputSet = new long[2];
		/** Set 3: the pass's storage images and buffers; 0 without storage. */
		final long[] storageSet = new long[2];
		int width;
		int height;
		int depth;
		/** This repetition would write a mip level the resource does not have at this window size: it does not run. */
		boolean skipped;
	}
}
