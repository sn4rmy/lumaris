package io.github.sn4rmy.lumaris.bench;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.bench.mixin.AnimationStateAccessor;
import io.github.sn4rmy.lumaris.bench.mixin.TextureAtlasAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;

/**
 * Holds everything that moves by itself, so that two runs of the same code give the same picture: clouds (game time), animated textures
 * (the client's level is frozen, the animations are put on their first frame), particles (there are none) and the time the pack's shaders see.
 */
public final class Still {
	/** Pack time in a still picture. */
	private static final long PACK_NANOS = 100_000_000_000L;
	/** Game time in a still picture, it moves the clouds. */
	public static final long GAME_TIME = 100_000L;
	/** Length of Lumaris's jitter sequence: with TAA the picture depends a little on the place in it. */
	private static final int JITTER_SAMPLES = 8;
	/** Degrees the sun and the moon move on in every frame of a still picture ({@code -PsunRate}): 0.0025 is their pace at 120 FPS. */
	private static final double SUN_RATE = Double.parseDouble(System.getProperty("lumaris.bench.sunRate", "0"));
	/** Nanoseconds the pack's clock moves on in every frame of a still picture ({@code -Pclock}): old packs divide by the time since the last frame. */
	private static final long CLOCK = Long.getLong("lumaris.bench.clock", 0L);
	/**
	 * The first picture is taken after so many frames, and the clock stops at it ({@code -PclockStop}). A second one ({@code -Pburst=2}) shows
	 * the same moment at rest: what differs is what the pack's filters make of things that move.
	 */
	private static final int CLOCK_STOP = Integer.getInteger("lumaris.bench.clockStop", 0);
	private static int stoppedAt;
	private static int beganAt;
	/** The pack's frame index of the last frame. */
	public static int frameIndex;
	private static boolean active;

	private Still() {
	}

	public static boolean active() {
		return active;
	}

	/** How far the sun has moved on since the picture began, in radians. */
	public static float sunMoved() {
		return active ? (float) Math.toRadians(SUN_RATE * (frameIndex - beganAt)) : 0.0F;
	}

	/** What the pack's clock shows. */
	public static long packNanos() {
		return PACK_NANOS + CLOCK * (Math.min(frameIndex, stoppedAt) - beganAt);
	}

	static void begin(Minecraft mc) {
		active = true;
		beganAt = frameIndex;
		stoppedAt = Integer.MAX_VALUE;
		mc.level.tickRateManager().setFrozen(true);
		mc.level.setTimeFromServer(GAME_TIME);
		// flames of torches are born at random, no new ones come while the level is frozen
		mc.particleEngine.clearParticles();
		mc.getAtlasManager().forEach((id, atlas) -> {
			TextureAtlasAccessor animated = (TextureAtlasAccessor) atlas;
			for (SpriteContents.AnimationState animation : animated.lumaris$animations()) {
				AnimationStateAccessor state = (AnimationStateAccessor) animation;
				state.lumaris$setFrame(0);
				state.lumaris$setSubFrame(0);
				state.lumaris$setDirty(true);
			}
			animated.lumaris$upload();
		});
	}

	/** Is it time for the first picture? */
	static boolean due(double seconds) {
		return CLOCK_STOP > 0 ? frameIndex - beganAt >= CLOCK_STOP : seconds >= 1.5;
	}

	/** The first picture shows the last frame. */
	static void taken() {
		if (CLOCK_STOP > 0) {
			stoppedAt = Math.min(stoppedAt, frameIndex);
		}
	}

	static boolean rightFrame() {
		return LumarisRenderer.activePackId() == null || frameIndex % JITTER_SAMPLES == 0;
	}

	static void end(Minecraft mc) {
		active = false;
		mc.level.tickRateManager().setFrozen(false);
	}
}
