package io.github.sn4rmy.refract.ui;

import io.github.sn4rmy.refract.RefractConfig;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.pack.PackDefinition;
import io.github.sn4rmy.refract.pack.PackDefinition.Option;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

/**
 * The options of one pack, built from its pack.json: bool and enum options as cycle buttons, int and float options with a range as
 * sliders, without a range as text fields. Changes are saved to config/refract.json and the pack is reloaded when the screen closes.
 */
public final class PackOptionsScreen extends OptionsSubScreen {
	private static final int WIDGET_WIDTH = 150;

	private final PackDefinition pack;
	private final List<Object> initial;
	private final List<Object> values;

	public PackOptionsScreen(Screen lastScreen, PackDefinition pack) {
		this(lastScreen, pack, RefractConfig.load().optionValues(pack));
	}

	private PackOptionsScreen(Screen lastScreen, PackDefinition pack, List<Object> values) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("refract.options.title", pack.name()));
		this.pack = pack;
		this.initial = RefractConfig.load().optionValues(pack);
		this.values = new ArrayList<>(values);
	}

	@Override
	protected void addOptions() {
		List<AbstractWidget> widgets = new ArrayList<>();
		for (int i = 0; i < this.pack.options().size(); i++) {
			Option option = this.pack.options().get(i);
			if (needsTextField(option)) {
				// a text field has no caption of its own: give it a row with a label
				flush(widgets);
				StringWidget label = new StringWidget(WIDGET_WIDTH, 20, Component.literal(option.displayName()), this.font);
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

	private static void describe(AbstractWidget widget, Option option) {
		if (option.description() != null) {
			widget.setTooltip(Tooltip.create(Component.literal(option.description())));
		}
	}

	private AbstractWidget widget(int index, Option option) {
		Component name = Component.literal(option.displayName());
		return switch (option.type()) {
			case BOOL -> CycleButton.onOffBuilder((Boolean) this.values.get(index))
				.create(name, (button, value) -> this.values.set(index, value));
			case ENUM -> CycleButton.<Integer>builder(v -> Component.literal(option.values().get(v)), (Integer) this.values.get(index))
				.withValues(IntStream.range(0, option.values().size()).boxed().toList())
				.create(name, (button, value) -> this.values.set(index, value));
			case INT, FLOAT -> new Slider(index, option);
		};
	}

	private EditBox textField(int index, Option option) {
		EditBox box = new EditBox(this.font, WIDGET_WIDTH, 20, Component.literal(option.displayName()));
		box.setValue(format(option, this.values.get(index)));
		box.setResponder(text -> {
			try {
				double parsed = Double.parseDouble(text.trim());
				this.values.set(index, option.type() == PackDefinition.OptionType.INT ? (Object) (int) clamp(option, Math.round(parsed))
					: (Object) (float) clamp(option, parsed));
				box.setTextColor(0xFFE0E0E0);
			} catch (NumberFormatException e) {
				box.setTextColor(0xFFFF5555);
			}
		});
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
			double current = ((Number) PackOptionsScreen.this.values.get(index)).doubleValue();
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
			this.setMessage(CommonComponents.optionNameValue(Component.literal(this.option.displayName()), Component.literal(format(this.option, shown))));
		}

		@Override
		protected void applyValue() {
			PackOptionsScreen.this.values.set(this.index, current());
		}
	}

	@Override
	protected void addFooter() {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(Component.translatable("refract.options.reset"), b -> {
			List<Object> defaults = new ArrayList<>();
			for (Option option : this.pack.options()) {
				defaults.add(option.defaultValue());
			}
			this.minecraft.gui.setScreen(new PackOptionsScreen(this.lastScreen, this.pack, defaults));
		}).width(150).build());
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
