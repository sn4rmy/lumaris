package io.github.sn4rmy.lumaris.shadow;

import io.github.sn4rmy.lumaris.vk.FrameData;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Cascades that are not drawn every frame (docs/FORMAT.md §4, {@code cascade_intervals}): what each was last drawn with, and whether that
 * still covers what the camera sees now. The matrices of a kept cascade only move along with the camera, so everything that stands still
 * is looked up exactly where it is. Render thread only.
 */
public final class ShadowCascades {
	/** How far what a cascade covers may have moved inside its kept map, in half sides of the map: packs fade shadows out about there. */
	private static final float MAX_DRIFT = 0.03F;
	/** Cosine of the largest turn of the light a kept map is used for (2 degrees, a few light steps). */
	private static final float MIN_LIGHT_COSINE = 0.9994F;
	/** The turn of the view, in radians, that the casters drawn into a map allow for before it has to be drawn again. */
	private static final float MIN_TURN = (float) Math.toRadians(0.5);
	private static final float MAX_TURN = (float) Math.toRadians(2.5);
	/**
	 * From this turn per frame on, a cascade with a larger one behind it may drift further: what its map misses at the edges of the picture
	 * comes from the larger one, a little coarser, for the frame or two until it is drawn again. A view that slows down gets it at once.
	 */
	private static final float FAST_TURN = MAX_TURN * 0.5F;
	private static final float MAX_FAST_DRIFT = 0.1F;
	private static final float MAX_FAST_TURN = (float) Math.toRadians(8.0);

	private static final class Drawn {
		final Matrix4f view = new Matrix4f();
		final Matrix4f projection = new Matrix4f();
		final ShadowVolume volume = new ShadowVolume();
		final Vector3f light = new Vector3f();
		float size;
		double cameraX;
		double cameraY;
		double cameraZ;
		boolean valid;
	}

	private final int[] intervals;
	private final Drawn[] drawn;
	private Vector3f @Nullable [] rays;
	private int raysFrame = -1;
	/** How far the view turned from the last frame to this one, in radians. */
	private float turn;

	/** {@code intervals}: per cascade, every how many frames it is drawn at least. */
	public ShadowCascades(int[] intervals) {
		this.intervals = intervals;
		this.drawn = new Drawn[intervals.length];
		for (int i = 0; i < intervals.length; i++) {
			this.drawn[i] = new Drawn();
		}
	}

	/** The maps were cleared or made anew. */
	public void invalidate() {
		for (Drawn d : this.drawn) {
			d.valid = false;
		}
	}

	/** The directions of the view's corners in this frame; the same frame may come more than once. */
	void look(FrameData frame, Vector3f[] now) {
		if (this.raysFrame == frame.frameIndex) {
			return;
		}
		this.turn = 0.0F;
		if (this.rays != null) {
			for (int i = 0; i < now.length; i++) {
				this.turn = Math.max(this.turn, now[i].distance(this.rays[i]));
			}
		}
		this.rays = now;
		this.raysFrame = frame.frameIndex;
	}

	/** By how much (radians) to widen the view for a cascade that is drawn now, so that it can be kept while the camera turns on. */
	float allowance(int cascade) {
		int interval = this.intervals[cascade];
		float most = turnsFast(cascade) ? MAX_FAST_TURN : MAX_TURN;
		if (interval == 1 || this.turn > most * 0.85F) {
			// turning too fast to keep it even once
			return 0.0F;
		}
		return Math.min(most, MIN_TURN + this.turn * interval * 1.5F);
	}

	private boolean turnsFast(int cascade) {
		return this.turn > FAST_TURN && cascade < this.intervals.length - 1;
	}

	/**
	 * Whether the cascade keeps its map in this frame: it is not its turn, and the map covers what the cascade would cover now.
	 *
	 * @param center the middle of the cascade's square, camera-relative, and {@code size} half its side
	 * @param corners the far corners of what the camera sees of the cascade, camera-relative; null when casters are not limited to the view
	 * @param margin blocks around what is seen in which casters matter (filtering)
	 */
	boolean keeps(int cascade, FrameData frame, Vector3f center, float size, Vector3f @Nullable [] corners, float margin) {
		Drawn d = this.drawn[cascade];
		// counted from the cascade's number, so that two cascades with intervals of 2 and 4 are not drawn in the same frames
		if (!d.valid || Math.floorMod(frame.frameIndex - cascade, this.intervals[cascade]) == 0
			|| d.light.dot(frame.shadowLightDirection) < MIN_LIGHT_COSINE || Math.abs(size - d.size) > d.size * MAX_DRIFT) {
			return false;
		}
		Vector3f moved = moved(d, frame);
		Vector3f clip = d.volume.viewProjection().transformPosition(new Vector3f(center).add(moved));
		float drift = turnsFast(cascade) ? MAX_FAST_DRIFT : MAX_DRIFT;
		if (Math.abs(clip.x) > drift || Math.abs(clip.y) > drift) {
			return false;
		}
		return corners == null || d.volume.covers(moved, corners, margin);
	}

	/** Gives the frame the matrices of the kept map, for the camera of this frame. */
	void keep(int cascade, FrameData frame) {
		Drawn d = this.drawn[cascade];
		Matrix4f view = frame.shadowCascadeView[cascade].set(d.view).translate(moved(d, frame));
		frame.shadowCascadeProjection[cascade].set(d.projection).mul(view, frame.shadowCascadeViewProjection[cascade]);
		frame.shadowCascadeSize[cascade] = d.size;
	}

	/** How far the camera has moved since the cascade was drawn. */
	private static Vector3f moved(Drawn d, FrameData frame) {
		return new Vector3f((float) (frame.cameraX - d.cameraX), (float) (frame.cameraY - d.cameraY), (float) (frame.cameraZ - d.cameraZ));
	}

	/** The shadow pass of this frame is recorded: the cascades it drew are as the frame describes them. */
	public void recorded(FrameData frame) {
		for (int i = 0; i < this.drawn.length; i++) {
			if (frame.shadowCascadeKept[i]) {
				continue;
			}
			Drawn d = this.drawn[i];
			d.view.set(frame.shadowCascadeView[i]);
			d.projection.set(frame.shadowCascadeProjection[i]);
			d.volume.set(frame.shadowVolumes[i]);
			d.light.set(frame.shadowLightDirection);
			d.size = frame.shadowCascadeSize[i];
			d.cameraX = frame.cameraX;
			d.cameraY = frame.cameraY;
			d.cameraZ = frame.cameraZ;
			d.valid = true;
		}
	}
}
