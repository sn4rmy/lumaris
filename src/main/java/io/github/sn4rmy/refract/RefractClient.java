package io.github.sn4rmy.refract;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RefractClient implements ClientModInitializer {
	public static final String MOD_ID = "refract";
	public static final Logger LOGGER = LoggerFactory.getLogger("Refract");

	@Override
	public void onInitializeClient() {
		LOGGER.info("Refract initialized");
	}
}
