package io.github.sn4rmy.lumaris.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
	/** Ticks the sky stays lit by a lightning bolt. */
	@Accessor("skyFlashTime")
	int lumaris$skyFlashTime();
}
