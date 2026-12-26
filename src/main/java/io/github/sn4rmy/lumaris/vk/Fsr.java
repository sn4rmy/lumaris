package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * AMD's FSR 3.1 upscaler, what an upscale pass runs (docs/FORMAT.md §4.18): the shaders are AMD's (assets/lumaris/fidelityfx), this class
 * does what the CPU part of their SDK does. It keeps its own history. All images stay in VK_IMAGE_LAYOUT_GENERAL.
 */
public final class Fsr {
	/** Its name among the GPU features (docs/FORMAT.md §6.5). */
	public static final String FEATURE = "fsr";
	private static final String SOURCES = "/assets/lumaris/fidelityfx/";
	/** Headers for other languages and 16-bit math, which nothing here uses. */
	private static final Set<String> LEFT_OUT = Set.of("ffx_core_cpu.h", "ffx_core_hlsl.h", "ffx_core_gpu_common_half.h");
	private static final String DEFINES = """
		#define FFX_GPU 1
		#define FFX_GLSL 1
		#define FFX_SPD_NO_WAVE_OPERATIONS 1
		#define FFX_FSR3UPSCALER_OPTION_UPSAMPLE_SAMPLERS_USE_DATA_HALF 0
		#define FFX_FSR3UPSCALER_OPTION_ACCUMULATE_SAMPLERS_USE_DATA_HALF 0
		#define FFX_FSR3UPSCALER_OPTION_REPROJECT_SAMPLERS_USE_DATA_HALF 1
		#define FFX_FSR3UPSCALER_OPTION_POSTPROCESSLOCKSTATUS_SAMPLERS_USE_DATA_HALF 0
		#define FFX_FSR3UPSCALER_OPTION_UPSAMPLE_USE_LANCZOS_TYPE 2
		#define FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE 0
		#define FFX_FSR3UPSCALER_OPTION_HDR_COLOR_INPUT 1
		#define FFX_FSR3UPSCALER_OPTION_LOW_RESOLUTION_MOTION_VECTORS 1
		#define FFX_FSR3UPSCALER_OPTION_JITTERED_MOTION_VECTORS 0
		#define FFX_FSR3UPSCALER_OPTION_INVERTED_DEPTH 1
		#define FFX_FSR3UPSCALER_OPTION_APPLY_SHARPENING 1
		""";
	/** 0 to 1. More than this draws dark lines around the texels of block textures. */
	private static final float SHARPNESS = 0.4F;

	private static final int SAMPLER_BINDING = 30;
	/** Places of the constants in the uniform buffer, 256 apart: the largest alignment a GPU may ask for. */
	private static final int CONSTANTS = 0;
	private static final int SPD_CONSTANTS = 256;
	private static final int RCAS_CONSTANTS = 512;
	private static final int UNIFORM_BYTES = 768;
	private static final int CONSTANTS_SIZE = 160;
	private static final int SMALL_CONSTANTS_SIZE = 32;
	/** Invocations in a workgroup of the pyramid passes, the largest ones. A GPU has to offer only 128. */
	private static final int LARGEST_GROUP = 256;

	/** What the passes read and write. Those with "LAST" and "NEXT" are pairs that change places every frame. */
	private enum Slot {
		COLOR, DEPTH, HAND_DEPTH, MOTION, REACTIVE, OUTPUT,
		LUMA, LAST_LUMA, LAST_ACCUMULATION, NEXT_ACCUMULATION, LAST_LUMA_HISTORY, NEXT_LUMA_HISTORY, LAST_UPSCALED, NEXT_UPSCALED,
		DILATED_MOTION, DILATED_DEPTH, PREVIOUS_DEPTH, FARTHEST_DEPTH, FARTHEST_DEPTH_HALF, SHADING_CHANGE, LOCKS, REACTIVE_MASKS, FRAME_INFO, ATOMIC, ZERO,
		MIPS, MIP_0, MIP_1, MIP_2, MIP_3, MIP_4, MIP_5;

		/** AMD keeps both in one image: the farthest depth is not needed any more when the instability is written. */
		static final Slot INSTABILITY = FARTHEST_DEPTH;
	}

