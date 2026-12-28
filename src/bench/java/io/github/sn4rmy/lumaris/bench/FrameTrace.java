package io.github.sn4rmy.lumaris.bench;

import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.util.profiling.metrics.MetricCategory;
import org.jspecify.annotations.Nullable;

/**
 * Every measured frame by itself, with {@code -Dlumaris.bench.frames=<file>}: how long it took, where the render thread spent it (the game's
 * profiler zones and a few of Lumaris's), garbage collection, and the times of its passes on the GPU. Averages hide what makes a single
 * frame slow. One line of JSON per frame.
 */
public final class FrameTrace implements ProfilerFiller {
	private static final @Nullable String FILE = System.getProperty("lumaris.bench.frames");
	/** The profiler reads a frame's timestamps when its place in the ring of four comes round again. */
	private static final int GPU_DELAY = 4;
	public static final FrameTrace INSTANCE = new FrameTrace();

	private static final class Frame {
		String step = "";
		double millis;
		double x, y, z, yaw;
		long gc;
		long allocated;
		final Map<String, Long> cpu = new LinkedHashMap<>();
		/** Bytes the render thread asked for, by zone. */
		final Map<String, Long> bytes = new LinkedHashMap<>();
		final Map<String, Double> gpu = new LinkedHashMap<>();
	}

	/** A frame as it is kept: maps of thousands of frames would make the garbage collector stop the game for 20 ms and more. */
	private record Kept(long number, String step, double[] numbers, int[] zones, long[] nanos, long[] bytes, int[] parts, double[] gpu) {
	}

	/** The last few frames, whose GPU times are still to come. */
	private final Map<Long, Frame> frames = new LinkedHashMap<>();
	private final List<Kept> kept = new ArrayList<>();
	private final Map<String, Integer> ids = new HashMap<>();
	private final List<String> names = new ArrayList<>();
	private final ArrayDeque<String> path = new ArrayDeque<>();
	private final ArrayDeque<Long> started = new ArrayDeque<>();
	private final ArrayDeque<Long> allocatedBefore = new ArrayDeque<>();
	private static final com.sun.management.ThreadMXBean THREADS = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
	private long allocated;
	private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
	private Frame frame = new Frame();
	private long frameStart;
	private long collected;
	private @Nullable String step;

	private FrameTrace() {
	}

	public static boolean active() {
		return FILE != null;
	}

	/** Frames from now on belong to this step; null: they are not measured. */
	void step(@Nullable String name) {
		this.step = name;
	}

	@Override
	public void startTick() {
		long now = System.nanoTime();
		long bytes = THREADS.getCurrentThreadAllocatedBytes();
		if (this.frameStart != 0L) {
			this.frame.allocated = bytes - this.allocated;
			this.frame.millis = (now - this.frameStart) / 1.0e6;
			if (!this.frame.step.isEmpty()) {
				this.frames.put(GpuProfiler.frames(), this.frame);
			}
			keep(GpuProfiler.frames() - 2 * GPU_DELAY);
		}
		this.frame = new Frame();
		this.frame.step = this.step == null ? "" : this.step;
		this.frameStart = now;
		this.path.clear();
		this.started.clear();
		this.allocatedBefore.clear();
		long total = 0L;
		for (GarbageCollectorMXBean collector : this.collectors) {
			total += collector.getCollectionTime();
		}
		this.frame.gc = total - this.collected;
		this.collected = total;
		var player = Minecraft.getInstance().player;
		if (player != null) {
			this.frame.x = player.getX();
			this.frame.y = player.getY();
			this.frame.z = player.getZ();
			this.frame.yaw = player.getYRot();
		}
		this.allocated = THREADS.getCurrentThreadAllocatedBytes();
	}

	@Override
	public void endTick() {
	}

	/** The time of a part of the frame whose timestamps have just been read. */
	public void gpu(String name, double millis) {
		Frame of = this.frames.get(GpuProfiler.frames() - GPU_DELAY);
		if (of != null) {
			of.gpu.merge(name, millis, Double::sum);
		}
	}

