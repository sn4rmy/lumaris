package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import io.github.sn4rmy.lumaris.shader.ShaderNames;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineTessellationDomainOriginStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineTessellationStateCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_TESSELLATION_DOMAIN_ORIGIN_LOWER_LEFT;

/** The compiled and checked shaders of a program: the part of its pipelines that comes from the pack. */
final class ProgramStages implements AutoCloseable {
	private record Module(ShaderCompiler.Stage stage, long handle) {}

	private final VkDevice vk;
	private final List<Module> modules = new ArrayList<>();
	private final boolean tessellated;

	private ProgramStages(VkDevice vk, boolean tessellated) {
		this.vk = vk;
		this.tessellated = tessellated;
	}

	/** Compiles the program's shaders and checks them against {@code shaders} and against each other. */
	static ProgramStages compile(VkDevice vk, Program program, ShaderCompiler compiler, ShaderInterface shaders) throws PackError {
		List<ShaderInterface.Shader> compiled = new ArrayList<>();
		ProgramStages out = new ProgramStages(vk, program.tessControl() != null);
		ShaderNames names = shaders.names().program(program);
		try {
			for (ShaderCompiler.Stage stage : ShaderCompiler.Stage.values()) {
				String path = program.shader(stage);
				if (path != null) {
					shaders.checkStage(stage, path);
					compiled.add(new ShaderInterface.Shader(stage, path, compiler.compile(path, stage, names)));
				}
			}
			shaders.program(program).checkGraphics(compiler, compiled);
			for (ShaderInterface.Shader shader : compiled) {
				out.modules.add(new Module(shader.stage(), Pipelines.module(vk, shader.spirv())));
			}
			return out;
		} catch (PackError | RuntimeException e) {
			out.close();
			throw e;
		} finally {
			for (ShaderInterface.Shader shader : compiled) {
				MemoryUtil.memFree(shader.spirv());
			}
		}
	}

	/** Shaders of Lumaris's own. */
	static ProgramStages builtIn(VkDevice vk, String vertexName, String vertex, String fragmentName, String fragment) throws PackError {
		ProgramStages out = new ProgramStages(vk, false);
		try {
			out.addBuiltIn(ShaderCompiler.Stage.VERTEX, vertexName, vertex);
			out.addBuiltIn(ShaderCompiler.Stage.FRAGMENT, fragmentName, fragment);
			return out;
		} catch (PackError | RuntimeException e) {
			out.close();
			throw e;
		}
	}

	private void addBuiltIn(ShaderCompiler.Stage stage, String name, String source) throws PackError {
		ByteBuffer spirv = ShaderCompiler.compileInternal(name, source, stage);
		try {
			this.modules.add(new Module(stage, Pipelines.module(this.vk, spirv)));
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	/** Sets the pipeline's stages, input assembly and tessellation. {@code topology}: how the vertices make triangles. */
	void apply(VkGraphicsPipelineCreateInfo info, MemoryStack stack, @Nullable VkSpecializationInfo spec, int topology) {
		VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(this.modules.size(), stack);
		ByteBuffer main = stack.UTF8("main");
		for (int i = 0; i < this.modules.size(); i++) {
			Module module = this.modules.get(i);
			stages.get(i).sType$Default().stage(bit(module.stage)).module(module.handle).pName(main).pSpecializationInfo(spec);
		}
		info.pStages(stages).pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
			.topology(this.tessellated ? VK_PRIMITIVE_TOPOLOGY_PATCH_LIST : topology));
		if (this.tessellated) {
			// lower left, as in OpenGL: "ccw" in the evaluation shader keeps the winding of the triangle
			info.pTessellationState(VkPipelineTessellationStateCreateInfo.calloc(stack).sType$Default().patchControlPoints(3)
				.pNext(VkPipelineTessellationDomainOriginStateCreateInfo.calloc(stack).sType$Default().domainOrigin(VK_TESSELLATION_DOMAIN_ORIGIN_LOWER_LEFT)));
		}
	}

	private static int bit(ShaderCompiler.Stage stage) {
		return switch (stage) {
			case VERTEX -> VK_SHADER_STAGE_VERTEX_BIT;
			case TESS_CONTROL -> VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
			case TESS_EVALUATION -> VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
			case GEOMETRY -> VK_SHADER_STAGE_GEOMETRY_BIT;
			case FRAGMENT -> VK_SHADER_STAGE_FRAGMENT_BIT;
			case COMPUTE -> VK_SHADER_STAGE_COMPUTE_BIT;
		};
	}

	/** Frees the modules; pipelines made from them stay. */
	@Override
	public void close() {
		for (Module module : this.modules) {
			Pipelines.destroyModule(this.vk, module.handle);
		}
		this.modules.clear();
	}
}
