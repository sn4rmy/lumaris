package io.github.sn4rmy.lumaris;

import io.github.sn4rmy.lumaris.pack.PackError;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/** Messages for the player: chat inside a world, a toast otherwise. Always logged too. */
public final class Notify {
	private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(8000L);

	private Notify() {
	}

	public static void packError(String packId, PackError error) {
		LumarisClient.LOGGER.error("[Lumaris] Pack '{}' disabled: {}", packId, error.getMessage(), error.getCause());
		String where = error.file() == null ? "" : error.line() > 0 ? error.file() + ":" + error.line() + ": " : error.file() + ": ";
		String firstLine = error.detail().lines().findFirst().orElse(error.detail());
		show(Component.literal("Lumaris: pack '" + packId + "' disabled"), Component.literal(where + firstLine), true);
	}

	public static void info(String title, String message) {
		LumarisClient.LOGGER.info("[Lumaris] {}: {}", title, message);
		show(Component.literal(title), Component.literal(message), false);
	}

	public static void warn(String title, String message) {
		LumarisClient.LOGGER.warn("[Lumaris] {}: {}", title, message);
		show(Component.literal(title), Component.literal(message), true);
	}

	private static void show(Component title, Component message, boolean error) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			mc.gui.hud.getChat().addClientSystemMessage(
				Component.empty()
					.append(title.copy().withStyle(error ? ChatFormatting.RED : ChatFormatting.GREEN))
					.append(Component.literal("\n"))
					.append(message.copy().withStyle(ChatFormatting.GRAY))
			);
		} else {
			SystemToast.addOrUpdate(mc.gui.toastManager(), TOAST, title, message);
		}
	}
}
