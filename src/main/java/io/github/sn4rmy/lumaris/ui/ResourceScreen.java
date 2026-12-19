package io.github.sn4rmy.lumaris.ui;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.ResourceView;
import io.github.sn4rmy.lumaris.pack.ResourceView.Channel;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public final class ResourceScreen extends Screen {
	private final List<String> choices;
	private String resource;
	private Channel channel;
	private float gain;
	private int zoom;
	private int slice;

	public ResourceScreen(PackDefinition pack, ResourceView view) {
		super(Component.translatable("key.lumaris.resources"));
		this.choices = ResourceView.choices(pack);
		this.resource = choices.contains(view.resource()) ? view.resource() : "";
		this.channel = view.channel();
		this.gain = view.gain();
		this.zoom = view.zoom();
		this.slice = view.slice();
	}

	@Override
	protected void init() {
		int x = width / 2 - 152;
		int y = height / 2 - 50;
		addRenderableWidget(CycleButton.<String>builder(s -> s.isEmpty() ? CommonComponents.OPTION_OFF : Component.literal(s), resource)
			.withValues(choices).create(x, y, 304, 20, label("resource"), (b, v) -> resource = v));
		addRenderableWidget(CycleButton.<Channel>builder(c -> Component.literal(c.name()), channel)
			.withValues(Channel.values()).create(x, y + 24, 150, 20, label("channel"), (b, v) -> channel = v));
		addRenderableWidget(CycleButton.<Float>builder(f -> Component.literal("×" + f), gain)
			.withValues(1f, 2f, 4f, 16f, 64f, 256f, 1024f, 0.003921569f, 0.0625f, 0.25f, 0.5f)
			.create(x + 154, y + 24, 150, 20, label("gain"), (b, v) -> gain = v));
		addRenderableWidget(CycleButton.<Integer>builder(i -> Component.literal("×" + i), zoom)
			.withValues(1, 2, 4, 8, 16).create(x, y + 48, 150, 20, label("zoom"), (b, v) -> zoom = v));
		addRenderableWidget(CycleButton.<Integer>builder(i -> Component.literal(i + "%"), slice)
			.withValues(IntStream.rangeClosed(0, 100).boxed().toList())
			.create(x + 154, y + 48, 150, 20, label("slice"), (b, v) -> slice = v));
		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> {
			LumarisRenderer.preview(resource.isEmpty() ? ResourceView.OFF : new ResourceView(resource, channel, gain, zoom, slice));
			onClose();
		}).bounds(x, y + 80, 150, 20).build());
		addRenderableWidget(Button.builder(label("reset"), b -> {
			LumarisRenderer.preview(ResourceView.OFF);
			onClose();
		}).bounds(x + 154, y + 80, 150, 20).build());
	}

	private static Component label(String key) {
		return Component.translatable("lumaris.view." + key);
	}
}
