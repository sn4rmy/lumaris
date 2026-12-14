package io.github.sn4rmy.refract.ui;

import com.mojang.blaze3d.Blaze3D;
import io.github.sn4rmy.refract.RefractConfig;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.pack.PackCatalog;
import io.github.sn4rmy.refract.pack.PackDefinition;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

/** Shader pack selection: one button per pack in refractpacks/, plus "none". Opened from the video settings. */
public final class PackListScreen extends OptionsSubScreen {
	private final List<PackCatalog.Entry> packs = PackCatalog.scan();
	private final @Nullable String selected = RefractConfig.load().pack();

	public PackListScreen(Screen lastScreen) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("refract.packs.title"));
	}

	@Override
	protected void addTitle() {
		LinearLayout header = LinearLayout.vertical().spacing(2);
		header.defaultCellSetting().alignHorizontallyCenter().alignVerticallyMiddle();
		header.addChild(new StringWidget(this.title, this.font));
		header.addChild(new StringWidget(status(), this.font));
		this.layout.addToHeader(header);
	}

	/** Where to switch the renderer, with the game's own option names. */
	public static MutableComponent noVulkan() {
		return Component.translatable("refract.packs.status.no_vulkan", Component.translatable("options.videoTitle"), Component.translatable("options.graphicsApi"));
	}

	private Component status() {
		if (!RefractRenderer.isVulkan()) {
			return PackListScreen.noVulkan().withStyle(ChatFormatting.RED);
		}
		String active = RefractRenderer.activePackId();
		String error = RefractRenderer.lastError();
		if (active != null) {
			return Component.translatable("refract.packs.status.active", displayName(active)).withStyle(ChatFormatting.GREEN);
		}
		if (this.selected != null && error != null) {
			return Component.translatable("refract.packs.status.error", this.selected).withStyle(ChatFormatting.RED);
		}
		return Component.translatable("refract.packs.status.none").withStyle(ChatFormatting.GRAY);
	}

	private String displayName(String id) {
		for (PackCatalog.Entry entry : this.packs) {
			if (entry.id().equals(id)) {
				return entry.displayName();
			}
		}
		return id;
	}

	@Override
	protected void addOptions() {
		boolean usable = RefractRenderer.isVulkan();
		Button none = Button.builder(label(Component.translatable("refract.packs.none"), this.selected == null), b -> select(null))
			.tooltip(Tooltip.create(Component.translatable("refract.packs.none.tooltip")))
			.width(310)
			.build();
		none.active = usable;
		this.list.addBig(none);
		for (PackCatalog.Entry entry : this.packs) {
			boolean isSelected = entry.id().equals(this.selected);
			MutableComponent name = Component.literal(entry.displayName());
			if (this.packs.stream().filter(other -> other.displayName().equals(entry.displayName())).count() > 1) {
				name.append(Component.literal(" (" + entry.id() + ")").withStyle(ChatFormatting.GRAY));
			}
			if (entry.error() != null) {
				name = Component.translatable("refract.packs.broken", entry.displayName()).withStyle(ChatFormatting.RED);
			}
			Button button = Button.builder(label(name, isSelected), b -> select(entry.id()))
				.tooltip(Tooltip.create(tooltip(entry)))
				.width(310)
				.build();
			button.active = usable;
			this.list.addBig(button);
		}
		if (this.packs.isEmpty()) {
			this.list.addHeader(Component.translatable("refract.packs.empty").withStyle(ChatFormatting.GRAY));
		}
		if (RefractRenderer.lastError() != null && this.selected != null) {
			this.list.addHeader(Component.literal(RefractRenderer.lastError().lines().findFirst().orElse("")).withStyle(ChatFormatting.RED));
		}
	}

	private static Component label(Component name, boolean selected) {
		return selected ? Component.literal("> ").append(name.copy().withStyle(ChatFormatting.BOLD)).append(" <") : name;
	}

	private static Component tooltip(PackCatalog.Entry entry) {
		MutableComponent text = Component.empty();
		PackDefinition pack = entry.definition();
		if (pack != null && !pack.description().isBlank()) {
			text.append(Component.literal(pack.description())).append("\n");
		}
		text.append(Component.literal(entry.location().getFileName().toString()).withStyle(ChatFormatting.DARK_GRAY));
		if (entry.error() != null) {
			text.append("\n").append(Component.literal(entry.error().getMessage()).withStyle(ChatFormatting.RED));
		}
		return text;
	}

	private void select(@Nullable String id) {
		RefractRenderer.selectPack(id);
		this.minecraft.gui.setScreen(new PackListScreen(this.lastScreen));
	}

	private PackCatalog.@Nullable Entry selectedEntry() {
		for (PackCatalog.Entry entry : this.packs) {
			if (entry.id().equals(this.selected)) {
				return entry;
			}
		}
		return null;
	}

	@Override
	protected void addFooter() {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(Component.translatable("refract.packs.open_folder"), b -> Blaze3D.openPath(PackCatalog.packsDir()))
			.width(100)
			.build());
		PackCatalog.Entry entry = selectedEntry();
		PackDefinition pack = entry != null ? entry.definition() : null;
		Button options = footer.addChild(Button.builder(Component.translatable("refract.packs.options"),
			b -> this.minecraft.gui.setScreen(new PackOptionsScreen(new PackListScreen(this.lastScreen), pack))).width(100).build());
		options.active = RefractRenderer.isVulkan() && pack != null && !pack.options().isEmpty();
		if (pack != null && pack.options().isEmpty()) {
			options.setTooltip(Tooltip.create(Component.translatable("refract.packs.options.none")));
		}
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).width(100).build());
		this.layout.addToFooter(footer);
	}
}
