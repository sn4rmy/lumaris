package io.github.sn4rmy.lumaris.ui;

import io.github.sn4rmy.lumaris.LumarisConfig;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.Upscaling;
import io.github.sn4rmy.lumaris.pack.Condition;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Profile;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

/**
 * The options of one pack, built from its pack.json: bool and enum options as cycle buttons, int and float options with a range as
 * sliders, without a range as text fields. Every page of the pack is a screen of its own over the same values; changes are saved and
 * applied as a batch when the first one closes.
 */
public final class PackOptionsScreen extends OptionsSubScreen {
	private static final int WIDGET_WIDTH = 150;
	/** So that tooltips do not flash by while the mouse crosses the screen. */
	private static final Duration TOOLTIP_DELAY = Duration.ofSeconds(1);

	private final PackDefinition pack;
	private final Map<String, String> labels;
	private final List<Object> initial;
	private final List<Object> values;
	/** Option ids and links to other pages ("[clouds]") in the order shown. */
	private final List<String> entries;
	/** The screen this page was opened from, null for the first page. */
	private final @Nullable PackOptionsScreen parent;
	/** By option on this page: makes its widget show the current value. */
	private final Map<Integer, Runnable> refreshers = new HashMap<>();
	/** The widgets of the options on this page. */
	private final Map<AbstractWidget, Option> widgets = new HashMap<>();
	private final Condition.State state = new Shown(LumarisRenderer.features());
	private @Nullable CycleButton<Optional<Profile>> profileButton;
	/** The profile the player chose last; it stays behind the values when they change some of them. */
	private @Nullable Profile profile;
	/** The upscaler, empty for none, and the size the world is drawn at with it. */
	private Optional<Upscaler> upscaler = Optional.empty();
	private Upscaling upscaling = Upscaling.QUALITY;
	private boolean upscalingChanged;

	public PackOptionsScreen(Screen lastScreen, PackDefinition pack) {
		this(lastScreen, pack, PackLabels.read(pack.id()));
	}

