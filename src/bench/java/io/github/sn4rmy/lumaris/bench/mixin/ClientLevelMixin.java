package io.github.sn4rmy.lumaris.bench.mixin;

import io.github.sn4rmy.lumaris.bench.Still;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** The server sends its time every second, also while the client stands still for a screenshot. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@ModifyVariable(method = "setTimeFromServer", at = @At("HEAD"), argsOnly = true)
	private long lumaris$stillTime(long gameTime) {
		return Still.active() ? Still.GAME_TIME : gameTime;
	}
}
