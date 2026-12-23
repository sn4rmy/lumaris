package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Keeps the world's draws of the translucent pass off the first-person hand (docs/FORMAT.md §4.8). The hand's depth is in its own
 * projection, so rain, particles or water closer than about an arm's length pass the test against it, while in the game the hand is
 * always on top. Around those draws the hand's pixels of translucent_depth are therefore moved to the near plane and back.
 */
final class HandCover {
	private static final String VERTEX = """
		#version 460
		void main() {
		    vec2 position = vec2(float((gl_VertexIndex << 1) & 2), float(gl_VertexIndex & 2)) * 2.0 - 1.0;
		    gl_Position = vec4(position, 0.0, 1.0);
		}
		""";
	private static final String FRAGMENT = """
		#version 460
		layout(set = 0, binding = 0) uniform sampler2D handDepth;
		void main() {
		    float hand = texelFetch(handDepth, ivec2(gl_FragCoord.xy), 0).r;
		    if (hand == 0.0) discard;
		    gl_FragDepth = %s;
		}
		""";

	private final VkDevice vk;
	final long setLayout;
	private final long pipelineLayout;
	private final long cover;
	private final long restore;

	/** {@code renderPass}: the translucent pass's, with {@code colorOutputs} colour attachments. */
	HandCover(VkDevice vk, List<Runnable> destroyers, long renderPass, int colorOutputs) throws PackError {
		this.vk = vk;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
			binding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
			VkBridge.check(vkCreateDescriptorSetLayout(vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(binding), null, out),
				"vkCreateDescriptorSetLayout");
			long setLayout = out.get(0);
			this.setLayout = setLayout;
			destroyers.add(() -> vkDestroyDescriptorSetLayout(vk, setLayout, null));
			VkBridge.check(vkCreatePipelineLayout(vk, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().setLayoutCount(1).pSetLayouts(stack.longs(setLayout)),
				null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			this.pipelineLayout = layout;
			destroyers.add(() -> vkDestroyPipelineLayout(vk, layout, null));
		}
		this.cover = pipeline(destroyers, "<lumaris:hand_cover.frag>", "1.0", renderPass, colorOutputs);
		this.restore = pipeline(destroyers, "<lumaris:hand_restore.frag>", "hand", renderPass, colorOutputs);
	}

	/** Inside the render pass, with viewport and scissor set. {@code set}: the hand's depth. */
	void cover(VkCommandBuffer cmd, MemoryStack stack, long set) {
		draw(cmd, stack, this.cover, set);
	}

	void restore(VkCommandBuffer cmd, MemoryStack stack, long set) {
		draw(cmd, stack, this.restore, set);
	}

	private void draw(VkCommandBuffer cmd, MemoryStack stack, long pipeline, long set) {
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipelineLayout, 0, stack.longs(set), null);
		vkCmdDraw(cmd, 3, 1, 0, 0);
	}

	private long pipeline(List<Runnable> destroyers, String name, String depth, long renderPass, int colorOutputs) throws PackError {
		ByteBuffer vertexSpirv = ShaderCompiler.compileInternal("<lumaris:hand_cover.vert>", VERTEX, ShaderCompiler.Stage.VERTEX);
		ByteBuffer fragmentSpirv = null;
		long vertexModule = 0L;
		long fragmentModule = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			fragmentSpirv = ShaderCompiler.compileInternal(name, FRAGMENT.formatted(depth), ShaderCompiler.Stage.FRAGMENT);
			vertexModule = Pipelines.module(this.vk, vertexSpirv);
			fragmentModule = Pipelines.module(this.vk, fragmentSpirv);
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main"));
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main"));
			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pStages(stages)
				.pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
				.pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
				.pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
				.pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1.0F))
				.pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
				.pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(true).depthWriteEnable(true).depthCompareOp(VK_COMPARE_OP_ALWAYS))
				// no colour: every write mask stays 0
				.pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
					.pAttachments(VkPipelineColorBlendAttachmentState.calloc(colorOutputs, stack)))
				.pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
					.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
				.layout(this.pipelineLayout)
				.renderPass(renderPass)
				.subpass(0);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(Pipelines.graphics(this.vk, info, out), "vkCreateGraphicsPipelines");
			long pipeline = out.get(0);
			destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null));
			return pipeline;
		} finally {
			if (vertexModule != 0L) {
				Pipelines.destroyModule(this.vk, vertexModule);
			}
			if (fragmentModule != 0L) {
				Pipelines.destroyModule(this.vk, fragmentModule);
			}
			MemoryUtil.memFree(vertexSpirv);
			if (fragmentSpirv != null) {
				MemoryUtil.memFree(fragmentSpirv);
			}
		}
	}
}
