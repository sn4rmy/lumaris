package io.github.sn4rmy.lumaris.perf;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.VulkanQueryPoolAccessor;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceQueueFamilyProperties;

/**
 * GPU timings for the F7 overlay, from timestamp queries: the start and end of the frame and of the game's opaque terrain (written
 * into the game's own command stream), the start of the pack and the end of each of its passes (written into Lumaris's command
 * buffer). Each frame of a ring of four has its own query pool; results are read when the frame comes round again, long after the
 * GPU is done with it (the game keeps two submissions in flight), and averaged over half a second.
 * Costs nothing while the overlay is off.
 */
public final class GpuProfiler {
	public static final String FRAME = "frame";
	public static final String FRAME_END = "frame_end";
	public static final String TERRAIN = "terrain";
	public static final String TERRAIN_END = "terrain_end";
	public static final String WORLD = "world";
	public static final String WORLD_END = "world_end";
	public static final String HAND = "hand";
	public static final String HAND_END = "hand_end";
	public static final String RAYS = "rays";
	public static final String RAYS_END = "rays_end";
	public static final String PACK = "pack";
	public static final String PACK_END = "pack_end";
	public static final String PASS_PREFIX = "pass:";
	/** {@link Timing#depth} of a pass of the pack; parts of the frame have less. */
	static final int PASS_DEPTH = 2;

	private static final int FRAMES = 4;
	/** Marks per frame, one per pass and a dozen more; without room for the last ones the times of the frame and the pack are lost. */
	private static final int SLOTS = 256;
	private static final long WINDOW_NANOS = 500_000_000L;

	private static boolean enabled;
	private static boolean recording;
	/** One pool per frame of the ring: a pool is reset on the host only when no submitted frame still uses it. */
	private static final @Nullable GpuQueryPool[] pools = new GpuQueryPool[FRAMES];
	private static final long[] vkPools = new long[FRAMES];
	private static long validMask;
	private static double nanosPerTick;
	private static int region;
	private static final String[][] labels = new String[FRAMES][SLOTS];
	private static final int[] used = new int[FRAMES];
	private static final boolean[] pending = new boolean[FRAMES];

	private static long lastFrameNanos;
	private static long windowStart;
	private static final Map<String, double[]> window = new LinkedHashMap<>();
	private static double cpuSum;
	private static int cpuCount;
	private static List<Timing> published = List.of();
	private static double publishedCpuMs;
	private static boolean unsupported;
	private static long frames;

	/** A duration in milliseconds, averaged over the last window. {@code depth} is for indentation. */
	public record Timing(String name, double millis, int depth) {}

	private GpuProfiler() {
	}

	public static boolean enabled() {
		return enabled;
	}

	public static void toggle() {
		enabled = !enabled;
		window.clear();
		published = List.of();
		cpuSum = 0;
		cpuCount = 0;
		lastFrameNanos = 0L;
		windowStart = System.nanoTime();
	}

	/** Frames rendered since the game started. */
	public static long frames() {
		return frames;
	}

	public static List<Timing> timings() {
		return published;
	}

	public static double cpuFrameMillis() {
		return publishedCpuMs;
	}

	public static void close() {
		enabled = false;
		recording = false;
		for (int i = 0; i < FRAMES; i++) {
			if (pools[i] != null) {
				pools[i].close();
				pools[i] = null;
			}
		}
	}

	/** True when the GPU has no usable timestamps on its graphics queue. */
	public static boolean unsupported() {
		return unsupported;
	}

	/** Start of a frame, before the game records anything for it. */
	public static void beginFrame() {
		frames++;
		recording = false;
		long now = System.nanoTime();
		if (enabled && lastFrameNanos != 0L) {
			cpuSum += (now - lastFrameNanos) / 1.0e6;
			cpuCount++;
		}
		lastFrameNanos = now;
		if (!enabled || !ensurePool()) {
			return;
		}
		region = (region + 1) % FRAMES;
		if (pending[region]) {
			collect(region);
		}
		used[region] = 0;
		pending[region] = true;
		recording = true;
		markGame(FRAME);
		if (now - windowStart >= WINDOW_NANOS) {
			publish();
			windowStart = now;
		}
	}

	/** End of the frame, after the GUI. */
	public static void endFrame() {
		markGame(FRAME_END);
		recording = false;
	}

