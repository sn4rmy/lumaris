package io.github.sn4rmy.refract;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.refract.mixin.GameRendererAccessor;
import io.github.sn4rmy.refract.pack.PackCatalog;
import io.github.sn4rmy.refract.pack.PackDefinition;
import io.github.sn4rmy.refract.pack.PackError;
import io.github.sn4rmy.refract.pack.PackParser;
import io.github.sn4rmy.refract.pack.PackSource;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import io.github.sn4rmy.refract.shader.ShaderCompiler;
import io.github.sn4rmy.refract.terrain.BlockIds;
import io.github.sn4rmy.refract.terrain.ExternalTerrain;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
import io.github.sn4rmy.refract.vk.FrameData;
import io.github.sn4rmy.refract.vk.PackRuntime;
import io.github.sn4rmy.refract.vk.VkBridge;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;

/** Owns the active pack and runs it once per frame. Render thread only. */
public final class RefractRenderer {

	private static @Nullable Boolean vulkan;
	private static @Nullable PackRuntime runtime;
	private static @Nullable String lastError;

	private static final FrameData frame = new FrameData();
	private static final Matrix4f capturedProjection = new Matrix4f();
	private static final Matrix4f drawnProjection = new Matrix4f();
	private static boolean projectionCaptured;
	private static long startNanos;
	private static long lastNanos;
	private static int frameIndex;
	private static boolean havePrevious;
	private static double cameraX;
	private static double cameraY;
	private static double cameraZ;
	/** Jitter (pixels) applied to the projection of the frame being rendered. */
	private static float jitterX;
	private static float jitterY;
	private static final int JITTER_SAMPLES = 8;

	private RefractRenderer() {
	}

	/** Called once the game window and GPU device exist. */
	public static void onClientStarted() {
		vulkan = VkBridge.device() != null;
		if (!vulkan) {
			Notify.warn("Refract is inactive", "Shader packs need the Vulkan renderer; the game is running on OpenGL.");
			return;
		}
		RefractClient.LOGGER.info("Vulkan backend detected, Refract is active");
		load(false);
	}

	/** True when the game runs on Vulkan, so packs can be used at all. */
	public static boolean isVulkan() {
		return Boolean.TRUE.equals(vulkan);
	}

	/** Selects a pack (null for none), saves the config and loads it. Used by the pack screen. */
	public static void selectPack(@Nullable String id) {
		RefractConfig config = RefractConfig.load();
		config.setPack(id);
		config.save();
		reload();
	}

	public static void reload() {
		if (!Boolean.TRUE.equals(vulkan)) {
			Notify.warn("Refract is inactive", "Shader packs need the Vulkan renderer.");
			return;
		}
		load(true);
	}

	/** True while a pack is loaded and the world is being rendered. */
	public static boolean isActive() {
		return runtime != null && Minecraft.getInstance().level != null;
	}

	/** Id of the loaded pack, or null when none is loaded (none selected, or disabled by an error). */
	public static @Nullable String activePackId() {
		PackRuntime active = runtime;
		return active == null ? null : active.pack().id();
	}

	/** Display name of the loaded pack, or null. */
	public static @Nullable String activePackName() {
		PackRuntime active = runtime;
		return active == null ? null : active.pack().name();
	}

	/** The error that disabled the last pack ("file:line: message"), or null if the last load succeeded. */
	public static @Nullable String lastError() {
		return lastError;
	}

	private static void fail(String packId, PackError error) {
		lastError = error.getMessage();
		Notify.packError(packId, error);
	}

	/** Remembers the world projection for the frame uniforms and returns the projection the world is drawn with. */
	public static Matrix4f captureProjection(Matrix4f projection) {
		capturedProjection.set(projection);
		drawnProjection.set(projection);
		projectionCaptured = true;
		jitterX = 0.0F;
		jitterY = 0.0F;
		PackRuntime active = runtime;
		RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		if (active == null || !active.jitter() || target.width <= 0 || target.height <= 0) {
			return projection;
		}
		int sample = frameIndex % JITTER_SAMPLES + 1;
		jitterX = halton(sample, 2) - 0.5F;
		jitterY = halton(sample, 3) - 0.5F;
		// a clip-space translation scaled by w shifts the image by a constant amount in NDC
		new Matrix4f().translation(jitterX * 2.0F / target.width, jitterY * 2.0F / target.height, 0.0F).mul(projection, drawnProjection);
		return new Matrix4f(drawnProjection);
	}

