package io.github.sn4rmy.lumaris;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import io.github.sn4rmy.lumaris.entity.EntityMotion;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.game.BlockOutlines;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.mixin.GameRendererAccessor;
import io.github.sn4rmy.lumaris.mixin.LevelRendererAccessor;
import io.github.sn4rmy.lumaris.pack.LoadedPack;
import io.github.sn4rmy.lumaris.pack.PackCatalog;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.ResourceView;
import io.github.sn4rmy.lumaris.ui.ResourceScreen;
import io.github.sn4rmy.lumaris.pack.PackSource;
import io.github.sn4rmy.lumaris.particle.NewParticles;
import io.github.sn4rmy.lumaris.particle.ParticleIds;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shadow.ShadowEntities;
import io.github.sn4rmy.lumaris.shadow.ShadowSections;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.terrain.ExternalTerrain;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import io.github.sn4rmy.lumaris.terrain.TerrainCapture;
import io.github.sn4rmy.lumaris.terrain.TerrainSupport;
import io.github.sn4rmy.lumaris.terrain.UnseenSections;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.Fsr;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import io.github.sn4rmy.lumaris.vk.MaterialMaps;
import io.github.sn4rmy.lumaris.vk.PackRuntime;
import io.github.sn4rmy.lumaris.vk.RayScene;
import io.github.sn4rmy.lumaris.vk.Pipelines;
import io.github.sn4rmy.lumaris.vk.WorldVoxels;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.WindowRenderState;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;

/** Owns the active pack and runs it once per frame. Render thread only. */
public final class LumarisRenderer {

	private static @Nullable Boolean vulkan;
	private static @Nullable PackRuntime runtime;
	private static @Nullable String lastError;
	/** The pack named by the running-pack marker on disk (LumarisConfig.writeRunning), or null when there is none. */
	private static @Nullable String markedRunning;
	/** The pack that was running when the last session ended without cleaning up: a second time in a row turns it off. */
	private static @Nullable String crashedPack;

	private static final FrameData frame = new FrameData();
	private static final float NEAR_PLANE = 0.05F;
	private static final Matrix4f capturedProjection = new Matrix4f();
	/** Of {@link #capturedProjection}. */
	private static float farPlane;
	/** How far the land beyond the chunks reaches, 0 while the pack does not draw it. */
	private static float farDistance;
	private static final Matrix4f drawnProjection = new Matrix4f();
	private static final Projection handProjection = new Projection();
	/** The player's choice the loaded pack was read with. */
	private static Upscaling upscaling = Upscaling.OFF;
	private static @Nullable Upscaler upscaler;
	private static long startNanos;
	private static long lastNanos;
	private static int frameIndex;
	private static boolean havePrevious;
	/** The world the last frame showed. */
	private static WeakReference<ClientLevel> lastLevel = new WeakReference<>(null);
	/** Blocks the camera can move within a frame before it counts as a teleport: far more than anything flies, even at a few FPS. */
	private static final double TELEPORT_DISTANCE = 48.0;
	/** Seconds a frame can last for shaders: a loading screen or a stall should not make adaptation and simulations jump. */
	private static final float MAX_DELTA_TIME = 0.25F;
	/** {@code frame.time} starts over after this many seconds, before a float gets too coarse for smooth animation. */
	private static final double TIME_PERIOD = 3600.0;
	private static double cameraX;
	private static double cameraY;
	private static double cameraZ;
	/** Jitter (pixels) applied to the projection of the frame being rendered. */
	private static float jitterX;
	private static float jitterY;
	private static final int JITTER_SAMPLES = 8;
	/** The jitter as a transformation of clip space. */
	private static final Matrix4f jitter = new Matrix4f();
	private static final Takes PLAYER_SKINS = new Takes(false, true, false);
	/** This frame's Lumaris work has begun (frame uniforms written), in the world slot or, without one, in the post slot. */
	private static boolean frameStarted;
	/** {@link #frame} describes the frame being rendered. */
	private static boolean frameDataReady;
	/** The world slot ran: the game's main pass draws onto transparent colour and keeps the pack's depth. */
	private static boolean overlay;
	private static boolean terrainDrawn;
	/** The translucent pass draws this frame's translucent terrain: the game skips its own. */
	private static boolean translucentTerrainTaken;
	private static boolean wholeFrame;
	/** {@link #worldMode()} as it was when the game began drawing the level, or null outside of that. */
	private static @Nullable Boolean levelWorldMode;
	/** Set while Lumaris asks the game whether it would draw the sky, past its own world-mode answer. */
	private static boolean queryingSky;

	private LumarisRenderer() {
	}

	/** Called once the game window and GPU device exist. */
	public static void onClientStarted() {
		vulkan = VkBridge.device() != null;
		if (!vulkan) {
			Notify.warn("Lumaris is inactive", "Shader packs need the Vulkan renderer; the game is running on OpenGL.");
			return;
		}
		LumarisClient.LOGGER.info("[Lumaris] Vulkan backend detected, Lumaris is active");
		String notice = turnOffCrashedPack();
		load(false);
		if (notice != null) {
			lastError = notice;
		}
	}

