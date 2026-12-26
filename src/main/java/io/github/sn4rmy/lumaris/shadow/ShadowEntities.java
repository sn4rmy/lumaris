package io.github.sn4rmy.lumaris.shadow;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.mixin.FeatureRenderDispatcherAccessor;
import io.github.sn4rmy.lumaris.mixin.StagedVertexBufferAccessor;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Models that only the shadow map and rays see: entities and block entities inside the shadow boxes or near the camera that the game did
 * not extract for it, and the camera's own entity in first person. They go into feature frames of their own, which are prepared, recorded
 * and closed before the game prepares the level's; the game never draws them. Render thread only.
 */
public final class ShadowEntities {
	/** Opaque models, and player skins, which the game draws in its translucent phase (EntityPipelines.skin). */
	public static final Takes TAKES = new Takes(true, true, false);
	/** Rays also meet what is mostly opaque of translucent models, and enchanted ones. */
	public static final Takes RAY_TAKES = new Takes(true, true, true, true, false);
	/** Block entities are looked for this far away at most; nearly all renderers stop at 64 blocks. */
	private static final float BLOCK_ENTITY_DISTANCE = 128.0F;

	/** {@code rays}: also what {@code shadow} has, without {@code self}, the camera's own entity in first person. */
	public record Models(List<EntityCapture.Draw> shadow, List<EntityCapture.Draw> rays, List<EntityCapture.Draw> self) {}

	/** Models are submitted in groups, a feature frame each: those that cast shadows, those only rays can see, the camera's own entity. */
	private static final int SHADOW = 0, RAYS = 1, SELF = 2;
	private static final SubmitNodeStorage[] STORAGES = new SubmitNodeStorage[3];
	private static final boolean[] ANY = new boolean[3];
	/** Entities and block entities the game extracted for the camera this frame. */
	private static final Set<Object> EXTRACTED = Collections.newSetFromMap(new IdentityHashMap<>());
	private static boolean collecting;

	private ShadowEntities() {
	}

	/** The game starts extracting a frame. */
	public static void beginExtraction() {
		EXTRACTED.clear();
	}

	/** The game extracted this entity or block entity for the camera: its model is in the level's feature frame. */
	public static void markExtracted(Object entity) {
		if (!collecting) {
			EXTRACTED.add(entity);
		}
	}

	public static void endFrame() {
		EXTRACTED.clear();
	}