	private enum Constants { NONE, SPD, RCAS }

	/** The passes in their order, with what is at their bindings: first what they sample, then what they write, then the constants. */
	private enum Pass {
		PREPARE_INPUTS(List.of(Slot.MOTION, Slot.DEPTH, Slot.COLOR, Slot.HAND_DEPTH),
			List.of(Slot.DILATED_MOTION, Slot.DILATED_DEPTH, Slot.PREVIOUS_DEPTH, Slot.FARTHEST_DEPTH, Slot.LUMA), Constants.NONE),
		LUMA_PYRAMID(List.of(Slot.LUMA, Slot.FARTHEST_DEPTH),
			List.of(Slot.ATOMIC, Slot.FRAME_INFO, Slot.MIP_0, Slot.MIP_1, Slot.MIP_2, Slot.MIP_3, Slot.MIP_4, Slot.MIP_5, Slot.FARTHEST_DEPTH_HALF), Constants.SPD),
		SHADING_CHANGE_PYRAMID(List.of(Slot.LUMA, Slot.LAST_LUMA, Slot.DILATED_MOTION, Slot.FRAME_INFO),
			List.of(Slot.ATOMIC, Slot.MIP_0, Slot.MIP_1, Slot.MIP_2, Slot.MIP_3, Slot.MIP_4, Slot.MIP_5), Constants.SPD),
		SHADING_CHANGE(List.of(Slot.MIPS), List.of(Slot.SHADING_CHANGE), Constants.NONE),
		PREPARE_REACTIVITY(List.of(Slot.PREVIOUS_DEPTH, Slot.DILATED_MOTION, Slot.DILATED_DEPTH, Slot.REACTIVE, Slot.ZERO, Slot.LAST_ACCUMULATION,
			Slot.SHADING_CHANGE, Slot.LUMA, Slot.FRAME_INFO, Slot.LAST_LUMA_HISTORY),
			List.of(Slot.REACTIVE_MASKS, Slot.LOCKS, Slot.NEXT_ACCUMULATION, Slot.NEXT_LUMA_HISTORY, Slot.INSTABILITY), Constants.NONE),
		// the fifth input is a table for the Lanczos filter, which only another way of filtering reads
		ACCUMULATE(List.of(Slot.FRAME_INFO, Slot.REACTIVE_MASKS, Slot.DILATED_MOTION, Slot.LAST_UPSCALED, Slot.ZERO, Slot.FARTHEST_DEPTH_HALF, Slot.LUMA,
			Slot.INSTABILITY, Slot.COLOR), List.of(Slot.NEXT_UPSCALED, Slot.OUTPUT, Slot.LOCKS), Constants.NONE),
		RCAS(List.of(Slot.FRAME_INFO, Slot.NEXT_UPSCALED), List.of(Slot.OUTPUT), Constants.RCAS);

		final List<Slot> sampled;
		final List<Slot> written;
		final Constants constants;

		Pass(List<Slot> sampled, List<Slot> written, Constants constants) {
			this.sampled = sampled;
			this.written = written;
			this.constants = constants;
		}

		String path() {
			return "fsr3upscaler/ffx_fsr3upscaler_" + name().toLowerCase(Locale.ROOT) + "_pass.glsl";
		}
	}

	/** What the pack and the runtime hand over: views of what is read, {@code reactive} 0 without a mask, and of what is written. */
	record Views(long color, long depth, long handDepth, long motion, long reactive, long output) {}

	private final VulkanDevice device;
	private final VkDevice vk;
	private final long[] setLayouts = new long[Pass.values().length];
	private final long[] pipelineLayouts = new long[Pass.values().length];
	private final long[] pipelines = new long[Pass.values().length];
	private final long samplerNearest;
	private final long samplerLinear;
	private final long uniformBuffer;
	private final ByteBuffer uniforms = MemoryUtil.memCalloc(UNIFORM_BYTES);

