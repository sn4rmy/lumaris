package io.github.sn4rmy.lumaris.compat.sodium;

import io.github.sn4rmy.lumaris.ui.PackListScreen;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Sodium replaces the game's video settings, where the pack button is: a Lumaris page in Sodium's settings opens the pack list instead.
 * Sodium finds it through the {@code sodium:config_api_user} entrypoint, so without Sodium this class is never loaded.
 */
public final class SodiumConfigPage implements ConfigEntryPoint {
	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		builder.registerOwnModOptions()
			.addPage(builder.createExternalPage()
				.setName(Component.translatable("lumaris.packs.title"))
				.setScreenConsumer(parent -> Minecraft.getInstance().gui.setScreen(new PackListScreen(parent))));
	}
}
