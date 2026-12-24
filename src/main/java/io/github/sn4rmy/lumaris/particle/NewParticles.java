package io.github.sn4rmy.lumaris.particle;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.particle.Particle;

/** The particles the game has made since the last frame, for packs that read {@code world_particles}. Render thread only. */
public final class NewParticles {
	/** As many as the game itself keeps of a kind; more pile up only while no frames are drawn. */
	private static final int LIMIT = 16384;
	private static final List<Particle> BORN = new ArrayList<>();
	private static boolean wanted;

	private NewParticles() {
	}

	public static void install(boolean read) {
		wanted = read;
		clear();
	}

	public static void born(Particle particle) {
		if (wanted && BORN.size() < LIMIT) {
			BORN.add(particle);
		}
	}

	public static List<Particle> born() {
		return BORN;
	}

	/** After a frame, and when the particles are of another world. */
	public static void clear() {
		BORN.clear();
	}
}