	/**
	 * Looks at how the last session ended. If the game stopped without cleaning up while the selected pack was loading or drawing a world,
	 * the pack may be the cause (a driver crash, a GPU hang) and take it down again in the next world; but a crash of another mod and a game
	 * closed in the task manager look the same. So once is only noted, and twice in a row with the same pack deselects it. Returns the
	 * message for the pack screen, or null.
	 */
	private static @Nullable String turnOffCrashedPack() {
		LumarisConfig.Running crashed = LumarisConfig.readRunning();
		if (crashed == null) {
			return null;
		}
		LumarisConfig.writeRunning(null);
		LumarisConfig config = LumarisConfig.load();
		String id = crashed.pack();
		if (!id.equals(config.pack())) {
			return null;
		}
		if (!crashed.again()) {
			crashedPack = id;
			LumarisClient.LOGGER.warn("[Lumaris] The game closed unexpectedly while pack '{}' was running. If that happens again, the pack will be turned off.", id);
			return null;
		}
		config.setPack(null);
		config.save();
		Notify.warn("Lumaris: pack '" + id + "' turned off", "The game closed unexpectedly twice in a row while it was running. Select it again if it was not the cause.");
		return "Pack '" + id + "' was turned off: the game closed unexpectedly twice in a row while it was running.";
	}

	/** Keeps the running-pack marker on disk while a pack is loaded and draws a world. Called every tick; a crash stops the ticks. */
	public static void updateRunningMarker() {
		PackRuntime active = runtime;
		markRunning(active != null && Minecraft.getInstance().level != null ? active.pack().id() : null);
	}

	private static @Nullable String dimensionId() {
		ClientLevel level = Minecraft.getInstance().level;
		return level != null ? level.dimension().identifier().toString() : null;
	}

	/** Called every tick: the pack has other passes or shaders for the dimension the player has just entered, so it is loaded for it. */
	public static void updateDimension() {
		PackRuntime active = runtime;
		if (active == null) {
			return;
		}
		if (Minecraft.getInstance().level == null) {
			active.leaveWorld();
			NewParticles.clear();
			return;
		}
		if (active.surroundingsChanged()) {
			load(false);
			return;
		}
		if (active.pack().dimensions().isEmpty()) {
			return;
		}
		String group = PackDefinition.dimensionGroup(active.pack().dimensions(), dimensionId());
		if (!group.equals(active.pack().dimension())) {
			LumarisClient.LOGGER.info("[Lumaris] Pack '{}': dimension group '{}', was '{}'", active.pack().id(), group, active.pack().dimension());
			load(false);
		}
	}

	private static void markRunning(@Nullable String id) {
		if (!Objects.equals(id, markedRunning)) {
			LumarisConfig.writeRunning(id == null ? null : new LumarisConfig.Running(id, id.equals(crashedPack)));
			markedRunning = id;
		}
	}

	/** True when the game runs on Vulkan, so packs can be used at all. */
	public static boolean isVulkan() {
		return Boolean.TRUE.equals(vulkan);
	}

	/** Selects a pack (null for none), saves the config and loads it. Used by the pack screen. */
	public static void selectPack(@Nullable String id) {
		LumarisConfig config = LumarisConfig.load();
		config.setPack(id);
		config.save();
		reload();
	}

	/** How the level is drawn in this frame: smaller only while a pack runs that enlarges it. */
	public static Upscaling upscaling() {
		return isActive() && runtime.pack().upscales() ? upscaling : Upscaling.OFF;
	}

	/** Ids of the optional GPU features that packs can use here, and which maps the resource packs have (docs/FORMAT.md §6.5). */
	public static List<String> features() {
		VulkanDevice device = VkBridge.device();
		List<String> features = new ArrayList<>();
		if (device != null) {
			GpuFeatures.enabled(device).forEach(feature -> features.add(feature.id()));
			if (canFsr()) {
				features.add(Fsr.FEATURE);
			}
			features.addAll(MaterialMaps.features());
			if (PackRuntime.farFeature()) {
				features.add(PackDefinition.FAR_TERRAIN);
			}
		}
		return features;
	}

	/** The GPU can run FSR. */
	public static boolean canFsr() {
		VulkanDevice device = VkBridge.device();
		return device != null && Fsr.supported(device);
	}

	/** The player's choice, null for no upscaling. Where the GPU cannot run FSR the plain stretch takes its place. */
	public static @Nullable Upscaler chosenUpscaler(LumarisConfig config) {
		return config.upscaling() == Upscaling.OFF ? null : canFsr() ? config.upscaler() : Upscaler.SIMPLE;
	}

	/** The player changed settings of the pack or the upscaling, and they are saved. */
	public static void applyOptions(PackDefinition pack, List<Object> values) {
		PackRuntime active = runtime;
		LumarisConfig config = LumarisConfig.load();
		// between modes only sizes change; another upscaler, or none, is a different set of passes
		if (chosenUpscaler(config) == upscaler && active != null && active.pack().id().equals(pack.id()) && active.pack().options().equals(pack.options())
			&& active.applyDynamicOptions(values)) {
			upscaling = config.upscaling();
			LumarisClient.LOGGER.info("[Lumaris] Updated dynamic options for '{}' in place", pack.id());
			return;
		}
		reload();
	}

	public static void reload() {
		if (!Boolean.TRUE.equals(vulkan)) {
			Notify.warn("Lumaris is inactive", "Shader packs need the Vulkan renderer.");
			return;
		}
		load(true);
	}

	/** True while a pack is loaded and the world is being rendered. */
	public static boolean isActive() {
		return runtime != null && Minecraft.getInstance().level != null;
	}

