package io.github.sn4rmy.refract.shadow;

import io.github.sn4rmy.refract.vk.FrameData;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * The shadow maps' views: orthographic boxes looking along the light, one per cascade. Positions are camera-relative, like everything
 * else the game draws.
 */
public final class ShadowFrustum {
	/**
	 * How far each box reaches past its own extent towards the light, so casters above the covered area (tall terrain, the build
	 * height when the light is high) still land in the map.
	 */
	public static final float TOWARDS_LIGHT = 256.0F;
	/** Where the split formula starts, in blocks: the first cascade never ends closer than this. */
	private static final double SPLIT_NEAR = 1.0;
	/** Widening of the view when casters outside it are culled, in texels of the cascade (filtering) and at least in blocks. */
	private static final float CULL_MARGIN_TEXELS = 16.0F;
	private static final float CULL_MARGIN_BLOCKS = 2.0F;

	/**
	 * Resolved shadow settings.
	 *
	 * @param ends where each cascade ends (view depth for the view fit, half side for the camera fit); the last one is {@code distance}
	 */
	public record Layout(int resolution, float distance, boolean viewFit, float[] ends) {
		public int cascades() {
			return this.ends.length;
		}
	}

	private ShadowFrustum() {
	}

	/**
	 * Where each of {@code count} cascades ends: {@code given} first, the rest from a blend of
	 * a logarithmic and a uniform split ({@code split} 1 is fully logarithmic), the last at {@code distance}.
	 */
	public static float[] splits(int count, float distance, double split, double[] given) {
		float[] ends = new float[count];
		for (int i = 0; i < count - 1; i++) {
			double t = (i + 1.0) / count;
			double log = SPLIT_NEAR * Math.pow(distance / SPLIT_NEAR, t);
			double uniform = SPLIT_NEAR + (distance - SPLIT_NEAR) * t;
			ends[i] = (float) (i < given.length ? given[i] : split * log + (1.0 - split) * uniform);
		}
		ends[count - 1] = distance;
		// increasing, each at least a block past the previous, all below the last
		for (int i = 0; i < count - 1; i++) {
			float min = i == 0 ? 1.0F : ends[i - 1] + 1.0F;
			ends[i] = Math.clamp(ends[i], min, Math.max(min, distance - (count - 1 - i)));
		}
		return ends;
	}

	/**
	 * Fills the shadow matrices of {@code frame}; {@code frame.shadowLightDirection}, the camera position, {@code frame.view} and
	 * {@code frame.projection} must be set.
	 */
	public static void update(FrameData frame, Layout layout) {
		Vector3f light = frame.shadowLightDirection;
		// the sun and moon move in the X-Y plane, so Z is a stable "up" for the map (no rotation of the texel grid over the day)
		boolean alongZ = Math.abs(light.z) > 0.99F;
		Matrix4d rotation = new Matrix4d().setLookAlong(-light.x, -light.y, -light.z, alongZ ? 1.0 : 0.0, 0.0, alongZ ? 0.0 : 1.0);
		Matrix4f rotationF = new Matrix4f(rotation);
		Vector3d cameraLight = rotation.transformPosition(new Vector3d(frame.cameraX, frame.cameraY, frame.cameraZ));

		// view fit: the camera's forward direction and the extent of its view per block of depth
		Vector3f forward = new Matrix4f(frame.view).invert().transformDirection(new Vector3f(0.0F, 0.0F, -1.0F)).normalize();
		double tanX = 1.0 / Math.abs(frame.projection.m00());
		double tanY = 1.0 / Math.abs(frame.projection.m11());
		double spread = tanX * tanX + tanY * tanY;

		Vector3f[] rays = layout.viewFit() ? viewRays(frame) : null;
		Matrix4f view = new Matrix4f();
		Matrix4f projection = new Matrix4f();
		float start = 0.0F;
		for (int i = 0; i < FrameData.MAX_CASCADES; i++) {
			if (i >= layout.cascades()) {
				frame.shadowCascadeViewProjection[i].identity();
				frame.shadowCascadeSize[i] = 0.0F;
				frame.shadowCascadeSplit[i] = 0.0F;
				continue;
			}
			float end = layout.ends()[i];
			Vector3f center = new Vector3f();
			float radius;
			if (layout.viewFit()) {
				// the smallest sphere around this slice of the view: its corners at depth `start` and `end`; the radius depends only on the
				// field of view, so the map's scale does not change while the camera turns
				double along = (end + start) * (1.0 + spread) / 2.0;
				if (along > end) {
					along = end;
				}
				double r = Math.sqrt((end - along) * (end - along) + end * end * spread);
				radius = (float) Math.ceil(r);
				center.set(forward).mul((float) along);
			} else {
				radius = end;
			}
			// snap the box to whole texels in light space, so the map does not shimmer while the camera moves
			Vector3f centerLight = rotationF.transformDirection(new Vector3f(center));
			double texel = 2.0 * radius / layout.resolution();
			double worldX = cameraLight.x + centerLight.x;
			double worldY = cameraLight.y + centerLight.y;
			double snappedX = Math.floor(worldX / texel) * texel;
			double snappedY = Math.floor(worldY / texel) * texel;
			view.translation((float) (cameraLight.x - snappedX), (float) (cameraLight.y - snappedY), -centerLight.z).mul(rotationF);
			projection.setOrtho(-radius, radius, -radius, radius, -(radius + TOWARDS_LIGHT), radius, true);
			projection.mul(view, frame.shadowCascadeViewProjection[i]);
			ShadowVolume volume = frame.shadowVolumes[i];
			volume.set(frame.shadowCascadeViewProjection[i]);
			if (rays != null) {
				// the deepest point of the view inside the cascade's box, at most
				float deepest = center.length() + radius * 1.75F;
				volume.limitToView(rays, forward, light, deepest, Math.max(CULL_MARGIN_BLOCKS, (float) texel * CULL_MARGIN_TEXELS));
			}
			frame.shadowCascadeView[i].set(view);
			frame.shadowCascadeProjection[i].set(projection);
			frame.shadowCascadeSize[i] = radius;
			frame.shadowCascadeSplit[i] = end;
			if (i == 0) {
				frame.shadowView.set(view);
				frame.shadowProjection.set(projection);
			}
			start = end;
		}
		frame.shadowCascadeCount = layout.cascades();
		frame.shadowResolution = layout.resolution();
		frame.shadowDistance = layout.distance();
	}

	/** Directions of the view's corners in camera-relative space, in order around the view. */
	private static Vector3f[] viewRays(FrameData frame) {
		Matrix4f inverse = new Matrix4f(frame.projection).mul(frame.view).invert();
		Vector3f[] rays = new Vector3f[4];
		for (int i = 0; i < 4; i++) {
			float x = i == 0 || i == 3 ? -1.0F : 1.0F;
			float y = i < 2 ? -1.0F : 1.0F;
			// reverse-Z: 1 is the near plane
			Vector3f near = inverse.transformProject(x, y, 1.0F, new Vector3f());
			rays[i] = inverse.transformProject(x, y, 0.1F, new Vector3f()).sub(near).normalize();
		}
		return rays;
	}

	public static void disable(FrameData frame) {
		frame.shadowView.identity();
		frame.shadowProjection.identity();
		frame.shadowResolution = 0;
		frame.shadowDistance = 0.0F;
		frame.shadowCascadeCount = 0;
		for (int i = 0; i < FrameData.MAX_CASCADES; i++) {
			frame.shadowCascadeViewProjection[i].identity();
			frame.shadowCascadeSize[i] = 0.0F;
			frame.shadowCascadeSplit[i] = 0.0F;
		}
	}
}
