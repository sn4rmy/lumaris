package io.github.sn4rmy.refract.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.mixin.DrawIndirectAccessor;
import io.github.sn4rmy.refract.mixin.VulkanGpuSamplerAccessor;
import io.github.sn4rmy.refract.pack.PackDefinition;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.shader.ShaderInterface;
import io.github.sn4rmy.refract.shadow.ShadowSections;
import io.github.sn4rmy.refract.shadow.ShadowVolume;
import io.github.sn4rmy.refract.terrain.ExternalTerrain;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.pipeline.variant.TerrainRenderPipelineVariant;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the game's terrain with a pack's shaders, from the game's own chunk buffers. Three uses:
 * <ul>
 * <li>terrain pass: replays the opaque indirect draws the game prepared for the camera this frame, into the pack's targets and the
 * game's depth buffer, before the game's main pass (which then skips its own opaque terrain);</li>
 * <li>shadow pass: draws the opaque sections inside the shadow frustum (own list and indirect commands, see {@link ShadowSections})
 * into {@code shadow_depth};</li>
 * <li>translucent pass: replays the translucent layer's draws (back to front, sorted indices) blended into the pack's layer, after the
 * game's frame (which then skips its own translucent terrain).</li>
 * </ul>
 * When another mod draws the terrain ({@link ExternalTerrain}, e.g. Sodium), the terrain pass draws that mod's sections from its
 * meshes instead, with the matching {@code <refract_terrain.glsl>} and vertex input.
 */
final class TerrainDraw {
	/** std140 RefractTerrain: two mat4, ivec4, vec4, ivec4. */
	static final int UNIFORM_SIZE = 2 * 64 + 3 * 16;
	/** The shadow pass keeps one RefractTerrain per cascade, this far apart (the largest minUniformBufferOffsetAlignment Vulkan allows). */
	static final int UNIFORM_STRIDE = 256;
	/** Instance data per chunk section: ivec3 position, float visibility, ivec2 buffer offsets (DynamicGpuData.ChunkSectionInfo). */
	private static final int SECTION_INFO_STRIDE = 24;
	private static final int DRAW_COMMAND_STRIDE = 20;
	private static final int TEXEL_SIZE = 16;
	private static final int SPEC_ID_CUTOUT = 1000;

	enum Mode {
		TERRAIN, SHADOW, TRANSLUCENT;

		/** The game's layers this mode draws; for an {@link ExternalTerrain} the index is the layer number it is asked for. */
		ChunkSectionLayer[] layers(boolean shadowTranslucent) {
			if (this == TRANSLUCENT) {
				return new ChunkSectionLayer[] {ChunkSectionLayer.TRANSLUCENT};
			}
			return this == SHADOW && shadowTranslucent ? ShadowSections.LAYERS_TRANSLUCENT : ShadowSections.LAYERS;
		}

		int externalLayer(int index) {
			return this == TRANSLUCENT ? ExternalTerrain.TRANSLUCENT : index;
		}
	}

	/** Draws sharing buffers: {@code drawCount} indirect commands at {@code commandOffset} of {@code commandBuffer}. */
	private record DrawGroup(int layer, GpuBufferSlice vertexBuffer, @Nullable GpuBuffer indexBuffer, long indexOffset,
		@Nullable IndexType indexType, long commandBuffer, long commandOffset, int drawCount) {}

	private final VulkanDevice device;
	private final VkDevice vk;
	private final Mode mode;
	private final boolean shadow;
	private final ChunkSectionLayer[] layers;
	final long setLayout;
	final long uniformBuffer;
	final Barriers.State uniformSync = new Barriers.State();
	private final ByteBuffer uniformBytes;
	private final long[] pipelines;
	/** Shadow pass with a multiplying translucent program: the translucent layer again, depth only (colour came from the first draw). */
	private long translucentDepthPipeline;
	private final List<Runnable> destroyers;
	/** Instance data and indirect commands built on the CPU each frame: shadow pass, and terrain pass with an external renderer. */
	private @Nullable HostRing shadowBuffers;
	private final @Nullable ExternalTerrain external;
	private final IntArrayList externalInstances = new IntArrayList();
	private final IntArrayList externalCommands = new IntArrayList();
	private boolean loggedExternalWait;
	private final ShadowSections shadowSections = new ShadowSections();
	private boolean loggedShadowSections;
	private static boolean warnedNoCapture;
	private static boolean warnedNoShadowTerrain;

	static String header() {
		ExternalTerrain external = ExternalTerrain.active();
		if (external != null) {
			return external.terrainHeader();
		}
		TerrainRenderPipelineVariant v = TerrainRenderPipelineVariant.SOLID;
		return ShaderCompiler.terrainHeader(v.vertexFaceSize() / TEXEL_SIZE, v.vertexBakedFaceSize() / TEXEL_SIZE, v.vertexBakedFaceSize() / 4 / TEXEL_SIZE);
	}

	TerrainDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode) {
		this(device, destroyers, mode, false);
	}

	/** {@code shadowTranslucent}: the shadow pass has a translucent program, so it also draws the translucent layer. */
	TerrainDraw(VulkanDevice device, List<Runnable> destroyers, Mode mode, boolean shadowTranslucent) {
		this.device = device;
		this.vk = device.vkDevice();
		this.mode = mode;
		this.shadow = mode == Mode.SHADOW;
		this.layers = mode.layers(shadowTranslucent);
		this.pipelines = new long[this.layers.length];
		this.destroyers = destroyers;
		this.uniformBytes = MemoryUtil.memCalloc(UNIFORM_SIZE);
		destroyers.add(() -> MemoryUtil.memFree(this.uniformBytes));
		// pack shaders are compiled against the external header, so both passes need its vertex input
		this.external = ExternalTerrain.active();
		if (this.shadow || this.external != null) {
			HostRing ring = new HostRing(device, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			this.shadowBuffers = ring;
			destroyers.add(ring::destroy);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(4, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, info, null, out), "vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.setLayout = layout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));

			VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
				.size(this.shadow ? (long) UNIFORM_STRIDE * FrameData.MAX_CASCADES : UNIFORM_SIZE)
				.usage(VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(device.vma(), bufferInfo, alloc, buffer, allocation, null), "vmaCreateBuffer");
			long b = buffer.get(0);
			long a = allocation.get(0);
			this.uniformBuffer = b;
			destroyers.add(() -> vmaDestroyBuffer(device.vma(), b, a));
		}
	}

	/**
	 * Terrain pass: the color targets and the game's depth are cleared (depth to 0, reverse-Z), then written. Shadow pass: no color
	 * targets, the depth target is cleared to 1 and written. Translucent pass: the colour targets are cleared, the depth (a copy of the
	 * scene's) is loaded.
	 */
	long renderPass(List<Integer> colorFormats, int depthFormat, Consumer<Long> register) {
		return renderPass(this.vk, colorFormats, depthFormat, true, this.mode != Mode.TRANSLUCENT, register);
	}

	/** Colour targets and a depth target, all cleared ({@code clear}: colour to 0, depth to the clear value) or all loaded. */
	static long renderPass(VkDevice vk, List<Integer> colorFormats, int depthFormat, boolean clear, Consumer<Long> register) {
		return renderPass(vk, colorFormats, depthFormat, clear, clear, register);
	}

	static long renderPass(VkDevice vk, List<Integer> colorFormats, int depthFormat, boolean clearColor, boolean clearDepth, Consumer<Long> register) {
		int loadOp = clearColor ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int count = colorFormats.size();
			VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(count + 1, stack);
			VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(Math.max(1, count), stack);
			for (int i = 0; i < count; i++) {
				attachments.get(i)
					.format(colorFormats.get(i))
					.samples(VK_SAMPLE_COUNT_1_BIT)
					.loadOp(loadOp)
					.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
					.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
					.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
					.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
					.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
				refs.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_GENERAL);
			}
			attachments.get(count)
				.format(depthFormat)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.loadOp(clearDepth ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
				.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
				.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
				.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
				.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
				.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
			VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack).attachment(count).layout(VK_IMAGE_LAYOUT_GENERAL);
			VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
			subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(count).pDepthStencilAttachment(depthRef);
			if (count > 0) {
				subpass.get(0).pColorAttachments(refs);
			}
			VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments).pSubpasses(subpass);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateRenderPass(vk, info, null, out), "vkCreateRenderPass");
			long renderPass = out.get(0);
			register.accept(renderPass);
			return renderPass;
		}
	}

	/** Which draws of the shadow pass to record: the opaque layers, the translucent layer, or its depth-only second draw. */
	enum Phase { ALL, OPAQUE, TRANSLUCENT, TRANSLUCENT_DEPTH }

	/** True if the shadow pass draws a translucent layer with its own program. */
	boolean hasTranslucentLayer() {
		return this.shadow && this.layers[this.layers.length - 1] == ChunkSectionLayer.TRANSLUCENT;
	}

	/** True if the translucent layer multiplies into the colour targets and needs the depth-only second draw. */
	boolean translucentMultiplies() {
		return this.translucentDepthPipeline != 0L;
	}

	/** The pipeline for a layer's draws in a phase, or 0 if the phase skips that layer. */
	private long pipelineFor(int layer, Phase phase) {
		boolean translucent = this.shadow && this.layers[layer] == ChunkSectionLayer.TRANSLUCENT;
		return switch (phase) {
			case ALL -> this.pipelines[layer];
			case OPAQUE -> translucent ? 0L : this.pipelines[layer];
			case TRANSLUCENT -> translucent ? this.pipelines[layer] : 0L;
			case TRANSLUCENT_DEPTH -> translucent ? this.translucentDepthPipeline : 0L;
		};
	}

	/** How a pipeline writes its colour targets. */
	private enum Blend { NONE, OVER, MULTIPLY, DEPTH_ONLY }

	/**
	 * One pipeline per layer, with the layer's alpha threshold (0 for solid) as specialization constant 1000. The shadow pass draws its
	 * translucent layer with the pass's translucent program.
	 */
	void createPipelines(Pass pass, ShaderCompiler compiler, ShaderInterface shaders, long pipelineLayout, long renderPass, ByteBuffer optionSpecData, int optionCount,
		Consumer<Long> register) throws PackError {
		PackDefinition.Program main = new PackDefinition.Program(pass.vertex(), pass.fragment());
		PackDefinition.Program translucent = this.shadow && pass.shadow() != null ? pass.shadow().translucent() : null;
		boolean multiply = translucent != null && pass.shadow().multiply();
		List<Long> modules = new ArrayList<>();
		shaders.texelBuffer(2, 0, "the terrain data", "usamplerBuffer", true).texture(2, 1, "the block atlas", false, false)
			.texture(2, 2, "the lightmap", false, false).uniforms(2, 3, "the terrain uniforms", UNIFORM_SIZE);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (VkVertexInputAttributeDescription attribute : vertexInput(stack).pVertexAttributeDescriptions()) {
				shaders.attribute(attribute.location(), attribute.format());
			}
		}
		try {
			long[] mainModules = modules(compiler, shaders, main, modules);
			long[] translucentModules = translucent != null ? modules(compiler, shaders, translucent, modules) : mainModules;
			for (int i = 0; i < this.layers.length; i++) {
				TerrainRenderPipelineVariant variant = switch (this.layers[i]) {
					case CUTOUT -> TerrainRenderPipelineVariant.CUTOUT;
					case TRANSLUCENT -> TerrainRenderPipelineVariant.TRANSLUCENT;
					default -> TerrainRenderPipelineVariant.SOLID;
				};
				float cutout = variant.hasAlphaCutout() ? variant.alphaCutoutThreshold() : 0.0F;
				boolean shadowTranslucent = this.shadow && this.layers[i] == ChunkSectionLayer.TRANSLUCENT;
				long[] m = shadowTranslucent ? translucentModules : mainModules;
				Blend blend = this.mode == Mode.TRANSLUCENT ? Blend.OVER : shadowTranslucent && multiply ? Blend.MULTIPLY : Blend.NONE;
				this.pipelines[i] = createPipeline(pass, m[0], m[1], pipelineLayout, renderPass, optionSpecData, optionCount, cutout, blend);
				register.accept(this.pipelines[i]);
				if (shadowTranslucent && multiply) {
					this.translucentDepthPipeline = createPipeline(pass, m[0], m[1], pipelineLayout, renderPass, optionSpecData, optionCount, cutout,
						Blend.DEPTH_ONLY);
					register.accept(this.translucentDepthPipeline);
				}
			}
		} finally {
			for (long module : modules) {
				vkDestroyShaderModule(this.vk, module, null);
			}
		}
	}

	private long[] modules(ShaderCompiler compiler, ShaderInterface shaders, PackDefinition.Program program, List<Long> created) throws PackError {
		ByteBuffer vertexSpirv = compiler.compile(program.vertex(), ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		try {
			fragmentSpirv = compiler.compile(program.fragment(), ShaderCompiler.Stage.FRAGMENT);
			shaders.checkGraphics(compiler, program.vertex(), vertexSpirv, program.fragment(), fragmentSpirv);
			long vertexModule = shaderModule(vertexSpirv);
			created.add(vertexModule);
			long fragmentModule = shaderModule(fragmentSpirv);
			created.add(fragmentModule);
			return new long[] {vertexModule, fragmentModule};
		} finally {
			MemoryUtil.memFree(vertexSpirv);
			if (fragmentSpirv != null) {
				MemoryUtil.memFree(fragmentSpirv);
			}
		}
	}

	private VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack) {
		if (this.external != null) {
			return this.external.vertexInput(stack);
		}
		VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
		binding.get(0).binding(0).stride(SECTION_INFO_STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
		VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(3, stack);
		attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SINT).offset(0);
		attributes.get(1).location(1).binding(0).format(VK_FORMAT_R32_SFLOAT).offset(12);
		attributes.get(2).location(2).binding(0).format(VK_FORMAT_R32G32_SINT).offset(16);
		return VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
			.pVertexBindingDescriptions(binding)
			.pVertexAttributeDescriptions(attributes);
	}

	private long shaderModule(ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateShaderModule(this.vk, info, null, out), "vkCreateShaderModule");
			return out.get(0);
		}
	}

	private long createPipeline(Pass pass, long vertexModule, long fragmentModule, long pipelineLayout, long renderPass, ByteBuffer optionSpecData,
		int optionCount, float cutout, Blend blendMode) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer specData = stack.calloc(4, optionCount * 4 + 4);
			MemoryUtil.memCopy(MemoryUtil.memAddress(optionSpecData), MemoryUtil.memAddress(specData), optionCount * 4L);
			specData.putFloat(optionCount * 4, cutout);
			VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(optionCount + 1, stack);
			for (int i = 0; i < optionCount; i++) {
				entries.get(i).constantID(i).offset(i * 4).size(4);
			}
			entries.get(optionCount).constantID(SPEC_ID_CUTOUT).offset(optionCount * 4).size(4);
			VkSpecializationInfo spec = VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(specData);

			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main")).pSpecializationInfo(spec);

			VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
				.topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL)
				.lineWidth(1.0F);
			VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true);
			if (this.shadow) {
				// both sides: thin geometry (leaves, plants, panes) must cast shadows whichever side faces the light
				raster.cullMode(VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_CLOCKWISE);
				// a multiplying translucent layer tints without hiding what lies further from the light; its depth comes from a second draw
				depth.depthWriteEnable(blendMode != Blend.MULTIPLY).depthCompareOp(VK_COMPARE_OP_LESS_OR_EQUAL);
			} else {
				// same culling and depth test as the game's terrain (reverse-Z); this depth is what the game draws everything else against
				raster.cullMode(VK_CULL_MODE_BACK_BIT).frontFace(VK_FRONT_FACE_CLOCKWISE);
				depth.depthWriteEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
			}
			VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
				.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			int count = colorOutputs(pass).size();
			VkPipelineColorBlendAttachmentState.Buffer blendAttachments = VkPipelineColorBlendAttachmentState.calloc(Math.max(1, count), stack);
			for (int i = 0; i < count; i++) {
				VkPipelineColorBlendAttachmentState state = blendAttachments.get(i);
				blendState(state, blendMode == Blend.OVER);
				if (blendMode == Blend.MULTIPLY) {
					state.blendEnable(true)
						.srcColorBlendFactor(VK_BLEND_FACTOR_DST_COLOR).dstColorBlendFactor(VK_BLEND_FACTOR_ZERO).colorBlendOp(VK_BLEND_OP_ADD)
						.srcAlphaBlendFactor(VK_BLEND_FACTOR_DST_ALPHA).dstAlphaBlendFactor(VK_BLEND_FACTOR_ZERO).alphaBlendOp(VK_BLEND_OP_ADD);
				} else if (blendMode == Blend.DEPTH_ONLY) {
					state.colorWriteMask(0);
				}
			}
			VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
			if (count > 0) {
				blend.pAttachments(blendAttachments);
			}
			VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
				.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pStages(stages)
				.pVertexInputState(vertexInput(stack))
				.pInputAssemblyState(assembly)
				.pViewportState(viewport)
				.pRasterizationState(raster)
				.pMultisampleState(multisample)
				.pDepthStencilState(depth)
				.pColorBlendState(blend)
				.pDynamicState(dynamic)
				.layout(pipelineLayout)
				.renderPass(renderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			int result = vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out);
			if (result != VK_SUCCESS) {
				throw new PackError(pass.fragment(), "pass '" + pass.name() + "': vkCreateGraphicsPipelines failed (VkResult " + result + ")");
			}
			return out.get(0);
		}
	}

	/** The outputs of a pass that are colour attachments (all but the depth outputs). */
	static List<String> colorOutputs(Pass pass) {
		return pass.outputs().stream().filter(out -> !out.equals(PackDefinition.TRANSLUCENT_DEPTH) && !out.equals(PackDefinition.SHADOW_DEPTH)
			&& !out.equals(PackDefinition.SHADOW_DEPTH_OPAQUE)).toList();
	}

	/** Writes all channels; {@code blend}: premultiplied "over" for colour and alpha, the translucent pass's rule (docs/FORMAT.md §4.8). */
	static void blendState(VkPipelineColorBlendAttachmentState state, boolean blend) {
		state.colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
		state.blendEnable(blend);
		if (blend) {
			state.srcColorBlendFactor(VK_BLEND_FACTOR_ONE).dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA).colorBlendOp(VK_BLEND_OP_ADD)
				.srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE).dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA).alphaBlendOp(VK_BLEND_OP_ADD);
		}
	}

	/** Records the terrain uniform update with the given matrices. Must happen outside a render pass. */
	void updateUniforms(VkCommandBuffer cmd, Matrix4f projection, Matrix4f modelView, FrameData frame) {
		updateUniforms(cmd, projection, modelView, frame, 0);
	}

	/** Offset of a cascade's RefractTerrain in {@link #uniformBuffer}. */
	static long uniformOffset(int cascade) {
		return (long) cascade * UNIFORM_STRIDE;
	}

	/** Shadow pass: the uniforms of one cascade. */
	void updateUniforms(VkCommandBuffer cmd, Matrix4f projection, Matrix4f modelView, FrameData frame, int cascade) {
		ByteBuffer b = this.uniformBytes;
		projection.get(0, b);
		modelView.get(64, b);
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		// w: entity programs of the terrain pass use each draw's own model-view (the game's decal offsets); the shadow pass does not
		b.putInt(128, bx).putInt(132, by).putInt(136, bz).putInt(140, this.shadow ? 0 : 1);
		b.putFloat(144, (float) (bx - frame.cameraX)).putFloat(148, (float) (by - frame.cameraY)).putFloat(152, (float) (bz - frame.cameraZ)).putFloat(156, 0.0F);
		b.putInt(160, cascade).putInt(164, 0).putInt(168, 0).putInt(172, 0);
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, uniformOffset(cascade), b);
	}

	/**
	 * Terrain and translucent pass: draws the captured camera terrain of this mode's layers inside the already begun render pass.
	 * Returns false if there was nothing to draw from (the game did not prepare terrain this frame, or not for the multi-draw-indirect
	 * path): the game then draws its own.
	 */
	boolean drawCaptured(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long lightmapSampler) {
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		if (captured == null || !(captured.sections() instanceof ChunkSectionsToRender.DrawIndirect indirect)) {
			if (!warnedNoCapture) {
				warnedNoCapture = true;
				String reason;
				if (FabricLoader.getInstance().isModLoaded("sodium")) {
					reason = "Sodium draws terrain with its own renderer";
				} else if (captured != null) {
					reason = "the game draws terrain without multi-draw indirect";
				} else {
					reason = "the game's terrain draws were not seen this frame";
				}
				RefractClient.LOGGER.warn("Terrain pass is not supported here ({}): its targets stay empty and the game draws its own terrain",
					reason);
			}
			return false;
		}
		DrawIndirectAccessor access = (DrawIndirectAccessor) (Object) indirect;
		GpuBufferSlice sectionInfos = access.refract$sectionInfos();
		if (sectionInfos.buffer() == null) {
			return true;
		}
		List<DrawGroup> groups = new ArrayList<>();
		for (int l = 0; l < this.layers.length; l++) {
			for (ChunkSectionsToRender.GpuMultiDrawIndexedIndirect group : access.refract$drawGroups().get(this.layers[l])) {
				if (group.drawCount() <= 0) {
					continue;
				}
				GpuBufferSlice index = group.indexBuffer();
				GpuBufferSlice commands = group.indirectCommandBuffer();
				groups.add(new DrawGroup(l, group.vertexBuffer(), index != null ? index.buffer() : null, index != null ? index.offset() : 0L,
					index != null ? group.indexType() : null, ((VulkanGpuBuffer) commands.buffer()).vkBuffer(), commands.offset(), group.drawCount()));
			}
		}
		long atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
		long atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		drawGroups(cmd, stack, pipelineLayout, atlasView, atlasSampler, lightmapSampler,
			((VulkanGpuBuffer) sectionInfos.buffer()).vkBuffer(), sectionInfos.offset(), groups, 0, Phase.ALL);
		return true;
	}

	/** True if the pass draws another mod's terrain: call {@link #prepareExternal} and {@link #drawExternal}. */
	boolean usesExternal() {
		return this.external != null;
	}

	/** Consecutive sections sharing buffers ({@code indexBuffer} 0: the shared quad indices): {@code count} indirect commands from {@code firstCommand}. */
	private record ExternalGroup(int layer, long vertexBuffer, long indexBuffer, int firstCommand, int count) {}

	/** {@code data} is the range from {@code base} in {@code buffer}: instance records first, commands from {@code commandOffset}. */
	record PreparedExternal(long buffer, long base, ByteBuffer data, long commandOffset, List<ExternalGroup> groups) {}

	/**
	 * Pass with an external renderer, before the render pass begins: one instance record and one indirect command per section. The
	 * terrain pass takes the sections the renderer drew this frame, the shadow pass every loaded section inside
	 * {@code volume}. Null while the meshes are not in the extended format yet (right after a pack was loaded).
	 */
	@Nullable PreparedExternal prepareExternal(FrameData frame, @Nullable ShadowVolume volume) {
		ExternalTerrain external = this.external;
		if (external == null || !external.extendedMeshesReady()) {
			if (external != null && !this.loggedExternalWait) {
				this.loggedExternalWait = true;
				RefractClient.LOGGER.info("{} pass: waiting for {} to rebuild its chunks with Refract's vertex data", this.shadow ? "Shadow" : "Terrain",
					external.name());
			}
			return null;
		}
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		IntArrayList instances = this.externalInstances;
		IntArrayList commands = this.externalCommands;
		instances.clear();
		commands.clear();
		List<ExternalGroup> groups = new ArrayList<>();
		int[] maxIndexCount = {0};
		for (int layer = 0; layer < this.layers.length; layer++) {
			int l = layer;
			// in the renderer's order (back to front for translucent sections): consecutive sections with the same buffers share a group
			ExternalTerrain.SectionSink sink = (vertexBuffer, indexBuffer, firstIndex, indexCount, baseVertex, x, y, z) -> {
				int instance = instances.size() / 4;
				instances.add(x);
				instances.add(y);
				instances.add(z);
				instances.add(0);
				if (indexBuffer == 0L) {
					maxIndexCount[0] = Math.max(maxIndexCount[0], firstIndex + indexCount);
				}
				ExternalGroup last = groups.isEmpty() ? null : groups.getLast();
				if (last != null && last.layer() == l && last.vertexBuffer() == vertexBuffer && last.indexBuffer() == indexBuffer) {
					groups.set(groups.size() - 1, new ExternalGroup(l, vertexBuffer, indexBuffer, last.firstCommand(), last.count() + 1));
				} else {
					groups.add(new ExternalGroup(l, vertexBuffer, indexBuffer, commands.size() / 5, 1));
				}
				commands.add(indexCount);
				commands.add(1);
				commands.add(firstIndex);
				commands.add(baseVertex);
				commands.add(instance);
			};
			if (volume != null) {
				external.collectShadow(this.mode.externalLayer(layer), volume, frame.cameraX, frame.cameraY, frame.cameraZ, sink);
			} else {
				external.collect(this.mode.externalLayer(layer), bx, by, bz, sink);
			}
		}
		if (this.shadow && !this.loggedShadowSections && !instances.isEmpty()) {
			this.loggedShadowSections = true;
			RefractClient.LOGGER.info("Shadow pass: {} {} sections in the shadow frustum", instances.size() / 4, external.name());
		}
		if (groups.isEmpty()) {
			return new PreparedExternal(0L, 0L, ByteBuffer.allocate(0), 0L, List.of());
		}
		// the shared quad index buffer grows outside a render pass
		RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(maxIndexCount[0]);

		long instanceBytes = (long) instances.size() * 4;
		long commandOffset = (instanceBytes + 15) & ~15L;
		long total = commandOffset + (long) commands.size() * 4;
		HostRing.Slot slot = this.shadowBuffers.acquire(total, frame.frameIndex);
		ByteBuffer data = slot.data();
		for (int i = 0; i < instances.size(); i++) {
			data.putInt(i * 4, instances.getInt(i));
		}
		for (int i = 0; i < commands.size(); i++) {
			data.putInt((int) commandOffset + i * 4, commands.getInt(i));
		}
		this.shadowBuffers.flush(slot, total);
		return new PreparedExternal(slot.buffer(), slot.offset(), data, commandOffset, groups);
	}

	/** Draws what {@link #prepareExternal} collected, inside the already begun render pass. */
	void drawExternal(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long linearSampler, PreparedExternal prepared) {
		drawExternal(cmd, stack, pipelineLayout, linearSampler, prepared, 0, Phase.ALL);
	}

	/** Shadow pass: {@code cascade} picks the cascade's uniforms, {@code phase} the layers. */
	void drawExternal(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long linearSampler, PreparedExternal prepared, int cascade,
		Phase phase) {
		if (prepared.groups().isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		long atlasView;
		long atlasSampler;
		if (captured != null) {
			atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
			atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		} else {
			GpuTextureView atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
			atlasView = ((VulkanGpuTextureView) atlas).vkImageView();
			atlasSampler = linearSampler;
		}
		long lightmapView = ((VulkanGpuTextureView) Minecraft.getInstance().gameRenderer.lightmap()).vkImageView();

		long pool = createFramePool(stack, 1);
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));
		long set = allocateSet(stack, pool);
		// binding 0 (the vanilla texel buffer) is not used by the external header, so it stays unwritten
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
		writes.get(0).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(atlasSampler).imageView(atlasView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(1).sType$Default().dstSet(set).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(linearSampler).imageView(lightmapView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(2).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(uniformOffset(cascade)).range(UNIFORM_SIZE));
		vkUpdateDescriptorSets(this.vk, writes, null);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 2, stack.longs(set), null);

		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		long boundIndex = -1L;
		boolean indirect = RenderSystem.isMultidrawIndirectAvailable();
		int maxDrawCount = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount());
		long boundPipeline = 0L;
		for (ExternalGroup group : prepared.groups()) {
			long pipeline = pipelineFor(group.layer(), phase);
			if (pipeline == 0L) {
				continue;
			}
			if (pipeline != boundPipeline) {
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
				boundPipeline = pipeline;
			}
			if (group.indexBuffer() != boundIndex) {
				boundIndex = group.indexBuffer();
				// the renderer's own index data (sorted translucent sections) is 32-bit
				if (boundIndex == 0L) {
					vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) quads.getBuffer()).vkBuffer(), 0L, indexType(quads.type()));
				} else {
					vkCmdBindIndexBuffer(cmd, boundIndex, 0L, VK_INDEX_TYPE_UINT32);
				}
			}
			vkCmdBindVertexBuffers(cmd, 0, stack.longs(group.vertexBuffer(), prepared.buffer()), stack.longs(0L, prepared.base()));
			long offset = prepared.commandOffset() + (long) group.firstCommand() * DRAW_COMMAND_STRIDE;
			if (indirect) {
				int remaining = group.count();
				while (remaining > 0) {
					int count = Math.min(remaining, maxDrawCount);
					vkCmdDrawIndexedIndirect(cmd, prepared.buffer(), prepared.base() + offset, count, DRAW_COMMAND_STRIDE);
					remaining -= count;
					offset += (long) count * DRAW_COMMAND_STRIDE;
				}
			} else {
				ByteBuffer data = prepared.data();
				for (int i = 0; i < group.count(); i++) {
					int at = (int) offset + i * DRAW_COMMAND_STRIDE;
					vkCmdDrawIndexed(cmd, data.getInt(at), 1, data.getInt(at + 8), data.getInt(at + 12), data.getInt(at + 16));
				}
			}
		}
	}

	/** Shadow pass, before {@link #prepareShadow} for the first cascade of a frame. */
	void beginShadowFrame() {
		this.shadowSections.beginFrame();
	}

	/** Shadow pass, before the render pass begins: the sections inside the shadow frustum and their draw commands. */
	@Nullable PreparedShadow prepareShadow(ShadowVolume volume, FrameData frame) {
		ShadowSections sections = this.shadowSections;
		if (FabricLoader.getInstance().isModLoaded("sodium")) {
			// a Sodium version without the Sodium path: the game's chunk storage is empty
			if (!warnedNoShadowTerrain) {
				warnedNoShadowTerrain = true;
				RefractClient.LOGGER.warn("Shadow pass has no terrain to draw (Sodium draws terrain with its own renderer): shadow_depth stays clear");
			}
			return null;
		}
		if (!RenderSystem.isMultidrawIndirectAvailable() || !sections.collect(volume, frame.cameraX, frame.cameraY, frame.cameraZ, this.layers)) {
			if (!warnedNoShadowTerrain) {
				warnedNoShadowTerrain = true;
				RefractClient.LOGGER.warn("Shadow pass has no terrain to draw ({}): shadow_depth stays clear",
					RenderSystem.isMultidrawIndirectAvailable() ? "the game's chunk renderer is not in use" : "the GPU lacks indirect draws with a first instance");
			}
			return null;
		}
		if (!this.loggedShadowSections && sections.sections > 0) {
			this.loggedShadowSections = true;
			RefractClient.LOGGER.info("Shadow pass: {} chunk sections in the shadow frustum", sections.sections);
		}
		if (sections.groups.isEmpty()) {
			return new PreparedShadow(0L, 0L, List.of());
		}
		// the shared quad index buffer must be large enough for sections the camera did not draw this frame
		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		if (sections.largestSequentialIndexCount > 0) {
			quads.getBuffer(sections.largestSequentialIndexCount);
		}

		long infoBytes = (long) sections.infos.size() * 4;
		long commandOffset = (infoBytes + 15) & ~15L;
		long total = commandOffset + (long) sections.commands.size() * 4;
		HostRing.Slot slot = this.shadowBuffers.acquire(total, frame.frameIndex);
		ByteBuffer data = slot.data();
		for (int i = 0; i < sections.infos.size(); i++) {
			data.putInt(i * 4, sections.infos.getInt(i));
		}
		for (int i = 0; i < sections.commands.size(); i++) {
			data.putInt((int) commandOffset + i * 4, sections.commands.getInt(i));
		}
		this.shadowBuffers.flush(slot, total);

		List<DrawGroup> groups = new ArrayList<>(sections.groups.size());
		for (ShadowSections.Group g : sections.groups) {
			groups.add(new DrawGroup(g.layer(), g.vertexBuffer().slice(), g.indexBuffer(), 0L, g.indexType(), slot.buffer(),
				slot.offset() + commandOffset + (long) g.firstCommand() * DRAW_COMMAND_STRIDE, g.count()));
		}
		return new PreparedShadow(slot.buffer(), slot.offset(), groups);
	}

	record PreparedShadow(long instanceBuffer, long instanceOffset, List<DrawGroup> groups) {}

	/** Shadow pass: draws what {@link #prepareShadow} collected, inside the already begun render pass. */
	void drawShadow(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long linearSampler, PreparedShadow prepared, int cascade,
		Phase phase) {
		if (prepared.groups().isEmpty()) {
			return;
		}
		TerrainCapture.Frame captured = TerrainCapture.thisFrame();
		long atlasView;
		long atlasSampler;
		if (captured != null) {
			atlasView = ((VulkanGpuTextureView) captured.atlas()).vkImageView();
			atlasSampler = ((VulkanGpuSamplerAccessor) (Object) captured.atlasSampler()).refract$vkSampler();
		} else {
			GpuTextureView atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
			atlasView = ((VulkanGpuTextureView) atlas).vkImageView();
			atlasSampler = linearSampler;
		}
		drawGroups(cmd, stack, pipelineLayout, atlasView, atlasSampler, linearSampler, prepared.instanceBuffer(), prepared.instanceOffset(),
			prepared.groups(), cascade, phase);
	}

	private void drawGroups(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long atlasView, long atlasSampler, long lightmapSampler,
		long instanceBuffer, long instanceOffset, List<DrawGroup> groups, int cascade, Phase phase) {
		if (groups.isEmpty()) {
			return;
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(this.device);
		GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
		long lightmapView = ((VulkanGpuTextureView) lightmap).vkImageView();
		int maxDrawCount = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount());
		RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);

		long pool = createFramePool(stack, groups.size());
		encoder.queueForDestroy(() -> vkDestroyDescriptorPool(this.vk, pool, null));

		vkCmdBindVertexBuffers(cmd, 0, stack.longs(instanceBuffer), stack.longs(instanceOffset));
		long boundPipeline = 0L;
		for (DrawGroup group : groups) {
			long pipeline = pipelineFor(group.layer(), phase);
			if (pipeline == 0L) {
				continue;
			}
			if (pipeline != boundPipeline) {
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
				boundPipeline = pipeline;
			}
			long set = allocateSet(stack, pool);
			long texelView = createTexelView(stack, group.vertexBuffer());
			encoder.queueForDestroy(() -> vkDestroyBufferView(this.vk, texelView, null));
			writeSet(stack, set, texelView, atlasView, atlasSampler, lightmapView, lightmapSampler, uniformOffset(cascade));
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 2, stack.longs(set), null);

			if (group.indexBuffer() != null) {
				vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) group.indexBuffer()).vkBuffer(), group.indexOffset(), indexType(group.indexType()));
			} else {
				vkCmdBindIndexBuffer(cmd, ((VulkanGpuBuffer) quads.getBuffer()).vkBuffer(), 0L, indexType(quads.type()));
			}

			long offset = group.commandOffset();
			int remaining = group.drawCount();
			while (remaining > 0) {
				int count = Math.min(remaining, maxDrawCount);
				vkCmdDrawIndexedIndirect(cmd, group.commandBuffer(), offset, count, DRAW_COMMAND_STRIDE);
				remaining -= count;
				offset += (long) count * DRAW_COMMAND_STRIDE;
			}
		}
	}

	private static int indexType(@Nullable IndexType type) {
		return type == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16;
	}

	private long createFramePool(MemoryStack stack, int sets) {
		VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
		sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(sets);
		sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2 * sets);
		sizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(sets);
		VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(sets).pPoolSizes(sizes);
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateDescriptorPool(this.vk, info, null, out), "vkCreateDescriptorPool");
		return out.get(0);
	}

	private long allocateSet(MemoryStack stack, long pool) {
		VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool).pSetLayouts(stack.longs(this.setLayout));
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkAllocateDescriptorSets(this.vk, info, out), "vkAllocateDescriptorSets");
		return out.get(0);
	}

	private long createTexelView(MemoryStack stack, GpuBufferSlice slice) {
		VkBufferViewCreateInfo info = VkBufferViewCreateInfo.calloc(stack).sType$Default()
			.buffer(((VulkanGpuBuffer) slice.buffer()).vkBuffer())
			.format(VK_FORMAT_R32G32B32A32_UINT)
			.offset(slice.offset())
			.range(slice.length());
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkCreateBufferView(this.vk, info, null, out), "vkCreateBufferView");
		return out.get(0);
	}

	private void writeSet(MemoryStack stack, long set, long texelView, long atlasView, long atlasSampler, long lightmapView, long lightmapSampler,
		long uniformOffset) {
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
		writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
			.pTexelBufferView(stack.longs(texelView));
		writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(atlasSampler).imageView(atlasView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(2).sType$Default().dstSet(set).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(lightmapSampler).imageView(lightmapView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		writes.get(3).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(uniformOffset).range(UNIFORM_SIZE));
		vkUpdateDescriptorSets(this.vk, writes, null);
	}
}
