package io.github.sn4rmy.refract.bench;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** bench/scenarios/*.json, see bench/README.md. Every scene is measured at every distance with every pack (null: no pack). */
record Scenario(double warmupSeconds, double measureSeconds, List<Integer> chunks, List<@Nullable String> packs, List<Scene> scenes) {

	private static final Gson GSON = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

	record Scene(String name, double x, double y, double z, float yaw, float pitch, int time, @Nullable List<String> commands) {}

	record Step(Scene scene, int chunks, @Nullable String pack) {
		@Override
		public String toString() {
			return this.scene.name + ", " + this.chunks + " chunks, " + (this.pack == null ? "no pack" : this.pack);
		}
	}

	static Scenario read(Path file) throws IOException {
		Scenario s = GSON.fromJson(Files.readString(file), Scenario.class);
		if (s == null || s.chunks == null || s.packs == null || s.scenes == null || !(s.measureSeconds > 0.0)) {
			throw new IOException(file + ": needs warmup_seconds, measure_seconds, chunks, packs and scenes");
		}
		return s;
	}

	List<Step> steps() {
		List<Step> steps = new ArrayList<>();
		for (Scene scene : this.scenes) {
			for (int distance : this.chunks) {
				for (String pack : this.packs) {
					steps.add(new Step(scene, distance, pack));
				}
			}
		}
		return steps;
	}
}
