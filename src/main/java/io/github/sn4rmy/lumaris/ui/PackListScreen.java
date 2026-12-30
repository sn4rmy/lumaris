package io.github.sn4rmy.lumaris.ui;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.LumarisConfig;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.LoadedPack;
import io.github.sn4rmy.lumaris.pack.PackCatalog;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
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

/**
 * Shader pack selection: one button per pack in shaderpacks/ and in the mod's jar, plus "none". Opened from the video settings or with a key.
 * Follows changes in the folder and takes packs that are dropped into the window, like the game's own screen for resource packs.
 */
public final class PackListScreen extends OptionsSubScreen {
	/** Ticks without a change before the folder is read again: copying a pack makes many. */
	private static final int QUIET_TICKS = 20;
	/** At the right of packs made for OptiFine and Iris. */
	private static final String OLD_MARK = "Iris";

	private List<PackCatalog.Entry> packs = List.of();
	/** The packs' own texts by pack id; old packs have none for the list. */
	private final Map<String, Map<String, String>> labels = new HashMap<>();
	private final @Nullable String selected = LumarisConfig.load().pack();
	private final Map<String, Integer> nameCounts = new HashMap<>();
	private final Map<String, Optional<Icon>> icons = new HashMap<>();
	private String query = "";
	private @Nullable EditBox search;
	private @Nullable FolderWatcher watcher;
	private int ticksToScan;

	public PackListScreen(@Nullable Screen lastScreen) {
		super(lastScreen, Minecraft.getInstance().options, Component.translatable("lumaris.packs.title"));
		scan();
	}

	private void scan() {
		this.packs = PackCatalog.scan();
		this.labels.clear();
		this.nameCounts.clear();
		for (PackCatalog.Entry pack : this.packs) {
			if (pack.definition() != null) {
				this.labels.put(pack.id(), PackLabels.read(pack.id()));
			}
			this.nameCounts.merge(name(pack), 1, Integer::sum);
		}
	}

	@Override
	public void added() {
		super.added();
		this.watcher = FolderWatcher.open(PackCatalog.packsDir());
	}

	@Override
	public void tick() {
		super.tick();
		if (this.watcher != null && this.watcher.poll()) {
			this.ticksToScan = QUIET_TICKS;
		}
		if (this.ticksToScan > 0 && --this.ticksToScan == 0) {
			boolean searching = this.search != null && this.search.isFocused();
			double scrolled = this.list != null ? this.list.scrollAmount() : 0;
			scan();
			closeIcons();
			this.layout.removeChildren();
			rebuildWidgets();
			if (this.list != null) {
				this.list.setScrollAmount(scrolled);
			}
			if (searching && this.search != null) {
				setFocused(this.search);
			}
		}
	}

	@Override
	public void onFilesDrop(List<Path> files) {
		Map<Boolean, List<Path>> dropped = files.stream().collect(Collectors.partitioningBy(PackCatalog::isPack));
		List<Path> accepted = dropped.get(true);
		List<Path> others = dropped.get(false);
		Runnable back = () -> this.minecraft.gui.setScreen(backToList());
		Runnable refuseOthers = others.isEmpty() ? back : () -> this.minecraft.gui.setScreen(new AlertScreen(back,
			Component.translatable("pack.dropRejected.title"), Component.translatable("pack.dropRejected.message", names(others))) {
			@Override
			public void onClose() {
				back.run();
			}
		});
		if (accepted.isEmpty()) {
			refuseOthers.run();
			return;
		}
		this.minecraft.gui.setScreen(new ConfirmScreen(yes -> {
			if (!yes) {
				back.run();
				return;
			}
			Map<Boolean, List<Path>> there = accepted.stream().collect(Collectors.partitioningBy(PackCatalog::isInstalled));
			List<Path> failed = there.get(false).stream().filter(pack -> !PackCatalog.install(pack)).toList();
			if (!failed.isEmpty()) {
				SystemToast.onPackCopyFailure(this.minecraft, names(failed));
			} else if (!there.get(true).isEmpty()) {
				SystemToast.addOrUpdate(this.minecraft.gui.toastManager(), SystemToast.SystemToastId.PACK_COPY_FAILURE,
					Component.translatable("pack.copyFailure"), Component.translatable("lumaris.packs.drop_exists", names(there.get(true))));
			}
			refuseOthers.run();
		}, Component.translatable("lumaris.packs.drop_confirm"), Component.literal(names(accepted))));
	}

