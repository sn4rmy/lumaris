package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import io.github.sn4rmy.lumaris.terrain.DrawnSections;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the land beyond the chunks ({@link FarTerrain}) with the {@code "far"} program of a terrain or translucent pass, into the same images and the
 * same depth as the chunks (docs/FORMAT.md §4.19).
 */
final class FarDraw {
	private static final boolean STATS = Boolean.getBoolean("lumaris.stats");
	private static final int INSTANCE_STRIDE = 16;
	private static final int COMMAND_INTS = 5;
	private static final int COMMAND_STRIDE = COMMAND_INTS * 4;
	/** The alpha below which a texel of a plant is a gap. */
	private static final float CUTOUT = 0.5F;
	/** Of a quad, two triangles. */
	private static final int INDICES = 6;

	/**
	 * Where the chunks are, for both passes: {@code LumarisDrawnSections} of far_fragment.glsl. The first part goes with the camera, the bits are
	 * written when one of them changes.
	 */
	static final class Sections {
		private static final int HEAD = 48;
		private final VulkanDevice device;
		private final DrawnSections drawn = new DrawnSections();
		private @Nullable PackBuffer buffer;

		Sections(VulkanDevice device, List<Runnable> destroyers) {
			this.device = device;
			DrawnSections.follow(true);
			destroyers.add(() -> {
				DrawnSections.follow(false);
				if (this.buffer != null) {
					this.buffer.destroy();
				}
			});
		}

		/** Outside a render pass, with a barrier to follow. */
		void update(VkCommandBuffer cmd, FrameData frame) {
			Minecraft mc = Minecraft.getInstance();
			ClientLevel level = mc.level;
			int x = Math.floorDiv((int) Math.floor(frame.cameraX), 16);
			int y = Math.floorDiv((int) Math.floor(frame.cameraY), 16);
			int z = Math.floorDiv((int) Math.floor(frame.cameraZ), 16);
			this.drawn.update(level.getMinSectionY(), level.getSectionsCount(), mc.options.getEffectiveRenderDistance(), x, z);
			long bytes = HEAD + this.drawn.words() * 4L;
			boolean write = this.drawn.takeChange();
			if (this.buffer == null || this.buffer.size() != bytes) {
				if (this.buffer != null) {
					this.buffer.destroyLater();
				}
				this.buffer = PackBuffer.gpu(this.device, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
				write = true;
			}
			ByteBuffer data = MemoryUtil.memCalloc((int) (write ? bytes : HEAD));
			try {
				data.putInt(x).putInt(y).putInt(z).putInt(this.drawn.minSectionY());
				data.putInt(this.drawn.width()).putInt(this.drawn.height()).putInt(this.drawn.viewDistance()).putInt(0);
				data.putFloat((float) Math.floorMod((int) Math.floor(frame.cameraX), 16)).putFloat((float) Math.floorMod((int) Math.floor(frame.cameraY), 16))
					.putFloat((float) Math.floorMod((int) Math.floor(frame.cameraZ), 16)).putFloat(this.drawn.viewBlocks());
				if (write) {
					this.drawn.write(data.slice().order(data.order()).asIntBuffer());
				}
				data.position(0);
				VkBridge.updateBuffer(cmd, this.buffer.handle(), 0L, data);
			} finally {
				MemoryUtil.memFree(data);
			}
		}

		/** Whether the chunks have all of this square of the world. */
		private boolean covered(FrameData frame, int x, int z, int width) {
			for (int cz = z >> 4; cz < z + width >> 4; cz++) {
				for (int cx = x >> 4; cx < x + width >> 4; cx++) {
					if (!this.drawn.covers(cx, cz, frame.cameraX, frame.cameraY, frame.cameraZ)) {
						return false;
					}
				}
			}
			return true;
		}

	}

	/** Whether chunks can be drawn over this square of the world. */
	private static boolean meets(FrameData frame, int x, int z, int width) {
		double reach = frame.chunkDistance + 32.0;
		return x < frame.cameraX + reach && x + width > frame.cameraX - reach && z < frame.cameraZ + reach && z + width > frame.cameraZ - reach;
	}

	private record Group(GpuBuffer quads, boolean meets, IntArrayList commands) {
		int count() {
			return this.commands.size() / COMMAND_INTS;
		}
	}

	private final VulkanDevice device;
	private final VkDevice vk;
	private final boolean translucent;
	/** Null for a pack that says by itself where this land begins ({@link PackDefinition#farApart()}). */
	private final @Nullable Sections sections;
	private final long setLayout;
	private final long pipelineLayout;
	private final long sampler;
	/** For land out of reach of the chunks, and for the rest: that has to look for them, and has plants with gaps. */
	private final long[] pipelines = new long[2];
	/** Set 3 of the pass in this frame, its storage; 0 without storage. */
	long storageSet;
	private final HostRing ring;
	private final List<Group> groups = new ArrayList<>();
	private final IntArrayList instances = new IntArrayList();
	private HostRing.@Nullable Slot slot;
	private long commandOffset;