	/** A timestamp in the game's command stream, outside a render pass. */
	public static void markGame(String label) {
		int index = slot(label);
		if (index >= 0) {
			RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pools[region], index);
		}
	}

	/** A timestamp inside one of the game's render passes. */
	public static void markGame(RenderPass renderPass, String label) {
		int index = slot(label);
		if (index >= 0) {
			renderPass.writeTimestamp(pools[region], index);
		}
	}

	/** A timestamp in a command buffer recorded by Lumaris. */
	public static void mark(VkCommandBuffer cmd, String label) {
		int index = slot(label);
		if (index >= 0) {
			VK12.vkResetQueryPool(cmd.getDevice(), vkPools[region], index, 1);
			KHRSynchronization2.vkCmdWriteTimestamp2KHR(cmd, KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR, vkPools[region], index);
		}
	}

	private static int slot(String label) {
		if (!recording || used[region] >= SLOTS) {
			return -1;
		}
		int index = used[region]++;
		labels[region][index] = label;
		return index;
	}

	private static boolean ensurePool() {
		if (pools[0] != null) {
			return true;
		}
		if (unsupported) {
			return false;
		}
		VulkanDevice device = VkBridge.device();
		if (device == null) {
			return false;
		}
		int bits = timestampValidBits(device);
		if (bits == 0) {
			unsupported = true;
			LumarisClient.LOGGER.warn("[Lumaris] GPU timings: the graphics queue has no timestamp support");
			return false;
		}
		validMask = bits >= 64 ? -1L : (1L << bits) - 1L;
		nanosPerTick = RenderSystem.getDevice().getDeviceInfo().timestampPeriod();
		for (int i = 0; i < FRAMES; i++) {
			GpuQueryPool pool = RenderSystem.getDevice().createTimestampQueryPool(SLOTS);
			pools[i] = pool;
			vkPools[i] = ((VulkanQueryPoolAccessor) pool).lumaris$vkQueryPool();
		}
		return true;
	}

	private static int timestampValidBits(VulkanDevice device) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var count = stack.mallocInt(1);
			vkGetPhysicalDeviceQueueFamilyProperties(device.vkDevice().getPhysicalDevice(), count, null);
			VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(count.get(0), stack);
			vkGetPhysicalDeviceQueueFamilyProperties(device.vkDevice().getPhysicalDevice(), count, families);
			int bits = 0;
			for (VkQueueFamilyProperties family : families) {
				if ((family.queueFlags() & org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT) != 0) {
					// the game uses one combined graphics/compute/present queue; the first graphics family is the usual choice
					bits = family.timestampValidBits();
					break;
				}
			}
			return bits;
		}
	}

	private static void collect(int r) {
		pending[r] = false;
		int count = used[r];
		GpuQueryPool pool = pools[r];
		if (count == 0 || pool == null) {
			return;
		}
		OptionalLong[] values = pool.getValues(0, count);
		Map<String, Long> at = new LinkedHashMap<>();
		for (int i = 0; i < count; i++) {
			if (values[i].isEmpty()) {
				return;
			}
			at.put(labels[r][i], values[i].getAsLong());
		}
		add(at, "GPU frame", FRAME, FRAME_END);
		add(at, "game: world + hand", FRAME, at.containsKey(PACK) ? PACK : FRAME_END);
		add(at, "game: opaque terrain", TERRAIN, TERRAIN_END);
		if (at.containsKey(WORLD)) {
			add(at, "pack: before the game's world", WORLD, WORLD_END);
		}
		if (at.containsKey(RAYS)) {
			add(at, "pack: scene for rays", RAYS, RAYS_END);
		}
		if (at.containsKey(HAND)) {
			add(at, "pack: hand", HAND, HAND_END);
		}
		if (at.containsKey(PACK)) {
			add(at, "pack", PACK, PACK_END);
			add(at, "game: effects + GUI", PACK_END, FRAME_END);
		}
		// a pass is timed from the previous mark of its slot
		String previous = null;
		for (int i = 0; i < count; i++) {
			String label = labels[r][i];
			if (label.equals(WORLD) || label.equals(PACK)) {
				previous = label;
			} else if (label.startsWith(PASS_PREFIX) && previous != null) {
				add(at, label, previous, label);
				previous = label;
			}
		}
	}

	private static void add(Map<String, Long> at, String name, String from, String to) {
		Long a = at.get(from);
		Long b = at.get(to);
		if (a == null || b == null) {
			return;
		}
		double millis = ((b - a) & validMask) * nanosPerTick / 1.0e6;
		double[] sum = window.computeIfAbsent(name, k -> new double[2]);
		sum[0] += millis;
		sum[1]++;
	}

	private static void publish() {
		List<Timing> out = new ArrayList<>();
		for (Map.Entry<String, double[]> e : window.entrySet()) {
			String name = e.getKey();
			int depth = name.equals("GPU frame") ? 0 : name.startsWith(PASS_PREFIX) ? PASS_DEPTH : 1;
			String shown = name.startsWith(PASS_PREFIX) ? name.substring(PASS_PREFIX.length()) : name;
			out.add(new Timing(shown, e.getValue()[0] / e.getValue()[1], depth));
		}
		published = out;
		publishedCpuMs = cpuCount > 0 ? cpuSum / cpuCount : 0.0;
		window.clear();
		cpuSum = 0;
		cpuCount = 0;
	}
}
