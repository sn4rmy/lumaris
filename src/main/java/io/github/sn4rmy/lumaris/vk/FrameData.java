package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.shadow.ShadowVolume;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.joml.Vector4i;

/** Contents of the LumarisFrame uniform block (std140, see docs/FORMAT.md §7). */
public final class FrameData {
	public static final int MAX_CASCADES = 4;
	public static final int MAX_BIOME_GROUPS = 16;
	// dimensionFlags
	public static final int DIMENSION_SKY_LIGHT = 1;
	public static final int DIMENSION_CEILING = 2;
	public static final int DIMENSION_SUN = 4;
	public static final int DIMENSION_END_SKY = 8;
	public static final int DIMENSION_FIXED_TIME = 16;
	public static final int SIZE = 10 * 64 + 14 * 16 + 8 * 4 + 16 + MAX_CASCADES * 64 + 3 * 16 + 18 * 16;

	public final Matrix4f view = new Matrix4f();
	public final Matrix4f projection = new Matrix4f();
	public final Matrix4f prevView = new Matrix4f();
	public final Matrix4f prevProjection = new Matrix4f();
	public final Vector4f cameraPosition = new Vector4f();
	public final Vector4f prevCameraPosition = new Vector4f();
	/** cameraPosition - prevCameraPosition, computed in double precision. */
	public final Vector4f cameraMotion = new Vector4f();
	public final Vector3f sunDirection = new Vector3f(0.0F, 1.0F, 0.0F);
	public final Vector3f moonDirection = new Vector3f(0.0F, -1.0F, 0.0F);
	/** xy: this frame's jitter in pixels, zw: last frame's. */
	public final Vector4f jitter = new Vector4f();
	public int width;
	public int height;
	/** The window's size. With upscaling the world is drawn smaller, at {@link #width} x {@link #height}. */
	public int displayWidth;
	public int displayHeight;
	public float time;
	public float deltaTime;
	public int frameIndex;
	public float rain;
	public float dayFactor;
	public float nearPlane;
	public float farPlane;
	public boolean historyValid;
	/** Camera-relative world position to shadow view; identity without a shadow pass. */
	public final Matrix4f shadowView = new Matrix4f();
	public final Matrix4f shadowProjection = new Matrix4f();
	/** Towards the light that casts the shadows: the sun, or the moon while the sun is below the horizon. */
	public final Vector3f shadowLightDirection = new Vector3f(0.0F, 1.0F, 0.0F);
	/** Shadow map size in texels, 0 without a shadow pass. */
	public int shadowResolution;
	public float shadowDistance;
	public float thunder;
	/** 0 = full moon … 7, as the game counts. */
	public int moonPhase;
	public float starBrightness;
	/** rgb: the game's sky colour above the camera (sRGB-encoded, as the game outputs it), a = 1. */
	public final Vector4f skyColor = new Vector4f();
	public final Vector4f fogColor = new Vector4f();
	/** rgba: the sunrise/sunset glow the game draws near the horizon, a its strength; 0 when there is none. */
	public final Vector4f sunsetColor = new Vector4f();
	/** x, y: render-distance fog start and end in blocks; z, w: environmental fog (water, lava, blindness...) start and end. */
	public final Vector4f fogRange = new Vector4f();
	/** The projection the game draws the first-person hand with (its own field of view, never jittered). */
	public final Matrix4f handProjection = new Matrix4f();
	/** x: distance at which the game's sky is fully fogged, y: distance at which clouds have faded out (blocks). */
	public final Vector4f fogEnd = new Vector4f();
	/** Per cascade: the shadow pass leaves it as it was drawn in an earlier frame. Not part of the uniforms. */
	public final boolean[] shadowCascadeKept = new boolean[MAX_CASCADES];
	/** Per cascade that is drawn: what to draw into it. Not part of the uniforms. */
	public final ShadowVolume[] shadowVolumes = {new ShadowVolume(), new ShadowVolume(), new ShadowVolume(), new ShadowVolume()};
	/** Per cascade: camera-relative position to that cascade's shadow clip space. Cascade 0 is shadowProjection * shadowView. */
	public final Matrix4f[] shadowCascadeViewProjection = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	/** Per cascade: half the side of the square it covers, in blocks (0 for cascades the pack does not have). */
	public final float[] shadowCascadeSize = new float[MAX_CASCADES];
	/** Per cascade: the distance from the camera where it ends (view depth for the "view" fit, radius for "camera"). */
	public final float[] shadowCascadeSplit = new float[MAX_CASCADES];
	/** 1 for a pack without cascades, 0 without a shadow pass. */
	public int shadowCascadeCount;
	/** 0 = air, 1 = water, 2 = lava, 3 = powder snow. */
	public int cameraFluid;
	public int worldDay;
	/** Ticks of the day, 0 to 24000, with the fraction of the current tick. */
	public float worldTime;
	public final Vector4i cameraBlock = new Vector4i();
	public final Vector4f cameraFract = new Vector4f();
	/** x, y: block and sky light at the camera, 0..1; z, w: the same, smoothed over time. */
	public final Vector4f cameraLight = new Vector4f();
	/** x: temperature, y: downfall of the biome at the camera; z, w: how much it rains or snows there when it does. Smoothed over time. */
	public final Vector4f climate = new Vector4f();
	/** x: night vision, y: blindness, z: darkness, w: the darkness effect's pulse. */
	public final Vector4f effects = new Vector4f();
	/** xyz: the player's eyes relative to the camera. */
	public final Vector4f playerEye = new Vector4f();
	/** x: lowest block, y: height, z: sea level. */
	public final Vector4i worldBounds = new Vector4i();
	/** x, y: light the blocks in the main hand and off hand give, 0..15; z, w: their block ids. */
	public final Vector4i heldLight = new Vector4i();
	public float wetness;
	public float lightningFlash;
	public float gamma;
	public float cloudHeight;
	public int dimensionFlags;
	/** 0 = first person, 1 = third person. */
	public int cameraView;
	/** xyz: towards the End's flash, w: its strength. */
	public final Vector4f endFlash = new Vector4f(0.0F, 1.0F, 0.0F, 0.0F);
	/** rgb: the light the game gives every place here, with no sky and no lamp near (sRGB-encoded), a = 1. */
	public final Vector4f ambientLight = new Vector4f(0.0F, 0.0F, 0.0F, 1.0F);
	/** How much of each of the pack's biome groups the camera is in, faded over time. */
	public final float[] biomeWeights = new float[MAX_BIOME_GROUPS];
	/** How far the land beyond the chunks reaches in blocks, 0 without any. */
	public float farDistance;
	/** How far chunks are drawn in blocks, the render distance. */
	public float chunkDistance;