	/** The ray tracing scene of the active pack, null without one. */
	public static RayScene.@Nullable Stats rayStats() {
		PackRuntime active = runtime;
		return active != null ? active.rayStats() : null;
	}

	public static @Nullable WorldVoxels voxels() {
		PackRuntime active = runtime;
		return active != null ? active.voxels() : null;
	}

	/** A pack in world mode is loaded and a world is rendered: the pack draws the opaque world itself (docs/FORMAT.md §4.3). */
	public static boolean worldMode() {
		PackRuntime active = runtime;
		return active != null && active.worldMode() && Minecraft.getInstance().level != null;
	}

	/** The game is about to draw the level (GameRenderer.renderLevel). */
	public static void beginLevel() {
		BlockOutlines.clear();
		levelWorldMode = worldMode();
	}

	/**
	 * World mode turns the game's improved transparency off. The game asks several times per frame and builds its frame graph on the first
	 * answers, so the answer stays the same until the level is drawn, also when the pack fails and is unloaded in between.
	 */
	public static boolean disablesImprovedTransparency() {
		return levelWorldMode != null ? levelWorldMode : worldMode();
	}

	/** The world slot ran this frame: the game's main pass loads the pack's depth and clears colour to transparent. */
	public static boolean overlayThisFrame() {
		return overlay;
	}

	/** The game must not draw its sky into its own image (world mode); Lumaris still asks for the real answer. */
	public static boolean hidesGameSky() {
		return !queryingSky && worldMode();
	}

	/** The loaded pack draws the first-person hand itself (a hand program, world mode). */
	public static boolean drawsHand() {
		PackRuntime active = runtime;
		return active != null && active.drawsHand() && active.worldMode();
	}

	/** The pack's terrain pass drew this frame's opaque terrain: the game skips its own. */
	public static boolean packDrewTerrain() {
		return terrainDrawn;
	}

	/** The game's draws of this category go to the pack this frame (world mode): record them instead of drawing. */
	public static boolean drawsGame(GameCategory category) {
		return overlay && GameCapture.takes(category);
	}

	/** The pack draws the outline of the block the player aims at: the game does not even submit it. */
	public static boolean takesOutline() {
		return worldMode() && GameCapture.takes(GameCategory.OUTLINE);
	}

	/** The pack's translucent pass draws this frame's translucent terrain: the game skips its own. */
	public static boolean packTakesTranslucentTerrain() {
		return translucentTerrainTaken;
	}

	/** The game draws a whole frame, so {@link #renderFrame} follows the level; panorama screenshots draw only the level. */
	public static void beginFrame() {
		wholeFrame = true;
	}

	/** The pack draws translucent terrain after the level is done: the game's work on chunks waits for it (TerrainCapture.defer). */
	public static boolean defersChunkWork() {
		return translucentTerrainTaken && wholeFrame;
	}

	/** What the pack's hand programs take from the first-person hand (for entity ids while it is submitted). */
	public static Takes handTakes() {
		PackRuntime active = runtime;
		return active != null ? active.handTakes() : Takes.NONE;
	}

	/** The loaded pack turns off this game element (docs/FORMAT.md, hide). */
	public static boolean hides(String element) {
		PackRuntime active = runtime;
		return active != null && active.pack().hide().contains(element);
	}

	/** The light of the first-person hand, for the game too: with the loaded pack's hand_light at least that of the blocks it holds. */
	public static int handLight(int lightCoords, ItemStack mainHand, ItemStack offHand) {
		PackRuntime active = runtime;
		if (active == null || !active.pack().handLight()) {
			return lightCoords;
		}
		int held = Math.max(WorldFrame.heldLight(mainHand), WorldFrame.heldLight(offHand));
		return LightCoordsUtil.withBlock(lightCoords, Math.max(LightCoordsUtil.block(lightCoords), held));
	}

	/** Id of the loaded pack, or null when none is loaded (none selected, or disabled by an error). */
	public static @Nullable String activePackId() {
		PackRuntime active = runtime;
		return active == null ? null : active.pack().id();
	}

	/** False while a pack asks for chunk meshes whose shade holds only ambient occlusion (directional_shade). Read by mesh workers. */
	private static volatile boolean directionalShade = true;

	public static boolean shadesFacesByDirection() {
		return directionalShade;
	}

	/** Chunks behind the game's fog may be left out: without a pack that draws the terrain, or if it says so (fog_culling). */
	public static boolean fogHidesTerrain() {
		PackRuntime active = runtime;
		return active == null || !active.worldMode() || active.pack().fogCulling();
	}

	/** The loaded pack's sun_tilt in radians, 0 without one. */
	public static float sunTilt() {
		PackRuntime active = runtime;
		return active == null ? 0.0F : active.sunTilt();
	}

	/** The loaded pack, or null. */
	public static @Nullable PackDefinition activePack() {
		PackRuntime active = runtime;
		return active == null ? null : active.pack();
	}

	/** The error that disabled the last pack ("file:line: message"), or null if the last load succeeded. */
	public static @Nullable String lastError() {
		return lastError;
	}

	private static void fail(String packId, PackError error) {
		view = ResourceView.OFF;
		lastError = error.getMessage();
		Notify.packError(packId, error);
	}

