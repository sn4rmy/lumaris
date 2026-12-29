package io.github.sn4rmy.lumaris.shadow;

import io.github.sn4rmy.lumaris.vk.FrameData;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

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
	private static final double MOUNTAINS = 128.0;
	/** Where the split formula starts, in blocks: the first cascade never ends closer than this. */
	private static final double SPLIT_NEAR = 1.0;
	/** Widening of the view when casters outside it are culled, in texels of the cascade (filtering) and at least in blocks. */
	private static final float CULL_MARGIN_TEXELS = 16.0F;
	private static final float CULL_MARGIN_BLOCKS = 2.0F;

	/**
	 * Resolved shadow settings.
	 *
	 * @param ends where each cascade ends (distance from the camera for the view fit, half side for the camera fit); the last one is {@code distance}
	 */
	public record Layout(int resolution, float distance, boolean viewFit, float[] ends) {
		public int cascades() {
			return this.ends.length;
		}
	}

	/**
	 * What the pack asks for, with its options resolved. {@code split} and {@code given}: see {@link #splits}.
	 */
	public record Settings(int resolution, float distance, boolean viewFit, int cascades, double split, double[] given) {
		/** The layout when nothing farther away than {@code visible} blocks can be seen: texels past that would be wasted. */
		public Layout within(float visible) {
			float distance = Math.min(this.distance, visible);
			return new Layout(this.resolution, distance, this.viewFit, splits(this.cascades, distance, this.split, this.given));
		}
	}

	private ShadowFrustum() {
	}

	/**
	 * How far from the camera the farthest block is that can be seen. The game shows the chunks whose offset from the camera's, less one
	 * on each axis, is shorter than the render distance, so their far corners are up to two chunks further on both axes. Above and below:
	 * down to the sea, and mountains of {@link #MOUNTAINS} blocks above the camera.
	 */
	public static float visibleDistance(int renderDistance, double aboveSea) {
		return (float) Math.hypot((renderDistance + 2.0 * Math.sqrt(2.0)) * 16.0, Math.max(MOUNTAINS, aboveSea));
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
	 * {@code frame.projection} must be set. {@code cascades}: which of them keep the map of an earlier frame
	 * ({@link FrameData#shadowCascadeKept}); null when all are drawn.
	 */
	public static void update(FrameData frame, Layout layout, @Nullable ShadowCascades cascades) {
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

		// the view fit's cascades end at distances from the camera; up to that depth the whole width of the view is closer than that
		double depthOfDistance = layout.viewFit() ? 1.0 / Math.sqrt(1.0 + spread) : 1.0;
		// every cascade reaches as far towards the light as the last one: a mountain far away shades the ground at the camera too
		int last = layout.cascades() - 1;
		Slice lastSlice = slice(last > 0 ? layout.ends()[last - 1] * depthOfDistance : 0.0, layout.ends()[last] * depthOfDistance, spread);
		double lastReach = layout.viewFit() ? lastSlice.radius + TOWARDS_LIGHT + lastSlice.along * forward.dot(light) : layout.ends()[last] + TOWARDS_LIGHT;

		Vector3f[] rays = layout.viewFit() ? viewRays(frame) : null;
		if (cascades != null && rays != null) {
			cascades.look(frame, rays);
		}
		Matrix4f view = new Matrix4f();
		Matrix4f projection = new Matrix4f();
		float start = 0.0F;
		for (int i = 0; i < FrameData.MAX_CASCADES; i++) {
			frame.shadowCascadeKept[i] = false;
			if (i >= layout.cascades()) {
				frame.shadowCascadeViewProjection[i].identity();
				frame.shadowCascadeSize[i] = 0.0F;
				frame.shadowCascadeSplit[i] = 0.0F;
				continue;
			}
			float end = (float) (layout.ends()[i] * depthOfDistance);
			Vector3f center = new Vector3f();
			float radius;
			if (layout.viewFit()) {
				Slice slice = slice(start, end, spread);
				radius = (float) slice.radius;
				center.set(forward).mul((float) slice.along);
			} else {
				radius = end;
			}
			start = end;
			frame.shadowCascadeSplit[i] = layout.ends()[i];
			double texel = 2.0 * radius / layout.resolution();
			float reach = Math.max(radius + TOWARDS_LIGHT, (float) (lastReach - center.dot(light)));
			// the deepest point of the view inside the cascade's box, at most; looking towards the light the box goes on for its reach
			float deepest = center.length() + radius * 1.75F + Math.max(0.0F, forward.dot(light)) * (reach - radius);
			float margin = Math.max(CULL_MARGIN_BLOCKS, (float) texel * CULL_MARGIN_TEXELS);
			if (cascades != null && cascades.keeps(i, frame, center, radius, rays != null ? ShadowVolume.corners(rays, forward, deepest) : null, margin)) {
				frame.shadowCascadeKept[i] = true;
				cascades.keep(i, frame);
				continue;
			}
			// snap the box to whole texels in light space, so the map does not shimmer while the camera moves
			Vector3f centerLight = rotationF.transformDirection(new Vector3f(center));
			double worldX = cameraLight.x + centerLight.x;
			double worldY = cameraLight.y + centerLight.y;
			double snappedX = Math.floor(worldX / texel) * texel;
			double snappedY = Math.floor(worldY / texel) * texel;
			view.translation((float) (cameraLight.x - snappedX), (float) (cameraLight.y - snappedY), -centerLight.z).mul(rotationF);
			projection.setOrtho(-radius, radius, -radius, radius, -reach, radius, true);
			projection.mul(view, frame.shadowCascadeViewProjection[i]);
			ShadowVolume volume = frame.shadowVolumes[i];
			volume.set(frame.shadowCascadeViewProjection[i]);
			if (rays != null) {
				float turn = cascades != null ? cascades.allowance(i) : 0.0F;
				volume.limitToView(turn > 0.0F ? widened(rays, forward, turn * (1.0 / Math.min(tanX, tanY) + Math.min(tanX, tanY))) : rays, forward, light,
					deepest * (float) (1.0 + turn * Math.sqrt(spread)), margin);
			}
			frame.shadowCascadeView[i].set(view);
			frame.shadowCascadeProjection[i].set(projection);
			frame.shadowCascadeSize[i] = radius;
		}
		frame.shadowView.set(frame.shadowCascadeView[0]);
		frame.shadowProjection.set(frame.shadowCascadeProjection[0]);
		frame.shadowCascadeCount = layout.cascades();
		frame.shadowResolution = layout.resolution();
		frame.shadowDistance = layout.distance();
	}

	/**
	 * One map with a view and a projection from elsewhere, which are in {@code frame} already. {@code onlySeen}: things that cannot shade
	 * anything the camera sees within {@code distance} are left out.
	 */
	public static void given(FrameData frame, int resolution, float distance, boolean onlySeen) {
		Matrix4f view = frame.shadowCascadeView[0];
		Matrix4f projection = frame.shadowCascadeProjection[0];
		disable(frame);
		projection.mul(view, frame.shadowCascadeViewProjection[0]);
		ShadowVolume volume = frame.shadowVolumes[0];
		volume.set(frame.shadowCascadeViewProjection[0]);
		if (onlySeen) {
			Vector3f forward = new Matrix4f(frame.view).invert().transformDirection(new Vector3f(0.0F, 0.0F, -1.0F)).normalize();
			Vector3f light = new Matrix4f(view).invert().transformDirection(new Vector3f(0.0F, 0.0F, 1.0F)).normalize();
			// the corners of the map are farther away than its sides
			volume.limitToView(viewRays(frame), forward, light, distance * 1.75F, Math.max(CULL_MARGIN_BLOCKS, 2.0F * distance / resolution * CULL_MARGIN_TEXELS));
		}
		frame.shadowView.set(view);
		frame.shadowProjection.set(projection);
		frame.shadowCascadeCount = 1;
		frame.shadowCascadeSize[0] = distance;
		frame.shadowCascadeSplit[0] = distance;
		frame.shadowResolution = resolution;
		frame.shadowDistance = distance;
	}

	/** The smallest sphere around a slice of the view: its centre's depth along the view and its radius. */
	private record Slice(double along, double radius) {}

	/**
	 * The slice between two depths; the sphere goes through its corners. It depends only on the field of view, so the map's scale does not
	 * change while the camera turns. {@code spread}: squared extent of the view's corners per block of depth.
	 */
	private static Slice slice(double start, double end, double spread) {
		double along = Math.min(end, (end + start) * (1.0 + spread) / 2.0);
		return new Slice(along, Math.ceil(Math.sqrt((end - along) * (end - along) + end * end * spread)));
	}

	/** The view with its corners moved outwards by a share of their distance from its middle. */
	private static Vector3f[] widened(Vector3f[] rays, Vector3f forward, double share) {
		Vector3f[] out = ShadowVolume.corners(rays, forward, 1.0F);
		for (Vector3f ray : out) {
			ray.sub(forward).mul((float) (1.0 + share)).add(forward).normalize();
		}
		return out;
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
			frame.shadowCascadeKept[i] = false;
			frame.shadowCascadeViewProjection[i].identity();
			frame.shadowCascadeSize[i] = 0.0F;
			frame.shadowCascadeSplit[i] = 0.0F;
		}
	}
}
