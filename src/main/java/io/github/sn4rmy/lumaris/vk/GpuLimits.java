package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The limits of the GPU a pack can run into. Vulkan does not report going over them: it is undefined behaviour, usually a lost device.
 * docs/FORMAT.md §3.2 lists what every GPU allows.
 */
record GpuLimits(int colorOutputs, int samplers, int sampledImages, int storageImages, int storageBuffers, long storageBufferRange, int stageResources, int imageSize,
	int volumeSize, int varyingLocations, int[] workgroupSize, int[] workgroupCount, int workgroupInvocations, int sharedBytes,
	ShaderInterface.StageLimits stages) {
	/** Textures Lumaris binds itself in set 2, at most: entity programs have 3, terrain and game programs 2 and a texel buffer. */
	private static final int OWN_TEXTURES = 3;
	/** Uniform buffers Lumaris binds itself, at most: the frame's, the player's and the 3 of game programs. */
	private static final int OWN_BUFFERS = 5;
	/** What rays that see models bind in set 0: the block atlas and the textures of the models, a sampler for each of the two. */
	private static final int RAY_TEXTURES = 1 + PackDefinition.RayVolume.TEXTURES;
	private static final int RAY_SAMPLERS = 2;
	/** Inputs of a pass that work on every GPU, and as many outputs and storage as a pass is likely to have. */
	private static final int INPUTS = 16;
	private static final int OUTPUTS = 16;

	static GpuLimits of(VkDevice device) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), props);
			VkPhysicalDeviceLimits l = props.limits();
			return new GpuLimits(
				min(l.maxColorAttachments(), l.maxFragmentOutputAttachments()),
				min(l.maxPerStageDescriptorSamplers(), l.maxDescriptorSetSamplers()),
				min(l.maxPerStageDescriptorSampledImages(), l.maxDescriptorSetSampledImages()),
				min(l.maxPerStageDescriptorStorageImages(), l.maxDescriptorSetStorageImages()),
				min(l.maxPerStageDescriptorStorageBuffers(), l.maxDescriptorSetStorageBuffers()),
				Integer.toUnsignedLong(l.maxStorageBufferRange()),
				min(l.maxPerStageResources()),
				min(l.maxImageDimension2D(), l.maxFramebufferWidth(), l.maxFramebufferHeight(), l.maxViewportDimensions(0), l.maxViewportDimensions(1)),
				min(l.maxImageDimension3D()),
				min(l.maxVertexOutputComponents(), l.maxFragmentInputComponents()) / 4,
				new int[] {l.maxComputeWorkGroupSize(0), l.maxComputeWorkGroupSize(1), l.maxComputeWorkGroupSize(2)},
				new int[] {min(l.maxComputeWorkGroupCount(0)), min(l.maxComputeWorkGroupCount(1)), min(l.maxComputeWorkGroupCount(2))},
				min(l.maxComputeWorkGroupInvocations()),
				min(l.maxComputeSharedMemorySize()),
				new ShaderInterface.StageLimits(min(l.maxGeometryOutputVertices()), min(l.maxGeometryTotalOutputComponents()), min(l.maxGeometryShaderInvocations()),
					min(l.maxTessellationPatchSize()), VkBridge.subgroupOperations(device, VK_SHADER_STAGE_GEOMETRY_BIT | VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT
						| VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT)));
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

	/** Rays leave a pass the inputs every GPU has. */
	boolean roomForRays() {
		return this.sampledImages >= RAY_TEXTURES + OWN_TEXTURES + INPUTS && this.samplers >= RAY_SAMPLERS + OWN_TEXTURES + INPUTS
			&& this.stageResources >= RAY_TEXTURES + 1 + OWN_TEXTURES + OWN_BUFFERS + INPUTS + OUTPUTS;
	}

	/** Counts of inputs, outputs and storage of every pass that runs. */
	void checkPasses(PackDefinition pack) throws PackError {
		for (Pass pass : pack.schedule()) {
			boolean compute = pass.type() == PassType.COMPUTE;
			int outputs = compute ? pass.outputs().size() : pass.colorOutputs().size();
			int buffers = 0;
			for (PackDefinition.Storage storage : pass.storage()) {
				if (pack.buffer(storage.resource()) != null) {
					buffers++;
				}
			}
			int images = pass.storage().size() - buffers;
			if (compute) {
				check(pass, outputs + images, this.storageImages, "outputs and storage images of a compute pass");
			} else {
				check(pass, outputs, this.colorOutputs, "colour outputs");
				check(pass, images, this.storageImages, "storage images");
			}
			check(pass, buffers, this.storageBuffers, "storage buffers");
			int own = !compute && pass.type() != PassType.FULLSCREEN ? OWN_TEXTURES : 0;
			boolean models = pack.rays() != null && pack.rays().entities() > 0;
			int rayTextures = pack.rays() == null ? 0 : models ? RAY_TEXTURES : 1;
			int raySamplers = pack.rays() == null ? 0 : models ? RAY_SAMPLERS : 1;
			check(pass, pass.inputs().size(), Math.min(this.samplers - raySamplers, this.sampledImages - rayTextures) - own, "inputs");
			// the scene itself is one more
			check(pass, pass.inputs().size() + outputs + pass.storage().size(), this.stageResources - own - (rayTextures > 0 ? rayTextures + 1 : 0) - OWN_BUFFERS,
				"inputs, outputs and storage");
		}
	}

	private static void check(Pass pass, int count, int limit, String what) throws PackError {
		if (count > limit) {
			throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': " + count + " " + what + ", this GPU allows " + limit);
		}
	}

	/** The size of a resource (for the current window, if it has a scale): width, height and depth for a 3D one. */
	void checkSize(Resource resource, int[] size) throws PackError {
		int limit = size.length > 2 ? this.volumeSize : this.imageSize;
		int largest = 0;
		for (int side : size) {
			largest = Math.max(largest, side);
		}
		if (largest > limit) {
			String sides = String.join("x", java.util.Arrays.stream(size).mapToObj(String::valueOf).toList());
			throw new PackError(PackParser.PACK_JSON, resource.line(), "resource '" + resource.name() + "'" + (resource.size() == null ? " (scale " + (resource.scale().option() != null ? "'" + resource.scale().option() + "'" : resource.scale().value()) + ")" : "")
				+ " would be " + sides + " pixels, this GPU allows " + limit + (size.length > 2 ? " for 3D images" : ""));
		}
	}
}
