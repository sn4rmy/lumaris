package io.github.sn4rmy.refract;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.sn4rmy.refract.compat.sodium.SodiumSupport;
import io.github.sn4rmy.refract.compat.sodium.SodiumTerrain;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import io.github.sn4rmy.refract.perf.ProfilerOverlay;
import io.github.sn4rmy.refract.terrain.BlockIds;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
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
		KeyMapping profilerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.refract.profiler", InputConstants.KEY_F7, category));
		KeyMapping resources = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.refract.resources", InputConstants.KEY_F8, category));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "profiler"), new ProfilerOverlay());
		initCompat();

		ClientLifecycleEvents.CLIENT_STARTED.register(client -> RefractRenderer.onClientStarted());
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> RefractRenderer.shutdown());
		CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
			BlockIds.tagsChanged();
			var world = RefractRenderer.voxels();
			if (world != null) {
				world.invalidate();
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			RefractRenderer.updateDimension();
			RefractRenderer.updateRunningMarker();
			while (reloadKey.consumeClick()) {
				RefractRenderer.reload();
			}
			while (resources.consumeClick()) {
				RefractRenderer.openResources();
			}
			while (profilerKey.consumeClick()) {
				if (RefractRenderer.isVulkan()) {
					GpuProfiler.toggle();
				}
			}
		});
	}

	private static void initCompat() {
		if (SodiumSupport.supported()) {
			SodiumTerrain.init();
		} else if (SodiumSupport.installedVersion().isPresent()) {
			LOGGER.warn("Sodium {} is not a version Refract supports ({}): terrain and shadow passes stay empty",
				SodiumSupport.installedVersion().get(), SodiumSupport.supportedVersions());
		}
	}
}
