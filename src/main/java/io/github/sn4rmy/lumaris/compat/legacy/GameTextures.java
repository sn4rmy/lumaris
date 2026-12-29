package io.github.sn4rmy.lumaris.compat.legacy;

import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Textures of the game and of resource packs that an old pack asks for: {@code minecraft:textures/environment/clouds.png}. */
final class GameTextures {
	private static final int MAX_BYTES = 64 << 20;

	private GameTextures() {
	}

	/** Null if there is no such texture, or no game around. */
	static byte @Nullable [] read(String name) {
		Minecraft minecraft = Minecraft.getInstance();
		Identifier id = Identifier.tryParse(name);
		if (minecraft == null || id == null) {
			return null;
		}
		var resource = minecraft.getResourceManager().getResource(id);
		if (resource.isEmpty()) {
			return null;
		}
		try (var in = resource.get().open()) {
			return in.readNBytes(MAX_BYTES);
		} catch (IOException e) {
			return null;
		}
	}
}
