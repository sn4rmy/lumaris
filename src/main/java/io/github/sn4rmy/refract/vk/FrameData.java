package io.github.sn4rmy.refract.vk;

import io.github.sn4rmy.refract.shadow.ShadowVolume;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Contents of the RefractFrame uniform block (std140, see docs/FORMAT.md §7). */
public final class FrameData {
	public static final int MAX_CASCADES = 4;
	public static final int SIZE = 10 * 64 + 14 * 16 + 8 * 4 + 16 + MAX_CASCADES * 64 + 3 * 16;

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
	/** Per cascade: what to draw into it. Not part of the uniforms. */
	public final ShadowVolume[] shadowVolumes = {new ShadowVolume(), new ShadowVolume(), new ShadowVolume(), new ShadowVolume()};
	/** Per cascade: camera-relative position to that cascade's shadow clip space. Cascade 0 is shadowProjection * shadowView. */
	public final Matrix4f[] shadowCascadeViewProjection = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	/** Per cascade: half the side of the square it covers, in blocks (0 for cascades the pack does not have). */
	public final float[] shadowCascadeSize = new float[MAX_CASCADES];
	/** Per cascade: the distance from the camera where it ends (view depth for the "view" fit, radius for "camera"). */
	public final float[] shadowCascadeSplit = new float[MAX_CASCADES];
	/** 1 for a pack without cascades, 0 without a shadow pass. */
	public int shadowCascadeCount;

	// not part of the uniform block
	/** The projection the game draws the world with this frame (jitter included). */
	public final Matrix4f drawProjection = new Matrix4f();
	/** Per cascade: the view and projection the shadow programs draw it with (their product is shadowCascadeViewProjection). */
	public final Matrix4f[] shadowCascadeView = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	public final Matrix4f[] shadowCascadeProjection = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	public double cameraX;
	public double cameraY;
	public double cameraZ;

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
		buffer.putInt(o + 4, 0).putInt(o + 8, 0).putInt(o + 12, 0);
	}
}
