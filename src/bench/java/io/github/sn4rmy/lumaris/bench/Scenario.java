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
import org.jspecify.annotations.Nullable;

/**
 * bench/scenarios/*.json, see bench/README.md. Every scene is measured at every distance, window size and pack. A pack is an id, null
 * for no pack, or {@code {"pack": id, "name": ..., "options": {...}}}.
 */
record Scenario(double warmupSeconds, double measureSeconds, List<Integer> chunks, List<JsonElement> packs, List<Scene> scenes,
	@Nullable List<List<Integer>> sizes) {

	private static final Gson GSON = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

	/**
	 * {@code fly}: blocks per tick the camera moves while warming up and measuring, from the scene's place. {@code only}: the names of
	 * the packs measured here, null for all. {@code third_person}: the camera behind the player (F5), who is then in the picture.
	 * {@code turn}: degrees per second the camera turns in a scene with {@code fly}; it looks along {@code yaw} when the picture is taken.
	 */
	record Scene(String name, double x, double y, double z, float yaw, float pitch, int time, @Nullable List<String> commands, @Nullable List<Double> fly,
		@Nullable List<String> only, @Nullable Boolean thirdPerson, @Nullable Float turn) {}

	/** {@code name}: how results and pictures call it. {@code upscaling}, {@code upscaler}: as in config/lumaris.json, null for off and FSR. */
	record Pack(@Nullable String id, String name, @Nullable JsonObject options, @Nullable String upscaling, @Nullable String upscaler) {}

	/** {@code recorded}: false for the flight before the others, which loads the chunks along the way. */
	record Step(Scene scene, int chunks, Pack pack, int width, int height, boolean recorded) {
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
		return s;
	}

	private List<Pack> packList() {
		List<Pack> out = new ArrayList<>();
		for (JsonElement e : this.packs) {
			if (e == null || e.isJsonNull()) {
				out.add(new Pack(null, "none", null, null, null));
			} else if (e.isJsonPrimitive()) {
				out.add(new Pack(e.getAsString(), e.getAsString(), null, null, null));
			} else {
				JsonObject o = e.getAsJsonObject();
				String id = o.has("pack") && !o.get("pack").isJsonNull() ? o.get("pack").getAsString() : null;
				String name = o.has("name") ? o.get("name").getAsString() : id == null ? "none" : id;
				out.add(new Pack(id, name, o.has("options") ? o.getAsJsonObject("options") : null,
					o.has("upscaling") ? o.get("upscaling").getAsString() : null, o.has("upscaler") ? o.get("upscaler").getAsString() : null));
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
					if (scene.fly != null && size == sizes.getFirst() && !here.isEmpty()) {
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
