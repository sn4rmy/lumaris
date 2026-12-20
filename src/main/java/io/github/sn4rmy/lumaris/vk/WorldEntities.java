package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.entity.EntityTags;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.vulkan.VkCommandBuffer;

import static io.github.sn4rmy.lumaris.pack.PackDefinition.ENTITY_HEADER_BYTES;
import static io.github.sn4rmy.lumaris.pack.PackDefinition.ENTITY_STRIDE;
import static org.lwjgl.vulkan.VK10.vkCmdUpdateBuffer;

/** One bounded snapshot per frame, independent of visibility and the pack's model passes. */
final class WorldEntities {
	/** A jump this far between two samples is a teleport, not movement. */
	private static final double JUMP = 16.0;
	/** Older samples say nothing about the current movement. */
	private static final double MAX_TICKS = 20.0;
	private final long buffer;
	private final ByteBuffer data;
	private final int limit;
	private final PriorityQueue<Entity> nearest;
	/** Interpolated position and the entity's own time (its ticks plus the partial tick) in the last written frame. */
	private Map<Entity, Sample> previous = new IdentityHashMap<>();
	private Map<Entity, Sample> current = new IdentityHashMap<>();
	private double x, y, z;

	private record Sample(double x, double y, double z, double time) {}

	WorldEntities(long buffer, int bytes) {
		this.buffer = buffer;
		this.data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
		this.limit = (bytes - ENTITY_HEADER_BYTES) / ENTITY_STRIDE;
		this.nearest = new PriorityQueue<>(limit, Comparator.comparingDouble((Entity e) -> e.distanceToSqr(x, y, z))
			.thenComparingInt(Entity::getId).reversed());
	}

	void update(VkCommandBuffer cmd, FrameData frame) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		x = frame.cameraX;
		y = frame.cameraY;
		z = frame.cameraZ;
		int total = 0;
		data.clear();
		if (level != null) {
			for (Entity entity : level.entitiesForRendering()) {
				if (entity.isRemoved() || entity.isInvisible() || entity.isSpectator()) {
					continue;
				}
				total++;
				if (nearest.size() == limit) {
					if (nearest.comparator().compare(entity, nearest.element()) <= 0) {
						continue;
					}
					nearest.remove();
				}
				nearest.add(entity);
			}
		}
		int count = nearest.size();
		data.putInt(count).putInt(total).putLong(0);
		// The farthest comes off first. Write backwards so shaders can take a shorter prefix.
		while (!nearest.isEmpty()) {
			Entity entity = nearest.remove();
			float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));
			AABB box = entity.tickCount == 0 ? entity.getBoundingBox() : entity.getInterpolatedBoundingBox(partial);
			Vec3 velocity = velocity(entity, partial);
			int flags = (entity == mc.getCameraEntity() ? 1 : 0) | (entity.isOnFire() ? 2 : 0) | (entity.isCurrentlyGlowing() ? 4 : 0);
			data.position(ENTITY_HEADER_BYTES + nearest.size() * ENTITY_STRIDE);
			data.putFloat((float) (box.minX - x)).putFloat((float) (box.minY - y)).putFloat((float) (box.minZ - z)).putInt(entity.getId());
			data.putFloat((float) (box.maxX - x)).putFloat((float) (box.maxY - y)).putFloat((float) (box.maxZ - z)).putInt(EntityTags.groupId(entity.getType()));
			data.putFloat((float) velocity.x).putFloat((float) velocity.y).putFloat((float) velocity.z).putInt(flags);
		}
		vkCmdUpdateBuffer(cmd, buffer, 0, data.position(0).limit(ENTITY_HEADER_BYTES + count * ENTITY_STRIDE));
		Map<Entity, Sample> old = previous;
		previous = current;
		current = old;
		current.clear();
	}

	/**
	 * Blocks per tick from the rendered positions, like motion vectors. The game's own movement vector is zero for other players (the
	 * server does not send it) and differs from the interpolated position for mobs.
	 */
	private Vec3 velocity(Entity entity, float partial) {
		Vec3 position = entity.getPosition(partial);
		Sample now = new Sample(position.x, position.y, position.z, (double) entity.tickCount + partial);
		current.put(entity, now);
		Sample last = previous.get(entity);
		if (last == null) {
			return Vec3.ZERO;
		}
		double ticks = now.time - last.time;
		double dx = now.x - last.x, dy = now.y - last.y, dz = now.z - last.z;
		if (!(ticks > 0.0 && ticks <= MAX_TICKS) || dx * dx + dy * dy + dz * dz >= JUMP * JUMP) {
			return Vec3.ZERO;
		}
		return new Vec3(dx / ticks, dy / ticks, dz / ticks);
	}
}