	/** Remembers the world projection for the frame uniforms and returns the projection the world is drawn with. */
	public static Matrix4f captureProjection(Matrix4f projection) {
		farPlane = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState.depthFar;
		farDistance = 0.0F;
		if (runtime != null && runtime.drawsFar()) {
			farDistance = FarTerrain.active().distance();
			if (!runtime.pack().farApart()) {
				projection = reachingTo(projection, Math.max(farPlane, farDistance * 1.5F + 512.0F));
			}
		}
		capturedProjection.set(projection);
		drawnProjection.set(projection);
		jitterX = 0.0F;
		jitterY = 0.0F;
		jitter.identity();
		PackRuntime active = runtime;
		RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		if (active == null || !active.jitter() || target.width <= 0 || target.height <= 0) {
			return projection;
		}
		int samples = active.fsr() ? Fsr.jitterPhases(target.width, RenderScale.display(Minecraft.getInstance().gameRenderer).width) : JITTER_SAMPLES;
		int sample = frameIndex % samples + 1;
		jitterX = halton(sample, 2) - 0.5F;
		jitterY = halton(sample, 3) - 0.5F;
		// a clip-space translation scaled by w shifts the image by a constant amount in NDC
		jitter.translation(jitterX * 2.0F / target.width, jitterY * 2.0F / target.height, 0.0F).mul(projection, drawnProjection);
		return new Matrix4f(drawnProjection);
	}

	/** The projection to draw the first-person hand with instead of the game's, or null. FSR takes every pixel for jittered. */
	public static @Nullable Matrix4f handProjection(Projection projection) {
		PackRuntime active = runtime;
		return active != null && active.fsr() ? jitter.mul(projection.getMatrix(new Matrix4f()), new Matrix4f()) : null;
	}

	/**
	 * The projection with its far plane further away. The game's depth is reversed (0 is the far plane) and in floats, which are finest near 0: near
	 * things keep their precision. Works in clip space, after whatever the view bobbing has added.
	 */
	private static Matrix4f reachingTo(Matrix4f projection, float to) {
		float scale = to / (to - NEAR_PLANE) / (farPlane / (farPlane - NEAR_PLANE));
		float lean = scale * NEAR_PLANE / (farPlane - NEAR_PLANE) - NEAR_PLANE / (to - NEAR_PLANE);
		farPlane = to;
		return new Matrix4f().m22(scale).m32(lean).mul(projection);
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

	private static ResourceView view = ResourceView.OFF;
	private static @Nullable String viewPack;

	public static void openResources() {
		if (isActive()) {
			Minecraft.getInstance().gui.setScreen(new ResourceScreen(runtime.pack(), view));
		}
	}

	public static void preview(ResourceView selection) {
		if (runtime != null && !view.equals(selection)) {
			view = selection;
			viewPack = runtime.pack().id();
			load(false);
		}
	}

	private static void load(boolean userTriggered) {
		// block ids and the mesh format stay until the new pack is known: if they are the same, chunks are not rebuilt
		destroyRuntime();
		lastError = null;
		LumarisConfig config = LumarisConfig.load();
		String id = config.pack();
		if (!Objects.equals(viewPack, id)) {
			view = ResourceView.OFF;
		}
		if (id == null) {
			uninstall();
			if (userTriggered) {
				Notify.info("Lumaris", "No pack selected (set \"pack\" in config/lumaris.json).");
			}
			return;
		}
		VulkanDevice device = VkBridge.device();
		if (device == null) {
			uninstall();
			return;
		}
		markRunning(id);
		PackRuntime loaded = null;
		try {
			Path location = PackCatalog.find(id);
			PackSource source = PackSource.open(location);
			List<String> features = features();
			Upscaler chosen = chosenUpscaler(config);
			LoadedPack read = LoadedPack.load(source, new PackParser.Environment((options, profiles) -> config.optionValues(id, options, profiles), dimensionId(), features, chosen));
			PackDefinition pack = read.definition();
			String terrainProblem = TerrainSupport.problem();
			if (terrainProblem != null && (pack.hasTerrain() || pack.translucentPass() != null || pack.scheduled(PackDefinition.PassType.SHADOW) != null)) {
				throw new PackError(null, terrainProblem + ". This pack draws the world itself (terrain, translucent or shadow passes) and "
					+ "cannot run; packs that only work on the finished picture still do.");
			}
			ShaderCompiler compiler = read.compiler(PackRuntime.terrainHeader(), features);
			pack = view.apply(pack, compiler);
			long start = System.nanoTime();
			loaded = new PackRuntime(device, pack, compiler, read.options(), Minecraft.getInstance().gameRenderer.mainRenderTarget(),
				((GameRendererAccessor) Minecraft.getInstance().gameRenderer).lumaris$hud3DTarget());
			startNanos = System.nanoTime();
			lastNanos = startNanos;
			frameIndex = 0;
			havePrevious = false;
			frameDataReady = false;
			LumarisClient.LOGGER.info("[Lumaris] Loaded pack '{}' ({}) from {} in {} ms", id, pack.name(), location, (System.nanoTime() - start) / 1_000_000);
			boolean readsMeshes = pack.hasTerrain() || pack.scheduled(PackDefinition.PassType.SHADOW) != null || loaded.tracesRays();
			installMeshData(readsMeshes || loaded.voxels() != null || loaded.readsNewParticles() || loaded.readsPlayer() ? pack.blockGroups() : List.of(), readsMeshes,
				!pack.hasTerrain() || pack.directionalShade());
			EntityMotion.install(pack.drawsEntities() && pack.reads(PackDefinition.MOTION));
			EntityTags.install(pack.entityGroups(), loaded.taggedTakes(), pack.handProgram() != null || pack.translucentPass() != null && pack.translucentPass().hand() != null,
				pack.foreign());
			BlockMark.install(loaded.drawsCracks());
			Set<GameCategory> gameCategories = EnumSet.noneOf(GameCategory.class);
			for (GameCategory category : GameCategory.values()) {
				if (pack.gameProgram(category) != null) {
					gameCategories.add(category);
				}
			}
			GameCapture.install(gameCategories);
			ParticleIds.install(pack.particleGroups(), pack.hide(), gameCategories.contains(GameCategory.PARTICLES));
			NewParticles.install(loaded.readsNewParticles());
			UnseenSections.install(loaded.meshDistance());
			WorldFrame.install(pack.biomeGroups(), pack.wetnessTime());
			PlayerState.install(pack.itemGroups());
			// a pack that draws the world covers what another mod puts into the game's picture
			useFar(loaded.drawsFar() ? FarTerrain.Use.DRAWS : pack.worldMode() ? FarTerrain.Use.HIDES : FarTerrain.Use.LEAVES);
			runtime = loaded;
			upscaling = config.upscaling();
			upscaler = chosen;
			if (!pack.unusedPasses().isEmpty()) {
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': skipping passes that do not reach the screen: {}", id,
					pack.unusedPasses().stream().map(PackDefinition.Pass::name).toList());
			}
			if (!pack.disabled().isEmpty()) {
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': passes that are not enabled: {}", id, pack.disabled().stream().map(PackDefinition.Pass::name).toList());
			}
			if (userTriggered) {
				Notify.info("Lumaris", "Loaded pack '" + pack.name() + "'");
			}
		} catch (PackError e) {
			discard(loaded);
			fail(id, e);
		} catch (RuntimeException | Error e) {
			// errors too: no pack may take the game down, whatever it makes the parser or the compiler run out of
			discard(loaded);
			fail(id, VkBridge.packError("unexpected error while loading", e));
		} finally {
			if (runtime == null || !runtime.readsMaps()) {
				MaterialMaps.free();
			}
			updateRunningMarker();
		}
	}

