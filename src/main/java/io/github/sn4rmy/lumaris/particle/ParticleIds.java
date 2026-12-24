package io.github.sn4rmy.lumaris.particle;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ParticleGroup;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Particle ids of the active pack (docs/FORMAT.md, particle_groups). The game puts block and sky light into the low bytes of two 16-bit
 * numbers of a particle's vertices; the high bytes carry the ids to the pack's particles program, which reads them in
 * {@code gameVertex()}. Render thread only.
 */
public final class ParticleIds {
	private static final int LIGHT = 0x00FF00FF;
	private static final Map<ParticleType<?>, Integer> IDS = new IdentityHashMap<>();
	private static boolean[] hidden = new boolean[1];
	private static boolean anyHidden;
	/** The pack draws the particles, so their vertices may carry ids. */
	private static boolean drawn;
	private static int current;

	private ParticleIds() {
	}

	public static void install(List<ParticleGroup> groups, Set<String> hide, boolean packDraws) {
		IDS.clear();
		hidden = new boolean[groups.size() + 1];
		anyHidden = false;
		drawn = packDraws;
		current = 0;
		for (int i = 0; i < groups.size(); i++) {
			ParticleGroup group = groups.get(i);
			hidden[i + 1] = hide.contains(PackDefinition.HIDE_PARTICLES + group.name());
			anyHidden |= hidden[i + 1];
			for (String id : group.particles()) {
				ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.getOptional(Identifier.parse(id)).orElse(null);
				if (type == null) {
					LumarisClient.LOGGER.warn("[Lumaris] Particle group '{}': unknown particle '{}' (ignored)", group.name(), id);
				} else {
					IDS.putIfAbsent(type, i + 1);
				}
			}
		}
	}

	/** 1 + the index of the first group with the particle's kind, 0 if none. */
	public static int groupId(Particle particle) {
		ParticleType<?> type = ((ParticleKind) particle).lumaris$type();
		return type != null ? IDS.getOrDefault(type, 0) : 0;
	}

	/** The block group of the block the particle is a piece of, 0 if none. */
	public static int blockId(Particle particle) {
		BlockState block = ((ParticleKind) particle).lumaris$block();
		return block != null ? BlockIds.idOf(block) : 0;
	}

	/** The game is about to extract the particle's quads. False: the pack hides it. */
	public static boolean begin(Particle particle) {
		if (!drawn && !anyHidden) {
			return true;
		}
		int group = groupId(particle);
		if (hidden[group]) {
			return false;
		}
		if (drawn) {
			// block groups beyond the 16 bits have no room and read as 0 (docs/FORMAT.md §4.9)
			int id = group + blockId(particle) * hidden.length;
			current = id <= 0xFFFF ? id : group;
		}
		return true;
	}

	public static void end() {
		current = 0;
	}

	/** Adds the ids of the particle being extracted to the light of its quad. */
	public static int encode(int light) {
		int id = current;
		return id == 0 ? light : light & LIGHT | (id & 0xFF) << 8 | (id & 0xFF00) << 16;
	}
}