	private int renderWidth;
	private int renderHeight;
	private int width;
	private int height;
	/** By slot, the image for even and odd frames of FSR. */
	private final Map<Slot, GpuImage[]> images = new EnumMap<>(Slot.class);
	/** By pass, the pack's parity and FSR's. */
	private final long[][][] sets = new long[Pass.values().length][2][2];
	private boolean fresh;
	private int frame;

	/** Whether the GPU can write all formats FSR keeps its images in, enough images in one pass, and has room for its workgroups. */
	public static boolean supported(VulkanDevice device) {
		GpuLimits limits = GpuLimits.of(device.vkDevice());
		if (limits.workgroupSize()[0] < LARGEST_GROUP || limits.workgroupInvocations() < LARGEST_GROUP) {
			return false;
		}
		for (Pass pass : Pass.values()) {
			if (pass.written.size() > limits.storageImages()) {
				return false;
			}
		}
		for (int format : new int[] {VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16_SFLOAT, VK_FORMAT_R16G16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT}) {
			if (!VkBridge.hasFormatFeatures(device.vkDevice(), format, VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)) {
				return false;
			}
		}
		return VkBridge.hasFormatFeatures(device.vkDevice(), VK_FORMAT_R32_UINT, VK_FORMAT_FEATURE_STORAGE_IMAGE_ATOMIC_BIT);
	}

	/** After how many frames the jitter starts over: more of them the more pixels each one has to fill. */
	public static int jitterPhases(int renderWidth, int displayWidth) {
		float ratio = (float) displayWidth / renderWidth;
		return Math.max(1, (int) (8.0F * ratio * ratio));
	}

	/**
	 * What to add to the mip level of textures in the world: the enlarged picture has more detail than one frame drawn smaller. AMD
	 * advises 1 instead of 0.5, but then grass and other busy pixel art gets grainy far away.
	 */
	static float mipBias(int renderWidth, int displayWidth) {
		return (float) (Math.log((double) renderWidth / displayWidth) / Math.log(2.0)) - 0.5F;
	}

	/** {@code outputFormat}: GLSL's name of the output's format. */
	Fsr(VulkanDevice device, String outputFormat, List<Runnable> destroyers, PipelineBuilds builds) {
		this.device = device;
		this.vk = device.vkDevice();
		destroyers.add(() -> MemoryUtil.memFree(this.uniforms));
		this.samplerNearest = VkBridge.createSampler(this.vk, true, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, VK_LOD_CLAMP_NONE);
		destroyers.add(() -> vkDestroySampler(this.vk, this.samplerNearest, null));
		this.samplerLinear = VkBridge.createSampler(this.vk, false, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, VK_LOD_CLAMP_NONE);
		destroyers.add(() -> vkDestroySampler(this.vk, this.samplerLinear, null));
		this.uniformBuffer = createUniformBuffer(destroyers);
		for (Pass pass : Pass.values()) {
			long layout = createLayout(pass, destroyers);
			builds.add(() -> createPipeline(pass, layout, outputFormat), pipeline -> this.pipelines[pass.ordinal()] = pipeline);
		}
	}