	/** Undoes a load that failed after the runtime was created: nothing has drawn with it yet. */
	private static void discard(@Nullable PackRuntime loaded) {
		runtime = null;
		if (loaded != null) {
			loaded.destroy();
		}
		uninstall();
	}

	/** The game is closing: frees the pack's Vulkan objects while the device still exists. */
	public static void shutdown() {
		if (runtime != null) {
			PackRuntime old = runtime;
			runtime = null;
			old.destroy();
		}
		GameCapture.install(Set.of());
		RenderScale.free();
		MaterialMaps.close();
		GpuProfiler.close();
		Pipelines.destroyCache();
		markRunning(null);
	}

	private static void destroyRuntime() {
		RenderScale.free();
		if (runtime != null) {
			PackRuntime old = runtime;
			runtime = null;
			old.destroy();
		}
	}

	/**
	 * Disables the pack after an error in the middle of a frame. Command buffers recorded earlier in this frame (the world slot's) use its
	 * Vulkan objects and are queued but not submitted yet, so waiting for the GPU is not enough: the game's encoder destroys them once the
	 * GPU has finished this frame. The command buffer being recorded is never submitted; the game resets its pool two frames later.
	 */
	private static void failFrame(PackRuntime failed, VulkanDevice device, Throwable e) {
		runtime = null;
		EntityCapture.abandon(EntityTags.takes());
		VkBridge.encoder(device).queueForDestroy(failed::destroy);
		MaterialMaps.free();
		uninstall();
		fail(failed.pack().id(), VkBridge.packError("error while rendering", e));
	}

	/** Takes back what a pack changes in the game outside its runtime. */
	private static void uninstall() {
		installMeshData(List.of(), false, true);
		EntityMotion.install(false);
		EntityTags.install(List.of(), Takes.NONE, false, null);
		BlockMark.install(false);
		GameCapture.install(Set.of());
		ParticleIds.install(List.of(), Set.of(), false);
		NewParticles.install(false);
		UnseenSections.install(0.0F);
		useFar(FarTerrain.Use.LEAVES);
	}

	/** The land beyond the chunks carries the block ids the last {@link #installMeshData} set. */
	private static void useFar(FarTerrain.Use use) {
		FarTerrain far = FarTerrain.active();
		if (far != null) {
			far.use(use, blockIdsChanged);
		}
		blockIdsChanged = false;
	}

	private static boolean blockIdsChanged;

	/**
	 * Block ids, the shade of block faces and, with another chunk renderer, the extended vertex format are baked into chunk meshes: a
	 * change means rebuilding them.
	 */
	private static void installMeshData(List<PackDefinition.BlockGroup> groups, boolean drawsTerrain, boolean shadeFaces) {
		boolean ids = BlockIds.install(groups);
		blockIdsChanged |= ids;
		boolean rebuild = ids | directionalShade != shadeFaces;
		directionalShade = shadeFaces;
		ExternalTerrain external = ExternalTerrain.active();
		if (external != null && external.requestExtendedMeshes(drawsTerrain)) {
			rebuild = true;
		}
		if (rebuild) {
			LumarisClient.LOGGER.info("[Lumaris] Block ids, face shade or the chunk vertex format changed: rebuilding chunk meshes");
			Minecraft.getInstance().levelExtractor.allChanged();
		}
	}