	// not part of the uniform block
	/** The view has jumped (a teleport, another world): nothing of earlier frames fits this one. */
	public boolean historyReset;
	/** The projection the game draws the world with this frame (jitter included). */
	public final Matrix4f drawProjection = new Matrix4f();
	/** The projection the hand is drawn with this frame: {@link #handProjection}, jittered while upscaling. */
	public final Matrix4f drawHandProjection = new Matrix4f();
	/** Per cascade: the view and projection the shadow programs draw it with (their product is shadowCascadeViewProjection). */
	public final Matrix4f[] shadowCascadeView = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	public final Matrix4f[] shadowCascadeProjection = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	public double cameraX;
	public double cameraY;
	public double cameraZ;

	/** Data behind the frame uniforms for a pack that brings its own ({@link io.github.sn4rmy.lumaris.pack.PackDefinition.Foreign}). */
	public interface Extra {
		/** Called once per frame before anything else, when the camera and the world are known. */
		void begin(FrameData frame);

		/** {@code offset}: where its part of the block starts. */
		void write(FrameData frame, ByteBuffer block, int offset);

		/** Fills the view and projection of the shadow map. */
		void shadow(FrameData frame, Matrix4f view, Matrix4f projection);
	}

	private final Matrix4f scratch = new Matrix4f();

