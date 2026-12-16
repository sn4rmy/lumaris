package io.github.sn4rmy.refract.bench;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.compat.sodium.SodiumSupport;
import io.github.sn4rmy.refract.perf.GpuProfiler;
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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.phys.Vec3;

/**
 * Benchmark mode, only with {@code -Drefract.bench=<scenario file>} ({@code ./gradlew bench}, see bench/README.md): opens the
 * benchmark world, goes through the scenes, writes frame and GPU times to the CSV file {@code -Drefract.bench.out} and closes the
 * game. When anything goes wrong the game closes without writing the file.
 */
public final class Bench {
	private static final String SCENARIO = System.getProperty("refract.bench");
	private static final String OUT = System.getProperty("refract.bench.out", "refract-bench.csv");
	private static final String WORLD = "refract-bench";
	/** Only visit the scenes, so that the world has all chunks the scenario needs ({@code ./gradlew benchWorld}). */
	private static final boolean PREPARE = Boolean.getBoolean("refract.bench.prepare");
	private static final double TIMEOUT_SECONDS = PREPARE ? 1200.0 : 180.0;
	private static final int SETTLED_TICKS = 40;
	/**
	 * Yaw and pitch of the look around before measuring. The game builds a section when it is first seen, and the shadow pass draws what
	 * is built, also behind the camera.
	 */
	private static final float[][] LOOKS = {{0, -30}, {90, -30}, {180, -30}, {270, -30}, {270, 35}, {180, 35}, {90, 35}, {0, 35}};

	private enum State { TITLE, JOIN, START, LOAD, LOOK, BUILD, WARMUP, MEASURE, DONE }

	private final Scenario scenario;
	private final List<Scenario.Step> steps;
	private final String name;
	private final String renderer = SodiumSupport.installedVersion().isPresent() ? "sodium" : "game";
	private final List<String> rows = new ArrayList<>();
	private final DoubleArrayList frames = new DoubleArrayList();
	private final Map<String, double[]> gpu = new LinkedHashMap<>();
	private List<GpuProfiler.Timing> lastTimings = List.of();
	private State state = State.TITLE;
	private long stateStart = System.nanoTime();
	private int step;
	private int look;
	private int settledTicks;
	private int lastSections;

	private Bench(Path file) throws IOException {
		this.scenario = Scenario.read(file);
		this.steps = this.scenario.steps();
		this.name = file.getFileName().toString().replaceFirst("\\.json$", "");
	}

