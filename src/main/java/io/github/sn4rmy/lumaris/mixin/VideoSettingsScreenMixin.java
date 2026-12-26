package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.LumarisConfig;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.ui.PackLabels;
import io.github.sn4rmy.lumaris.ui.PackListScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A "Shader Packs" button at the top of the video settings. */
@Mixin(VideoSettingsScreen.class)
abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
	@Unique
	private @Nullable Button lumaris$packs;

	private VideoSettingsScreenMixin(Screen lastScreen, Options options, Component title) {
		super(lastScreen, options, title);
	}

	@Inject(method = "addOptions", at = @At("HEAD"))
	private void lumaris$addPackButton(CallbackInfo ci) {
		if (this.list == null) {
			return;
		}
		Button button = Button.builder(lumaris$label(), b -> this.minecraft.gui.setScreen(new PackListScreen(this))).build();
		if (!LumarisRenderer.isVulkan()) {
			button.active = false;
			button.setTooltip(Tooltip.create(PackListScreen.noVulkan().withStyle(ChatFormatting.RED)));
		}
		this.list.addHeader(Component.translatable("lumaris.video.header").withStyle(ChatFormatting.UNDERLINE, ChatFormatting.BOLD));
		this.list.addBig(button);
		this.lumaris$packs = button;
	}

	/** Also on the way back from the pack list, where the player may have chosen another pack. */
	@Inject(method = "repositionElements", at = @At("TAIL"))
	private void lumaris$refreshPackButton(CallbackInfo ci) {
		if (this.lumaris$packs != null) {
			this.lumaris$packs.setMessage(lumaris$label());
		}
	}

	@Unique
	private static Component lumaris$label() {
		String pack = LumarisConfig.load().pack();
		PackDefinition loaded = LumarisRenderer.activePack();
		return Component.translatable("lumaris.video.button", pack == null ? Component.translatable("lumaris.packs.none")
			: loaded != null ? Component.literal(PackLabels.name(loaded)) : Component.translatable("lumaris.packs.broken", pack));
	}
}
