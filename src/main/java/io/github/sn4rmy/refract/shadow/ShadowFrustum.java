package io.github.sn4rmy.refract.shadow;

import io.github.sn4rmy.refract.vk.FrameData;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * The shadow map's view: an orthographic box around the camera, looking along the light. Positions are camera-relative, like
 * everything else the game draws.
 */
public final class ShadowFrustum {
	/**
	 * How far the box reaches past {@code distance} towards the light, so casters above the covered area (tall terrain,
	 * the build height when the light is high) still land in the map.
	 */
	public static final float TOWARDS_LIGHT = 256.0F;

	private ShadowFrustum() {
	}

	/** Fills the shadow matrices of {@code frame}; {@code frame.shadowLightDirection} and the camera position must be set. */
	public static void update(FrameData frame, int resolution, float distance) {
		Vector3f light = frame.shadowLightDirection;
		// the sun and moon move in the X-Y plane, so Z is a stable "up" for the map (no rotation of the texel grid over the day)
		boolean alongZ = Math.abs(light.z) > 0.99F;
		Matrix4d rotation = new Matrix4d().setLookAlong(-light.x, -light.y, -light.z, alongZ ? 1.0 : 0.0, 0.0, alongZ ? 0.0 : 1.0);

		// snap the box to whole texels in light space, so the map does not shimmer while the camera moves
		Vector3d camera = rotation.transformPosition(new Vector3d(frame.cameraX, frame.cameraY, frame.cameraZ));
		double texel = 2.0 * distance / resolution;
		double snappedX = Math.floor(camera.x / texel) * texel;
		double snappedY = Math.floor(camera.y / texel) * texel;
		frame.shadowView.translation((float) (camera.x - snappedX), (float) (camera.y - snappedY), 0.0F).mul(new Matrix4f(rotation));

		frame.shadowProjection.setOrtho(-distance, distance, -distance, distance, -(distance + TOWARDS_LIGHT), distance, true);
		frame.shadowResolution = resolution;
		frame.shadowDistance = distance;
	}

	public static void disable(FrameData frame) {
		frame.shadowView.identity();
		frame.shadowProjection.identity();
		frame.shadowResolution = 0;
		frame.shadowDistance = 0.0F;
	}
}