	/**
	 * Called before the game prepares the level's models, while its feature dispatcher is free: collects the models only the shadow map
	 * and rays show (ShadowEntities) if the shadow pass draws entities or the scene for rays has them.
	 */
	public static void beforeLevelFeatures(LevelRenderer levelRenderer, FeatureRenderDispatcher dispatcher) {
		PackRuntime active = runtime;
		Minecraft mc = Minecraft.getInstance();
		if (active == null || mc.level == null || !active.drawsShadowEntities() && active.rayEntityDistance() == 0) {
			return;
		}
		VulkanDevice device = VkBridge.device();
		try {
			prepareFrameData(mc);
			active.updateShadowFrustum(frame);
			active.models().unseen(ShadowEntities.collect(levelRenderer, dispatcher, frame, active.drawsShadowEntities() ? active.shadowEntityDistance() : 0.0F,
				active.rayEntityDistance()));
		} catch (RuntimeException | Error e) {
			failFrame(active, device, e);
		}
	}

	/**
	 * The world slot: called inside the game's main pass before its render pass opens. Writes the frame uniforms, draws the game's sky
	 * into sky_color if a pass reads it, and runs the pack's shadow and terrain passes.
	 */
	public static void beforeMainPass(LevelRenderer levelRenderer) {
		PackRuntime active = runtime;
		Minecraft mc = Minecraft.getInstance();
		if (active == null || mc.level == null || frameStarted) {
			return;
		}
		VulkanDevice device = VkBridge.device();
		RenderTarget scene = mc.gameRenderer.mainRenderTarget();
		if (scene.getColorTexture() == null || scene.getDepthTexture() == null) {
			return;
		}
		GpuSampler sampler = ((LevelRendererAccessor) levelRenderer).lumaris$chunkLayerSampler();
		GpuTextureView atlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
		if (sampler != null) {
			TerrainCapture.captureTextures(sampler, atlas);
		}
		VulkanCommandEncoder encoder = VkBridge.encoder(device);
		VkCommandBuffer cmd = null;
		FeatureRenderDispatcher.PreparedFrame features = EntityCapture.levelFrame();
		try {
			// the game has only asked for the quad indices its terrain needs, and makes room for them after this slot
			RenderSystem.resizeAllAutoStorageIndexBuffers();
			prepareFrameData(mc);
			TextureTarget sky = active.skyTarget(scene.width, scene.height);
			if (sky != null || active.drawsSky()) {
				drawGameSky(levelRenderer, sky, active.drawsSky());
			}
			if (active.drawsFar()) {
				FarTerrain.active().prepare(frame);
			}
			active.models().level(EntityCapture.record(features, active.worldTakes()));
			active.models().skins(active.drawsShadowEntities() ? EntityCapture.record(features, PLAYER_SKINS) : List.of());
			if (active.rayEntityDistance() > 0) {
				active.models().rays(EntityCapture.record(features, ShadowEntities.RAY_TAKES));
			}
			cmd = encoder.allocateAndBeginTransientCommandBuffer();
			active.beginFrame(cmd, scene, ((GameRendererAccessor) mc.gameRenderer).lumaris$hud3DTarget(), RenderScale.display(mc.gameRenderer), frame);
			if (active.hasWorldSlot()) {
				active.recordWorld(cmd, frame);
			}
			VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		} catch (RuntimeException | Error e) {
			failFrame(active, device, e);
			return;
		}
		encoder.execute(cmd);
		frameStarted = true;
		overlay = active.worldMode();
		terrainDrawn = active.terrainDrawn();
		translucentTerrainTaken = terrainDrawn && active.takesTranslucentTerrain();
		// translucent models are drawn later, by the translucent pass, and only in world mode (the game's frame is an overlay)
		if (!overlay) {
			active.models().dropTranslucent();
		} else if (!active.entitiesDrawn()) {
			active.models().dropOverlays();
		}
		Takes drawn = active.drawnTakes(overlay);
		if (features != null && drawn.any()) {
			EntityCapture.markDrawn(features, drawn);
		}
	}

	/**
	 * The hand slot: the game has prepared the first-person hand's models and is about to draw them. The terrain pass's hand program
	 * draws the opaque ones into its gbuffer and hand_depth now; the translucent pass's hand program draws the translucent ones later.
	 * The game skips what the pack takes and draws the rest (glint) on top.
	 */
	public static void beforeHand(FeatureRenderDispatcher.PreparedFrame features) {
		PackRuntime active = runtime;
		Minecraft mc = Minecraft.getInstance();
		if (active == null || !overlay || !active.drawsHand() || mc.level == null) {
			return;
		}
		VulkanDevice device = VkBridge.device();
		VulkanCommandEncoder encoder = VkBridge.encoder(device);
		VkCommandBuffer cmd = null;
		Takes takes = active.handTakes();
		try {
			List<EntityCapture.Draw> draws = EntityCapture.record(features, takes);
			if (draws.isEmpty()) {
				return;
			}
			if (!active.models().hand(draws)) {
				EntityCapture.markDrawn(features, takes);
				return;
			}
			cmd = encoder.allocateAndBeginTransientCommandBuffer();
			active.recordHand(cmd);
			VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		} catch (RuntimeException | Error e) {
			failFrame(active, device, e);
			// they carry the player's entity id too, see EntityCapture.abandon
			EntityCapture.markDrawn(features, takes);
			return;
		}
		encoder.execute(cmd);
		EntityCapture.markDrawn(features, takes);
	}

