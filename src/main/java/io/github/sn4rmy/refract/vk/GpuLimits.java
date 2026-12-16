package io.github.sn4rmy.refract.vk;

import io.github.sn4rmy.refract.pack.PackDefinition;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackDefinition.PassType;
import io.github.sn4rmy.refract.pack.PackDefinition.Resource;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.pack.PackParser;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/**
 * The limits of the GPU a pack can run into. Vulkan does not report going over them: it is undefined behaviour, usually a lost device.
 * docs/FORMAT.md §3.2 lists what every GPU allows.
 */
record GpuLimits(int colorOutputs, int textures, int storageImages, int stageResources, int imageSize, int varyingLocations, int[] workgroupSize,
	int workgroupInvocations, int sharedBytes) {
	/** Textures Refract binds itself in set 2, at most: entity programs have 3, terrain and game programs 2 and a texel buffer. */
	private static final int OWN_TEXTURES = 3;
	/** Uniform buffers Refract binds itself, at most: the frame's and the 3 of game programs. */
	private static final int OWN_BUFFERS = 4;

	static GpuLimits of(VkDevice device) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), props);
			VkPhysicalDeviceLimits l = props.limits();
			return new GpuLimits(
				min(l.maxColorAttachments(), l.maxFragmentOutputAttachments()),
				min(l.maxPerStageDescriptorSamplers(), l.maxPerStageDescriptorSampledImages(), l.maxDescriptorSetSamplers(), l.maxDescriptorSetSampledImages()),
				min(l.maxPerStageDescriptorStorageImages(), l.maxDescriptorSetStorageImages()),
				min(l.maxPerStageResources()),
				min(l.maxImageDimension2D(), l.maxFramebufferWidth(), l.maxFramebufferHeight(), l.maxViewportDimensions(0), l.maxViewportDimensions(1)),
				min(l.maxVertexOutputComponents(), l.maxFragmentInputComponents()) / 4,
				new int[] {l.maxComputeWorkGroupSize(0), l.maxComputeWorkGroupSize(1), l.maxComputeWorkGroupSize(2)},
				min(l.maxComputeWorkGroupInvocations()),
				min(l.maxComputeSharedMemorySize()));
		}
	}

	/** The smallest of some uint32 limits; "no limit" values above 2^31 count as the largest int. */
	private static int min(int... limits) {
		int out = Integer.MAX_VALUE;
		for (int limit : limits) {
			out = limit < 0 ? out : Math.min(out, limit);
		}
		return out;
	}

	/** Counts of inputs and outputs of every pass that runs. */
	void checkPasses(PackDefinition pack) throws PackError {
		for (Pass pass : pack.schedule()) {
			boolean compute = pass.type() == PassType.COMPUTE;
			int outputs = compute ? pass.outputs().size() : TerrainDraw.colorOutputs(pass).size();
			if (compute) {
				check(pass, outputs, this.storageImages, "outputs of a compute pass");
			} else {
				check(pass, outputs, this.colorOutputs, "colour outputs");
			}
			boolean own = !compute && pass.type() != PassType.FULLSCREEN;
			check(pass, pass.inputs().size(), this.textures - (own ? OWN_TEXTURES : 0), "inputs");
			check(pass, pass.inputs().size() + outputs, this.stageResources - (own ? OWN_TEXTURES : 0) - OWN_BUFFERS, "inputs and outputs");
		}
	}

	private static void check(Pass pass, int count, int limit, String what) throws PackError {
		if (count > limit) {
			throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': " + count + " " + what + ", this GPU allows " + limit);
		}
	}

	/** The size of a resource for the current window. */
	void checkSize(Resource resource, int width, int height) throws PackError {
		if (Math.max(width, height) > this.imageSize) {
			throw new PackError(PackParser.PACK_JSON, resource.line(), "resource '" + resource.name() + "' (scale " + resource.scale() + ") would be " + width + "x" + height
				+ " pixels, this GPU allows " + this.imageSize);
		}
	}
}