	private static float halton(int index, int base) {
		float result = 0.0F;
		float fraction = 1.0F;
		for (int i = index; i > 0; i /= base) {
			fraction /= base;
			result += fraction * (i % base);
		}
		return result;
	}

	private static void load(boolean userTriggered) {
		unload();
		lastError = null;
		RefractConfig config = RefractConfig.load();
		String id = config.pack();
		if (id == null) {
			if (userTriggered) {
				Notify.info("Refract", "No pack selected (set \"pack\" in config/refract.json).");
			}
			return;
		}
		VulkanDevice device = VkBridge.device();
		if (device == null) {
			return;
		}
		try {
			Path location = PackCatalog.find(id);
			PackSource source = PackSource.open(location);
			PackDefinition pack = PackParser.parse(source);
			ShaderCompiler compiler = new ShaderCompiler(source, pack, PackRuntime.terrainHeader());
			long start = System.nanoTime();
			runtime = new PackRuntime(device, pack, compiler, config.optionValues(pack), Minecraft.getInstance().gameRenderer.mainRenderTarget());
			startNanos = System.nanoTime();
			lastNanos = startNanos;
			frameIndex = 0;
			havePrevious = false;
			RefractClient.LOGGER.info("Loaded pack '{}' ({}) from {} in {} ms", id, pack.name(), location, (System.nanoTime() - start) / 1_000_000);
			installMeshData(pack.hasTerrain() ? pack.blockGroups() : List.of(), pack.hasTerrain() || pack.scheduled(PackDefinition.PassType.SHADOW) != null);
			if (!pack.unusedPasses().isEmpty()) {
				RefractClient.LOGGER.info("Pack '{}': skipping passes that do not reach the screen: {}", id,
					pack.unusedPasses().stream().map(PackDefinition.Pass::name).toList());
			}
			if (userTriggered) {
				Notify.info("Refract", "Loaded pack '" + pack.name() + "'");
			}
		} catch (PackError e) {
			fail(id, e);
		} catch (RuntimeException e) {
			fail(id, new PackError("unexpected error while loading: " + e, e));
		}
	}

	/** The game is closing: frees the pack's Vulkan objects while the device still exists. */
	public static void shutdown() {
		if (runtime != null) {
			PackRuntime old = runtime;
			runtime = null;
			old.destroy();
		}
		GpuProfiler.close();
	}

	private static void unload() {
		if (runtime != null) {
			PackRuntime old = runtime;
			runtime = null;
			old.destroy();
		}
		installMeshData(List.of(), false);
	}

	/**
	 * Block ids, and with another chunk renderer the extended vertex format, are baked into chunk meshes: a change means rebuilding
	 * them.
	 */
	private static void installMeshData(List<PackDefinition.BlockGroup> groups, boolean drawsTerrain) {
		boolean rebuild = BlockIds.install(groups);
		ExternalTerrain external = ExternalTerrain.active();
		if (external != null && external.requestExtendedMeshes(drawsTerrain)) {
			rebuild = true;
		}
		if (rebuild) {
			Minecraft.getInstance().levelExtractor.allChanged();
		}
	}

	/** Runs the active pack. Called after the world, hand and vanilla post effects, before the GUI. */
	public static void renderFrame() {
		try {
			renderActivePack();
		} finally {
			TerrainCapture.endFrame();
		}
	}