	/**
	 * Has the game's sky renderer draw into {@code target}, as the game does for its "improved fog" sky pass; with {@code record}, its
	 * draws are also recorded for the pack's sky pass (docs/FORMAT.md §4.9).
	 */
	private static void drawGameSky(LevelRenderer levelRenderer, @Nullable TextureTarget target, boolean record) {
		LevelRenderState state = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState;
		Vector4f fogColor = state.cameraRenderState.fogData.color;
		boolean visible;
		queryingSky = true;
		try {
			visible = ((LevelRendererAccessor) levelRenderer).lumaris$shouldRenderSky();
		} finally {
			queryingSky = false;
		}
		SkyRenderer sky = levelRenderer.skyRenderer();
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		if (!visible || sky == null) {
			if (target != null) {
				encoder.clearColorTexture(target.getColorTexture(), fogColor);
			}
			return;
		}
		sky.prepare(state.skyRenderState);
		if (target == null) {
			GameCapture.record(GameCategory.SKY, null, false, pass -> {
				RenderSystem.bindDefaultUniforms(pass);
				if (runtime.pack().foreign() != null && state.skyRenderState.skybox == DimensionType.Skybox.OVERWORLD) {
					GameCapture.drawHorizon(pass, fogColor);
				}
				sky.render(state.skyRenderState, pass, fogColor);
			});
			return;
		}
		try (RenderPass pass = encoder.createRenderPass(() -> "Lumaris: game sky", RenderPassLayouts.COLOR_ONLY, target.getColorTextureView(),
			Optional.of(fogColor))) {
			if (record) {
				GameCapture.record(GameCategory.SKY, pass, true, recording -> {
					RenderSystem.bindDefaultUniforms(recording);
					sky.render(state.skyRenderState, recording, fogColor);
				});
			} else {
				RenderSystem.bindDefaultUniforms(pass);
				sky.render(state.skyRenderState, pass, fogColor);
			}
		}
	}

	/** Runs the active pack. Called after the world and the hand, before everything the game puts on top: outlines, post effects, the GUI. */
	public static void renderFrame(GameRenderer renderer) {
		RenderTarget scene = renderer.mainRenderTarget();
		RenderTarget hand = ((GameRendererAccessor) renderer).lumaris$hud3DTarget();
		RenderScale.end(renderer);
		RenderTarget display = renderer.mainRenderTarget();
		try {
			if (!renderActivePack(scene, hand, display) && scene != display) {
				RenderScale.stretch(VkBridge.device(), scene, display);
			}
		} finally {
			levelWorldMode = null;
			frameStarted = false;
			frameDataReady = false;
			overlay = false;
			terrainDrawn = false;
			translucentTerrainTaken = false;
			wholeFrame = false;
			TerrainCapture.endFrame();
			EntityCapture.endFrame();
			EntityMotion.endFrame();
			ShadowEntities.endFrame();
			GameCapture.endFrame();
			if (runtime != null) {
				runtime.models().clear();
			}
			TerrainCapture.runDeferred();
			ShadowSections.applyChanges();
		}
	}

	/** @return whether the pack put its picture into {@code display} */
	private static boolean renderActivePack(RenderTarget scene, RenderTarget hand, RenderTarget display) {
		PackRuntime active = runtime;
		Minecraft mc = Minecraft.getInstance();
		if (active == null || mc.level == null) {
			return false;
		}
		VulkanDevice device = VkBridge.device();
		if (scene.getColorTexture() == null || scene.getDepthTexture() == null) {
			return false;
		}

		VulkanCommandEncoder encoder = VkBridge.encoder(device);
		VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
		try {
			if (!frameStarted) {
				// the game's main pass did not run (or the pack was loaded during the frame): nothing was drawn before it
				prepareFrameData(mc);
				active.beginFrame(cmd, scene, hand, display, frame);
			}
			active.recordPost(cmd, scene, display, frame);
			VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		} catch (RuntimeException | Error e) {
			failFrame(active, device, e);
			return false;
		}
		encoder.execute(cmd);
		frameIndex++;
		return true;
	}

	private static float quantize(float angle, float step) {
		return step > 0.0F ? Math.round(angle / step) * step : angle;
	}

	/** Same rotation the sky renderer applies to the sun and moon quads (SkyRenderer.renderSunMoonAndStars). */
	private static Vector3f celestialDirection(float angle) {
		return new Matrix4f().rotateY((float) Math.toRadians(-90.0)).rotateZ(sunTilt()).rotateX(angle).transformDirection(new Vector3f(0.0F, 1.0F, 0.0F)).normalize();
	}

	/** Fills {@link #frame} once per frame, at the first of Lumaris's entry points that needs it. */
	private static void prepareFrameData(Minecraft mc) {
		if (!frameDataReady) {
			PackRuntime active = runtime;
			if (active != null) {
				// before anything of this frame reaches the GPU, which may hang on it
				markRunning(active.pack().id());
			}
			updateFrameData(mc);
			if (active != null) {
				active.prepare(frame);
			}
			frameDataReady = true;
		}
	}