	/**
	 * This frame's draws of models out of view. Must run while no feature frame is in use; {@code frame} holds this frame's cascades,
	 * {@code shadowDistance} limits entities in the shadow map other than the camera's, {@code rayDistance} those for rays, 0 for none.
	 * The draws stay valid until the game's frame ends.
	 */
	public static Models collect(LevelRenderer levelRenderer, FeatureRenderDispatcher features, FrameData frame, float shadowDistance, float rayDistance) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null) {
			return new Models(List.of(), List.of(), List.of());
		}
		LevelRenderState state = mc.gameRenderer.gameRenderState().levelRenderState;
		collecting = true;
		try {
			for (int i = 0; i < STORAGES.length; i++) {
				ANY[i] = false;
				if (STORAGES[i] == null) {
					STORAGES[i] = new SubmitNodeStorage();
				}
			}
			submitEntities(mc, level, levelRenderer.entityRenderDispatcher(), state, frame, shadowDistance, rayDistance);
			submitBlockEntities(level, levelRenderer.blockEntityRenderDispatcher(), state, frame, shadowDistance, rayDistance);
		} catch (Throwable e) {
			// what was submitted before must not turn up in the first frame of the next pack
			Arrays.fill(STORAGES, null);
			throw e;
		} finally {
			collecting = false;
		}
		List<EntityCapture.Draw> shadow = new ArrayList<>(), rays = new ArrayList<>(), self = new ArrayList<>();
		for (int group = 0; group < STORAGES.length; group++) {
			if (!ANY[group]) {
				continue;
			}
			FeatureRenderDispatcher.PreparedFrame prepared;
			try {
				prepared = features.prepareFrame(STORAGES[group]);
			} catch (Throwable e) {
				Arrays.fill(STORAGES, null);
				abandon(features, e);
				throw e;
			}
			try (prepared) {
				if (group != RAYS && shadowDistance > 0.0F) {
					shadow.addAll(EntityCapture.record(prepared, TAKES));
				}
				if (rayDistance > 0.0F) {
					(group == SELF ? self : rays).addAll(EntityCapture.record(prepared, RAY_TAKES));
				}
			}
		}
		return new Models(shadow, rays, self);
	}

	/**
	 * A model failed while the dispatcher was preparing it. The game shares the dispatcher and its vertex buffer and never expects that:
	 * its own next prepareFrame would find the frame in use, the next vertex would be added to a half-written one, and vertex data that is
	 * not freed would make the buffer grow with every frame. So everything is put back as after a finished frame.
	 */
	private static void abandon(FeatureRenderDispatcher features, Throwable failure) {
		FeatureRenderDispatcherAccessor dispatcher = (FeatureRenderDispatcherAccessor) features;
		StagedVertexBufferAccessor vertices = (StagedVertexBufferAccessor) dispatcher.lumaris$stagedVertexBuffer();
		try {
			vertices.lumaris$setLastVertexBuilder(null);
			vertices.lumaris$setLastBuildingDraw(null);
			// the vertices of the mesh that was being written count as a result too, so that discard drops them with the others
			vertices.lumaris$stagingBuffer().build();
			vertices.lumaris$stagingBuffer().discard();
			dispatcher.lumaris$preparedFrame().close();
		} catch (RuntimeException e) {
			failure.addSuppressed(e);
		}
	}

	private static void submitEntities(Minecraft mc, ClientLevel level, EntityRenderDispatcher dispatcher, LevelRenderState state, FrameData frame,
		float shadowDistance, float rayDistance) {
		Camera camera = mc.gameRenderer.mainCamera();
		Entity cameraEntity = camera.entity();
		Vec3 cameraPos = state.cameraRenderState.pos;
		DeltaTracker delta = mc.getDeltaTracker();
		PoseStack poseStack = new PoseStack();
		Takes takes = rayDistance > 0.0F ? RAY_TAKES : TAKES;
		for (Entity entity : level.entitiesForRendering()) {
			// in its first tick an entity has no previous position to interpolate from
			if (entity.tickCount == 0 || EXTRACTED.contains(entity)) {
				continue;
			}
			float partialTicks = delta.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));
			int group = rayDistance > 0.0F ? SELF : SHADOW;
			if (entity != cameraEntity) {
				// as in the game, the player is not shown while the camera follows something else
				if (entity instanceof LocalPlayer || !entity.shouldRender(cameraPos.x, cameraPos.y, cameraPos.z)) {
					continue;
				}
				double away = entity.distanceToSqr(cameraPos);
				group = away <= shadowDistance * shadowDistance && castsShadow(frame, entity.getInterpolatedBoundingBox(partialTicks).inflate(0.5), cameraPos)
					? SHADOW : RAYS;
				if (group == RAYS && away > rayDistance * rayDistance) {
					continue;
				}
			}
			EntityRenderState entityState = dispatcher.extractEntity(entity, partialTicks);
			EntityTags.beginEntity(entityState.entityType, takes);
			try {
				dispatcher.submit(entityState, state.cameraRenderState, entityState.x - cameraPos.x, entityState.y - cameraPos.y, entityState.z - cameraPos.z,
					poseStack, STORAGES[group]);
			} finally {
				EntityTags.end();
			}
			ANY[group] = true;
		}
	}

	private static void submitBlockEntities(ClientLevel level, BlockEntityRenderDispatcher dispatcher, LevelRenderState state, FrameData frame,
		float shadowDistance, float rayDistance) {
		Vec3 cameraPos = state.cameraRenderState.pos;
		PoseStack poseStack = new PoseStack();
		Takes takes = rayDistance > 0.0F ? RAY_TAKES : TAKES;
		float distance = Math.min(Math.max(shadowDistance, rayDistance), BLOCK_ENTITY_DISTANCE);
		int minX = SectionPos.blockToSectionCoord(cameraPos.x - distance);
		int maxX = SectionPos.blockToSectionCoord(cameraPos.x + distance);
		int minZ = SectionPos.blockToSectionCoord(cameraPos.z - distance);
		int maxZ = SectionPos.blockToSectionCoord(cameraPos.z + distance);
		for (int cx = minX; cx <= maxX; cx++) {
			for (int cz = minZ; cz <= maxZ; cz++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) {
					continue;
				}
				for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
					BlockPos pos = blockEntity.getBlockPos();
					// most block entities have no renderer; models may reach past their block (banners, beds)
					if (dispatcher.getRenderer(blockEntity) == null || blockEntity.isRemoved() || EXTRACTED.contains(blockEntity)
						|| !pos.closerToCenterThan(cameraPos, distance)) {
						continue;
					}
					int group = pos.closerToCenterThan(cameraPos, shadowDistance) && castsShadow(frame, new AABB(pos).inflate(1.0), cameraPos) ? SHADOW : RAYS;
					if (group == RAYS && !pos.closerToCenterThan(cameraPos, rayDistance)) {
						continue;
					}
					// null for the ones the game draws wherever the camera looks (and has extracted already), and beyond their view distance
					BlockEntityRenderState blockState = dispatcher.tryExtractRenderState(blockEntity, state.worldPartialTicks, null, false);
					if (blockState == null) {
						continue;
					}
					poseStack.pushPose();
					poseStack.translate(pos.getX() - cameraPos.x, pos.getY() - cameraPos.y, pos.getZ() - cameraPos.z);
					EntityTags.beginBlockEntity(blockState.blockEntityType, takes);
					try {
						dispatcher.submit(blockState, poseStack, STORAGES[group], state.cameraRenderState);
					} finally {
						EntityTags.end();
					}
					poseStack.popPose();
					ANY[group] = true;
				}
			}
		}
	}

	/** Whether a world-space box can cast a shadow into some cascade that is drawn this frame. */
	private static boolean castsShadow(FrameData frame, AABB box, Vec3 cameraPos) {
		float x = (float) (box.minX - cameraPos.x);
		float y = (float) (box.minY - cameraPos.y);
		float z = (float) (box.minZ - cameraPos.z);
		for (int c = 0; c < frame.shadowCascadeCount; c++) {
			if (!frame.shadowCascadeKept[c] && frame.shadowVolumes[c].intersects(x, y, z, (float) box.getXsize(), (float) box.getYsize(), (float) box.getZsize())) {
				return true;
			}
		}
		return false;
	}
}
