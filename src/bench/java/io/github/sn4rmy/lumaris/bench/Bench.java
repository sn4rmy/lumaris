package io.github.sn4rmy.lumaris.bench;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.compat.sodium.SodiumSupport;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The benchmark, a development mod of its own that is not in Lumaris's jar. Does nothing without {@code -Dlumaris.bench=<scenario file>}
 * ({@code ./gradlew bench}, see bench/README.md): opens the benchmark world, goes through the scenes, writes frame and GPU times to the
 * CSV file {@code -Dlumaris.bench.out} and a picture of every step to {@code -Dlumaris.bench.shots}, and closes the game. When anything
 * goes wrong the game closes without writing the file.
 */
public final class Bench implements ClientModInitializer {
	private static final String SCENARIO = System.getProperty("lumaris.bench");
	private static final String OUT = System.getProperty("lumaris.bench.out", "lumaris-bench.csv");
	private static final String SHOTS = System.getProperty("lumaris.bench.shots", "lumaris-bench-shots");
	/** Only take the pictures. */
	private static final boolean SHOTS_ONLY = Boolean.getBoolean("lumaris.bench.shotsOnly");
	/**
	 * Pictures of each still scene, 1.5 seconds apart ({@code -Pburst=2}): nothing moves in them, so what differs is noise. In flight as many,
	 * one right after the other.
	 */
	private static final int BURST = Integer.getInteger("lumaris.bench.burst", 1);
	private static final String WORLD = "lumaris-bench";
	/** Only visit the scenes, so that the world has all chunks the scenario needs ({@code ./gradlew benchWorld}). */
	private static final boolean PREPARE = Boolean.getBoolean("lumaris.bench.prepare");
	private static final double TIMEOUT_SECONDS = PREPARE ? 1200.0 : 180.0;
	private static final int SETTLED_TICKS = 40;
	/** Blocks: on a path the camera looks at the point so far ahead, so it turns round a corner in about half a second. */
	private static final double LOOK_AHEAD = 3.0;
	/** Time for the pack's TAA to forget what moved. */
	private static final double STILL_SECONDS = Double.parseDouble(System.getProperty("lumaris.bench.burstSeconds", "1.5"));
	/**
	 * Yaw and pitch of the look around before measuring. The game builds a section when it is first seen, and the shadow pass draws what
	 * is built, also behind the camera.
	 */
	private static final float[][] LOOKS = {{0, -30}, {90, -30}, {180, -30}, {270, -30}, {270, 35}, {180, 35}, {90, 35}, {0, 35}};

	private enum State { TITLE, JOIN, START, RESIZE, LOAD, LOOK, BUILD, WARMUP, MEASURE, MOVING, STILL, SAVING, DONE }

	private final Scenario scenario;
	private final List<Scenario.Step> steps;
	private final String name;
	private final String renderer = SodiumSupport.installedVersion().isPresent() ? "sodium" : "game";
	private final List<String> rows = new ArrayList<>();
	private @Nullable String resources;
	private java.util.concurrent.CompletableFuture<?> reloading = java.util.concurrent.CompletableFuture.completedFuture(null);
	private final DoubleArrayList frames = new DoubleArrayList();
	private final Map<String, double[]> gpu = new LinkedHashMap<>();
	/** The half seconds of a trial, logged after the measurement: writing to the console can take longer than ten frames. */
	private final List<String> windows = new ArrayList<>();
	private List<GpuProfiler.Timing> lastTimings = List.of();
	private State state = State.TITLE;
	private long stateStart = System.nanoTime();
	private long moveStart;
	private int step;
	private int look;
	/** The build that stands in the world as its commands made it. */
	private @Nullable String built;
	private int settledTicks;
	private int meanwhileTicks;
	private int burst;
	private int lastSections;

	private long lastFrame;
	private volatile boolean shotSaved;

	/** Called by the loader; the benchmark itself is made by the other constructor. */
	public Bench() {
		this.scenario = null;
		this.steps = List.of();
		this.name = "";
	}

	private Bench(Path file) throws IOException {
		this.scenario = Scenario.read(file);
		this.steps = this.scenario.steps();
		this.name = file.getFileName().toString().replaceFirst("\\.json$", "");
	}