	private static void updateFrameData(Minecraft mc) {
		LevelRenderState level = mc.gameRenderer.gameRenderState().levelRenderState;
		CameraRenderState camera = level.cameraRenderState;
		SkyRenderState sky = level.skyRenderState;

		double moved = camera.pos.distanceTo(new Vec3(cameraX, cameraY, cameraZ));
		if (havePrevious && (lastLevel.get() != mc.level || moved > TELEPORT_DISTANCE)) {
			havePrevious = false;
		}
		lastLevel = new WeakReference<>(mc.level);
		boolean jumped = !havePrevious;
		frame.historyReset = jumped;
		if (havePrevious) {
			frame.prevView.set(frame.view);
			frame.prevProjection.set(frame.projection);
			frame.prevCameraPosition.set(frame.cameraPosition);
			frame.cameraMotion.set((float) (camera.pos.x - cameraX), (float) (camera.pos.y - cameraY), (float) (camera.pos.z - cameraZ), 0.0F);
			frame.jitter.set(jitterX, jitterY, frame.jitter.x, frame.jitter.y);
		}
		frame.view.set(camera.viewRotationMatrix);
		frame.projection.set(capturedProjection);
		frame.cameraPosition.set((float) camera.pos.x, (float) camera.pos.y, (float) camera.pos.z, 1.0F);
		frame.drawProjection.set(drawnProjection);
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

		// the game fills the sky's state only under an Overworld sky and leaves the last values there otherwise
		boolean hasSun = sky.skybox == DimensionType.Skybox.OVERWORLD;
		PackRuntime active = runtime;
		if (hasSun) {
			frame.sunDirection.set(celestialDirection(sky.sunAngle));
			frame.moonDirection.set(celestialDirection(sky.moonAngle));
			// shadows follow the light in steps: a map rendered from a slightly different direction every frame makes edges crawl
			float step = active != null ? active.shadowLightStep() : 0.0F;
			Vector3f sun = celestialDirection(quantize(sky.sunAngle, step));
			frame.shadowLightDirection.set(sun.y >= 0.0F ? sun : celestialDirection(quantize(sky.moonAngle, step)));
		} else {
			frame.sunDirection.set(0.0F, -1.0F, 0.0F);
			frame.moonDirection.set(0.0F, -1.0F, 0.0F);
			// for packs that want shadows there all the same: the sun at noon
			frame.shadowLightDirection.set(celestialDirection(0.0F));
		}

		long now = System.nanoTime();
		frame.time = (float) ((now - startNanos) / 1.0e9 % TIME_PERIOD);
		frame.deltaTime = Math.min((now - lastNanos) / 1.0e9F, MAX_DELTA_TIME);
		lastNanos = now;
		frame.frameIndex = frameIndex;
		frame.rain = hasSun ? Math.clamp(1.0F - sky.rainBrightness, 0.0F, 1.0F) : 0.0F;
		float t = Math.clamp((frame.sunDirection.y + 0.1F) / 0.2F, 0.0F, 1.0F);
		frame.dayFactor = t * t * (3.0F - 2.0F * t);
		frame.nearPlane = NEAR_PLANE;
		frame.farPlane = farPlane;
		frame.farDistance = farDistance;
		frame.chunkDistance = mc.options.getEffectiveRenderDistance() * 16.0F;

		frame.thunder = hasSun && mc.level != null ? mc.level.getThunderLevel(level.worldPartialTicks) : 0.0F;
		frame.moonPhase = hasSun ? sky.moonPhase.index() : 0;
		frame.starBrightness = hasSun ? sky.starBrightness : 0.0F;
		Vector3fc skyColor = hasSun ? sky.skyColor : null;
		frame.skyColor.set(skyColor != null ? skyColor.x() : 0.0F, skyColor != null ? skyColor.y() : 0.0F, skyColor != null ? skyColor.z() : 0.0F, 1.0F);
		frame.fogColor.set(camera.fogData.color);
		Vector4fc sunset = hasSun ? sky.sunriseAndSunsetColor : null;
		if (sunset != null) {
			frame.sunsetColor.set(sunset);
		} else {
			frame.sunsetColor.set(0.0F);
		}
		// as GameRenderer.render3dHud sets it up for the hand
		WindowRenderState window = mc.gameRenderer.gameRenderState().windowRenderState;
		handProjection.setupPerspective(0.05F, camera.depthFar, camera.hudFov, window.width, window.height);
		handProjection.getMatrix(frame.handProjection);
		frame.drawHandProjection.set(active != null && active.fsr() ? jitter.mul(frame.handProjection, new Matrix4f()) : frame.handProjection);
		frame.fogRange.set(camera.fogData.renderDistanceStart, camera.fogData.renderDistanceEnd, camera.fogData.environmentalStart,
			camera.fogData.environmentalEnd);
		if (farDistance > 0.0F) {
			// the fog at the end of the world the player sees; the mod turns the game's off
			frame.fogRange.x = farDistance * 0.9F;
			frame.fogRange.y = farDistance;
		}
		frame.fogEnd.set(camera.fogData.skyEnd, camera.fogData.cloudEnd, 0.0F, 0.0F);
		WorldFrame.update(frame, mc, level, jumped);
	}
}