	private static String names(List<Path> files) {
		return files.stream().map(file -> file.getFileName() != null ? file.getFileName().toString() : file.toString()).collect(Collectors.joining(", "));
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
				return name(entry);
			}
		}
		return id;
	}

	private String name(PackCatalog.Entry entry) {
		return entry.definition() != null ? PackLabels.name(entry.definition(), this.labels.get(entry.id())) : entry.id();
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
			String title = name(entry);
			if (!title.toLowerCase(Locale.ROOT).contains(filter) && !entry.id().toLowerCase(Locale.ROOT).contains(filter)) {
				continue;
			}
			found = true;
			boolean isSelected = entry.id().equals(this.selected);
			MutableComponent name = Component.literal(title);
			if (this.nameCounts.get(title) > 1) {
				name.append(Component.literal(" (" + entry.id() + ")").withStyle(ChatFormatting.GRAY));
			}
			if (entry.error() != null) {
				name = Component.translatable("lumaris.packs.broken", title).withStyle(ChatFormatting.RED);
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

	private Component tooltip(PackCatalog.Entry entry) {
		MutableComponent text = Component.empty();
		PackDefinition pack = entry.definition();
		String description = pack != null ? this.labels.get(entry.id()).getOrDefault("pack.description", pack.description()) : "";
		if (!description.isBlank()) {
			text.append(Component.literal(description)).append("\n");
		}
		text.append((entry.bundled() ? Component.translatable("lumaris.packs.bundled") : Component.literal(entry.location().getFileName().toString()))
			.withStyle(ChatFormatting.DARK_GRAY));
		if (entry.old()) {
			text.append("\n").append(Component.translatable("lumaris.packs.old").withStyle(ChatFormatting.DARK_GRAY));
		}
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
		closeIcons();
		if (this.watcher != null) {
			this.watcher.close();
			this.watcher = null;
		}
		super.removed();
	}

	private void closeIcons() {
		for (Optional<Icon> value : this.icons.values()) {
			value.ifPresent(icon -> {
				this.minecraft.getTextureManager().release(icon.id());
				icon.texture().close();
			});
		}
		this.icons.clear();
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
			int margin = icon.isPresent() ? 22 : 2;
			if (this.entry.old()) {
				int width = PackListScreen.this.font.width(OLD_MARK);
				graphics.text(PackListScreen.this.font, OLD_MARK, getRight() - 5 - width, getY() + 6, 0xFF909090);
				margin = Math.max(margin, width + 8);
			}
			extractScrollingStringOverContents(graphics.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE), getMessage(), margin);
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

	/** The settings of the chosen pack, null if there is none or it cannot be read. */
	private @Nullable PackDefinition selectedPack() {
		PackCatalog.Entry entry = selectedEntry();
		if (entry == null || entry.error() != null || !entry.old()) {
			return entry != null ? entry.definition() : null;
		}
		try {
			return LoadedPack.describe(PackSource.open(entry.location()));
		} catch (PackError | RuntimeException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot read the settings of {}: {}", entry.id(), e.getMessage());
			return null;
		}
	}

	@Override
	protected void addFooter() {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(Component.translatable("lumaris.packs.open_folder"), b -> Blaze3D.openPath(PackCatalog.packsDir()))
			.tooltip(Tooltip.create(Component.translatable("pack.dropInfo")))
			.width(100)
			.build());
		PackDefinition pack = selectedPack();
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
