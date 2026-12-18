package io.github.sn4rmy.refract.ui;

import io.github.sn4rmy.refract.RefractConfig;
import io.github.sn4rmy.refract.RefractClient;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.pack.Json;
import io.github.sn4rmy.refract.pack.PackCatalog;
import io.github.sn4rmy.refract.pack.PackDefinition;
import io.github.sn4rmy.refract.pack.PackDefinition.Option;
import io.github.sn4rmy.refract.pack.PackDefinition.Profile;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.pack.PackSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * The options of one pack, built from its pack.json: bool and enum options as cycle buttons, int and float options with a range as
 * sliders, without a range as text fields. A pack with profiles gets a button for them on top. Changes are saved to config/refract.json and the pack is reloaded when the screen closes.
 */
public final class PackOptionsScreen extends OptionsSubScreen {
	private static final int WIDGET_WIDTH = 150;

	private final PackDefinition pack;
	private final Map<String, String> labels = new HashMap<>();
	private final List<Object> initial;
	private final List<Object> values;
	/** One per option: makes its widget show the current value. */
	private final List<Runnable> refreshers = new ArrayList<>();
	private @Nullable CycleButton<Optional<Profile>> profileButton;

	public PackOptionsScreen(Screen lastScreen, PackDefinition pack) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("refract.options.title", pack.name()));
		this.pack = pack;
		try {
			PackSource source = PackSource.open(PackCatalog.find(pack.id()));
			readLanguage(source, "en_us");
			String language = Minecraft.getInstance().getLanguageManager().getSelected();
			if (!language.equals("en_us")) {
				readLanguage(source, language);
			}
		} catch (PackError e) {
			RefractClient.LOGGER.warn("Cannot read translations for {}: {}", pack.id(), e.getMessage());
		}
		this.initial = RefractConfig.load().optionValues(pack);
		this.values = new ArrayList<>(this.initial);
	}

	private void readLanguage(PackSource source, String language) {
		String file = "lang/" + language + ".json";
		if (!source.exists(file)) {
			return;
		}
		try {
			if (Json.parse(file, source.read(file)) instanceof Json.Obj obj) {
				obj.fields().forEach((key, value) -> {
					if (value instanceof Json.Str text && !text.value().isBlank()) {
						this.labels.put(key, text.value());
					}
				});
			}
		} catch (PackError e) {
			RefractClient.LOGGER.warn("Cannot read {} in {}: {}", file, source.id(), e.getMessage());
		}
	}

	private Component label(Option option) {
		return Component.literal(this.labels.getOrDefault("option." + option.id(), option.displayName()));
	}

	private @Nullable Tooltip description(String key, @Nullable String fallback) {
		String text = this.labels.getOrDefault(key + ".description", fallback);
		return text == null ? null : Tooltip.create(Component.literal(text));
	}

	@Override
	protected void addOptions() {
		this.refreshers.clear();
		if (!this.pack.profiles().isEmpty()) {
			this.profileButton = CycleButton.<Optional<Profile>>builder(
					p -> p.map(profile -> Component.literal(this.labels.getOrDefault("profile." + profile.id(), profile.displayName())))
						.orElse(Component.translatable("refract.options.profile.custom")),
					Optional.ofNullable(this.pack.currentProfile(this.values)))
				.withValues(this.pack.profiles().stream().map(Optional::of).toList())
				.withTooltip(p -> p.isEmpty() ? Tooltip.create(Component.translatable("refract.options.profile.custom.tooltip"))
					: description("profile." + p.get().id(), p.get().description()))
				.create(Component.translatable("refract.options.profile"), (button, p) -> setAll(this.pack.applyProfile(p.orElseThrow(), this.values)));
			this.list.addBig(this.profileButton);
		}
		List<AbstractWidget> widgets = new ArrayList<>();
		for (int i = 0; i < this.pack.options().size(); i++) {
			Option option = this.pack.options().get(i);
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
	}

	/** The player changed one option. */
	private void set(int index, Object value) {
		this.values.set(index, value);
		refreshProfile();
	}

	private void setAll(List<Object> newValues) {
		for (int i = 0; i < newValues.size(); i++) {
			this.values.set(i, newValues.get(i));
			this.refreshers.get(i).run();
			// a text field answers with its own, rounded value
			this.values.set(i, newValues.get(i));
		}
		refreshProfile();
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
			&& (option.min() == null || option.max() == null);
	}

	private void describe(AbstractWidget widget, Option option) {
		widget.setTooltip(description("option." + option.id(), option.description()));
	}

	private AbstractWidget widget(int index, Option option) {
		Component name = label(option);
		return switch (option.type()) {
			case BOOL -> {
				CycleButton<Boolean> button = CycleButton.onOffBuilder((Boolean) this.values.get(index)).create(name, (b, value) -> set(index, value));
				this.refreshers.add(() -> button.setValue((Boolean) this.values.get(index)));
				yield button;
			}
			case ENUM -> {
				CycleButton<Integer> button = CycleButton.<Integer>builder(v -> {
					String value = option.values().get(v);
					return Component.literal(this.labels.getOrDefault("value." + option.id() + "." + value, value));
				}, (Integer) this.values.get(index))
					.withValues(IntStream.range(0, option.values().size()).boxed().toList())
					.create(name, (b, value) -> set(index, value));
				this.refreshers.add(() -> button.setValue((Integer) this.values.get(index)));
				yield button;
			}
			case INT, FLOAT -> {
				Slider slider = new Slider(index, option);
				this.refreshers.add(slider::refresh);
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
		this.refreshers.add(() -> box.setValue(format(option, this.values.get(index))));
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
	 * defaults like 0.1 stay exact. The label shows the stored value, which only changes when the slider moves.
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
			this.min = option.min();
			this.max = option.max();
			refresh();
		}

		private void refresh() {
			double current = ((Number) PackOptionsScreen.this.values.get(this.index)).doubleValue();
			this.value = this.max > this.min ? Math.clamp((current - this.min) / (this.max - this.min), 0.0, 1.0) : 0.0;
			this.updateMessage();
		}

		private Object current() {
			double v = this.min + this.value * (this.max - this.min);
			if (this.option.type() == PackDefinition.OptionType.INT) {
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
			this.setMessage(CommonComponents.optionNameValue(label(this.option), Component.literal(format(this.option, shown))));
		}

		@Override
		protected void applyValue() {
			PackOptionsScreen.this.set(this.index, current());
		}
	}

	@Override
	protected void addFooter() {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(Component.translatable("refract.options.reset"),
			b -> setAll(this.pack.options().stream().map(Option::defaultValue).toList())).width(150).build());
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).width(150).build());
		this.layout.addToFooter(footer);
	}

	@Override
	public void onClose() {
		if (!this.values.equals(this.initial)) {
			RefractConfig config = RefractConfig.load();
			for (int i = 0; i < this.pack.options().size(); i++) {
				config.setOption(this.pack.id(), this.pack.options().get(i), this.values.get(i));
			}
			config.save();
			if (this.pack.id().equals(config.pack())) {
				RefractRenderer.reload();
			}
		}
		this.minecraft.gui.setScreen(this.lastScreen);
	}
}
