package io.github.sn4rmy.lumaris.ui;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisConfig;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.PackCatalog;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.util.PngInfo;
import org.jspecify.annotations.Nullable;

/** Shader pack selection: one button per pack in lumarispacks/ and in the mod's jar, plus "none". Opened from the video settings. */
public final class PackListScreen extends OptionsSubScreen {
	private final List<PackCatalog.Entry> packs = PackCatalog.scan();
	private final @Nullable String selected = LumarisConfig.load().pack();
	private final Map<String, Integer> nameCounts = new HashMap<>();
	private final Map<String, Optional<Icon>> icons = new HashMap<>();
	private String query = "";

	public PackListScreen(Screen lastScreen) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("lumaris.packs.title"));
		for (PackCatalog.Entry pack : this.packs) {
			this.nameCounts.merge(pack.displayName(), 1, Integer::sum);
		}
	}

	private PackListScreen backToList() {
		PackListScreen screen = new PackListScreen(this.lastScreen);
		screen.query = this.query;
		return screen;
	}

	@Override
	protected void addTitle() {
		this.layout.setHeaderHeight(54);
		LinearLayout header = LinearLayout.vertical().spacing(2);
		header.defaultCellSetting().alignHorizontallyCenter().alignVerticallyMiddle();
		header.addChild(new StringWidget(this.title, this.font));
		header.addChild(new StringWidget(status(), this.font));
		Component hint = Component.translatable("lumaris.packs.search");
		EditBox search = header.addChild(new EditBox(this.font, 306, 18, hint));
		search.setHint(hint);
		search.setMaxLength(128);
		search.setValue(this.query);
		search.setResponder(text -> {
			this.query = text;
			this.list.setFocused(null);
			this.list.replaceEntries(List.of());
			this.list.setScrollAmount(0);
			addOptions();
		});
		this.layout.addToHeader(header);
	}

	/** Where to switch the renderer, with the game's own option names. */
	public static MutableComponent noVulkan() {
		return Component.translatable("lumaris.packs.status.no_vulkan", Component.translatable("options.videoTitle"), Component.translatable("options.graphicsApi"));
	}

	private Component status() {
		if (!LumarisRenderer.isVulkan()) {
			return PackListScreen.noVulkan().withStyle(ChatFormatting.RED);
		}
		String active = LumarisRenderer.activePackId();
		String error = LumarisRenderer.lastError();
		if (active != null) {
			return Component.translatable("lumaris.packs.status.active", displayName(active)).withStyle(ChatFormatting.GREEN);
		}
		if (this.selected != null && error != null) {
			return Component.translatable("lumaris.packs.status.error", this.selected).withStyle(ChatFormatting.RED);
		}
		return Component.translatable("lumaris.packs.status.none").withStyle(ChatFormatting.GRAY);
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
		boolean usable = LumarisRenderer.isVulkan();
		Button none = Button.builder(label(Component.translatable("lumaris.packs.none"), this.selected == null), b -> select(null))
			.tooltip(Tooltip.create(Component.translatable("lumaris.packs.none.tooltip")))
			.width(310)
			.build();
		none.active = usable;
		this.list.addBig(none);
		String filter = this.query.strip().toLowerCase(Locale.ROOT);
		boolean found = false;
		for (PackCatalog.Entry entry : this.packs) {
			if (!entry.displayName().toLowerCase(Locale.ROOT).contains(filter) && !entry.id().toLowerCase(Locale.ROOT).contains(filter)) {
				continue;
			}
			found = true;
			boolean isSelected = entry.id().equals(this.selected);
			MutableComponent name = Component.literal(entry.displayName());
			if (this.nameCounts.get(entry.displayName()) > 1) {
				name.append(Component.literal(" (" + entry.id() + ")").withStyle(ChatFormatting.GRAY));
			}
			if (entry.error() != null) {
				name = Component.translatable("lumaris.packs.broken", entry.displayName()).withStyle(ChatFormatting.RED);
			}
			Button button = new PackButton(entry, label(name, isSelected));
			button.setTooltip(Tooltip.create(tooltip(entry)));
			button.active = usable;
			this.list.addBig(button);
		}
		if (this.packs.isEmpty()) {
			this.list.addHeader(Component.translatable("lumaris.packs.empty").withStyle(ChatFormatting.GRAY));
		} else if (!found) {
			this.list.addHeader(Component.translatable("lumaris.packs.no_matches").withStyle(ChatFormatting.GRAY));
		}
		if (LumarisRenderer.lastError() != null) {
			this.list.addHeader(Component.literal(LumarisRenderer.lastError().lines().findFirst().orElse("")).withStyle(ChatFormatting.RED));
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
		text.append((entry.bundled() ? Component.translatable("lumaris.packs.bundled") : Component.literal(entry.location().getFileName().toString()))
			.withStyle(ChatFormatting.DARK_GRAY));
		if (entry.error() != null) {
			text.append("\n").append(Component.literal(entry.error().getMessage()).withStyle(ChatFormatting.RED));
		}
		return text;
	}

	private void select(@Nullable String id) {
		LumarisRenderer.selectPack(id);
		this.minecraft.gui.setScreen(backToList());
	}

	private record Icon(Identifier id, TextureResources texture) {}

	private Optional<Icon> loadIcon(PackCatalog.Entry entry) {
		try {
			PackSource source = PackSource.open(entry.location());
			if (!source.exists("icon.png")) {
				return Optional.empty();
			}
			byte[] bytes = source.readBinary("icon.png", 1 << 20);
			PngInfo info = PngInfo.fromBytes(bytes);
			if (info.width() != info.height() || info.width() > 256) {
				return Optional.empty();
			}
			Identifier id = Identifier.fromNamespaceAndPath("lumaris", "pack_icon/" + this.icons.size());
			try (NativeImage image = NativeImage.read(bytes)) {
				TextureResources texture = TextureResources.from2dImage(id::toString, image);
				try {
					this.minecraft.getTextureManager().registerProvider(id, new ExternalTextureProvider(texture));
				} catch (RuntimeException e) {
					texture.close();
					throw e;
				}
				return Optional.of(new Icon(id, texture));
			}
		} catch (PackError | IOException | RuntimeException e) {
			return Optional.empty();
		}
	}

	@Override
	public void removed() {
		for (Optional<Icon> value : this.icons.values()) {
			value.ifPresent(icon -> {
				this.minecraft.getTextureManager().release(icon.id());
				icon.texture().close();
			});
		}
		this.icons.clear();
		super.removed();
	}

	private final class PackButton extends Button {
		private final PackCatalog.Entry entry;

		PackButton(PackCatalog.Entry entry, Component label) {
			super(0, 0, 310, 20, label, b -> select(entry.id()), DEFAULT_NARRATION);
			this.entry = entry;
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics) {
			extractDefaultSprite(graphics);
			Optional<Icon> icon = icons.computeIfAbsent(this.entry.id(), id -> loadIcon(this.entry));
			if (icon.isPresent()) {
				graphics.blit(GuiPipeline.TEXTURED, icon.get().id(), getX() + 3, getY() + 2, 0, 0, 16, 16, 16, 16);
			}
			extractScrollingStringOverContents(graphics.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE),
				getMessage(), icon.isPresent() ? 22 : 2);
		}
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
		footer.addChild(Button.builder(Component.translatable("lumaris.packs.open_folder"), b -> Blaze3D.openPath(PackCatalog.packsDir()))
			.width(100)
			.build());
		PackCatalog.Entry entry = selectedEntry();
		PackDefinition pack = entry != null ? entry.definition() : null;
		Button options = footer.addChild(Button.builder(Component.translatable("lumaris.packs.options"),
			b -> this.minecraft.gui.setScreen(new PackOptionsScreen(backToList(), pack))).width(100).build());
		boolean settings = pack != null && (!pack.options().isEmpty() || pack.upscales());
		options.active = LumarisRenderer.isVulkan() && settings;
		if (pack != null && !settings) {
			options.setTooltip(Tooltip.create(Component.translatable("lumaris.packs.options.none")));
		}
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).width(100).build());
		this.layout.addToFooter(footer);
	}
}