	FarDraw(VulkanDevice device, List<Runnable> destroyers, boolean translucent, @Nullable Sections sections, long frameLayout, long inputLayout, long storageLayout) {
		this.device = device;
		this.vk = device.vkDevice();
		this.translucent = translucent;
		this.sections = sections;
		this.ring = new HostRing(device, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
		destroyers.add(this.ring::destroy);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(6, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL_GRAPHICS);
			bindings.get(4).binding(4).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
			bindings.get(5).binding(5).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
			this.setLayout = Descriptors.setLayout(this.vk, destroyers, bindings);
		}
		this.pipelineLayout = Descriptors.pipelineLayout(this.vk, destroyers, 0, 0, Descriptors.drawSetLayouts(frameLayout, inputLayout, this.setLayout, storageLayout));
		this.sampler = VkBridge.createSampler(this.vk, true, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, VK_LOD_CLAMP_NONE);
		destroyers.add(() -> vkDestroySampler(this.vk, this.sampler, null));
	}

	void createPipelines(Pass pass, ShaderCompiler compiler, ShaderInterface shaders, long renderPass, OptionConstants options, PipelineBuilds builds) throws PackError {
		PackDefinition.Program program = pass.far();
		shaders.texelBuffer(2, 0, "the far terrain", "usamplerBuffer", true).texture(2, 1, "the block textures").texture(2, 2, "the lightmap")
			.uniforms(2, 3, "the terrain uniforms", TerrainDraw.UNIFORM_SIZE).texelBuffer(2, 4, "the models of the far terrain", "usamplerBuffer", true)
			.storageBuffer(2, 5, "the drawn chunk sections", Integer.MAX_VALUE, false).attribute(0, VK_FORMAT_R32G32B32_SINT);
		shaders.names().far(true);
		ProgramStages stages;
		try {
			stages = builds.stages(program, compiler, shaders);
		} finally {
			shaders.names().far(false);
		}
		for (int i = 0; i < this.pipelines.length; i++) {
			int kind = i;
			builds.add(() -> createPipeline(pass, program, stages, renderPass, options, kind == 1), pipeline -> this.pipelines[kind] = pipeline);
		}
	}

	private long createPipeline(Pass pass, PackDefinition.Program program, ProgramStages stages, long renderPass, OptionConstants options, boolean meets) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
			binding.get(0).binding(0).stride(INSTANCE_STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
			VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(1, stack);
			attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SINT).offset(0);
			var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default().pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
			var info = Pipelines.describe(stack, input, VK_CULL_MODE_BACK_BIT, VK_FRONT_FACE_CLOCKWISE,
				Blending.states(stack, pass, program, this.translucent ? Blend.OVER : Blend.OFF), this.pipelineLayout, renderPass);
			// a hair further away than it is (0 is the far plane): where a chunk is drawn too, the chunk mostly wins without the fragment shader having to
			// run. No more than that: the unit is that of the nearest point of a quad, and passes work out positions from this depth
			info.get(0).pRasterizationState().depthBiasEnable(true).depthBiasConstantFactor(-1.0F).depthBiasSlopeFactor(-0.05F);
			info.pDepthStencilState(Pipelines.depth(stack, true, true, VK_COMPARE_OP_GREATER_OR_EQUAL));
			stages.apply(info.get(0), stack, options.info(stack, meets && !this.translucent ? CUTOUT : 0.0F, meets ? 1 : 0), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			return Pipelines.graphics(this.vk, stack, info, program.fragment(), "pass '" + pass.name() + "', far");
		}
	}

	/** Before the render pass begins: the draws of this frame. False if there are none. */
	boolean prepare(FrameData frame) {
		FarTerrain land = FarTerrain.active();
		this.groups.clear();
		this.instances.clear();
		this.slot = null;
		if (land == null || land.models() == null || land.texture() == null || this.sections != null && this.sections.buffer == null) {
			return false;
		}
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		int[] most = {0};
		land.collect(this.translucent, (quads, first, count, x, y, z, width, models) -> {
			boolean near = meets(frame, x, z, width);
			if (near && this.sections != null && this.sections.covered(frame, x, z, width)) {
				return;
			}
			boolean meets = models || near;
			Group group = group(quads, meets);
			group.commands.add(count * INDICES);
			group.commands.add(1);
			group.commands.add(0);
			group.commands.add(first * 4);
			group.commands.add(this.instances.size() / 4);
			this.instances.add(x - bx);
			this.instances.add(y - by);
			this.instances.add(z - bz);
			this.instances.add(0);
			most[0] = Math.max(most[0], count);
		});
		if (STATS && frame.frameIndex % 200 == 199) {
			long quads = 0;
			int draws = 0;
			for (Group group : this.groups) {
				draws += group.count();
				for (int i = 0; i < group.commands.size(); i += COMMAND_INTS) {
					quads += group.commands.getInt(i) / INDICES;
				}
			}
			LumarisClient.LOGGER.info("[Lumaris] Far terrain{}: {} quads in {} draws, {} groups", this.translucent ? ", translucent" : "", quads, draws, this.groups.size());
		}
		if (this.groups.isEmpty()) {
			return false;
		}
		// the shared quad index buffer grows outside a render pass
		RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(most[0] * INDICES);
		int commands = this.groups.stream().mapToInt(group -> group.commands.size()).sum();
		this.commandOffset = this.instances.size() * 4L;
		this.slot = this.ring.acquire(this.commandOffset + commands * 4L, frame.frameIndex);
		var data = this.slot.data().asIntBuffer();
		data.put(this.instances.elements(), 0, this.instances.size());
		for (Group group : this.groups) {
			data.put(group.commands.elements(), 0, group.commands.size());
		}
		this.slot.flush();
		return true;
	}