	private PackOptionsScreen(Screen lastScreen, PackDefinition pack, Map<String, String> labels) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("lumaris.options.title", PackLabels.name(pack, labels)));
		this.pack = pack;
		this.parent = null;
		this.entries = pack.mainEntries();
		this.labels = labels;
		LumarisConfig config = LumarisConfig.load();
		this.profile = config.profile(pack);
		this.initial = config.optionValues(pack);
		this.values = new ArrayList<>(this.initial);
		this.upscaler = Optional.ofNullable(LumarisRenderer.chosenUpscaler(config));
		if (this.upscaler.isPresent()) {
			this.upscaling = config.upscaling();
		}
	}

	private PackOptionsScreen(PackOptionsScreen parent, PackDefinition.Page page) {
		super(parent, Minecraft.getInstance().options, parent.label(page));
		this.pack = parent.pack;
		this.parent = parent;
		this.entries = page.entries();
		this.labels = parent.labels;
		this.initial = parent.initial;
		this.values = parent.values;
	}

	private Component label(Option option) {
		return Component.literal(this.labels.getOrDefault("option." + option.id(), option.displayName()));
	}

	private Component label(PackDefinition.Page page) {
		return Component.literal(this.labels.getOrDefault("page." + page.id(), page.displayName()));
	}

	private @Nullable Tooltip description(String key, @Nullable String fallback) {
		String text = this.labels.getOrDefault(key + ".description", fallback);
		return text == null ? null : Tooltip.create(Component.literal(text));
	}

	private Component valueLabel(Option option, int index) {
		String value = option.values().get(index);
		return Component.literal(this.labels.getOrDefault("value." + option.id() + "." + value, value));
	}

	private PackOptionsScreen root() {
		return this.parent == null ? this : this.parent.root();
	}

	/** The values as the screen shows them. */
	private final class Shown implements Condition.State {
		private final List<String> features;

		Shown(List<String> features) {
			this.features = features;
		}

		@Override
		public Object value(String option) {
			PackDefinition pack = PackOptionsScreen.this.pack;
			return PackOptionsScreen.this.values.get(pack.options().indexOf(pack.option(option)));
		}

		@Override
		public boolean feature(String id) {
			return this.features.contains(id);
		}

		@Override
		public String dimension() {
			return PackDefinition.DEFAULT_DIMENSION;
		}

		@Override
		public @Nullable Upscaler upscaler() {
			return PackOptionsScreen.this.pack.upscales() ? root().upscaler.orElse(null) : null;
		}
	}

	/** Greys out the options that change nothing with the current values. Their tooltips begin with what they need. */
	private void refreshNeeds() {
		this.widgets.forEach((widget, option) -> {
			Condition needs = option.needs();
			boolean works = needs == null || needs.test(this.state);
			widget.active = works;
			if (widget instanceof EditBox box) {
				box.setEditable(works);
			}
			String text = this.labels.getOrDefault("option." + option.id() + ".description", option.description());
			if (works) {
				widget.setTooltip(text == null ? null : Tooltip.create(Component.literal(text)));
			} else {
				MutableComponent tooltip = Component.translatable("lumaris.options.needs", missing(needs, true)).withStyle(ChatFormatting.YELLOW);
				widget.setTooltip(Tooltip.create(text == null ? tooltip : Component.empty().append(tooltip).append("\n\n").append(text)));
			}
		});
	}

	/** What has to change for {@code condition} to become {@code wanted}, which it is not. */
	private Component missing(Condition condition, boolean wanted) {
		return switch (condition) {
			case Condition.Not not -> missing(not.part(), !wanted);
			case Condition.All all -> missing(all.parts(), wanted, wanted);
			case Condition.Any any -> missing(any.parts(), wanted, !wanted);
			case Condition.On on -> named(on.option(), CommonComponents.optionStatus(wanted));
			case Condition.Chosen chosen -> {
				Option option = this.pack.option(chosen.option());
				yield named(chosen.option(), either(IntStream.range(0, option.values().size()).filter(i -> (i == chosen.value()) == wanted)
					.mapToObj(i -> valueLabel(option, i))));
			}
			case Condition.Compared c -> {
				Option option = this.pack.option(c.option());
				String operator = wanted ? c.operator() : switch (c.operator()) {
					case "==" -> "!=";
					case "!=" -> "==";
					case "<" -> ">=";
					case "<=" -> ">";
					case ">" -> "<=";
					default -> "<";
				};
				String number = option.type() == PackDefinition.OptionType.INT && c.number() == Math.rint(c.number()) ? Long.toString((long) c.number())
					: format(option, (float) c.number());
				yield named(c.option(), Component.literal(switch (operator) {
					case "==" -> number;
					case "!=" -> "≠ " + number;
					case "<=" -> "≤ " + number;
					case ">=" -> "≥ " + number;
					default -> operator + " " + number;
				}));
			}
			case Condition.HasFeature has -> !wanted ? Component.translatable("lumaris.options.needs.no_feature", has.id())
				: has.id().equals("ray_query") ? Component.translatable("lumaris.options.needs.ray_query")
				// not the graphics card but the resource pack or another mod
				: has.id().endsWith("_maps") || has.id().equals(PackDefinition.FAR_TERRAIN) ? Component.translatable("lumaris.options.needs." + has.id())
				: Component.translatable("lumaris.options.needs.feature", has.id());
			case Condition.Upscales upscales -> {
				List<Optional<Upscaler>> choices = new ArrayList<>(List.of(Optional.empty()));
				Arrays.stream(Upscaler.values()).map(Optional::of).forEach(choices::add);
				choices.removeIf(u -> (u.isPresent() && (!upscales.temporal() || u.get().temporal)) != wanted);
				yield CommonComponents.optionNameValue(Component.translatable("lumaris.upscaling"),
					either(choices.stream().map(u -> Component.translatable("lumaris.upscaling." + id(u)))));
			}
			case Condition.InDimension in -> Component.literal(in.group());
			case Condition.Constant constant -> Component.literal(Boolean.toString(wanted));
		};
	}

	private static Component either(Stream<? extends Component> values) {
		return Component.literal(values.map(Component::getString).collect(Collectors.joining(" / ")));
	}

	/** {@code every}: all of the parts have to be as wanted, else one of them. */
	private Component missing(List<Condition> parts, boolean wanted, boolean every) {
		MutableComponent out = null;
		for (Condition part : parts) {
			if (every && part.test(this.state) == wanted) {
				continue;
			}
			Component text = missing(part, wanted);
			out = out == null ? text.copy() : every ? out.append(", ").append(text) : Component.translatable("lumaris.options.needs.or", out, text);
		}
		return out == null ? Component.empty() : out;
	}

	/** An option with a value it needs, and the page it is on if that is another one. */
	private Component named(String id, Component value) {
		MutableComponent text = CommonComponents.optionNameValue(label(this.pack.option(id)), value).copy();
		if (!this.entries.contains(id)) {
			this.pack.pages().stream().filter(page -> page.entries().contains(id) && !page.id().equals(PackDefinition.MAIN_PAGE)).findFirst()
				.ifPresent(page -> text.append(" (").append(label(page)).append(")"));
		}
		return text;
	}

	@Override
	protected void addOptions() {
		this.refreshers.clear();
		this.widgets.clear();
		if (this.parent == null && !this.pack.profiles().isEmpty()) {
			this.profileButton = CycleButton.<Optional<Profile>>builder(
					p -> p.map(profile -> Component.literal(this.labels.getOrDefault("profile." + profile.id(), profile.displayName())))
						.orElse(Component.translatable("lumaris.options.profile.custom")),
					Optional.ofNullable(this.pack.currentProfile(this.values)))
				.withValues(this.pack.profiles().stream().map(Optional::of).toList())
				.withTooltip(p -> p.isEmpty() ? Tooltip.create(Component.translatable("lumaris.options.profile.custom.tooltip"))
					: description("profile." + p.get().id(), p.get().description()))
				.create(Component.translatable("lumaris.options.profile"), (button, p) -> {
					this.profile = p.orElseThrow();
					setAll(this.pack.applyProfile(this.profile, this.values));
				});
			this.list.addBig(this.profileButton);
		}
		if (this.parent == null && this.pack.foreign() == null) {
			addUpscaling();
		}
		List<AbstractWidget> widgets = new ArrayList<>();
		for (String entry : this.entries) {
			String linked = PackDefinition.linkedPage(entry);
			if (linked != null) {
				PackDefinition.Page page = this.pack.page(linked);
				Button link = Button.builder(Component.translatable("lumaris.options.page", label(page)),
					b -> this.minecraft.gui.setScreen(new PackOptionsScreen(this, page))).width(WIDGET_WIDTH).build();
				link.setTooltip(description("page." + linked, page.description()));
				widgets.add(link);
				continue;
			}
			Option option = this.pack.option(entry);
			int i = this.pack.options().indexOf(option);
			if (needsTextField(option)) {
				// a text field has no caption of its own: give it a row with a label
				flush(widgets);
				StringWidget label = new StringWidget(WIDGET_WIDTH, 20, label(option), this.font);
				AbstractWidget field = textField(i, option);
				describe(label, option);
				describe(field, option);
				this.list.addSmall(label, field);
			} else {
				AbstractWidget widget = widget(i, option);
				describe(widget, option);
				widgets.add(widget);
			}
		}
		flush(widgets);
		refreshNeeds();
		for (ContainerEventHandler row : this.list.children()) {
			for (GuiEventListener child : row.children()) {
				if (child instanceof AbstractWidget widget) {
					widget.setTooltipDelay(TOOLTIP_DELAY);
				}
			}
		}
	}

	/** Not among the pack's options: the same choice for every pack that can enlarge the picture. */
	private void addUpscaling() {
		if (!this.pack.upscales()) {
			Button button = Button.builder(CommonComponents.optionNameValue(Component.translatable("lumaris.upscaling"), Component.translatable("lumaris.upscaling.off")),
				b -> { }).tooltip(Tooltip.create(Component.translatable("lumaris.upscaling.unsupported"))).build();
			button.active = false;
			this.list.addBig(button);
			return;
		}
		int width = this.minecraft.getWindow().getWidth();
		int height = this.minecraft.getWindow().getHeight();
		CycleButton<Upscaling> modeButton = CycleButton.<Upscaling>builder(mode -> Component.translatable("lumaris.upscaling." + mode.id), this.upscaling)
			.withValues(Arrays.stream(Upscaling.values()).filter(mode -> mode != Upscaling.OFF).toList())
			.withTooltip(mode -> Tooltip.create(Component.translatable("lumaris.upscaling.tooltip", mode.renderSize(width), mode.renderSize(height), width, height)))
			.create(Component.translatable("lumaris.upscaling.mode"), (button, mode) -> {
				this.upscaling = mode;
				this.upscalingChanged = true;
			});
		modeButton.active = this.upscaler.isPresent();
		List<Optional<Upscaler>> choices = new ArrayList<>(List.of(Optional.empty(), Optional.of(Upscaler.SIMPLE)));
		MutableComponent simple = Component.translatable("lumaris.upscaling.simple.tooltip");
		if (LumarisRenderer.canFsr()) {
			choices.add(Optional.of(Upscaler.FSR));
		} else {
			simple.append("\n\n").append(Component.translatable("lumaris.upscaling.no_fsr"));
		}
		this.list.addSmall(CycleButton.<Optional<Upscaler>>builder(u -> Component.translatable("lumaris.upscaling." + id(u)), this.upscaler)
			.withValues(choices)
			.withTooltip(u -> Tooltip.create(u.orElse(null) == Upscaler.SIMPLE ? simple : Component.translatable("lumaris.upscaling." + id(u) + ".tooltip")))
			.create(Component.translatable("lumaris.upscaling"), (button, u) -> {
				this.upscaler = u;
				this.upscalingChanged = true;
				modeButton.active = u.isPresent();
				refreshNeeds();
			}), modeButton);
	}

	private static String id(Optional<Upscaler> upscaler) {
		return upscaler.map(u -> u.id).orElse("off");
	}

	/** The player changed one option. */
	private void set(int index, Object value) {
		this.values.set(index, value);
		refreshProfile();
		refreshNeeds();
	}

	private void setAll(List<Object> newValues) {
		for (int i = 0; i < newValues.size(); i++) {
			this.values.set(i, newValues.get(i));
		}
		refresh();
	}

	/** Shows values that changed elsewhere: through a profile, the reset button or another page. */
	private void refresh() {
		for (Map.Entry<Integer, Runnable> refresher : this.refreshers.entrySet()) {
			Object value = this.values.get(refresher.getKey());
			refresher.getValue().run();
			// a text field answers with its own, rounded value
			this.values.set(refresher.getKey(), value);
		}
		refreshProfile();
		refreshNeeds();
	}

	/** The defaults of what this page and the pages it leads to show; the first page resets everything. */
	private List<Object> defaults() {
		List<Object> out = new ArrayList<>(this.values);
		List<String> open = new ArrayList<>(this.entries);
		List<String> seen = new ArrayList<>();
		while (!open.isEmpty()) {
			String entry = open.removeLast();
			String linked = PackDefinition.linkedPage(entry);
			if (linked == null) {
				Option option = this.pack.option(entry);
				out.set(this.pack.options().indexOf(option), option.defaultValue());
			} else if (!seen.contains(linked)) {
				seen.add(linked);
				open.addAll(this.pack.page(linked).entries());
			}
		}
		return out;
	}

	private void refreshProfile() {
		if (this.profileButton != null) {
			this.profileButton.setValue(Optional.ofNullable(this.pack.currentProfile(this.values)));
		}
	}

	private void flush(List<AbstractWidget> widgets) {
		if (!widgets.isEmpty()) {
			this.list.addSmall(List.copyOf(widgets));
			widgets.clear();
		}
	}

	private static boolean needsTextField(Option option) {
		return (option.type() == PackDefinition.OptionType.INT || option.type() == PackDefinition.OptionType.FLOAT)
			&& option.steps().isEmpty() && (option.min() == null || option.max() == null);
	}

	/** The tooltip comes with {@link #refreshNeeds}. */
	private void describe(AbstractWidget widget, Option option) {
		this.widgets.put(widget, option);
	}

	private AbstractWidget widget(int index, Option option) {
		Component name = label(option);
		return switch (option.type()) {
			case BOOL -> {
				CycleButton<Boolean> button = CycleButton.onOffBuilder((Boolean) this.values.get(index)).create(name, (b, value) -> set(index, value));
				this.refreshers.put(index, () -> button.setValue((Boolean) this.values.get(index)));
				yield button;
			}
			case ENUM -> {
				if (option.slider()) {
					Slider slider = new Slider(index, option);
					this.refreshers.put(index, slider::refresh);
					yield slider;
				}
				CycleButton<Integer> button = CycleButton.<Integer>builder(v -> valueLabel(option, v), (Integer) this.values.get(index))
					.withValues(IntStream.range(0, option.values().size()).boxed().toList())
					.create(name, (b, value) -> set(index, value));
				this.refreshers.put(index, () -> button.setValue((Integer) this.values.get(index)));
				yield button;
			}
			case INT, FLOAT -> {
				if (!option.steps().isEmpty()) {
					// a number from a fixed list cycles like an enum
					List<Object> steps = option.steps().stream()
						.map(s -> option.type() == PackDefinition.OptionType.INT ? (Object) (int) Math.round(s) : (Object) (float) (double) s).toList();
					CycleButton<Object> button = CycleButton.builder(v -> Component.literal(format(option, v)), this.values.get(index))
						.withValues(steps)
						.create(name, (b, value) -> set(index, value));
					this.refreshers.put(index, () -> button.setValue(this.values.get(index)));
					yield button;
				}
				Slider slider = new Slider(index, option);
				this.refreshers.put(index, slider::refresh);
				yield slider;
			}
		};
	}

	private EditBox textField(int index, Option option) {
		EditBox box = new EditBox(this.font, WIDGET_WIDTH, 20, label(option));
		box.setValue(format(option, this.values.get(index)));
		box.setResponder(text -> {
			try {
				double parsed = Double.parseDouble(text.trim());
				set(index, option.type() == PackDefinition.OptionType.INT ? (Object) (int) clamp(option, Math.round(parsed))
					: (Object) (float) clamp(option, parsed));
				box.setTextColor(0xFFE0E0E0);
			} catch (NumberFormatException e) {
				box.setTextColor(0xFFFF5555);
			}
		});
		this.refreshers.put(index, () -> box.setValue(format(option, this.values.get(index))));
		return box;
	}

	private static double clamp(Option option, double v) {
		if (option.min() != null) {
			v = Math.max(option.min(), v);
		}
		if (option.max() != null) {
			v = Math.min(option.max(), v);
		}
		return v;
	}

	private static String format(Option option, Object value) {
		if (option.type() == PackDefinition.OptionType.INT) {
			return Integer.toString((Integer) value);
		}
		String text = String.format(Locale.ROOT, "%.3f", (Float) value).replaceAll("0+$", "");
		return text.endsWith(".") ? text + "0" : text;
	}

	/**
	 * Slider over [min, max]. Int options snap to whole numbers, float options to a decimal step near 1/100 of the range, so typed-in
	 * defaults like 0.1 stay exact, and a list of values goes by their numbers. The label shows the stored value, which only changes when the slider moves.
	 */
	private final class Slider extends AbstractSliderButton {
		private final int index;
		private final Option option;
		private final double min;
		private final double max;

		Slider(int index, Option option) {
			super(0, 0, WIDGET_WIDTH, 20, Component.empty(), 0.0);
			this.index = index;
			this.option = option;
			boolean list = option.type() == PackDefinition.OptionType.ENUM;
			this.min = list ? 0 : option.min();
			this.max = list ? option.values().size() - 1 : option.max();
			refresh();
		}

		private void refresh() {
			double current = ((Number) PackOptionsScreen.this.values.get(this.index)).doubleValue();
			this.value = this.max > this.min ? Math.clamp((current - this.min) / (this.max - this.min), 0.0, 1.0) : 0.0;
			this.updateMessage();
		}

		private Object current() {
			double v = this.min + this.value * (this.max - this.min);
			if (this.option.type() != PackDefinition.OptionType.FLOAT) {
				return (int) Math.round(v);
			}
			double range = this.max - this.min;
			if (range <= 0.0) {
				return (float) this.min;
			}
			double step = Math.pow(10.0, Math.floor(Math.log10(range / 100.0)));
			return (float) (Math.round(v / step) * step);
		}

		@Override
		protected void updateMessage() {
			Object shown = PackOptionsScreen.this.values.get(this.index);
			this.setMessage(CommonComponents.optionNameValue(label(this.option),
				this.option.type() == PackDefinition.OptionType.ENUM ? valueLabel(this.option, (Integer) shown) : Component.literal(format(this.option, shown))));
		}

		@Override
		protected void applyValue() {
			PackOptionsScreen.this.set(this.index, current());
		}
	}

	@Override
	protected void addFooter() {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(Component.translatable("lumaris.options.reset"), b -> {
			// the first page resets everything, the profile too
			this.profile = null;
			setAll(defaults());
		}).width(150).build());
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).width(150).build());
		this.layout.addToFooter(footer);
	}

	@Override
	public void onClose() {
		if (this.parent != null) {
			this.parent.refresh();
			this.minecraft.gui.setScreen(this.parent);
			return;
		}
		if (!this.values.equals(this.initial) || this.upscalingChanged) {
			LumarisConfig config = LumarisConfig.load();
			if (this.upscalingChanged) {
				config.setUpscaling(this.upscaler.isPresent() ? this.upscaling : Upscaling.OFF);
				this.upscaler.ifPresent(config::setUpscaler);
			}
			Profile exact = this.pack.currentProfile(this.values);
			config.setOptions(this.pack, exact != null ? exact : this.profile, this.values);
			config.save();
			if (this.pack.id().equals(config.pack())) {
				LumarisRenderer.applyOptions(this.pack, this.values);
			}
		}
		this.minecraft.gui.setScreen(this.lastScreen);
	}
}