	public void write(ByteBuffer buffer) {
		int o = 0;
		this.view.get(o, buffer);
		o += 64;
		this.projection.get(o, buffer);
		o += 64;
		this.scratch.set(this.view).invert().get(o, buffer);
		o += 64;
		this.scratch.set(this.projection).invert().get(o, buffer);
		o += 64;
		this.prevView.get(o, buffer);
		o += 64;
		this.prevProjection.get(o, buffer);
		o += 64;
		this.cameraPosition.get(o, buffer);
		o += 16;
		this.prevCameraPosition.get(o, buffer);
		o += 16;
		this.cameraMotion.get(o, buffer);
		o += 16;
		new Vector4f(this.sunDirection, 0.0F).get(o, buffer);
		o += 16;
		new Vector4f(this.moonDirection, 0.0F).get(o, buffer);
		o += 16;
		new Vector4f(this.width, this.height, 1.0F / Math.max(1, this.width), 1.0F / Math.max(1, this.height)).get(o, buffer);
		o += 16;
		this.jitter.get(o, buffer);
		o += 16;
		buffer.putFloat(o, this.time);
		buffer.putFloat(o + 4, this.deltaTime);
		buffer.putInt(o + 8, this.frameIndex);
		buffer.putFloat(o + 12, this.rain);
		buffer.putFloat(o + 16, this.dayFactor);
		buffer.putFloat(o + 20, this.nearPlane);
		buffer.putFloat(o + 24, this.farPlane);
		buffer.putInt(o + 28, this.historyValid ? 1 : 0);
		o += 32;
		this.shadowView.get(o, buffer);
		o += 64;
		this.shadowProjection.get(o, buffer);
		o += 64;
		new Vector4f(this.shadowLightDirection, 0.0F).get(o, buffer);
		o += 16;
		float inverse = this.shadowResolution > 0 ? 1.0F / this.shadowResolution : 0.0F;
		new Vector4f(this.shadowResolution, this.shadowResolution, inverse, inverse).get(o, buffer);
		o += 16;
		buffer.putFloat(o, this.shadowDistance);
		buffer.putFloat(o + 4, this.thunder);
		buffer.putInt(o + 8, this.moonPhase);
		buffer.putFloat(o + 12, this.starBrightness);
		o += 16;
		this.skyColor.get(o, buffer);
		o += 16;
		this.fogColor.get(o, buffer);
		o += 16;
		this.sunsetColor.get(o, buffer);
		o += 16;
		this.fogRange.get(o, buffer);
		o += 16;
		this.handProjection.get(o, buffer);
		o += 64;
		this.scratch.set(this.handProjection).invert().get(o, buffer);
		o += 64;
		this.fogEnd.get(o, buffer);
		o += 16;
		for (Matrix4f m : this.shadowCascadeViewProjection) {
			m.get(o, buffer);
			o += 64;
		}
		for (int i = 0; i < MAX_CASCADES; i++) {
			buffer.putFloat(o + i * 4, this.shadowCascadeSize[i]);
			buffer.putFloat(o + 16 + i * 4, this.shadowCascadeSplit[i]);
		}
		o += 32;
		buffer.putInt(o, this.shadowCascadeCount);
		buffer.putInt(o + 4, this.cameraFluid).putInt(o + 8, this.worldDay).putFloat(o + 12, this.worldTime);
		o += 16;
		this.cameraBlock.get(o, buffer);
		o += 16;
		this.cameraFract.get(o, buffer);
		o += 16;
		this.cameraLight.get(o, buffer);
		o += 16;
		this.climate.get(o, buffer);
		o += 16;
		this.effects.get(o, buffer);
		o += 16;
		this.playerEye.get(o, buffer);
		o += 16;
		this.worldBounds.get(o, buffer);
		o += 16;
		this.heldLight.get(o, buffer);
		o += 16;
		buffer.putFloat(o, this.wetness).putFloat(o + 4, this.lightningFlash).putFloat(o + 8, this.gamma).putFloat(o + 12, this.cloudHeight);
		o += 16;
		this.endFlash.get(o, buffer);
		o += 16;
		for (int i = 0; i < MAX_BIOME_GROUPS; i++) {
			buffer.putFloat(o + i * 4, this.biomeWeights[i]);
		}
		o += MAX_BIOME_GROUPS * 4;
		buffer.putInt(o, this.dimensionFlags).putInt(o + 4, this.cameraView);
		int displayWidth = Math.max(1, this.displayWidth);
		int displayHeight = Math.max(1, this.displayHeight);
		buffer.putFloat(o + 8, (float) this.width / displayWidth).putFloat(o + 12, (float) this.height / displayHeight);
		o += 16;
		new Vector4f(displayWidth, displayHeight, 1.0F / displayWidth, 1.0F / displayHeight).get(o, buffer);
		o += 16;
		this.ambientLight.get(o, buffer);
		buffer.putFloat(o + 16, this.farDistance).putFloat(o + 20, this.chunkDistance);
	}
}
