package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** What an old pack finds defined before its first line (shaders.txt, "Standard Macros", and those Iris added). */
final class Macros {
	/** What the game is drawing, in the numbers of {@code renderStage}. */
	static final List<String> STAGES = List.of("NONE", "SKY", "SUNSET", "CUSTOM_SKY", "SUN", "MOON", "STARS", "VOID", "TERRAIN_SOLID", "TERRAIN_CUTOUT_MIPPED",
		"TERRAIN_CUTOUT", "ENTITIES", "BLOCK_ENTITIES", "DESTROY", "OUTLINE", "DEBUG", "HAND_SOLID", "TERRAIN_TRANSLUCENT", "TRIPWIRE", "PARTICLES", "CLOUDS",
		"RAIN_SNOW", "WORLD_BORDER", "HAND_TRANSLUCENT");

	/** What a pack may ask for with {@code iris.features.*} and gets. */
	static final List<String> FEATURES = List.of("SEPARATE_HARDWARE_SAMPLERS", "HIGHER_SHADOWCOLOR", "CUSTOM_IMAGES", "PER_BUFFER_BLENDING", "COMPUTE_SHADERS",
		"ENTITY_TRANSLUCENT", "BLOCK_EMISSION_ATTRIBUTE", "SSBO", "REVERSED_CULLING", "CAN_DISABLE_WEATHER", "FADE_VARIABLE");

	/** What Distant Horizons makes the land of, in its numbers. */
	private static final List<String> FAR_MATERIALS = List.of("UNKNOWN", "LEAVES", "STONE", "WOOD", "METAL", "DIRT", "LAVA", "DEEPSLATE", "SNOW", "SAND", "TERRACOTTA",
		"NETHER_STONE", "WATER", "GRASS", "AIR", "ILLUMINATED");

	private static final List<String> VENDORS = List.of("NVIDIA", "AMD", "INTEL", "MESA");

	static final String FAR_LAND = "DISTANT_HORIZONS";

	private Macros() {
	}

	/**
	 * @param minecraft the version as a number, 260401
	 * @param device the name of the graphics card
	 * @param features what the pack asks for
	 * @param farLand there is land beyond the chunks, from Distant Horizons
	 */
	static Map<String, String> standard(int minecraft, String device, List<String> features, boolean farLand) {
		Map<String, String> out = new HashMap<>();
		out.put("MC_VERSION", Integer.toString(minecraft));
		out.put("MC_GL_VERSION", "460");
		out.put("MC_GLSL_VERSION", "460");
		out.put("MC_RENDER_QUALITY", "1.0");
		out.put("MC_SHADOW_QUALITY", "1.0");
		out.put("MC_HAND_DEPTH", "0.125");
		out.put("MC_MIPMAP_LEVEL", "4");
		// always, as in Iris: without such textures in the resource pack they are flat and dull
		out.put("MC_NORMAL_MAP", "");
		out.put("MC_SPECULAR_MAP", "");
		out.put("IS_IRIS", "");
		out.put("LUMARIS", "");
		out.put("IRIS_VERSION", "11205");
		out.put("IRIS_TAG_SUPPORT", "2");
		String system = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		out.put(system.contains("win") ? "MC_OS_WINDOWS" : system.contains("mac") ? "MC_OS_MAC" : "MC_OS_LINUX", "");
		String name = device.toUpperCase(Locale.ROOT);
		out.put("MC_GL_VENDOR_" + VENDORS.stream().filter(vendor -> name.contains(vendor) || vendor.equals("AMD") && name.contains("RADEON")).findFirst()
			.orElse("OTHER"), "");
		out.put("MC_GL_RENDERER_" + (name.contains("GEFORCE") ? "GEFORCE" : name.contains("RADEON") ? "RADEON" : name.contains("INTEL") ? "INTEL" : "OTHER"), "");
		for (int i = 0; i < STAGES.size(); i++) {
			out.put("MC_RENDER_STAGE_" + STAGES.get(i), Integer.toString(i));
		}
		for (int i = 0; i < FAR_MATERIALS.size(); i++) {
			out.put("DH_BLOCK_" + FAR_MATERIALS.get(i), Integer.toString(i));
		}
		if (farLand) {
			out.put(FAR_LAND, "");
			out.put("DISTANT_HORIZONS_TEXTURES", "");
		}
		for (String feature : features) {
			if (FEATURES.contains(feature)) {
				out.put("IRIS_FEATURE_" + feature, "");
			}
		}
		return out;
	}
}
