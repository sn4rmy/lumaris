package io.github.sn4rmy.refract.vk;

import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Contents of the RefractFrame uniform block (std140, see docs/FORMAT.md §7). */
public final class FrameData {
	public static final int SIZE = 6 * 64 + 7 * 16 + 8 * 4;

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

	// not part of the uniform block
	/** The projection the game draws the world with this frame (jitter included). */
	public final Matrix4f drawProjection = new Matrix4f();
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
	}
}