	@Override
	public void push(String name) {
		this.path.push(this.path.isEmpty() ? name : this.path.peek() + "/" + name);
		this.allocatedBefore.push(THREADS.getCurrentThreadAllocatedBytes());
		this.started.push(System.nanoTime());
	}

	@Override
	public void pop() {
		if (!this.path.isEmpty()) {
			long now = System.nanoTime();
			String zone = this.path.pop();
			this.frame.cpu.merge(zone, now - this.started.pop(), Long::sum);
			this.frame.bytes.merge(zone, THREADS.getCurrentThreadAllocatedBytes() - this.allocatedBefore.pop(), Long::sum);
		}
	}

	@Override
	public void push(Supplier<String> name) {
		push(name.get());
	}

	@Override
	public void popPush(String name) {
		pop();
		push(name);
	}

	@Override
	public void popPush(Supplier<String> name) {
		pop();
		push(name.get());
	}

	@Override
	public void markForCharting(MetricCategory category) {
	}

	@Override
	public void incrementCounter(String name, int amount) {
	}

	@Override
	public void incrementCounter(Supplier<String> name, int amount) {
	}

	private int id(String name) {
		return this.ids.computeIfAbsent(name, n -> {
			this.names.add(n);
			return this.names.size() - 1;
		});
	}

	/** Packs the frames up to this one. */
	private void keep(long last) {
		for (Iterator<Map.Entry<Long, Frame>> i = this.frames.entrySet().iterator(); i.hasNext(); ) {
			Map.Entry<Long, Frame> e = i.next();
			if (e.getKey() > last) {
				return;
			}
			Frame f = e.getValue();
			this.kept.add(new Kept(e.getKey(), f.step, new double[] {f.millis, f.x, f.y, f.z, f.yaw, f.gc, f.allocated},
				f.cpu.keySet().stream().mapToInt(this::id).toArray(), f.cpu.values().stream().mapToLong(v -> v).toArray(),
				f.bytes.values().stream().mapToLong(v -> v).toArray(), f.gpu.keySet().stream().mapToInt(this::id).toArray(),
				f.gpu.values().stream().mapToDouble(v -> v).toArray()));
			i.remove();
		}
	}

	private String quoted(int id) {
		return '"' + this.names.get(id).replace('\\', '/').replace('"', '\'') + '"';
	}

	void write() {
		keep(Long.MAX_VALUE);
		List<String> lines = new ArrayList<>();
		for (Kept f : this.kept) {
			double[] n = f.numbers;
			StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "{\"step\":\"%s\",\"frame\":%d,\"ms\":%.3f,\"x\":%.2f,\"y\":%.2f,\"z\":%.2f,\"yaw\":%.1f,\"gc\":%.0f,\"alloc\":%.0f",
				f.step, f.number, n[0], n[1], n[2], n[3], n[4], n[5], n[6]));
			String comma = ",\"cpu\":{";
			for (int i = 0; i < f.zones.length; i++, comma = ",") {
				line.append(comma).append(quoted(f.zones[i])).append(String.format(Locale.ROOT, ":%.3f", f.nanos[i] / 1.0e6));
			}
			line.append(f.zones.length == 0 ? ",\"cpu\":{}" : "}");
			comma = ",\"bytes\":{";
			for (int i = 0; i < f.zones.length; i++, comma = ",") {
				line.append(comma).append(quoted(f.zones[i])).append(':').append(f.bytes[i]);
			}
			line.append(f.zones.length == 0 ? ",\"bytes\":{}" : "}");
			comma = ",\"gpu\":{";
			for (int i = 0; i < f.parts.length; i++, comma = ",") {
				line.append(comma).append(quoted(f.parts[i])).append(String.format(Locale.ROOT, ":%.4f", f.gpu[i]));
			}
			line.append(f.parts.length == 0 ? ",\"gpu\":{}" : "}");
			lines.add(line.append('}').toString());
		}
		try {
			Path file = Path.of(FILE).toAbsolutePath();
			Files.createDirectories(file.getParent());
			Files.write(file, lines);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
