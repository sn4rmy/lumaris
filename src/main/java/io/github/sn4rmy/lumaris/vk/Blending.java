package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlendFactor;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassProgram;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;

import static org.lwjgl.vulkan.VK10.*;

/** What a pack's programs write into their pass's colour outputs, and how it is blended (docs/FORMAT.md §4.10). */
final class Blending {
	private static final int ALL_CHANNELS = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;

	private Blending() {
	}

	/** One attachment state per colour output of the pass (never empty); {@code fallback}: where the program does not say how it blends. */
	static VkPipelineColorBlendAttachmentState.Buffer states(MemoryStack stack, Pass pass, Program program, Blend fallback) {
		List<String> outputs = pass.colorOutputs();
		VkPipelineColorBlendAttachmentState.Buffer states = VkPipelineColorBlendAttachmentState.calloc(Math.max(1, outputs.size()), stack);
		for (int i = 0; i < outputs.size(); i++) {
			if (program.writes(outputs.get(i))) {
				set(states.get(i), program.blend(outputs.get(i), fallback));
			}
		}
		return states;
	}

	private static void set(VkPipelineColorBlendAttachmentState state, Blend blend) {
		state.colorWriteMask(ALL_CHANNELS).blendEnable(blend.enabled());
		if (blend.enabled()) {
			int op = switch (blend.op()) {
				case ADD -> VK_BLEND_OP_ADD;
				case MIN -> VK_BLEND_OP_MIN;
				case MAX -> VK_BLEND_OP_MAX;
			};
			state.srcColorBlendFactor(factor(blend.srcColor())).dstColorBlendFactor(factor(blend.dstColor())).colorBlendOp(op)
				.srcAlphaBlendFactor(factor(blend.srcAlpha())).dstAlphaBlendFactor(factor(blend.dstAlpha())).alphaBlendOp(op);
		}
	}

	private static int factor(BlendFactor factor) {
		return switch (factor) {
			case ZERO -> VK_BLEND_FACTOR_ZERO;
			case ONE -> VK_BLEND_FACTOR_ONE;
			case SRC_COLOR -> VK_BLEND_FACTOR_SRC_COLOR;
			case ONE_MINUS_SRC_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
			case DST_COLOR -> VK_BLEND_FACTOR_DST_COLOR;
			case ONE_MINUS_DST_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
			case SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
			case ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
			case DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
			case ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
			case SRC_ALPHA_SATURATE -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
		};
	}

	/** True if some program of the pass blends into the output. */
	static boolean blendsInto(Pass pass, String output) {
		return pass.programs().stream().anyMatch(p -> p.blendsInto(output));
	}

	/** Without the {@code independent_blend} feature every output of a program must be written and blended the same way. */
	static void checkUniform(Pass pass) throws PackError {
		for (PassProgram p : pass.programs()) {
			Set<Object> rules = new HashSet<>();
			for (String out : pass.colorOutputs()) {
				rules.add(!p.program().writes(out) ? "not written" : p.program().blend().containsKey(out) ? p.program().blend().get(out) : "the pass's");
			}
			if (rules.size() > 1) {
				throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': " + (p.what().isEmpty() ? "it" : "its '" + p.what() + "' program")
					+ " treats its outputs differently ('writes', 'blend'), which needs the GPU feature 'independent_blend'; this GPU or its driver does not offer it");
			}
		}
	}
}
