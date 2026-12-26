package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackParser;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import org.joml.Vector3f;

/** Passes with {@code update}: when each runs, and {@code frame.age}, the frames since it did (docs/FORMAT.md §4.17). */
final class PassUpdates {
	private final ByteBuffer frameBytes;
	private final int agesOffset;
	/** In {@code frame.age} by name. */
	private final List<String> aged;
	/** In the order they run. */
	private final List<Cache> caches = new ArrayList<>();
	/** Counts frames for {@link Cache#lastRun}. */
	private long frame;
	private final Vector3f look = new Vector3f();
	private int world;

	/** When a pass with {@code update} runs, and what the frame looked like the last time it did. */
	static final class Cache {
		private final Pass pass;
		private final int ageIndex;
		private int every;
		private double moved;
		private double turned;
		private double sun;
		private double weather;
		/** Runs at the next chance whatever the triggers say: what it wrote is gone or out of date. */
		private boolean stale = true;
		private boolean due;
		private long lastRun = -1;
		private double x, y, z;
		private final Vector3f look = new Vector3f();
		private final Vector3f sunDirection = new Vector3f();
		private float rain, thunder;
		private int world;

		private Cache(Pass pass, int ageIndex) {
			this.pass = pass;
			this.ageIndex = ageIndex;
		}

		/** The pass runs this frame. */
		boolean due() {
			return this.due;
		}

		private void resolve(ToDoubleFunction<Setting> values) {
			PackDefinition.Update u = this.pass.update();
			this.every = u.every() == null ? 0 : (int) Math.clamp(Math.round(values.applyAsDouble(u.every())), 1, PackParser.MAX_UPDATE_FRAMES);
			this.moved = u.moved() == null ? -1.0 : values.applyAsDouble(u.moved());
			this.turned = u.turned() == null ? -1.0 : Math.toRadians(values.applyAsDouble(u.turned()));
			this.sun = u.sun() == null ? -1.0 : Math.toRadians(values.applyAsDouble(u.sun()));
			this.weather = u.weather() == null ? -1.0 : values.applyAsDouble(u.weather());
		}
	}

	/** {@code agesOffset}: where {@code frame.age} starts in {@code frameBytes}. */
	PassUpdates(ByteBuffer frameBytes, int agesOffset, List<String> aged) {
		this.frameBytes = frameBytes;
		this.agesOffset = agesOffset;
		this.aged = aged;
		for (int i = 0; i < aged.size(); i++) {
			// passes that never run, turned off by their 'enabled' or unused
			frameBytes.putInt(agesOffset + 4 * i, -1);
		}
	}

	/** {@code values}: what a setting comes to with the pack's options. */
	Cache add(Pass pass, ToDoubleFunction<Setting> values) {
		Cache cache = new Cache(pass, this.aged.indexOf(pass.name()));
		cache.resolve(values);
		this.caches.add(cache);
		return cache;
	}

	/** Dynamic options have other values now. */
	void optionsChanged(ToDoubleFunction<Setting> values) {
		for (Cache cache : this.caches) {
			cache.resolve(values);
			cache.stale = true;
		}
	}

	/**
	 * Decides which passes run this frame and writes their ages. {@code world}: changes with the blocks around the camera. {@code reset}:
	 * what earlier frames left is gone (first frame, resize, teleport, other dimension). A pass also runs when one of these passes that it
	 * reads from runs this frame.
	 */
	void decide(FrameData frame, int world, boolean reset) {
		if (this.caches.isEmpty()) {
			return;
		}
		this.frame++;
		this.look.set(-frame.view.m02(), -frame.view.m12(), -frame.view.m22()).normalize();
		this.world = world;
		Set<String> fresh = new HashSet<>();
		for (Cache c : this.caches) {
			if (reset) {
				c.stale = true;
			}
			c.due = c.stale || c.lastRun < 0 || triggered(c, frame) || c.pass.reads().stream().anyMatch(input -> fresh.contains(input.resource()));
			if (c.due) {
				fresh.addAll(c.pass.writes());
			}
			int age = c.due ? 0 : (int) Math.min(Integer.MAX_VALUE, this.frame - c.lastRun);
			this.frameBytes.putInt(this.agesOffset + 4 * c.ageIndex, age);
		}
	}

	private boolean triggered(Cache c, FrameData frame) {
		if (c.every > 0 && this.frame - c.lastRun >= c.every) {
			return true;
		}
		if (c.moved >= 0.0) {
			double dx = frame.cameraX - c.x, dy = frame.cameraY - c.y, dz = frame.cameraZ - c.z;
			if (dx * dx + dy * dy + dz * dz >= c.moved * c.moved && (dx != 0.0 || dy != 0.0 || dz != 0.0)) {
				return true;
			}
		}
		if (c.turned >= 0.0 && this.look.angle(c.look) >= c.turned && !this.look.equals(c.look)) {
			return true;
		}
		if (c.sun >= 0.0 && frame.sunDirection.angle(c.sunDirection) >= c.sun && !frame.sunDirection.equals(c.sunDirection)) {
			return true;
		}
		if (c.weather >= 0.0 && Math.max(Math.abs(frame.rain - c.rain), Math.abs(frame.thunder - c.thunder)) >= Math.max(c.weather, 1e-4)) {
			return true;
		}
		return c.pass.update().world() && c.world != this.world;
	}

	/** The pass runs now: this frame is what later triggers compare with. */
	void ran(Cache c, FrameData frame) {
		c.due = false;
		c.stale = false;
		c.lastRun = this.frame;
		c.x = frame.cameraX;
		c.y = frame.cameraY;
		c.z = frame.cameraZ;
		c.look.set(this.look);
		c.sunDirection.set(frame.sunDirection);
		c.rain = frame.rain;
		c.thunder = frame.thunder;
		c.world = this.world;
	}
}