	/** Opaque pieces that share buffers are drawn together; translucent ones keep their order. */
	private Group group(GpuBuffer quads, boolean meets) {
		for (int i = this.groups.size() - 1; i >= 0; i--) {
			Group group = this.groups.get(i);
			if (group.quads == quads && group.meets == meets) {
				return group;
			}
			if (this.translucent) {
				break;
			}
		}
		Group group = new Group(quads, meets, new IntArrayList());
		this.groups.add(group);
		return group;
	}

	/** Inside the begun render pass, after {@link #prepare}. {@code uniforms}: LumarisTerrain of the pass. */
	void draw(VkCommandBuffer cmd, MemoryStack stack, long frameSet, long inputSet, long uniforms, long linearSampler) {
		FarTerrain land = FarTerrain.active();
		if (this.slot == null || land == null) {
			return;
		}
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 0, stack.longs(frameSet, inputSet), null);
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		vkCmdBindIndexBuffer(cmd, VkBridge.vkBuffer(indices.getBuffer()), 0L, indices.type() == IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16);
		vkCmdBindVertexBuffers(cmd, 0, stack.longs(this.slot.buffer()), stack.longs(this.slot.offset()));
		int sets = this.groups.size();
		long pool = Descriptors.framePool(this.device, sets, VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER, 2 * sets, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2 * sets,
			VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, sets, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, sets);
		long models = texels(land.models());
		int maxDraws = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount());
		long offset = this.slot.offset() + this.commandOffset;
		long bound = 0L;
		for (Group group : this.groups) {
			long pipeline = this.pipelines[group.meets ? 1 : 0];
			if (pipeline != bound) {
				vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
				bound = pipeline;
			}
			try (MemoryStack inner = stack.push()) {
				Descriptors.bindDrawSets(cmd, inner, this.pipelineLayout, set(pool, texels(group.quads), models, land.texture(), uniforms, linearSampler), this.storageSet);
			}
			for (int done = 0; done < group.count(); done += maxDraws) {
				vkCmdDrawIndexedIndirect(cmd, this.slot.buffer(), offset + (long) done * COMMAND_STRIDE, Math.min(maxDraws, group.count() - done), COMMAND_STRIDE);
			}
			offset += (long) group.count() * COMMAND_STRIDE;
		}
	}

	private long set(long pool, long quads, long models, GpuTextureView texture, long uniforms, long linearSampler) {
		long set = Descriptors.allocate(this.vk, pool, this.setLayout);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(this.sections == null ? 5 : 6, stack);
			writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
				.pTexelBufferView(stack.longs(quads));
			Descriptors.texture(stack, writes.get(1), set, 1, VkBridge.vkView(texture), this.sampler);
			Descriptors.texture(stack, writes.get(2), set, 2, VkBridge.vkView(Minecraft.getInstance().gameRenderer.lightmap()), linearSampler);
			Descriptors.uniforms(stack, writes.get(3), set, 3, uniforms, 0L, TerrainDraw.UNIFORM_SIZE);
			writes.get(4).sType$Default().dstSet(set).dstBinding(4).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(1)
				.pTexelBufferView(stack.longs(models));
			if (this.sections != null) {
				Descriptors.storageBuffer(stack, writes.get(5), set, 5, this.sections.buffer.handle(), 0L, VK_WHOLE_SIZE);
			}
			vkUpdateDescriptorSets(this.vk, writes, null);
		}
		return set;
	}

	/** A view of the whole buffer as four words per texel, for this frame. */
	private long texels(GpuBuffer buffer) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateBufferView(this.vk, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(VkBridge.vkBuffer(buffer))
				.format(VK_FORMAT_R32G32B32A32_UINT).offset(0L).range(VK_WHOLE_SIZE), null, out), "vkCreateBufferView");
			long view = out.get(0);
			VkBridge.encoder(this.device).queueForDestroy(() -> vkDestroyBufferView(this.vk, view, null));
			return view;
		}
	}
}
