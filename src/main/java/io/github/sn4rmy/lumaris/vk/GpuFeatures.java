package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.VulkanDeviceAccessor;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;

/**
 * Optional GPU features that packs can use (docs/FORMAT.md §6.5). The game does not enable them on its device; Lumaris adds each one to
 * the game's optional feature sets, so the game turns on those the GPU has, and packs are told which ones they got.
 */
public final class GpuFeatures {
	/** A feature of the GPU, or "fsr", which is on where the upscaler can run ({@link Fsr#supported}), or material maps in the resource packs. */
	public static boolean known(String id) {
		return Feature.byId(id) != null || id.equals(Fsr.FEATURE) || id.equals(PackDefinition.FAR_TERRAIN) || MaterialMaps.Layer.byFeature(id) != null;
	}

	public enum Feature {
		INDEPENDENT_BLEND("independentBlend", -1),
		FRAGMENT_STORES("fragmentStoresAndAtomics", -1),
		VERTEX_STORES("vertexPipelineStoresAndAtomics", -1),
		GEOMETRY_SHADERS("geometryShader", 2),
		TESSELLATION("tessellationShader", 3),
		IMAGE_GATHER_EXTENDED("shaderImageGatherExtended", 25),
		STORAGE_READ_WITHOUT_FORMAT("shaderStorageImageReadWithoutFormat", 55),
		STORAGE_WRITE_WITHOUT_FORMAT("shaderStorageImageWriteWithoutFormat", 56),
		CLIP_DISTANCE("shaderClipDistance", 32),
		CULL_DISTANCE("shaderCullDistance", 33),
		FLOAT64("shaderFloat64", 10),
		INT64("shaderInt64", 11),
		INT16("shaderInt16", 22),
		FLOAT16("shaderFloat16", 9, VulkanFeatureSets.VK12_FEATURES_STRUCT),
		INT8("shaderInt8", 39, VulkanFeatureSets.VK12_FEATURES_STRUCT),
		STORAGE_16BIT("storageBuffer16BitAccess", 4433, VulkanFeatureSets.VK11_FEATURES_STRUCT),
		STORAGE_8BIT("storageBuffer8BitAccess", 4448, VulkanFeatureSets.VK12_FEATURES_STRUCT),
		SUBGROUP_EXTENDED_TYPES("shaderSubgroupExtendedTypes", -1, VulkanFeatureSets.VK12_FEATURES_STRUCT),
		/** Extensions and three features rather than one: {@link #RAY_QUERY_SET}. */
		RAY_QUERY("rayQuery", 4472);

		/** The member of {@link #struct}. */
		final String vulkanName;
		/** The SPIR-V capability that needs it, or -1. */
		public final int capability;
		final VulkanPNextStruct struct;

		Feature(String vulkanName, int capability) {
			this(vulkanName, capability, VulkanFeatureSets.VK10_FEATURES_STRUCT);
		}

		Feature(String vulkanName, int capability, VulkanPNextStruct struct) {
			this.vulkanName = vulkanName;
			this.capability = capability;
			this.struct = struct;
		}

		/** The name packs use: in "requires", conditions and the LUMARIS_FEATURE_ macros. */
		public String id() {
			return this.name().toLowerCase(Locale.ROOT);
		}

		public static @Nullable Feature byId(String id) {
			for (Feature feature : values()) {
				if (feature.id().equals(id)) {
					return feature;
				}
			}
			return null;
		}
	}

	private static final Map<Feature, FeatureSet> SETS = new EnumMap<>(Feature.class);
	/** What {@link RayScene} needs. Buffer addresses go through the game's own struct: no other may name a Vulkan 1.2 feature next to it. */
	private static final FeatureSet RAY_QUERY_SET = new FeatureSet("Lumaris: rayQuery",
		Set.of("VK_KHR_acceleration_structure", "VK_KHR_ray_query", "VK_KHR_deferred_host_operations"), Set.of(
			new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class), "accelerationStructure"),
			new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class), "rayQuery"),
			new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "bufferDeviceAddress"),
			// each ray may meet a model with another texture
			new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "shaderSampledImageArrayNonUniformIndexing")));
	/** PhysicalStorageBufferAddresses: the ray header reads what was hit through addresses. */
	private static final int CAPABILITY_BUFFER_ADDRESSES = 5347;
	private static final int CAPABILITY_NON_UNIFORM = 5301;
	private static final int CAPABILITY_NON_UNIFORM_TEXTURES = 5307;
	private static @Nullable Set<Feature> enabled;

	private GpuFeatures() {
	}

	private static FeatureSet set(Feature feature) {
		if (feature == Feature.RAY_QUERY) {
			return RAY_QUERY_SET;
		}
		return SETS.computeIfAbsent(feature, f -> new FeatureSet("Lumaris: " + f.vulkanName, Set.of(),
			Set.of(new VulkanFeature(f.struct, f.vulkanName))));
	}

	/** One optional feature set per feature, for the game's device creation. */
	public static List<FeatureSet> featureSets() {
		List<FeatureSet> sets = new ArrayList<>();
		for (Feature feature : Feature.values()) {
			sets.add(set(feature));
		}
		return sets;
	}

	/** The features the game's device has turned on, without rays where they would leave packs too few textures. */
	public static Set<Feature> enabled(VulkanDevice device) {
		Set<Feature> result = enabled;
		if (result == null) {
			FeatureSet on = ((VulkanDeviceAccessor) (Object) device).lumaris$enabledFeatures();
			result = EnumSet.noneOf(Feature.class);
			for (Feature feature : Feature.values()) {
				if (on.contains(set(feature))) {
					result.add(feature);
				}
			}
			if (result.contains(Feature.RAY_QUERY) && !GpuLimits.of(device.vkDevice()).roomForRays()) {
				LumarisClient.LOGGER.info("[Lumaris] No ray tracing: this GPU allows too few textures or samplers in a shader");
				result.remove(Feature.RAY_QUERY);
			}
			enabled = result;
		}
		return result;
	}

	/** SPIR-V capabilities the enabled features allow, with the feature's name. */
	public static Map<Integer, String> capabilities(Set<Feature> features) {
		Map<Integer, String> out = new HashMap<>();
		for (Feature feature : features) {
			if (feature.capability >= 0) {
				out.put(feature.capability, feature.id());
			}
			if (feature == Feature.RAY_QUERY) {
				out.put(CAPABILITY_BUFFER_ADDRESSES, feature.id());
				out.put(CAPABILITY_NON_UNIFORM, feature.id());
				out.put(CAPABILITY_NON_UNIFORM_TEXTURES, feature.id());
			}
		}
		return out;
	}

	public static String names(Set<Feature> features) {
		return String.join(", ", features.stream().map(Feature::id).toList());
	}
}
