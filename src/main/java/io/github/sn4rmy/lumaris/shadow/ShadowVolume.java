package io.github.sn4rmy.lumaris.shadow;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * What can cast a shadow into one cascade, for culling. Always the cascade's own box; with {@link #limitToView} also only what lies
 * between the light and something the camera sees. All positions are camera-relative.
 */
public final class ShadowVolume {
	/** The four sides of the view pyramid and its base, and one plane for each of its eight edges at most. */
	private static final int MAX_PLANES = 5 + 8;

	private final Matrix4f viewProjection = new Matrix4f();
	/** Inward normal and offset: a point is inside when {@code n · p + d >= 0}. */
	private final float[] planes = new float[MAX_PLANES * 4];
	private int planeCount;

	/** Positions to the cascade's clip space. */
	public Matrix4f viewProjection() {
		return this.viewProjection;
	}

	void set(ShadowVolume other) {
		this.viewProjection.set(other.viewProjection);
		System.arraycopy(other.planes, 0, this.planes, 0, other.planeCount * 4);
		this.planeCount = other.planeCount;
	}

	/**
	 * Whether everything that can shadow a point of another view pyramid is inside, apart from the box: the volume is convex and open
	 * towards the light, so it is enough to look at the pyramid's corners.
	 *
	 * @param apex the pyramid's camera position, from this volume's camera
	 * @param corners the corners of its base, from its own camera; they need {@code margin} blocks around them
	 */
	boolean covers(Vector3f apex, Vector3f[] corners, float margin) {
		for (int i = 0; i < this.planeCount; i++) {
			float nx = this.planes[i * 4];
			float ny = this.planes[i * 4 + 1];
			float nz = this.planes[i * 4 + 2];
			float distance = nx * apex.x + ny * apex.y + nz * apex.z + this.planes[i * 4 + 3];
			if (distance < 0.0F) {
				return false;
			}
			for (Vector3f corner : corners) {
				if (distance + nx * corner.x + ny * corner.y + nz * corner.z < margin) {
					return false;
				}
			}
		}
		return true;
	}

	/** The whole box of {@code viewProjection}. */
	void set(Matrix4f viewProjection) {
		this.viewProjection.set(viewProjection);
		this.planeCount = 0;
	}

	/**
	 * Keeps only what can shadow a point the camera sees: the view pyramid up to {@code depth}, swept towards the light.
	 *
	 * @param rays the directions of the view's corners, in order around the view
	 * @param light unit vector towards the light
	 * @param margin blocks by which the volume is widened (filter radius, normal offset)
	 */
	void limitToView(Vector3f[] rays, Vector3f forward, Vector3f light, float depth, float margin) {
		this.planeCount = 0;
		Vector3f[] corners = corners(rays, forward, depth);
		Vector3f inside = new Vector3f(forward).mul(depth * 0.5F);
		Vector3f[] normals = new Vector3f[5];
		for (int i = 0; i < 4; i++) {
			normals[i] = facing(new Vector3f(corners[i]).cross(corners[(i + 1) % 4]), inside);
		}
		normals[4] = new Vector3f(forward).negate();
		// swept towards the light, the pyramid stays bounded only by the faces that look away from it...
		boolean[] kept = new boolean[5];
		for (int i = 0; i < 5; i++) {
			kept[i] = normals[i].dot(light) >= 0.0F;
			if (kept[i]) {
				add(normals[i], i == 4 ? depth + margin : margin);
			}
		}
		// ...and by planes along the light through its outline: the edges between a kept and a dropped face
		for (int i = 0; i < 4; i++) {
			if (kept[(i + 3) % 4] != kept[i]) {
				Vector3f normal = new Vector3f(corners[i]).cross(light);
				if (normal.lengthSquared() > 1.0e-6F * depth * depth) {
					add(facing(normal, inside), margin);
				}
			}
			if (kept[i] != kept[4]) {
				Vector3f edge = new Vector3f(corners[(i + 1) % 4]).sub(corners[i]);
				Vector3f normal = edge.cross(light, new Vector3f());
				if (normal.lengthSquared() > 1.0e-6F * edge.lengthSquared()) {
					facing(normal, new Vector3f(inside).sub(corners[i]));
					add(normal, margin - normal.dot(corners[i]));
				}
			}
		}
	}

	/** Where the corners of the view are at a depth. */
	static Vector3f[] corners(Vector3f[] rays, Vector3f forward, float depth) {
		Vector3f[] corners = new Vector3f[rays.length];
		for (int i = 0; i < rays.length; i++) {
			corners[i] = new Vector3f(rays[i]).mul(depth / Math.max(1.0e-3F, rays[i].dot(forward)));
		}
		return corners;
	}

	/** Unit length, pointing to the side of {@code towards}. */
	private static Vector3f facing(Vector3f normal, Vector3f towards) {
		normal.normalize();
		return normal.dot(towards) < 0.0F ? normal.negate() : normal;
	}

	private void add(Vector3f normal, float offset) {
		int at = this.planeCount++ * 4;
		this.planes[at] = normal.x;
		this.planes[at + 1] = normal.y;
		this.planes[at + 2] = normal.z;
		this.planes[at + 3] = offset;
	}

	/** Whether an axis-aligned box may cast a shadow into the cascade; its minimum corner is at the given position. Conservative. */
	public boolean intersects(float x, float y, float z, float sizeX, float sizeY, float sizeZ) {
		float hx = sizeX * 0.5F;
		float hy = sizeY * 0.5F;
		float hz = sizeZ * 0.5F;
		float cx = x + hx;
		float cy = y + hy;
		float cz = z + hz;
		for (int i = 0; i < this.planeCount; i++) {
			float nx = this.planes[i * 4];
			float ny = this.planes[i * 4 + 1];
			float nz = this.planes[i * 4 + 2];
			if (nx * cx + ny * cy + nz * cz + Math.abs(nx) * hx + Math.abs(ny) * hy + Math.abs(nz) * hz + this.planes[i * 4 + 3] < 0.0F) {
				return false;
			}
		}
		// the clip box (x, y in [-1, 1], z in [0, 1]) of an affine transform
		Matrix4f m = this.viewProjection;
		if (m.m03() != 0.0F || m.m13() != 0.0F || m.m23() != 0.0F) {
			// a light with a perspective: the box says nothing
			return true;
		}
		float px = m.m00() * cx + m.m10() * cy + m.m20() * cz + m.m30();
		float py = m.m01() * cx + m.m11() * cy + m.m21() * cz + m.m31();
		float pz = m.m02() * cx + m.m12() * cy + m.m22() * cz + m.m32();
		float ex = hx * Math.abs(m.m00()) + hy * Math.abs(m.m10()) + hz * Math.abs(m.m20());
		float ey = hx * Math.abs(m.m01()) + hy * Math.abs(m.m11()) + hz * Math.abs(m.m21());
		float ez = hx * Math.abs(m.m02()) + hy * Math.abs(m.m12()) + hz * Math.abs(m.m22());
		return px + ex >= -1.0F && px - ex <= 1.0F && py + ey >= -1.0F && py - ey <= 1.0F && pz + ez >= 0.0F && pz - ez <= 1.0F;
	}
}