	@Override
	public void onInitializeClient() {
		if (SCENARIO == null) {
			return;
		}
		Bench bench;
		try {
			bench = new Bench(Path.of(SCENARIO));
		} catch (IOException | RuntimeException e) {
			throw new IllegalArgumentException("Cannot read the benchmark scenario " + SCENARIO, e);
		}
		LumarisClient.LOGGER.info("Benchmark '{}': {} steps", bench.name, bench.steps.size());
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			try (var zone = Profiler.get().zone("bench")) {
				bench.tick(mc);
			}
		});
		// drawn once per frame
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("lumaris-bench", "frame_times"), graphics -> bench.frame());
	}

	private void frame() {
		long now = System.nanoTime();
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && onTheWay()) {
			mc.player.setYRot(yaw());
			mc.player.yRotO = mc.player.getYRot();
		}
		if (this.state == State.MEASURE && this.lastFrame != 0L) {
			this.frames.add((now - this.lastFrame) / 1.0e6);
		}
		this.lastFrame = this.state == State.MEASURE ? now : 0L;
	}

	private void tick(Minecraft mc) {
		if (this.state == State.DONE) {
			return;
		}
		double seconds = (System.nanoTime() - this.stateStart) / 1.0e9;
		if (seconds > TIMEOUT_SECONDS) {
			fail(mc, "stuck in " + this.state + " for " + (int) seconds + " s" + (mc.player == null ? "" : ", " + this.lastSections + " sections, at " + mc.player.position()));
			return;
		}
		if (this.state.ordinal() > State.START.ordinal()) {
			if (mc.level == null || mc.player == null) {
				fail(mc, "the world was closed");
				return;
			}
			hold(mc);
		}
		if ((this.state == State.WARMUP || this.state == State.MEASURE) && scene().meanwhile() != null && !PREPARE) {
			Scenario.Meanwhile meanwhile = scene().meanwhile();
			if (this.meanwhileTicks++ % meanwhile.ticks() == 0) {
				command(mc, meanwhile.commands().get(this.meanwhileTicks / meanwhile.ticks() % meanwhile.commands().size()));
			}
		}
		switch (this.state) {
			case TITLE -> {
				if (mc.gui.screen() instanceof TitleScreen && mc.gui.overlay() == null) {
					// on OpenGL only runs without a Lumaris pack (Iris for comparison), and without GPU times
					if (!LumarisRenderer.isVulkan() && this.steps.stream().anyMatch(st -> st.pack().id() != null)) {
						fail(mc, "not running on Vulkan");
						return;
					}
					mc.createWorldOpenFlows().openWorld(WORLD, () -> {});
					enter(State.JOIN);
				}
			}
			case JOIN -> {
				if (mc.level != null && mc.player != null && mc.gui.screen() == null) {
					for (String rule : new String[] {"advance_time false", "advance_weather false", "spawn_mobs false", "spawn_monsters false",
						"random_tick_speed 0", "mob_drops false", "send_command_feedback false"}) {
						command(mc, "gamerule " + rule);
					}
					command(mc, "weather clear");
					command(mc, "gamemode creative @a");
					enter(State.START);
				}
			}
			case START -> {
				if (seconds >= 1.0 && resources(mc)) {
					resize(mc);
				}
			}
			case RESIZE -> {
				Scenario.Step s = this.steps.get(this.step);
				// a window may not grow past the screen: then the size it got goes into the results
				if (mc.getWindow().getWidth() == s.width() && mc.getWindow().getHeight() == s.height() || seconds >= 5.0) {
					start(mc);
				}
			}
			case LOAD -> {
				if ((trial() || SHOTS_ONLY) && this.step > 0 && this.steps.get(this.step).samePlace(this.steps.get(this.step - 1))) {
					if (settled(mc, SETTLED_TICKS / 4)) {
						warmUp(mc);
					}
				} else if (settled(mc, SETTLED_TICKS) && chunksLoaded(mc)) {
					if (scene().build() == null || !scene().build().equals(this.built) || scene().commands() != null) {
						// mobs saved with the world
						command(mc, "kill @e[type=!player]");
						if (scene().build() != null) {
							this.scenario.builds().get(scene().build()).forEach(c -> command(mc, c));
						}
						if (scene().commands() != null) {
							scene().commands().forEach(c -> command(mc, c));
						}
						this.built = scene().commands() == null ? scene().build() : null;
					}
					// which sections get built depends on the order the chunks came in: build them again with all chunks there
					mc.levelExtractor.allChanged();
					this.look = 0;
					enter(State.LOOK);
				}
			}
			case LOOK -> {
				if (settled(mc, 5)) {
					this.look++;
					enter(this.look < LOOKS.length ? State.LOOK : State.BUILD);
				}
			}
			case BUILD -> {
				if (settled(mc, SETTLED_TICKS)) {
					warmUp(mc);
				}
			}
			case WARMUP -> {
				if (PREPARE) {
					next(mc);
				} else if (seconds >= this.scenario.warmupSeconds()) {
					if (!this.steps.get(this.step).recorded()) {
						if (seconds >= this.scenario.warmupSeconds() + this.scenario.measureSeconds()) {
							next(mc);
						}
						return;
					}
					if (SHOTS_ONLY) {
						if (scene().moves()) {
							shoot(mc, "-moving");
							enter(State.MOVING);
						} else {
							still(mc);
						}
						return;
					}
					this.frames.clear();
					this.gpu.clear();
					this.lastTimings = GpuProfiler.timings();
					FrameTrace.INSTANCE.step(scene().name() + " " + this.steps.get(this.step).pack().name());
					enter(State.MEASURE);
				}
			}
			case MEASURE -> {
				addTimings();
				if (seconds >= this.scenario.measureSeconds()) {
					FrameTrace.INSTANCE.step(null);
					if (record(mc)) {
						if (trial()) {
							profiler(false);
							next(mc);
						} else if (scene().moves()) {
							shoot(mc, "-moving");
							enter(State.MOVING);
						} else {
							still(mc);
						}
					}
				}
			}
			case MOVING -> {
				if (this.shotSaved && ++this.burst < BURST) {
					shoot(mc, "-moving-again" + this.burst);
				} else if (this.shotSaved) {
					this.burst = 0;
					if (scene().path() != null) {
						// where it stopped is a little different every time
						profiler(false);
						next(mc);
					} else {
						still(mc);
					}
				}
			}
			case STILL -> {
				if ((this.burst == 0 ? Still.due(seconds) : seconds >= STILL_SECONDS) && Still.rightFrame()) {
					shoot(mc, this.burst == 0 ? "" : "-again" + this.burst);
					Still.taken();
					enter(State.SAVING);
				}
			}
			case SAVING -> {
				if (this.shotSaved && ++this.burst < BURST) {
					enter(State.STILL);
				} else if (this.shotSaved) {
					this.burst = 0;
					Still.end(mc);
					next(mc);
				}
			}
			case DONE -> {
			}
		}
	}

	/**
	 * Another pack at the same place finds the chunks as the last one left them, and no pictures are taken: a step takes half the time.
	 * The log gets the GPU times of every half second.
	 */
	private boolean trial() {
		return Boolean.TRUE.equals(this.scenario.trial()) && !SHOTS_ONLY;
	}

	private void warmUp(Minecraft mc) {
		mc.gui.hud.getChat().clearMessages(false);
		this.meanwhileTicks = 0;
		profiler(true);
		System.gc();
		enter(State.WARMUP);
		this.moveStart = this.stateStart;
	}

	/** Puts the step's resource pack on; true once the game has it. */
	private boolean resources(Minecraft mc) {
		String wanted = this.steps.get(this.step).pack().resources();
		if (!java.util.Objects.equals(wanted, this.resources)) {
			var packs = mc.getResourcePackRepository();
			packs.reload();
			List<String> selected = new ArrayList<>(packs.getSelectedIds());
			selected.remove("file/" + this.resources);
			if (wanted != null) {
				selected.add("file/" + wanted);
			}
			packs.setSelected(selected);
			this.resources = wanted;
			this.reloading = mc.reloadResourcePacks();
		}
		return this.reloading.isDone() && mc.gui.overlay() == null;
	}

	private void resize(Minecraft mc) {
		Scenario.Step s = this.steps.get(this.step);
		if (s.width() > 0 && (mc.getWindow().getWidth() != s.width() || mc.getWindow().getHeight() != s.height())) {
			mc.getWindow().setWindowed(s.width(), s.height());
			enter(State.RESIZE);
			return;
		}
		start(mc);
	}

	private void start(Minecraft mc) {
		Scenario.Step s = this.steps.get(this.step);
		LumarisClient.LOGGER.info("Benchmark step {}/{}: {}", this.step + 1, this.steps.size(), s);
		mc.options.renderDistance().set(s.chunks());
		mc.options.simulationDistance().set(Math.min(s.chunks(), 12));
		// without this the server keeps sending chunks for the old distance
		mc.options.broadcastOptions();
		selectPack(s.pack());
		if (!packLoaded(mc)) {
			return;
		}
		command(mc, "time set " + s.scene().time());
		command(mc, String.format(Locale.ROOT, "execute in %s run tp @a %.2f %.2f %.2f %.1f %.1f", s.scene().in(), s.scene().x(), s.scene().y(), s.scene().z(), s.scene().yaw(), s.scene().pitch()));
		enter(State.LOAD);
	}

	private void next(Minecraft mc) {
		if (++this.step < this.steps.size()) {
			enter(State.START);
			return;
		}
		if (!PREPARE && !SHOTS_ONLY) {
			try {
				Path out = Path.of(OUT).toAbsolutePath();
				Files.createDirectories(out.getParent());
				List<String> lines = new ArrayList<>(List.of("scenario,renderer,scene,chunks,pack,metric,ms,environment"));
				lines.addAll(this.rows);
				Files.write(out, lines);
			} catch (IOException e) {
				fail(mc, "cannot write " + OUT + ": " + e);
				return;
			}
		}
		if (FrameTrace.active()) {
			FrameTrace.INSTANCE.write();
		}
		LumarisClient.LOGGER.info("Benchmark done");
		enter(State.DONE);
		mc.stop();
	}

	private void fail(Minecraft mc, String why) {
		LumarisClient.LOGGER.error("Benchmark failed: {}", why);
		enter(State.DONE);
		mc.stop();
	}

	private void enter(State next) {
		this.state = next;
		this.stateStart = System.nanoTime();
		this.settledTicks = 0;
		this.lastSections = -1;
	}

	/** The F7 overlay changes all the time: on for the measurement, off for the picture. */
	private static void profiler(boolean on) {
		if (LumarisRenderer.isVulkan() && GpuProfiler.enabled() != on) {
			GpuProfiler.toggle();
		}
	}

	private void still(Minecraft mc) {
		profiler(false);
		Still.begin(mc);
		enter(State.STILL);
	}

	/** A picture of the step; {@code tag} goes after the scene name, "-moving" for one taken in flight. */
	private void shoot(Minecraft mc, String tag) {
		Scenario.Step s = this.steps.get(this.step);
		Path file = Path.of(SHOTS, sceneName(mc, s) + tag + "-" + s.chunks() + "-" + s.pack().name()
			+ (this.renderer.equals("sodium") ? "_sodium.png" : "_vanilla.png"));
		this.shotSaved = false;
		Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
			try (image) {
				Files.createDirectories(file.getParent());
				image.writeToFile(file);
				this.shotSaved = true;
			} catch (IOException e) {
				// SAVING runs into its timeout
				LumarisClient.LOGGER.error("Cannot write {}", file, e);
			}
		});
	}

	/** The pack with the step's options: the benchmark owns the config of its game directory. */
	private static void selectPack(Scenario.Pack pack) {
		com.google.gson.JsonObject root = new com.google.gson.JsonObject();
		root.addProperty("pack", pack.id());
		com.google.gson.JsonObject options = new com.google.gson.JsonObject();
		if (pack.id() != null && pack.options() != null) {
			options.add(pack.id(), pack.options());
			// what the step does not name is the default, whatever profile it looks like
			com.google.gson.JsonObject profiles = new com.google.gson.JsonObject();
			profiles.add(pack.id(), com.google.gson.JsonNull.INSTANCE);
			root.add("profiles", profiles);
		}
		root.add("options", options);
		if (pack.upscaling() != null) {
			root.addProperty("upscaling", pack.upscaling());
		}
		if (pack.upscaler() != null) {
			root.addProperty("upscaler", pack.upscaler());
		}
		try {
			Files.createDirectories(io.github.sn4rmy.lumaris.LumarisConfig.path().getParent());
			Files.writeString(io.github.sn4rmy.lumaris.LumarisConfig.path(), root.toString());
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
		LumarisRenderer.reload();
	}

	private boolean packLoaded(Minecraft mc) {
		String wanted = this.steps.get(this.step).pack().id();
		if (Objects.equals(LumarisRenderer.activePackId(), wanted)) {
			return true;
		}
		String error = "pack '" + wanted + "' is not active: " + LumarisRenderer.lastError();
		if (SHOTS_ONLY) {
			// the picture shows the game without a pack, the other packs still get theirs
			LumarisClient.LOGGER.error(error);
			return true;
		}
		fail(mc, error);
		return false;
	}

	/** Keeps the camera in place: the server ends flying when the game mode changes, and the mouse would turn the player. */
	private void hold(Minecraft mc) {
		Scenario.Scene scene = this.steps.get(this.step).scene();
		if (mc.mouseHandler.isMouseGrabbed()) {
			mc.mouseHandler.releaseMouse();
		}
		mc.player.getAbilities().flying = true;
		boolean moving = scene.moves() && onTheWay();
		mc.player.setDeltaMovement(!moving ? Vec3.ZERO : scene.path() != null ? scene.along(travelled()).subtract(mc.player.position())
			: new Vec3(scene.fly().get(0), scene.fly().get(1), scene.fly().get(2)));
		boolean looking = this.state == State.LOOK;
		net.minecraft.client.CameraType camera = Boolean.TRUE.equals(scene.thirdPerson()) && !looking
			? net.minecraft.client.CameraType.THIRD_PERSON_BACK : net.minecraft.client.CameraType.FIRST_PERSON;
		if (mc.options.getCameraType() != camera) {
			mc.options.setCameraType(camera);
		}
		mc.player.setYRot(looking ? LOOKS[this.look][0] : yaw());
		mc.player.setXRot(looking ? LOOKS[this.look][1] : scene.pitch());
	}

	private Scenario.Scene scene() {
		return this.steps.get(this.step).scene();
	}

	private boolean onTheWay() {
		return this.state == State.WARMUP || this.state == State.MEASURE || this.state == State.MOVING;
	}

	/** Seconds on the way since the warm-up began, without the pauses. */
	private double moveSeconds() {
		double seconds = (System.nanoTime() - this.moveStart) / 1.0e9;
		List<Double> pause = scene().pause();
		if (pause == null) {
			return seconds;
		}
		double turn = pause.get(0) + pause.get(1);
		return Math.floor(seconds / turn) * pause.get(0) + Math.min(seconds % turn, pause.get(0));
	}

	private double travelled() {
		return scene().speed() * 20.0 * moveSeconds();
	}

	private float yaw() {
		Scenario.Scene scene = scene();
		double yaw = scene.yaw();
		if (!onTheWay()) {
			return (float) yaw;
		}
		if (scene.path() != null) {
			Vec3 way = scene.along(travelled() + LOOK_AHEAD).subtract(scene.along(travelled()));
			yaw = Math.toDegrees(Math.atan2(-way.x, way.z));
		} else if (scene.turn() != null && this.state == State.WARMUP) {
			yaw -= scene.turn() * (this.scenario.warmupSeconds() - moveSeconds());
		}
		if (scene.swing() != null) {
			yaw += scene.swing().get(0) * Math.sin(moveSeconds() * 2.0 * Math.PI / scene.swing().get(1));
		}
		return (float) yaw;
	}

	private static boolean atScene(Minecraft mc, Scenario.Scene scene) {
		return mc.level.dimension().identifier().toString().equals(scene.in()) && mc.player.position().distanceToSqr(scene.x(), scene.y(), scene.z()) < 1.0;
	}

	/** Everything in view is built and the number of drawn sections has stopped changing. */
	private boolean settled(Minecraft mc, int ticks) {
		// the game's visibility graph grows section by section as they are built, and what it ends up with depends on their order (1050
		// to 1230 drawn sections for the same view): calculate it anew until it stays the same
		mc.levelRenderer.sectionOcclusionGraph().invalidate();
		int sections = mc.levelRenderer.hasRenderedAllSections() ? mc.levelExtractor.countRenderedSections() : -1;
		// looking around, an empty view counts too: straight up from above the terrain there is nothing to draw
		boolean some = sections > 0 || sections == 0 && this.state == State.LOOK;
		this.settledTicks = some && sections == this.lastSections && atScene(mc, this.steps.get(this.step).scene()) ? this.settledTicks + 1 : 0;
		this.lastSections = sections;
		return this.settledTicks >= ticks;
	}

	private boolean chunksLoaded(Minecraft mc) {
		boolean[] all = {true};
		ChunkTrackingView.of(mc.player.chunkPosition(), this.steps.get(this.step).chunks())
			.forEach(pos -> all[0] &= mc.level.getChunkSource().hasChunk(pos.x(), pos.z()));
		return all[0];
	}

	private void addTimings() {
		List<GpuProfiler.Timing> timings = GpuProfiler.timings();
		if (timings == this.lastTimings) {
			return;
		}
		this.lastTimings = timings;
		if (trial()) {
			// some passes jump between two costs with nothing changed: averages hide it
			this.windows.add(String.format(Locale.ROOT, "Benchmark window: %s %s at %s %d: %s", scene().name(), this.steps.get(this.step).pack().name(),
				Minecraft.getInstance().player.position(), Math.round(Minecraft.getInstance().player.getYRot()), timings));
		}
		for (GpuProfiler.Timing t : timings) {
			double[] sum = this.gpu.computeIfAbsent(t.name(), k -> new double[2]);
			sum[0] += t.millis();
			sum[1]++;
		}
	}

	private boolean record(Minecraft mc) {
		this.windows.forEach(LumarisClient.LOGGER::info);
		this.windows.clear();
		// an error while drawing unloads the pack
		if (!packLoaded(mc)) {
			return false;
		}
		double[] sorted = this.frames.toDoubleArray();
		if (sorted.length < 100 || this.gpu.isEmpty() && LumarisRenderer.isVulkan()) {
			fail(mc, "only " + sorted.length + " frames and " + this.gpu.size() + " GPU timings");
			return false;
		}
		Arrays.sort(sorted);
		int slowest = Math.max(1, sorted.length / 100);
		double average = Arrays.stream(sorted).average().orElseThrow();
		double low = Arrays.stream(sorted, sorted.length - slowest, sorted.length).average().orElseThrow();
		Scenario.Step s = this.steps.get(this.step);
		LumarisClient.LOGGER.info(String.format(Locale.ROOT, "Benchmark: %s: %.0f fps, 1%% low %.0f fps, %d sections", s, 1000.0 / average, 1000.0 / low,
			mc.levelExtractor.countRenderedSections()));
		row(mc, "frame avg", average);
		row(mc, "frame 1% low", low);
		this.gpu.forEach((metric, sum) -> row(mc, metric.equals("GPU frame") ? metric : "GPU " + metric, sum[0] / sum[1]));
		return true;
	}

	private void row(Minecraft mc, String metric, double millis) {
		Scenario.Step s = this.steps.get(this.step);
		this.rows.add(String.format(Locale.ROOT, "%s,%s,%s,%d,%s,%s,%.4f,%s", this.name, this.renderer, sceneName(mc, s), s.chunks(),
			s.pack().name(), metric.replace(',', ';'), millis, environment(mc)));
	}

	/** With window sizes in the scenario, the size the window really had. */
	private static String sceneName(Minecraft mc, Scenario.Step s) {
		return s.width() > 0 ? s.scene().name() + "@" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight() : s.scene().name();
	}

	private static String environment(Minecraft mc) {
		var device = RenderSystem.getDevice().getDeviceInfo();
		return String.join(" / ", device.name(), device.driverInfo(), "Minecraft " + SharedConstants.getCurrentVersion().name(),
			SodiumSupport.installedVersion().map(v -> "Sodium " + v).orElse("no Sodium"), mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight())
			.replace(',', ';');
	}

	private static void command(Minecraft mc, String command) {
		MinecraftServer server = mc.getSingleplayerServer();
		server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
	}
}
