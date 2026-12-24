package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.mixin.ParticleAccessor;
import io.github.sn4rmy.lumaris.mixin.SingleQuadParticleAccessor;
import io.github.sn4rmy.lumaris.particle.NewParticles;
import io.github.sn4rmy.lumaris.particle.ParticleIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.lwjgl.vulkan.VkCommandBuffer;

import static io.github.sn4rmy.lumaris.pack.PackDefinition.PARTICLE_HEADER_BYTES;
import static io.github.sn4rmy.lumaris.pack.PackDefinition.PARTICLE_STRIDE;

/**
 * The list of new particles (docs/FORMAT.md §3.5). Written when the frame starts and not when the game makes them: fireworks and
 * crumbs get their colour and speed after they have been added.
 */
final class WorldParticles {
	private static final int BLOCK_ATLAS = 1;
	private static final int ITEM_ATLAS = 2;
	private final long buffer;
	private final ByteBuffer data;
	private final int limit;

	WorldParticles(long buffer, int bytes) {
		this.buffer = buffer;
		this.data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
		this.limit = (bytes - PARTICLE_HEADER_BYTES) / PARTICLE_STRIDE;
	}

	void update(VkCommandBuffer cmd, FrameData frame) {
		List<Particle> born = NewParticles.born();
		int total = born.size();
		int count = Math.min(total, this.limit);
		if (total > count) {
			born.sort(Comparator.comparingDouble(p -> distanceSquared((ParticleAccessor) p, frame)));
		}
		this.data.clear();
		this.data.putInt(count).putInt(total).putLong(0L);
		for (int i = 0; i < count; i++) {
			write(born.get(i), frame);
		}
		VkBridge.updateBuffer(cmd, this.buffer, 0, this.data.flip());
		NewParticles.clear();
	}

	private static double distanceSquared(ParticleAccessor p, FrameData frame) {
		double x = p.lumaris$x() - frame.cameraX;
		double y = p.lumaris$y() - frame.cameraY;
		double z = p.lumaris$z() - frame.cameraZ;
		return x * x + y * y + z * z;
	}

	/** Smoke and some others grow from nothing in their first ticks: their full size then. */
	private static float size(SingleQuadParticle particle) {
		return Math.max(particle.getQuadSize(0.0F), ((SingleQuadParticleAccessor) particle).lumaris$size());
	}

	private void write(Particle particle, FrameData frame) {
		ParticleAccessor p = (ParticleAccessor) particle;
		SingleQuadParticleAccessor quad = particle instanceof SingleQuadParticle ? (SingleQuadParticleAccessor) particle : null;
		this.data.putFloat((float) (p.lumaris$x() - frame.cameraX)).putFloat((float) (p.lumaris$y() - frame.cameraY))
			.putFloat((float) (p.lumaris$z() - frame.cameraZ)).putFloat(quad != null ? size((SingleQuadParticle) particle) : 0.0F);
		this.data.putFloat((float) p.lumaris$xd()).putFloat((float) p.lumaris$yd()).putFloat((float) p.lumaris$zd()).putFloat(particle.getLifetime());
		int flags = 0;
		if (quad != null) {
			Identifier atlas = quad.lumaris$layer().textureAtlasLocation();
			flags = atlas.equals(TextureAtlas.LOCATION_BLOCKS) ? BLOCK_ATLAS : atlas.equals(TextureAtlas.LOCATION_ITEMS) ? ITEM_ATLAS : 0;
			this.data.putFloat(quad.lumaris$red()).putFloat(quad.lumaris$green()).putFloat(quad.lumaris$blue()).putFloat(quad.lumaris$alpha());
			float u0 = quad.lumaris$u0();
			float u1 = quad.lumaris$u1();
			float v0 = quad.lumaris$v0();
			float v1 = quad.lumaris$v1();
			this.data.putFloat(Math.min(u0, u1)).putFloat(Math.min(v0, v1)).putFloat(Math.max(u0, u1)).putFloat(Math.max(v0, v1));
		} else {
			this.data.putFloat(1.0F).putFloat(1.0F).putFloat(1.0F).putFloat(1.0F).putLong(0L).putLong(0L);
		}
		this.data.putInt(ParticleIds.groupId(particle)).putInt(ParticleIds.blockId(particle)).putInt(flags).putInt(p.lumaris$light(0.0F));
	}
}