	private long createUniformBuffer(List<Runnable> destroyers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default()
				.size(UNIFORM_BYTES)
				.usage(VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(this.device.vma(), info, alloc, buffer, allocation, null), "vmaCreateBuffer");
			long b = buffer.get(0);
			long a = allocation.get(0);
			destroyers.add(() -> vmaDestroyBuffer(this.device.vma(), b, a));
			return b;
		}
	}

	private static ByteBuffer compile(Pass pass, String outputFormat) throws PackError {
		String text = source(pass.path(), "");
		int body = text.indexOf('\n', text.indexOf("#version")) + 1;
		text = text.substring(0, body) + DEFINES + "#define LUMARIS_OUTPUT_FORMAT " + outputFormat + "\n" + text.substring(body);
		return ShaderCompiler.compileInternal("<fsr:" + pass.name().toLowerCase(Locale.ROOT) + ">", text, ShaderCompiler.Stage.COMPUTE);
	}

	private long createLayout(Pass pass, List<Runnable> destroyers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			int index = pass.ordinal();
			int images = pass.sampled.size() + pass.written.size();
			int buffers = pass.constants == Constants.NONE ? 1 : 2;
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(images + buffers + 2, stack);
			for (int i = 0; i < bindings.capacity(); i++) {
				int type = i < pass.sampled.size() ? VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE : i < images ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
					: i < images + buffers ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_SAMPLER;
				bindings.get(i).binding(i < images + buffers ? i : SAMPLER_BINDING + i - images - buffers).descriptorType(type).descriptorCount(1)
					.stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			}
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long setLayout = out.get(0);
			this.setLayouts[index] = setLayout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, setLayout, null));
			VkBridge.check(vkCreatePipelineLayout(this.vk, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().setLayoutCount(1)
				.pSetLayouts(stack.longs(setLayout)), null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			this.pipelineLayouts[index] = layout;
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, layout, null));
			return layout;
		}
	}

	private long createPipeline(Pass pass, long layout, String outputFormat) throws PackError {
		ByteBuffer spirv = compile(pass, outputFormat);
		long module = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			module = Pipelines.module(this.vk, spirv);
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default().layout(layout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
				.stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")));
			VkBridge.check(Pipelines.compute(this.vk, info, out), "vkCreateComputePipelines");
			return out.get(0);
		} finally {
			if (module != 0L) {
				Pipelines.destroyModule(this.vk, module);
			}
			MemoryUtil.memFree(spirv);
		}
	}

	/** A file of AMD's with its includes put in their places. They are looked for next to the file, then at the top. */
	private static String source(String path, String directory) throws PackError {
		String found = Fsr.class.getResource(SOURCES + directory + path) != null ? directory + path : path;
		String text;
		try (InputStream in = Fsr.class.getResourceAsStream(SOURCES + found)) {
			if (in == null) {
				throw new PackError(null, "Lumaris's own file " + found + " is missing");
			}
			text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new PackError("cannot read Lumaris's own file " + found + ": " + e, e);
		}
		String next = found.substring(0, found.lastIndexOf('/') + 1);
		StringBuilder out = new StringBuilder();
		for (String line : text.split("\n")) {
			String trimmed = line.strip();
			if (trimmed.startsWith("#include")) {
				String name = trimmed.substring(trimmed.indexOf('"') + 1, trimmed.lastIndexOf('"'));
				if (!LEFT_OUT.contains(name)) {
					out.append(source(name, next));
				}
			} else {
				out.append(line);
			}
			out.append('\n');
		}
		return out.toString();
	}

	/**
	 * Makes what depends on the sizes. {@code views}: for even and odd frames of the pack; {@code destroyers} are run before the next call.
	 */
	void resize(int renderWidth, int renderHeight, int width, int height, Views[] views, List<Runnable> destroyers) {
		this.renderWidth = renderWidth;
		this.renderHeight = renderHeight;
		this.width = width;
		this.height = height;
		this.fresh = true;
		this.images.clear();
		int halfWidth = Math.max(1, renderWidth / 2);
		int halfHeight = Math.max(1, renderHeight / 2);
		pair(Slot.LUMA, Slot.LAST_LUMA, renderWidth, renderHeight, VK_FORMAT_R16_SFLOAT, destroyers);
		pair(Slot.LAST_ACCUMULATION, Slot.NEXT_ACCUMULATION, renderWidth, renderHeight, VK_FORMAT_R8_UNORM, destroyers);
		pair(Slot.LAST_LUMA_HISTORY, Slot.NEXT_LUMA_HISTORY, renderWidth, renderHeight, VK_FORMAT_R16G16B16A16_SFLOAT, destroyers);
		pair(Slot.LAST_UPSCALED, Slot.NEXT_UPSCALED, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, destroyers);
		single(Slot.DILATED_MOTION, renderWidth, renderHeight, VK_FORMAT_R16G16_SFLOAT, 1, destroyers);
		single(Slot.DILATED_DEPTH, renderWidth, renderHeight, VK_FORMAT_R32_SFLOAT, 1, destroyers);
		single(Slot.PREVIOUS_DEPTH, renderWidth, renderHeight, VK_FORMAT_R32_UINT, 1, destroyers);
		single(Slot.FARTHEST_DEPTH, renderWidth, renderHeight, VK_FORMAT_R16_SFLOAT, 1, destroyers);
		single(Slot.FARTHEST_DEPTH_HALF, halfWidth, halfHeight, VK_FORMAT_R16_SFLOAT, 1, destroyers);
		single(Slot.SHADING_CHANGE, halfWidth, halfHeight, VK_FORMAT_R8_UNORM, 1, destroyers);
		single(Slot.LOCKS, width, height, VK_FORMAT_R8_UNORM, 1, destroyers);
		single(Slot.REACTIVE_MASKS, renderWidth, renderHeight, VK_FORMAT_R8G8B8A8_UNORM, 1, destroyers);
		single(Slot.FRAME_INFO, 1, 1, VK_FORMAT_R32G32B32A32_SFLOAT, 1, destroyers);
		single(Slot.ATOMIC, 1, 1, VK_FORMAT_R32_UINT, 1, destroyers);
		single(Slot.ZERO, 1, 1, VK_FORMAT_R8_UNORM, 1, destroyers);
		single(Slot.MIPS, halfWidth, halfHeight, VK_FORMAT_R16G16_SFLOAT, GpuImage.fullMipChain(halfWidth, halfHeight, 1), destroyers);
		createSets(views, destroyers);
	}

	private void single(Slot slot, int width, int height, int format, int mips, List<Runnable> destroyers) {
		GpuImage image = GpuImage.create(this.device, width, height, 1, false, format,
			VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, 0, mips);
		destroyers.add(() -> image.destroy(this.device));
		this.images.put(slot, new GpuImage[] {image, image});
	}

	private void pair(Slot first, Slot second, int width, int height, int format, List<Runnable> destroyers) {
		single(first, width, height, format, 1, destroyers);
		single(second, width, height, format, 1, destroyers);
		GpuImage a = image(first, 0);
		GpuImage b = image(second, 0);
		this.images.put(first, new GpuImage[] {a, b});
		this.images.put(second, new GpuImage[] {b, a});
	}

	private GpuImage image(Slot slot, int parity) {
		return this.images.get(slot)[parity];
	}

	private void createSets(Views[] views, List<Runnable> destroyers) {
		int passes = Pass.values().length;
		int count = passes * 4;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(4, stack);
			sizes.get(0).type(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).descriptorCount(count * 9);
			sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(count * 9);
			sizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(count * 2);
			sizes.get(3).type(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(count * 2);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorPool(this.vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(count).pPoolSizes(sizes), null, out),
				"vkCreateDescriptorPool");
			long pool = out.get(0);
			destroyers.add(() -> vkDestroyDescriptorPool(this.vk, pool, null));
			for (Pass pass : Pass.values()) {
				for (int packParity = 0; packParity < 2; packParity++) {
					for (int parity = 0; parity < 2; parity++) {
						try (MemoryStack inner = stack.push()) {
							this.sets[pass.ordinal()][packParity][parity] = createSet(inner, pool, pass, views[packParity], parity);
						}
					}
				}
			}
		}
	}

	private long createSet(MemoryStack stack, long pool, Pass pass, Views views, int parity) {
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkAllocateDescriptorSets(this.vk, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool)
			.pSetLayouts(stack.longs(this.setLayouts[pass.ordinal()])), out), "vkAllocateDescriptorSets");
		long set = out.get(0);
		int images = pass.sampled.size() + pass.written.size();
		int buffers = pass.constants == Constants.NONE ? 1 : 2;
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(images + buffers + 2, stack);
		for (int i = 0; i < images; i++) {
			boolean sampled = i < pass.sampled.size();
			Slot slot = sampled ? pass.sampled.get(i) : pass.written.get(i - pass.sampled.size());
			writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
				.descriptorType(sampled ? VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
				.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view(stack, slot, views, parity)).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		}
		for (int i = 0; i < buffers; i++) {
			int offset = i == 0 ? CONSTANTS : pass.constants == Constants.SPD ? SPD_CONSTANTS : RCAS_CONSTANTS;
			writes.get(images + i).sType$Default().dstSet(set).dstBinding(images + i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(offset).range(i == 0 ? CONSTANTS_SIZE : SMALL_CONSTANTS_SIZE));
		}
		for (int i = 0; i < 2; i++) {
			writes.get(images + buffers + i).sType$Default().dstSet(set).dstBinding(SAMPLER_BINDING + i).descriptorCount(1)
				.descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER)
				.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(i == 0 ? this.samplerNearest : this.samplerLinear));
		}
		vkUpdateDescriptorSets(this.vk, writes, null);
		return set;
	}

	private long view(MemoryStack stack, Slot slot, Views views, int parity) {
		return switch (slot) {
			case COLOR -> views.color;
			case DEPTH -> views.depth;
			case HAND_DEPTH -> views.handDepth;
			case MOTION -> views.motion;
			case REACTIVE -> views.reactive != 0L ? views.reactive : image(Slot.ZERO, 0).view;
			case OUTPUT -> views.output;
			// a small window has fewer levels: then nothing writes the last ones
			case MIP_0, MIP_1, MIP_2, MIP_3, MIP_4, MIP_5 -> image(Slot.MIPS, 0).view(this.device, stack, slot.ordinal() - Slot.MIP_0.ordinal());
			default -> image(slot, parity).view;
		};
	}

	/**
	 * Records all passes. The caller has made what the pack and the runtime hand over readable by compute shaders, and the output writable;
	 * afterwards the output is written by a compute shader. {@code reset}: earlier frames show something else.
	 */
	void record(VkCommandBuffer cmd, FrameData data, int packParity, boolean reset) {
		boolean restart = reset || this.fresh;
		this.frame = restart ? 0 : this.frame + 1;
		int parity = this.frame & 1;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (this.fresh) {
				initialize(cmd, stack);
				this.fresh = false;
			}
			if (restart) {
				for (Slot slot : List.of(Slot.LUMA, Slot.LAST_LUMA, Slot.LAST_ACCUMULATION, Slot.NEXT_ACCUMULATION, Slot.LAST_LUMA_HISTORY,
					Slot.NEXT_LUMA_HISTORY, Slot.LAST_UPSCALED, Slot.NEXT_UPSCALED, Slot.LOCKS, Slot.ZERO)) {
					clear(cmd, stack, slot, 0.0F, 0.0F);
				}
				clear(cmd, stack, Slot.FRAME_INFO, -1.0F, 1.0F);
			}
			// all bits zero: also the farthest depth there is, for the depth of the last frame
			clear(cmd, stack, Slot.PREVIOUS_DEPTH, 0.0F, 0.0F);
			clear(cmd, stack, Slot.ATOMIC, 0.0F, 0.0F);
			clear(cmd, stack, Slot.MIPS, 0.0F, 0.0F);
			writeConstants(data);
			vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, this.uniforms);
			barrier(cmd, stack, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
			for (Pass pass : Pass.values()) {
				int index = pass.ordinal();
				if (index > 0) {
					// each one reads what one before it wrote
					barrier(cmd, stack, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
				}
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelines[index]);
				vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayouts[index], 0, stack.longs(this.sets[index][packParity][parity]), null);
				switch (pass) {
					case LUMA_PYRAMID, SHADING_CHANGE_PYRAMID -> dispatch(cmd, this.renderWidth, this.renderHeight, 64);
					case SHADING_CHANGE -> dispatch(cmd, this.renderWidth / 2, this.renderHeight / 2, 8);
					case ACCUMULATE -> dispatch(cmd, this.width, this.height, 8);
					case RCAS -> dispatch(cmd, this.width, this.height, 16);
					default -> dispatch(cmd, this.renderWidth, this.renderHeight, 8);
				}
			}
		}
	}

	private static void dispatch(VkCommandBuffer cmd, int width, int height, int group) {
		vkCmdDispatch(cmd, Math.max(1, (width + group - 1) / group), Math.max(1, (height + group - 1) / group), 1);
	}

	private static void barrier(VkCommandBuffer cmd, MemoryStack stack, int stage, int access) {
		try (MemoryStack inner = stack.push()) {
			VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, inner).sType$Default().srcAccessMask(access)
				.dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_UNIFORM_READ_BIT);
			vkCmdPipelineBarrier(cmd, stage, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null);
		}
	}

	private void initialize(VkCommandBuffer cmd, MemoryStack stack) {
		List<GpuImage> all = this.images.values().stream().map(pair -> pair[0]).toList();
		VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(all.size(), stack);
		for (int i = 0; i < all.size(); i++) {
			barriers.get(i).sType$Default()
				.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
				.oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
				.newLayout(VK_IMAGE_LAYOUT_GENERAL)
				.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.image(all.get(i).image);
			barriers.get(i).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(1);
		}
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barriers);
	}

	private void clear(VkCommandBuffer cmd, MemoryStack stack, Slot slot, float r, float g) {
		try (MemoryStack inner = stack.push()) {
			VkClearColorValue color = VkClearColorValue.calloc(inner).float32(0, r).float32(1, g);
			VkImageSubresourceRange range = VkImageSubresourceRange.calloc(inner).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(1);
			vkCmdClearColorImage(cmd, image(slot, 0).image, VK_IMAGE_LAYOUT_GENERAL, color, range);
		}
	}

	private void writeConstants(FrameData data) {
		ByteBuffer b = this.uniforms;
		int o = CONSTANTS;
		// this frame's and the last one's sizes, then the largest ones: a change of size makes everything anew
		for (int i = 0; i < 6; i++) {
			boolean display = i == 2 || i == 3 || i == 5;
			b.putInt(o + i * 8, display ? this.width : this.renderWidth).putInt(o + i * 8 + 4, display ? this.height : this.renderHeight);
		}
		// distance = [1] / (depth - [0]); of the hand's projection, which has the world's planes and no view bobbing in it
		Matrix4f planes = data.handProjection;
		b.putFloat(o + 48, -planes.m22()).putFloat(o + 52, planes.m32());
		float tanX = 1.0F / data.projection.m00();
		b.putFloat(o + 56, tanX).putFloat(o + 60, 1.0F / data.projection.m11());
		data.jitter.get(o + 64, b);
		// motion_vectors are what FSR wants: the last frame's place minus this one's, in parts of the image, without the jitter
		b.putFloat(o + 80, 1.0F).putFloat(o + 84, 1.0F);
		b.putFloat(o + 88, (float) this.renderWidth / this.width).putFloat(o + 92, (float) this.renderHeight / this.height);
		b.putFloat(o + 96, 0.0F).putFloat(o + 100, 0.0F);
		b.putFloat(o + 104, tanX).putFloat(o + 108, jitterPhases(this.renderWidth, this.width));
		b.putFloat(o + 112, Math.clamp(data.deltaTime, 0.0F, 1.0F));
		// change of exposure, metres per block
		b.putFloat(o + 116, 1.0F).putFloat(o + 120, 1.0F);
		b.putFloat(o + 124, this.frame);
		// AMD's defaults: velocity factor, reactiveness, shading change, accumulation per frame, least accumulation where something was uncovered
		b.putFloat(o + 128, 1.0F).putFloat(o + 132, 1.0F).putFloat(o + 136, 1.0F).putFloat(o + 140, 1.0F / 3.0F).putFloat(o + 144, -1.0F / 3.0F);

		o = SPD_CONSTANTS;
		int levels = Math.min(31 - Integer.numberOfLeadingZeros(Math.max(this.renderWidth, this.renderHeight)), 12);
		b.putInt(o, levels).putInt(o + 4, ((this.renderWidth + 63) / 64) * ((this.renderHeight + 63) / 64));
		b.putInt(o + 8, 0).putInt(o + 12, 0).putInt(o + 16, this.renderWidth).putInt(o + 20, this.renderHeight);

		o = RCAS_CONSTANTS;
		float sharpness = (float) Math.pow(2.0, 2.0 * SHARPNESS - 2.0);
		int half = Float.floatToFloat16(sharpness) & 0xFFFF;
		b.putInt(o, Float.floatToRawIntBits(sharpness)).putInt(o + 4, half | half << 16);
	}
}
