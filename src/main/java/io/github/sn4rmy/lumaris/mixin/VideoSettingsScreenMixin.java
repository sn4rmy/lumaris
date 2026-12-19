package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.LumarisConfig;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.ui.PackListScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A "Shader Packs" button at the top of the video settings. */
@Mixin(VideoSettingsScreen.class)
abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
	private VideoSettingsScreenMixin(Screen lastScreen, Options options, Component title) {
		super(lastScreen, options, title);
	}

	@Inject(method = "addOptions", at = @At("HEAD"))
	private void lumaris$addPackButton(CallbackInfo ci) {
		if (this.list == null) {
			return;
		}
		String pack = LumarisConfig.load().pack();
		String loaded = LumarisRenderer.activePackName();
		Component current = pack == null ? Component.translatable("lumaris.packs.none")
			: loaded != null ? Component.literal(loaded) : Component.translatable("lumaris.packs.broken", pack);
		Button button = Button.builder(Component.translatable("lumaris.video.button", current), b -> this.minecraft.gui.setScreen(new PackListScreen(this)))
			.build();
		if (!LumarisRenderer.isVulkan()) {
			button.active = false;
			button.setTooltip(Tooltip.create(PackListScreen.noVulkan().withStyle(ChatFormatting.RED)));
		}
		this.list.addHeader(Component.translatable("lumaris.video.header").withStyle(ChatFormatting.UNDERLINE, ChatFormatting.BOLD));
		this.list.addBig(button);
	}
}