	private static void renderActivePack() {
		PackRuntime active = runtime;
		Minecraft mc = Minecraft.getInstance();
		if (active == null || mc.level == null) {
			return;
		}
		VulkanDevice device = VkBridge.device();
		if (device == null) {
			return;
		}
		RenderTarget scene = mc.gameRenderer.mainRenderTarget();
		if (scene.getColorTexture() == null || scene.getDepthTexture() == null) {
			return;
		}
		updateFrameData(mc);

		VulkanCommandEncoder encoder = VkBridge.encoder(device);
		VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
		try {
			active.record(cmd, scene, ((GameRendererAccessor) mc.gameRenderer).refract$hud3DTarget(), frame);
			VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		} catch (RuntimeException e) {
			// the command buffer is never submitted; its pool is reset by the game two frames later
			String id = active.pack().id();
			unload();
			fail(id, new PackError("error while rendering: " + e, e));
			return;
		}
		encoder.execute(cmd);
		frameIndex++;
	}

	private static float quantize(float angle, float step) {
		return step > 0.0F ? Math.round(angle / step) * step : angle;
	}

	/** Same rotation the sky renderer applies to the sun and moon quads (SkyRenderer.renderSunMoonAndStars). */
	private static Vector3f celestialDirection(float angle) {
		return new Matrix4f().rotateY((float) Math.toRadians(-90.0)).rotateX(angle).transformDirection(new Vector3f(0.0F, 1.0F, 0.0F)).normalize();
	}

	private static void updateFrameData(Minecraft mc) {
		LevelRenderState level = mc.gameRenderer.gameRenderState().levelRenderState;
		CameraRenderState camera = level.cameraRenderState;
		SkyRenderState sky = level.skyRenderState;

		if (havePrevious) {
			frame.prevView.set(frame.view);
			frame.prevProjection.set(frame.projection);
			frame.prevCameraPosition.set(frame.cameraPosition);
			frame.cameraMotion.set((float) (camera.pos.x - cameraX), (float) (camera.pos.y - cameraY), (float) (camera.pos.z - cameraZ), 0.0F);
			frame.jitter.set(jitterX, jitterY, frame.jitter.x, frame.jitter.y);
		}
		frame.view.set(camera.viewRotationMatrix);
		frame.projection.set(projectionCaptured ? capturedProjection : camera.projectionMatrix);
		frame.cameraPosition.set((float) camera.pos.x, (float) camera.pos.y, (float) camera.pos.z, 1.0F);
		frame.drawProjection.set(projectionCaptured ? drawnProjection : camera.projectionMatrix);
		frame.cameraX = camera.pos.x;
		frame.cameraY = camera.pos.y;
		frame.cameraZ = camera.pos.z;
		cameraX = camera.pos.x;
		cameraY = camera.pos.y;
		cameraZ = camera.pos.z;
		if (!havePrevious) {
			frame.prevView.set(frame.view);
			frame.prevProjection.set(frame.projection);
			frame.prevCameraPosition.set(frame.cameraPosition);
			frame.cameraMotion.set(0.0F);
			frame.jitter.set(jitterX, jitterY, jitterX, jitterY);
			havePrevious = true;
		}

		frame.sunDirection.set(celestialDirection(sky.sunAngle));
		frame.moonDirection.set(celestialDirection(sky.moonAngle));
		// shadows follow the light in steps: a map rendered from a slightly different direction every frame makes edges crawl
		PackRuntime active = runtime;
		float step = active != null ? active.shadowLightStep() : 0.0F;
		Vector3f sun = celestialDirection(quantize(sky.sunAngle, step));
		frame.shadowLightDirection.set(sun.y >= 0.0F ? sun : celestialDirection(quantize(sky.moonAngle, step)));

		long now = System.nanoTime();
		frame.time = (now - startNanos) / 1.0e9F;
		frame.deltaTime = (now - lastNanos) / 1.0e9F;
		lastNanos = now;
		frame.frameIndex = frameIndex;
		frame.rain = Math.clamp(1.0F - sky.rainBrightness, 0.0F, 1.0F);
		float t = Math.clamp((frame.sunDirection.y + 0.1F) / 0.2F, 0.0F, 1.0F);
		frame.dayFactor = t * t * (3.0F - 2.0F * t);
		frame.nearPlane = 0.05F;
		frame.farPlane = camera.depthFar;
	}
}
