package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.shader.SpirvInfo;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Shader modules and pipelines of packs, made through one {@code VkPipelineCache} that lives as long as the game: a reload (F6, an option,
 * a profile) makes the same pipelines again and gets them from the cache. Each stage gets only the specialization constants its module
 * declares, so changing an option leaves the pipelines that do not use it identical. While a pack loads, {@link PipelineBuilds} makes
 * pipelines on several threads.
 */
public final class Pipelines {
	private static @Nullable VkDevice cacheDevice;
	private static long cache;
	/** The constant ids each live shader module declares. */
	private static final Map<Long, int[]> SPEC_IDS = new ConcurrentHashMap<>();

	private Pipelines() {
	}

	public static long module(VkDevice vk, ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateShaderModule(vk, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, out), "vkCreateShaderModule");
			SPEC_IDS.put(out.get(0), SpirvInfo.specIds(spirv));
			return out.get(0);
		}
	}

	public static void destroyModule(VkDevice vk, long module) {
		SPEC_IDS.remove(module);
		vkDestroyShaderModule(vk, module, null);
	}

	/** vkCreateGraphicsPipelines through the cache; returns the VkResult. */
	public static int graphics(VkDevice vk, VkGraphicsPipelineCreateInfo.Buffer info, LongBuffer out) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (VkGraphicsPipelineCreateInfo pipeline : info) {
				for (int i = 0; i < pipeline.stageCount(); i++) {
					usedConstants(pipeline.pStages().get(i), stack);
				}
			}
			return vkCreateGraphicsPipelines(vk, cache(vk), info, null, out);
		}
	}

	/** vkCreateComputePipelines through the cache; returns the VkResult. */
	public static int compute(VkDevice vk, VkComputePipelineCreateInfo.Buffer info, LongBuffer out) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (VkComputePipelineCreateInfo pipeline : info) {
				usedConstants(pipeline.stage(), stack);
			}
			return vkCreateComputePipelines(vk, cache(vk), info, null, out);
		}
	}

	/** The game is closing. */
	public static void destroyCache() {
		if (cache != 0L && cacheDevice != null) {
			vkDestroyPipelineCache(cacheDevice, cache, null);
		}
		cache = 0L;
		cacheDevice = null;
	}

	private static synchronized long cache(VkDevice vk) {
		if (cache == 0L) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer out = stack.mallocLong(1);
				VkBridge.check(vkCreatePipelineCache(vk, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreatePipelineCache");
				cache = out.get(0);
				cacheDevice = vk;
			}
		}
		return cache;
	}

	/** Replaces the stage's specialization info by one with only the constants its module declares, packed in id order of the original. */
	private static void usedConstants(VkPipelineShaderStageCreateInfo stage, MemoryStack stack) {
		VkSpecializationInfo all = stage.pSpecializationInfo();
		if (all == null) {
			return;
		}
		VkSpecializationMapEntry.Buffer entries = all.pMapEntries();
		ByteBuffer data = all.pData();
		if (entries == null || data == null) {
			return;
		}
		int[] ids = SPEC_IDS.getOrDefault(stage.module(), new int[0]);
		int count = 0;
		int bytes = 0;
		for (VkSpecializationMapEntry entry : entries) {
			if (declares(ids, entry.constantID())) {
				count++;
				bytes += (int) entry.size();
			}
		}
		VkSpecializationInfo used = VkSpecializationInfo.calloc(stack);
		if (count > 0) {
			VkSpecializationMapEntry.Buffer usedEntries = VkSpecializationMapEntry.calloc(count, stack);
			ByteBuffer usedData = stack.calloc(8, bytes);
			int k = 0;
			int offset = 0;
			for (VkSpecializationMapEntry entry : entries) {
				if (declares(ids, entry.constantID())) {
					usedEntries.get(k++).constantID(entry.constantID()).offset(offset).size(entry.size());
					MemoryUtil.memCopy(MemoryUtil.memAddress(data) + entry.offset(), MemoryUtil.memAddress(usedData) + offset, entry.size());
					offset += (int) entry.size();
				}
			}
			used.pMapEntries(usedEntries).pData(usedData);
		}
		stage.pSpecializationInfo(used);
	}

	private static boolean declares(int[] ids, int id) {
		for (int known : ids) {
			if (known == id) {
				return true;
			}
		}
		return false;
	}
}
