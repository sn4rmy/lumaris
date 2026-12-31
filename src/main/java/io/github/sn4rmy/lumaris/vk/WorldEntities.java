package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.vulkan.VkCommandBuffer;

import static io.github.sn4rmy.lumaris.pack.PackDefinition.ENTITY_HEADER_BYTES;
import static io.github.sn4rmy.lumaris.pack.PackDefinition.ENTITY_STRIDE;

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
		this.nearest = new PriorityQueue<>(limit, Comparator.comparingDouble(this::order)
			.thenComparingInt(Entity::getId).reversed());
	}

	/** Lightning comes before everything else: it lights up the land from far away, and a farm next to the player must not push it out. */
	private double order(Entity entity) {
		return entity instanceof LightningBolt ? -1.0 : entity.distanceToSqr(x, y, z);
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
				// an invisible one in the list would tell where it hides; the game still draws the torch in the player's own hand
				if (entity.isRemoved() || entity.isSpectator() || entity.isInvisible() && entity != mc.getCameraEntity()) {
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
			Vec3 look = entity.getViewVector(partial);
			BlockState main = null;
			BlockState off = null;
			if (entity instanceof LivingEntity living) {
				main = heldBlock(living.getMainHandItem());
				off = heldBlock(living.getOffhandItem());
			} else if (entity instanceof ItemEntity item) {
				main = heldBlock(item.getItem());
			}
			int mainLight = main != null ? main.getLightEmission() : 0;
			int offLight = off != null ? off.getLightEmission() : 0;
			int ownLight = Math.max(entity.isOnFire() ? 15 : 0, Math.max(mainLight, offLight));
			int flags = (entity == mc.getCameraEntity() ? 1 : 0) | (entity.isOnFire() ? 2 : 0) | (entity.isCurrentlyGlowing() ? 4 : 0)
				| (entity instanceof Player ? 8 : 0) | (entity instanceof ItemEntity ? 16 : 0) | (entity instanceof LivingEntity ? 32 : 0)
				| (entity.isInWater() ? 64 : 0) | (entity.onGround() ? 128 : 0) | (entity.isInvisible() ? 256 : 0);
			data.position(ENTITY_HEADER_BYTES + nearest.size() * ENTITY_STRIDE);
			data.putFloat((float) (box.minX - x)).putFloat((float) (box.minY - y)).putFloat((float) (box.minZ - z)).putInt(entity.getId());
			data.putFloat((float) (box.maxX - x)).putFloat((float) (box.maxY - y)).putFloat((float) (box.maxZ - z)).putInt(EntityTags.groupId(entity.getType()));
			data.putFloat((float) velocity.x).putFloat((float) velocity.y).putFloat((float) velocity.z).putInt(flags);
			data.putFloat((float) look.x).putFloat((float) look.y).putFloat((float) look.z).putInt(ownLight | mainLight << 4 | offLight << 8);
			data.putInt(main != null ? BlockIds.idOf(main) : 0).putInt(off != null ? BlockIds.idOf(off) : 0).putFloat(entity.getEyeHeight())
				.putFloat(entity.tickCount + partial);
		}
		VkBridge.updateBuffer(cmd, buffer, 0, data.position(0).limit(ENTITY_HEADER_BYTES + count * ENTITY_STRIDE));
		Map<Entity, Sample> old = previous;
		previous = current;
		current = old;
		current.clear();
	}

	/** The maps hold entities, and those hold their world with all its chunks. */
	void forget() {
		previous.clear();
		current.clear();
	}

	private static BlockState heldBlock(ItemStack stack) {
		return stack.getItem() instanceof BlockItem item ? item.getBlock().defaultBlockState() : null;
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
