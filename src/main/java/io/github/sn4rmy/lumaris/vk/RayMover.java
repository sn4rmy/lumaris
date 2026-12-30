package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.RayShaders;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler.Stage;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import io.github.sn4rmy.lumaris.shader.ShaderNames;
import java.nio.ByteBuffer;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The vertex shader of the pack's terrain pass, run for the blocks that move in the scene for rays. It draws nothing: compiled with
 * LUMARIS_RAY_GEOMETRY, {@code terrainClipPosition} writes down where the shader puts each corner. So rays meet blocks where the screen shows them.
 */
final class RayMover {
	private final VkDevice vk;
	private final long layout;
	private final long renderPass;
	private final long framebuffer;
	private long pipeline;
	/** Of the sections of one frame. */
	private final ByteBuffer args = MemoryUtil.memCalloc(RayShaders.MOVING_PUSH_BYTES);

	/** {@code setLayouts}: those of the terrain pass. {@code shaders}: what its vertex shader may use, without the vertices of the game. */
	RayMover(VkDevice vk, List<Runnable> destroyers, Pass pass, ShaderCompiler compiler, ShaderInterface shaders, long[] setLayouts, OptionConstants options,
		PipelineBuilds builds) throws PackError {
		this.vk = vk;
		this.layout = Descriptors.pipelineLayout(vk, destroyers, VK_SHADER_STAGE_VERTEX_BIT, RayShaders.MOVING_PUSH_BYTES, setLayouts);
		this.renderPass = RenderPasses.create(vk, destroyers, List.of(), new boolean[0], VK_FORMAT_UNDEFINED, false);
		this.framebuffer = RenderPasses.framebuffer(vk, destroyers, this.renderPass, 1, 1);
		destroyers.add(() -> MemoryUtil.memFree(this.args));
		String path = pass.program().vertex();
		shaders.noAttributes().pushConstants(RayShaders.MOVING_PUSH_BYTES);
		ShaderNames names = shaders.names().program(pass.program());
		names.rayGeometry(true);
		ByteBuffer spirv = null;
		try {
			spirv = compiler.compile(path, Stage.VERTEX, names);
			shaders.program(pass.program()).checkGraphics(compiler, List.of(new ShaderInterface.Shader(Stage.VERTEX, path, spirv)));
			if (!compiler.calls(path, Stage.VERTEX, "terrainClipPosition")) {
				throw new PackError(path, "world_rays.moving: this shader has to give the place of each vertex to terrainClipPosition");
			}
			long module = Pipelines.module(vk, spirv);
			builds.afterwards(() -> Pipelines.destroyModule(vk, module));
			builds.add(() -> createPipeline(pass, module, options), pipeline -> this.pipeline = pipeline);
		} finally {
			names.rayGeometry(false);
			MemoryUtil.memFree(spirv);
		}
	}

	private long createPipeline(Pass pass, long module, OptionConstants options) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = Pipelines.describe(stack, null, VK_CULL_MODE_NONE, VK_FRONT_FACE_COUNTER_CLOCKWISE, null, this.layout, this.renderPass);
			info.get(0).pRasterizationState().rasterizerDiscardEnable(true);
			VkPipelineShaderStageCreateInfo.Buffer stage = VkPipelineShaderStageCreateInfo.calloc(1, stack);
			stage.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(module).pName(stack.UTF8("main")).pSpecializationInfo(options.info(stack, 0.0F));
			// lines, because points would have to have a size
			info.get(0).pStages(stage).pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_LINE_LIST));
			return Pipelines.graphics(this.vk, stack, info, pass.program().vertex(), "world_rays.moving");
		}
	}

	/** {@code reach}: beyond, everything is at rest. */
	void begin(VkCommandBuffer cmd, MemoryStack stack, long[] sets, float reach) {
		RenderPasses.begin(cmd, this.renderPass, this.framebuffer, 1, 1, null);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0, stack.longs(sets), null);
		this.args.putFloat(24, reach);
	}

	/** Addresses of what is kept of {@code count} quads and of where their positions go; the corner of their section, from the camera's block. */
	void move(VkCommandBuffer cmd, long quads, long rest, long to, int count, int x, int y, int z) {
		this.args.putLong(0, quads).putLong(8, rest).putLong(16, to).putInt(32, x).putInt(36, y).putInt(40, z);
		vkCmdPushConstants(cmd, this.layout, VK_SHADER_STAGE_VERTEX_BIT, 0, this.args);
		vkCmdDraw(cmd, 4 * count, 1, 0, 0);
	}

	void end(VkCommandBuffer cmd) {
		vkCmdEndRenderPass(cmd);
	}
}
