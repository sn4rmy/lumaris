package io.github.sn4rmy.refract;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RefractClient implements ClientModInitializer {
	public static final String MOD_ID = "refract";
	public static final Logger LOGGER = LoggerFactory.getLogger("Refract");

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		KeyMapping reloadKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.refract.reload", InputConstants.KEY_F6, category));

		ClientLifecycleEvents.CLIENT_STARTED.register(client -> RefractRenderer.onClientStarted());
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (reloadKey.consumeClick()) {
				RefractRenderer.reload();
			}
		});
	}
}
