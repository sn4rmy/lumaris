package io.github.sn4rmy.lumaris.bench;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * bench/scenarios/*.json, see bench/README.md. Every scene is measured at every distance, window size and pack. A pack is an id, null
 * for no pack, or {@code {"pack": id, "name": ..., "options": {...}}}. {@code trial}: for comparing packs quickly, see {@link Bench}.
 */
record Scenario(double warmupSeconds, double measureSeconds, List<Integer> chunks, List<JsonElement> packs, List<Scene> scenes,
	@Nullable List<List<Integer>> sizes, @Nullable Map<String, List<String>> builds, @Nullable Boolean trial) {

	private static final Gson GSON = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

	/**
	 * {@code fly}: blocks per tick the camera moves while warming up and measuring, from the scene's place. {@code only}: the names of
	 * the packs measured here, null for all. {@code third_person}: the camera behind the player (F5), who is then in the picture.
	 * {@code turn}: degrees per second the camera turns in a scene with {@code fly}; it looks along {@code yaw} when the picture is taken.
	 * {@code build}: a list of commands in {@code builds}, run before {@code commands}. {@code path}: points the camera runs through at
	 * {@code speed} blocks per tick, from the scene's place and back to it, looking where it goes. {@code swing}: degrees and seconds,
	 * the camera looks that far to the left and right, once in so many seconds, also while measuring. {@code meanwhile}: commands that go
	 * on while warming up and measuring. {@code pause}: seconds a moving camera goes and seconds it then rests, in turns.
	 * {@code dimension}: the_nether or the_end.
	 */
	record Scene(String name, double x, double y, double z, float yaw, float pitch, int time, @Nullable List<String> commands, @Nullable List<Double> fly,
		@Nullable List<String> only, @Nullable Boolean thirdPerson, @Nullable Float turn, @Nullable String build, @Nullable List<List<Double>> path,
		@Nullable Double speed, @Nullable List<Double> swing, @Nullable Meanwhile meanwhile, @Nullable List<Double> pause, @Nullable String dimension) {

		String in() {
			return this.dimension == null ? "minecraft:overworld" : "minecraft:" + this.dimension;
		}

		/** False for a scene that only turns on the spot: it loads no chunks on the way. */
		boolean travels() {
			return this.path != null || this.fly != null && this.fly.stream().anyMatch(v -> v != 0.0);
		}

		boolean moves() {
			return this.fly != null || this.path != null;
		}

		/** Where the camera is after {@code distance} blocks of the path. */
		Vec3 along(double distance) {
			List<Vec3> points = new ArrayList<>(List.of(new Vec3(this.x, this.y, this.z)));
			this.path.forEach(p -> points.add(new Vec3(p.get(0), p.get(1), p.get(2))));
			points.add(points.getFirst());
			double length = 0.0;
			for (int i = 1; i < points.size(); i++) {
				length += points.get(i).distanceTo(points.get(i - 1));
			}
			double left = distance % length;
			for (int i = 1; i < points.size(); i++) {
				double part = points.get(i).distanceTo(points.get(i - 1));
				if (left <= part && part > 0.0) {
					return points.get(i - 1).lerp(points.get(i), left / part);
				}
				left -= part;
			}
			return points.getFirst();
		}
	}

	/** One command every {@code ticks} ticks, from the first to the last and again. */
	record Meanwhile(int ticks, List<String> commands) {}

	/**
	 * {@code name}: how results and pictures call it. {@code upscaling}, {@code upscaler}: as in config/lumaris.json, null for off and FSR.
	 * {@code resources}: a resource pack in the folder resourcepacks that the player has on, null for none.
	 */
	record Pack(@Nullable String id, String name, @Nullable JsonObject options, @Nullable String upscaling, @Nullable String upscaler, @Nullable String resources) {}

	/** {@code recorded}: false for the flight before the others, which loads the chunks along the way. */
	record Step(Scene scene, int chunks, Pack pack, int width, int height, boolean recorded) {
		boolean samePlace(Step other) {
			return this.scene == other.scene && this.chunks == other.chunks && this.width == other.width && this.height == other.height;
		}

		@Override
		public String toString() {
			return this.scene.name + ", " + this.chunks + " chunks, " + (this.width > 0 ? this.width + "x" + this.height + ", " : "") + this.pack.name
				+ (this.recorded ? "" : " (not recorded)");
		}
	}

	static Scenario read(Path file) throws IOException {
		Scenario s = GSON.fromJson(Files.readString(file), Scenario.class);
		if (s == null || s.chunks == null || s.packs == null || s.scenes == null || !(s.measureSeconds > 0.0)) {
			throw new IOException(file + ": needs warmup_seconds, measure_seconds, chunks, packs and scenes");
		}
		for (Scene scene : s.scenes) {
			if (scene.build != null && (s.builds == null || !s.builds.containsKey(scene.build))) {
				throw new IOException(file + ": scene " + scene.name + " needs the build " + scene.build);
			}
			if (scene.path != null && (scene.speed == null || scene.fly != null)) {
				throw new IOException(file + ": scene " + scene.name + " needs a speed for its path, and no fly");
			}
			if (scene.meanwhile != null && (scene.meanwhile.ticks < 1 || scene.meanwhile.commands == null || scene.meanwhile.commands.isEmpty())) {
				throw new IOException(file + ": scene " + scene.name + " needs ticks and commands in meanwhile");
			}
		}
		return s;
	}

	private List<Pack> packList() {
		List<Pack> out = new ArrayList<>();
		for (JsonElement e : this.packs) {
			if (e == null || e.isJsonNull()) {
				out.add(new Pack(null, "none", null, null, null, null));
			} else if (e.isJsonPrimitive()) {
				out.add(new Pack(e.getAsString(), e.getAsString(), null, null, null, null));
			} else {
				JsonObject o = e.getAsJsonObject();
				String id = o.has("pack") && !o.get("pack").isJsonNull() ? o.get("pack").getAsString() : null;
				String name = o.has("name") ? o.get("name").getAsString() : id == null ? "none" : id;
				out.add(new Pack(id, name, o.has("options") ? o.getAsJsonObject("options") : null,
					o.has("upscaling") ? o.get("upscaling").getAsString() : null, o.has("upscaler") ? o.get("upscaler").getAsString() : null,
					o.has("resources") ? o.get("resources").getAsString() : null));
			}
		}
		return out;
	}

	List<Step> steps() {
		List<Step> steps = new ArrayList<>();
		List<Pack> packs = packList();
		List<List<Integer>> sizes = this.sizes == null ? List.of(List.of(0, 0)) : this.sizes;
		for (Scene scene : this.scenes) {
			List<Pack> here = scene.only == null ? packs : packs.stream().filter(p -> scene.only.contains(p.name())).toList();
			for (int distance : this.chunks) {
				for (List<Integer> size : sizes) {
					if (scene.travels() && size == sizes.getFirst() && !here.isEmpty()) {
						steps.add(new Step(scene, distance, here.getFirst(), size.get(0), size.get(1), false));
					}
					for (Pack pack : here) {
						steps.add(new Step(scene, distance, pack, size.get(0), size.get(1), true));
					}
				}
			}
		}
		return steps;
	}
}
