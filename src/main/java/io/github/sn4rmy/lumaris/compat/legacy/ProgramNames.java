package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The programs that draw the world, and which one stands in for a missing one. */
final class ProgramNames {
	/** The land of Distant Horizons. */
	static final String FAR_TERRAIN = "dh_terrain";
	static final String FAR_WATER = "dh_water";

	private static final Map<String, String> FALLBACK = Map.ofEntries(
		Map.entry("gbuffers_line", "gbuffers_basic"),
		Map.entry("gbuffers_textured", "gbuffers_basic"),
		Map.entry("gbuffers_textured_lit", "gbuffers_textured"),
		Map.entry("gbuffers_skybasic", "gbuffers_basic"),
		Map.entry("gbuffers_skytextured", "gbuffers_textured"),
		Map.entry("gbuffers_clouds", "gbuffers_textured"),
		Map.entry("gbuffers_terrain", "gbuffers_textured_lit"),
		Map.entry("gbuffers_terrain_solid", "gbuffers_terrain"),
		Map.entry("gbuffers_terrain_cutout", "gbuffers_terrain"),
		Map.entry("gbuffers_damagedblock", "gbuffers_terrain"),
		Map.entry("gbuffers_block", "gbuffers_terrain"),
		Map.entry("gbuffers_block_translucent", "gbuffers_block"),
		Map.entry("gbuffers_beaconbeam", "gbuffers_textured"),
		Map.entry("gbuffers_entities", "gbuffers_textured_lit"),
		Map.entry("gbuffers_entities_translucent", "gbuffers_entities"),
		Map.entry("gbuffers_lightning", "gbuffers_entities"),
		Map.entry("gbuffers_particles", "gbuffers_textured_lit"),
		Map.entry("gbuffers_particles_translucent", "gbuffers_particles"),
		Map.entry("gbuffers_armor_glint", "gbuffers_textured"),
		Map.entry("gbuffers_spidereyes", "gbuffers_textured"),
		Map.entry("gbuffers_hand", "gbuffers_textured_lit"),
		Map.entry("gbuffers_hand_water", "gbuffers_hand"),
		Map.entry("gbuffers_weather", "gbuffers_textured_lit"),
		Map.entry("gbuffers_water", "gbuffers_terrain"),
		Map.entry(FAR_WATER, FAR_TERRAIN),
		Map.entry("shadow_solid", "shadow"),
		Map.entry("shadow_cutout", "shadow"),
		Map.entry("shadow_water", "shadow"),
		Map.entry("shadow_entities", "shadow"),
		Map.entry("shadow_block", "shadow")
	);

	static final List<String> WORLD = List.of("gbuffers_basic", "gbuffers_line", "gbuffers_textured", "gbuffers_textured_lit", "gbuffers_skybasic",
		"gbuffers_skytextured", "gbuffers_clouds", "gbuffers_terrain", "gbuffers_terrain_solid", "gbuffers_terrain_cutout", "gbuffers_damagedblock",
		"gbuffers_block", "gbuffers_block_translucent", "gbuffers_beaconbeam", "gbuffers_entities", "gbuffers_entities_translucent", "gbuffers_lightning",
		"gbuffers_particles", "gbuffers_particles_translucent", "gbuffers_armor_glint", "gbuffers_spidereyes", "gbuffers_hand", "gbuffers_hand_water",
		"gbuffers_weather", "gbuffers_water", FAR_TERRAIN, FAR_WATER, "shadow", "shadow_solid", "shadow_cutout", "shadow_water", "shadow_entities", "shadow_block");

	private ProgramNames() {
	}

	/** The program that draws what {@code name} is for, null if the pack leaves it to the game. */
	static LegacyPack.@Nullable Program find(Map<String, LegacyPack.Program> programs, String name) {
		for (String at = name; at != null; at = FALLBACK.get(at)) {
			LegacyPack.Program program = programs.get(at);
			if (program != null && program.draws()) {
				return program;
			}
		}
		return null;
	}
}
