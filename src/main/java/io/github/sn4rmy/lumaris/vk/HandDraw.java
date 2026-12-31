package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import java.nio.ByteBuffer;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/**
 * A hand program (docs/FORMAT.md §4.7, §4.8), drawn with the hand's projection.
 * <ul>
 * <li>Terrain pass: in the hand slot, just before the game draws the first-person hand, it draws the hand's opaque models into the
 * terrain pass's outputs (loaded, not cleared) and into the game's hand depth (hand_depth). Then it clears the game's overlay to
 * transparent wherever the hand now is: the main pass drew water, particles and the like there, behind the hand, and the game draws
 * only what is left of the hand (glint, translucent parts) on top.</li>
 * <li>Translucent pass ({@code translucent}): after the pass's world draws, it blends the hand's translucent models into the pass's
 * outputs, tested against hand_depth without writing it.</li>
 * </ul>
 */
final class HandDraw {
	private static final String CLEAR_VERTEX = """
		#version 460
		void main() {
		    vec2 position = vec2(float((gl_VertexIndex << 1) & 2), float(gl_VertexIndex & 2)) * 2.0 - 1.0;
		    gl_Position = vec4(position, 0.0, 1.0);
		}
		""";
	private static final String CLEAR_FRAGMENT = """
		#version 460
		layout(location = 0) out vec4 color;
		void main() {
		    color = vec4(0.0);
		}
		""";

	private final VkDevice vk;
	private final boolean translucent;
	private final EntityDraw entities;
	private final long renderPass;
	private final long uniformBuffer;
	private final ByteBuffer uniformBytes;
	private long clearRenderPass;
	private long clearPipelineLayout;
	private long clearPipeline;
	private final long[] framebuffer = new long[2];
	private long clearFramebuffer;
	private int width;
	private int height;

	HandDraw(VulkanDevice device, List<Runnable> destroyers, Pass pass, Program program, ShaderCompiler compiler, ShaderInterface shaders, long frameSetLayout,
		long inputSetLayout, long storageSetLayout, List<Integer> colorFormats, int sceneFormat, int depthFormat, OptionConstants options, boolean translucent,
		PipelineBuilds builds) throws PackError {
		this.vk = device.vkDevice();
		this.translucent = translucent;
		this.uniformBytes = MemoryUtil.memCalloc(TerrainDraw.UNIFORM_SIZE);
		destroyers.add(() -> MemoryUtil.memFree(this.uniformBytes));
		this.uniformBuffer = PackBuffer.gpu(device, TerrainDraw.UNIFORM_SIZE, PackBuffer.UNIFORMS).until(destroyers).handle();
		this.renderPass = RenderPasses.create(this.vk, destroyers, colorFormats, new boolean[colorFormats.size()], depthFormat, false);
		this.entities = new EntityDraw(device, destroyers, translucent ? EntityDraw.Mode.TRANSLUCENT_HAND : EntityDraw.Mode.GBUFFER, frameSetLayout,
			inputSetLayout, storageSetLayout);
		this.entities.createPipelines(pass, program, compiler, shaders, this.renderPass, options, builds);
		if (translucent) {
			return;
		}

		this.clearRenderPass = RenderPasses.create(this.vk, destroyers, List.of(sceneFormat), new boolean[1], depthFormat, false);
		this.clearPipelineLayout = Descriptors.pipelineLayout(this.vk, destroyers, 0, 0);
		this.clearPipeline = createClearPipeline();
		destroyers.add(() -> vkDestroyPipeline(this.vk, this.clearPipeline, null));
	}

	/** Its shaders read the material maps of the textures. */
	boolean readsMaps() {
		return this.entities.readsMaps();
	}

	/** A full-screen triangle at the far plane that passes the depth test only where the hand is (reverse-Z: hand depth > 0). */
	private long createClearPipeline() throws PackError {
		try (ProgramStages stages = ProgramStages.builtIn(this.vk, "<lumaris:hand_clear.vert>", CLEAR_VERTEX, "<lumaris:hand_clear.frag>", CLEAR_FRAGMENT);
			MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
			attachment.get(0).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
			var info = Pipelines.describe(stack, null, VK_CULL_MODE_NONE, VK_FRONT_FACE_COUNTER_CLOCKWISE, attachment, this.clearPipelineLayout, this.clearRenderPass);
			info.pDepthStencilState(Pipelines.depth(stack, true, false, VK_COMPARE_OP_LESS));
			stages.apply(info.get(0), stack, null, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			return Pipelines.graphics(this.vk, stack, info);
		}
	}

	/** Screen-sized state: framebuffers over the terrain pass's outputs (per frame parity), the game's colour and the hand depth. */
	void createFramebuffers(long[][] outputViews, long sceneColorView, long handDepthView, int width, int height, List<Runnable> sizedDestroyers) {
		this.width = width;
		this.height = height;
		for (int parity = 0; parity < 2; parity++) {
			long[] views = new long[outputViews[parity].length + 1];
			System.arraycopy(outputViews[parity], 0, views, 0, outputViews[parity].length);
			views[views.length - 1] = handDepthView;
			this.framebuffer[parity] = RenderPasses.framebuffer(this.vk, sizedDestroyers, this.renderPass, width, height, views);
		}
		if (!this.translucent) {
			this.clearFramebuffer = RenderPasses.framebuffer(this.vk, sizedDestroyers, this.clearRenderPass, width, height, sceneColorView, handDepthView);
		}
	}

	/** The pass uniforms of the hand program: the hand's projection; the draws' own model-view (the camera rotation) applies. */
	void updateUniforms(VkCommandBuffer cmd, FrameData frame) {
		ByteBuffer b = this.uniformBytes;
		frame.drawHandProjection.get(0, b);
		frame.view.get(64, b);
		int bx = (int) Math.floor(frame.cameraX);
		int by = (int) Math.floor(frame.cameraY);
		int bz = (int) Math.floor(frame.cameraZ);
		b.putInt(128, bx).putInt(132, by).putInt(136, bz).putInt(140, 1);
		b.putFloat(144, (float) (bx - frame.cameraX)).putFloat(148, (float) (by - frame.cameraY)).putFloat(152, (float) (bz - frame.cameraZ)).putFloat(156, 0.0F);
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, b);
	}

	/** The pass uniforms ({@link #updateUniforms}). */
	long uniformBuffer() {
		return this.uniformBuffer;
	}

	/** Set 3 of the pass in this frame (its storage), 0 without storage. */
	void storageSet(long set) {
		this.entities.storageSet = set;
	}

	/** Records the hand's draws; around them the caller puts barriers (the terrain pass's: full ones, in the hand slot). */
	void record(VkCommandBuffer cmd, MemoryStack stack, List<EntityCapture.Draw> draws, long frameSet, long inputSet, int parity, long linearSampler,
		long nearestSampler) {
		RenderPasses.begin(cmd, this.renderPass, this.framebuffer[parity], this.width, this.height, null);
		this.entities.draw(cmd, stack, draws, frameSet, inputSet, this.uniformBuffer, linearSampler, nearestSampler);
		vkCmdEndRenderPass(cmd);
		if (this.translucent) {
			return;
		}

		// the clear pass tests against the depth just written
		VkBridge.fullBarrier(cmd);
		RenderPasses.begin(cmd, this.clearRenderPass, this.clearFramebuffer, this.width, this.height, null);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.clearPipeline);
		vkCmdDraw(cmd, 3, 1, 0, 0);
		vkCmdEndRenderPass(cmd);
	}
}
