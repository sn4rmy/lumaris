package io.github.sn4rmy.lumaris;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.github.sn4rmy.lumaris.compat.distanthorizons.DhSupport;
import io.github.sn4rmy.lumaris.compat.sodium.SodiumSupport;
import io.github.sn4rmy.lumaris.compat.sodium.SodiumTerrain;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.perf.ProfilerOverlay;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.terrain.TerrainSupport;
import io.github.sn4rmy.lumaris.ui.PackListScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LumarisClient implements ClientModInitializer {
	public static final String MOD_ID = "lumaris";
	public static final Logger LOGGER = LoggerFactory.getLogger("Lumaris");

	@Override
	public void onInitializeClient() {
		PackParser.runtimeVersion = FabricLoader.getInstance().getModContainer(MOD_ID)
			.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		KeyMapping packsKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lumaris.packs", InputConstants.UNKNOWN.getValue(), category));
		KeyMapping reloadKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lumaris.reload", InputConstants.KEY_F6, category));
		KeyMapping profilerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lumaris.profiler", InputConstants.KEY_F7, category));
		KeyMapping resources = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.lumaris.resources", InputConstants.KEY_F8, category));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "profiler"), new ProfilerOverlay());
		initCompat();

		ClientLifecycleEvents.CLIENT_STARTED.register(client -> LumarisRenderer.onClientStarted());
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> LumarisRenderer.shutdown());
		CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
			if (!client) {
				// the integrated server, on its own thread; the client gets the same tags right after, on the render thread
				return;
			}
			EntityTags.tagsChanged();
			PlayerState.tagsChanged();
			if (BlockIds.tagsChanged() && Minecraft.getInstance().level != null) {
				Minecraft.getInstance().levelExtractor.allChanged();
			}
			var world = LumarisRenderer.voxels();
			if (world != null) {
				world.invalidate();
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			Notify.tick();
			LumarisRenderer.updateDimension();
			LumarisRenderer.updateRunningMarker();
			while (packsKey.consumeClick()) {
				client.gui.setScreen(new PackListScreen(null));
			}
			while (reloadKey.consumeClick()) {
				LumarisRenderer.reload();
			}
			while (resources.consumeClick()) {
				LumarisRenderer.openResources();
			}
			while (profilerKey.consumeClick()) {
				if (LumarisRenderer.isVulkan()) {
					GpuProfiler.toggle();
				}
			}
		});
	}

	private static void initCompat() {
		if (SodiumSupport.supported()) {
			SodiumTerrain.init();
		}
		DhSupport.init();
		SodiumSupport.problem().ifPresent(TerrainSupport::unavailable);
		// loads the class, so that the mixin plugin has checked the block id hooks before the first pack loads
		LOGGER.debug("[Lumaris] Block ids are written by {}", SectionBufferBuilder.class.getName());
		if (DynamicGpuData.CHUNK_SECTION_UBO_SIZE != TerrainSupport.SECTION_INFO_STRIDE) {
			TerrainSupport.unavailable("this version of Minecraft lays out its chunk data in a way this Lumaris does not know");
		}
		String problem = TerrainSupport.problem();
		if (problem != null) {
			LOGGER.warn("[Lumaris] {}: packs with terrain, translucent or shadow passes will not load", problem);
		}
	}
}