	public static void init() {
		if (SCENARIO == null) {
			return;
		}
		Bench bench;
		try {
			bench = new Bench(Path.of(SCENARIO));
		} catch (IOException | RuntimeException e) {
			throw new IllegalArgumentException("Cannot read the benchmark scenario " + SCENARIO, e);
		}
		RefractClient.LOGGER.info("Benchmark '{}': {} steps", bench.name, bench.steps.size());
		ClientTickEvents.END_CLIENT_TICK.register(bench::tick);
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
		switch (this.state) {
			case TITLE -> {
				if (mc.gui.screen() instanceof TitleScreen && mc.gui.overlay() == null) {
					if (!RefractRenderer.isVulkan()) {
						fail(mc, "not running on Vulkan");
						return;
					}
					mc.createWorldOpenFlows().openWorld(WORLD, () -> {});
					enter(State.JOIN);
				}
			}
			case JOIN -> {
				if (mc.level != null && mc.player != null && mc.gui.screen() == null) {
					if (!GpuProfiler.enabled()) {
						GpuProfiler.toggle();
					}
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
				if (seconds >= 1.0) {
					start(mc);
				}
			}
			case LOAD -> {
				if (settled(mc, SETTLED_TICKS) && chunksLoaded(mc)) {
					// mobs saved with the world
					command(mc, "kill @e[type=!player]");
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
					mc.gui.hud.getChat().clearMessages(false);
					System.gc();
					enter(State.WARMUP);
				}
			}
			case WARMUP -> {
				if (PREPARE) {
					next(mc);
				} else if (seconds >= this.scenario.warmupSeconds()) {
					this.frames.clear();
					this.gpu.clear();
					this.lastTimings = GpuProfiler.timings();
					GpuProfiler.recordFrames(this.frames);
					enter(State.MEASURE);
				}
			}
			case MEASURE -> {
				addTimings();
				if (seconds >= this.scenario.measureSeconds()) {
					GpuProfiler.recordFrames(null);
					if (record(mc)) {
						next(mc);
					}
				}
			}
			case DONE -> {
			}
		}
	}

	private void start(Minecraft mc) {
		Scenario.Step s = this.steps.get(this.step);
		RefractClient.LOGGER.info("Benchmark step {}/{}: {}", this.step + 1, this.steps.size(), s);
		mc.options.renderDistance().set(s.chunks());
		mc.options.simulationDistance().set(Math.min(s.chunks(), 12));
		// without this the server keeps sending chunks for the old distance
		mc.options.broadcastOptions();
		RefractRenderer.selectPack(s.pack());
		if (!packLoaded(mc)) {
			return;
		}
		command(mc, "time set " + s.scene().time());
		command(mc, String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.1f %.1f", s.scene().x(), s.scene().y(), s.scene().z(), s.scene().yaw(), s.scene().pitch()));
		enter(State.LOAD);
	}

	private void next(Minecraft mc) {
		if (++this.step < this.steps.size()) {
			enter(State.START);
			return;
		}
		if (!PREPARE) {
			try {
				Path out = Path.of(OUT).toAbsolutePath();
				Files.createDirectories(out.getParent());
				List<String> lines = new ArrayList<>(List.of("scenario,renderer,scene,chunks,pack,metric,ms,environment"));
				lines.addAll(this.rows);
				Files.write(out, lines);
				RefractClient.LOGGER.info("Benchmark done: {}", out);
			} catch (IOException e) {
				fail(mc, "cannot write " + OUT + ": " + e);
				return;
			}
		}
		enter(State.DONE);
		mc.stop();
	}

	private void fail(Minecraft mc, String why) {
		RefractClient.LOGGER.error("Benchmark failed: {}", why);
		GpuProfiler.recordFrames(null);
		enter(State.DONE);
		mc.stop();
	}

	private void enter(State next) {
		this.state = next;
		this.stateStart = System.nanoTime();
		this.settledTicks = 0;
		this.lastSections = -1;
	}

	private boolean packLoaded(Minecraft mc) {
		String wanted = this.steps.get(this.step).pack();
		if (Objects.equals(RefractRenderer.activePackId(), wanted)) {
			return true;
		}
		fail(mc, "pack '" + wanted + "' is not active: " + RefractRenderer.lastError());
		return false;
	}

	/** Keeps the camera in place: the server ends flying when the game mode changes, and the mouse would turn the player. */
	private void hold(Minecraft mc) {
		Scenario.Scene scene = this.steps.get(this.step).scene();
		if (mc.mouseHandler.isMouseGrabbed()) {
			mc.mouseHandler.releaseMouse();
		}
		mc.player.getAbilities().flying = true;
		mc.player.setDeltaMovement(Vec3.ZERO);
		boolean looking = this.state == State.LOOK;
		mc.player.setYRot(looking ? LOOKS[this.look][0] : scene.yaw());
		mc.player.setXRot(looking ? LOOKS[this.look][1] : scene.pitch());
	}

	private static boolean atScene(Minecraft mc, Scenario.Scene scene) {
		return mc.player.position().distanceToSqr(scene.x(), scene.y(), scene.z()) < 1.0;
	}

	/** Everything in view is built and the number of drawn sections has stopped changing. */
	private boolean settled(Minecraft mc, int ticks) {
		// the game's visibility graph grows section by section as they are built, and what it ends up with depends on their order (1050
		// to 1230 drawn sections for the same view): calculate it anew until it stays the same
		mc.levelRenderer.sectionOcclusionGraph().invalidate();
		int sections = mc.levelRenderer.hasRenderedAllSections() ? mc.levelExtractor.countRenderedSections() : -1;
		this.settledTicks = sections > 0 && sections == this.lastSections && atScene(mc, this.steps.get(this.step).scene()) ? this.settledTicks + 1 : 0;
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
		for (GpuProfiler.Timing t : timings) {
			double[] sum = this.gpu.computeIfAbsent(t.name(), k -> new double[2]);
			sum[0] += t.millis();
			sum[1]++;
		}
	}

	private boolean record(Minecraft mc) {
		// an error while drawing unloads the pack
		if (!packLoaded(mc)) {
			return false;
		}
		double[] sorted = this.frames.toDoubleArray();
		if (sorted.length < 100 || this.gpu.isEmpty()) {
			fail(mc, "only " + sorted.length + " frames and " + this.gpu.size() + " GPU timings");
			return false;
		}
		Arrays.sort(sorted);
		int slowest = Math.max(1, sorted.length / 100);
		double average = Arrays.stream(sorted).average().orElseThrow();
		double low = Arrays.stream(sorted, sorted.length - slowest, sorted.length).average().orElseThrow();
		Scenario.Step s = this.steps.get(this.step);
		RefractClient.LOGGER.info(String.format(Locale.ROOT, "Benchmark: %s: %.0f fps, 1%% low %.0f fps, %d sections", s, 1000.0 / average, 1000.0 / low,
			mc.levelExtractor.countRenderedSections()));
		row(mc, "frame avg", average);
		row(mc, "frame 1% low", low);
		this.gpu.forEach((metric, sum) -> row(mc, metric.equals("GPU frame") ? metric : "GPU " + metric, sum[0] / sum[1]));
		return true;
	}

	private void row(Minecraft mc, String metric, double millis) {
		Scenario.Step s = this.steps.get(this.step);
		this.rows.add(String.format(Locale.ROOT, "%s,%s,%s,%d,%s,%s,%.4f,%s", this.name, this.renderer, s.scene().name(), s.chunks(),
			s.pack() == null ? "none" : s.pack(), metric.replace(',', ';'), millis, environment(mc)));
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
