package io.github.sn4rmy.lumaris.ui;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.ResourceView;
import io.github.sn4rmy.lumaris.pack.ResourceView.Channel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** The F8 screen: a searchable list of the images and buffers of the running pack, and how to show the chosen one. */
public final class ResourceScreen extends OptionsSubScreen {
	private static final int WIDGET_WIDTH = 150;
	/** Of {@link net.minecraft.client.gui.components.OptionsList}. */
	private static final int ROW_HEIGHT = 25;

	private final List<String> choices;
	private final Map<String, Button> buttons = new LinkedHashMap<>();
	private final boolean showing;
	private String resource;
	private Channel channel;
	private float gain;
	private int zoom;
	private int slice;
	private String query = "";
	private @Nullable EditBox search;

	public ResourceScreen(PackDefinition pack, ResourceView view) {
		super(null, Minecraft.getInstance().options, Component.translatable("key.lumaris.resources"));
		this.choices = ResourceView.choices(pack);
		this.resource = this.choices.contains(view.resource()) ? view.resource() : "";
		this.showing = !this.resource.isEmpty();
		this.channel = view.channel();
		this.gain = view.gain();
		this.zoom = view.zoom();
		this.slice = view.slice();
	}

	@Override
	protected void addTitle() {
		this.layout.setHeaderHeight(42);
		LinearLayout header = LinearLayout.vertical().spacing(3);
		header.defaultCellSetting().alignHorizontallyCenter().alignVerticallyMiddle();
		header.addChild(new StringWidget(this.title, this.font));
		Component hint = label("search");
		EditBox search = header.addChild(new EditBox(this.font, 306, 18, hint));
		search.setHint(hint);
		search.setMaxLength(128);
		search.setValue(this.query);
		this.search = search;
		search.setResponder(text -> {
			this.query = text;
			this.list.setFocused(null);
			this.list.replaceEntries(List.of());
			this.list.setScrollAmount(0);
			addOptions();
		});
		this.layout.addToHeader(header);
	}

	@Override
	protected void init() {
		super.init();
		// the one shown now, with a row above it
		this.list.setScrollAmount((this.choices.indexOf(this.resource) / 2 - 1) * ROW_HEIGHT);
	}

	@Override
	protected void setInitialFocus() {
		if (this.search != null) {
			setInitialFocus(this.search);
		}
	}

	@Override
	protected void addOptions() {
		this.buttons.clear();
		String filter = this.query.strip().toLowerCase(Locale.ROOT);
		for (String name : this.choices) {
			if (name.toLowerCase(Locale.ROOT).contains(filter)) {
				this.buttons.put(name, Button.builder(Component.empty(), b -> choose(name)).width(WIDGET_WIDTH).build());
			}
		}
		choose(this.resource);
		if (this.buttons.isEmpty()) {
			this.list.addHeader(label("no_matches").copy().withStyle(ChatFormatting.GRAY));
		}
		this.list.addSmall(List.<AbstractWidget>copyOf(this.buttons.values()));
	}

	private void choose(String name) {
		this.resource = name;
		this.buttons.forEach((id, button) -> button.setMessage(id.equals(name)
			? Component.literal("> ").append(Component.literal(id).withStyle(ChatFormatting.BOLD)).append(" <") : Component.literal(id)));
	}

	@Override
	protected void addFooter() {
		this.layout.setFooterHeight(78);
		LinearLayout footer = LinearLayout.vertical().spacing(4);
		LinearLayout colours = footer.addChild(LinearLayout.horizontal().spacing(10));
		colours.addChild(CycleButton.<Channel>builder(c -> Component.literal(c.name()), this.channel)
			.withValues(Channel.values()).create(0, 0, WIDGET_WIDTH, 20, label("channel"), (b, v) -> this.channel = v));
		colours.addChild(CycleButton.<Float>builder(f -> Component.literal(f < 1 ? "×1/" + Math.round(1 / f) : "×" + Math.round(f)), this.gain)
			.withValues(1f, 2f, 4f, 16f, 64f, 256f, 1024f, 0.003921569f, 0.0625f, 0.25f, 0.5f)
			.create(0, 0, WIDGET_WIDTH, 20, label("gain"), (b, v) -> this.gain = v));
		LinearLayout place = footer.addChild(LinearLayout.horizontal().spacing(10));
		place.addChild(CycleButton.<Integer>builder(i -> Component.literal("×" + i), this.zoom)
			.withValues(1, 2, 4, 8, 16).create(0, 0, WIDGET_WIDTH, 20, label("zoom"), (b, v) -> this.zoom = v));
		place.addChild(new Slice());
		LinearLayout end = footer.addChild(LinearLayout.horizontal().spacing(10));
		end.addChild(Button.builder(CommonComponents.GUI_DONE, b -> {
			if (!this.resource.isEmpty()) {
				LumarisRenderer.preview(new ResourceView(this.resource, this.channel, this.gain, this.zoom, this.slice));
			}
			onClose();
		}).width(WIDGET_WIDTH).build());
		Button reset = end.addChild(Button.builder(label("reset"), b -> {
			LumarisRenderer.preview(ResourceView.OFF);
			onClose();
		}).width(WIDGET_WIDTH).build());
		reset.active = this.showing;
		this.layout.addToFooter(footer);
	}

	private static Component label(String key) {
		return Component.translatable("lumaris.view." + key);
	}

	/** Where to cut a volume or which layer to show, in percent. */
	private final class Slice extends AbstractSliderButton {
		Slice() {
			super(0, 0, WIDGET_WIDTH, 20, Component.empty(), ResourceScreen.this.slice / 100.0);
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			setMessage(CommonComponents.optionNameValue(label("slice"), Component.literal(ResourceScreen.this.slice + "%")));
		}

		@Override
		protected void applyValue() {
			ResourceScreen.this.slice = (int) Math.round(this.value * 100.0);
		}
	}
}
