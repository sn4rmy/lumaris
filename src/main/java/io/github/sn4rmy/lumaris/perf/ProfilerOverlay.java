package io.github.sn4rmy.lumaris.perf;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** The F7 overlay: FPS, CPU frame time and the GPU timings of {@link GpuProfiler}, as many as fit on the screen. */
public final class ProfilerOverlay implements HudElement {
	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		if (!GpuProfiler.enabled()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		Font font = mc.font;
		List<String> header = new ArrayList<>();
		PackDefinition pack = LumarisRenderer.activePack();
		header.add("Lumaris: " + (pack != null ? pack.name() : "no pack") + ", " + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight()
			+ ", " + mc.options.getEffectiveRenderDistance() + " chunks");
		header.add(String.format(Locale.ROOT, "%d fps, frame %.2f ms", mc.getFps(), GpuProfiler.cpuFrameMillis()));
		if (GpuProfiler.unsupported()) {
			header.add("GPU timestamps are not supported");
		}
		int lineHeight = font.lineHeight + 1;
		int x = 3;
		int y = 3;
		List<GpuProfiler.Timing> timings = rows(GpuProfiler.timings(), (graphics.guiHeight() - 2 * y) / lineHeight - header.size());

		int indent = 8;
		int nameWidth = 0;
		int valueWidth = font.width("000.00 ms");
		for (GpuProfiler.Timing t : timings) {
			nameWidth = Math.max(nameWidth, t.depth() * indent + font.width(t.name()));
		}
		int width = nameWidth + 8 + valueWidth;
		for (String line : header) {
			width = Math.max(width, font.width(line));
		}
		graphics.fill(x - 2, y - 2, x + width + 2, y + (header.size() + timings.size()) * lineHeight + 1, 0xA0000000);
		for (String line : header) {
			graphics.text(font, line, x, y, 0xFFFFFFFF, false);
			y += lineHeight;
		}
		for (GpuProfiler.Timing t : timings) {
			graphics.text(font, t.name(), x + t.depth() * indent, y, t.depth() == 0 ? 0xFFFFFF80 : 0xFFE0E0E0, false);
			String value = String.format(Locale.ROOT, "%.2f ms", t.millis());
			graphics.text(font, value, x + width - font.width(value), y, 0xFFE0E0E0, false);
			y += lineHeight;
		}
	}

	/** The parts of the frame, then the passes from the slowest to the fastest; those without room share the last of {@code max} rows. */
	public static List<GpuProfiler.Timing> rows(List<GpuProfiler.Timing> timings, int max) {
		List<GpuProfiler.Timing> out = new ArrayList<>(timings.stream().filter(t -> t.depth() < GpuProfiler.PASS_DEPTH).toList());
		// as shown, to a hundredth: passes that look equal keep the order of the frame instead of trading places
		List<GpuProfiler.Timing> passes = timings.stream().filter(t -> t.depth() == GpuProfiler.PASS_DEPTH)
			.sorted(Comparator.comparingLong(t -> -Math.round(t.millis() * 100))).toList();
		int room = Math.max(1, max - out.size());
		if (passes.size() <= room) {
			out.addAll(passes);
			return out;
		}
		out.addAll(passes.subList(0, room - 1));
		List<GpuProfiler.Timing> rest = passes.subList(room - 1, passes.size());
		out.add(new GpuProfiler.Timing(rest.size() + " more passes", rest.stream().mapToDouble(GpuProfiler.Timing::millis).sum(), GpuProfiler.PASS_DEPTH));
		return out;
	}
}
