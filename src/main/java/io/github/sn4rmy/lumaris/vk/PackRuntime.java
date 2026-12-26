package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.TextureFormat;
import io.github.sn4rmy.lumaris.shader.MotionShaders;
import io.github.sn4rmy.lumaris.entity.EntityMotion;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import io.github.sn4rmy.lumaris.shader.ShaderNames;
import io.github.sn4rmy.lumaris.shader.SpirvInfo;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.shadow.ShadowCascades;
import io.github.sn4rmy.lumaris.shadow.ShadowEntities;
import io.github.sn4rmy.lumaris.shadow.ShadowFrustum;
import io.github.sn4rmy.lumaris.shadow.ShadowVolume;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;

/**
 * Vulkan objects for one loaded pack and the per-frame recording of its passes.
 * Everything here runs on the render thread. All images stay in VK_IMAGE_LAYOUT_GENERAL, like Mojang's.
 */
public final class PackRuntime {
	private final VulkanDevice device;
	private final VkDevice vk;
	private final PackDefinition pack;
	private final ByteBuffer specData;
	private final Set<String> storageResources = new HashSet<>();
	/** Resources a graphics pass writes (colour attachments) and those of them that are blended into. */
	private final Set<String> attachmentResources = new HashSet<>();
	private final Set<String> blendedResources = new HashSet<>();
	/** Resources some scheduled pass or 'final' uses; unused ones are not allocated. */
	private final Set<String> usedResources = new HashSet<>();
	/** Resources whose size matters to a shader, because it reads them by texel or asks for it. */
	private final Set<String> texelResources = new HashSet<>();
	/** The format of each used resource on this GPU: the declared one or its substitute (VK-14). */
	private final Map<String, TextureFormat> formats = new HashMap<>();
	/** Resources this GPU cannot filter linearly: their inputs use nearest filtering. */
	private final Set<String> nearestOnly = new HashSet<>();
	/** Width, height and, for 3D resources, depth of resources with a fixed size, with the pack's options applied. */
	private final Map<String, int[]> fixedSizes = new HashMap<>();
	private final Map<String, Float> scales = new HashMap<>();
	private final Map<String, Integer> highestMip = new HashMap<>();
	/** Passes whose skipped repetitions have been logged. */
	private final Set<String> loggedLevels = new HashSet<>();
	/** Storage buffers of the pack by name (docs/FORMAT.md §3.4). */
	private final Map<String, StorageBuffer> buffers = new LinkedHashMap<>();
	/** Those of {@link #buffers} whose size follows the picture: {@link #ensureSized} makes them, never smaller than what a shader or a pass needs. */
	private final List<PackDefinition.Buffer> screenBuffers = new ArrayList<>();
	private final Map<String, Long> leastBytes = new HashMap<>();
	private final Map<String, Long> screenBytes = new HashMap<>();
	/** For what is worked out again when the size of the picture changes. The options in such calculations are never dynamic. */
	private final List<Object> optionValues;
	private @Nullable WorldVoxels voxels;
	private @Nullable RayScene rays;
	private long raySampler;
	private @Nullable GpuTextureView boundAtlas;
	private @Nullable WorldEntities worldEntities;
	private @Nullable WorldParticles worldParticles;
	/** Commands of indirect dispatches and draws (docs/FORMAT.md §4.16); null when no pass takes its counts from a buffer. */
	private @Nullable IndirectCommands indirect;
	/** The buffer each slot of {@link #indirect} takes its counts from. */
	private final List<String> indirectSources = new ArrayList<>();

	public boolean tracesRays() {
		return this.rays != null;
	}

	/** How far from the camera chunk sections it does not see matter, in blocks: they cast shadows or are hit by rays. 0 if they don't. */
	public float meshDistance() {
		return Math.max(this.shadow != null ? this.shadowDistance + ShadowFrustum.TOWARDS_LIGHT : 0.0F, this.rays != null ? this.pack.rays().distance() : 0.0F);
	}

	/** Sections, quads and bytes of the ray tracing scene, and whether it is complete; null without one. For the overlay and tests. */
	public RayScene.@Nullable Stats rayStats() {
		return this.rays != null ? this.rays.stats() : null;
	}

	public @Nullable WorldVoxels voxels() {
		return this.voxels;
	}

	/** A pass reads the list of new particles. */
	public boolean readsNewParticles() {
		return this.worldParticles != null;
	}

	/** The game shows no world: nothing here may keep the last one in memory. */
	public void leaveWorld() {
		if (this.worldEntities != null) {
			this.worldEntities.forget();
		}
		if (this.rays != null) {
			this.rays.leaveWorld();
		}
	}
	/** Set 2 of passes that have nothing there but bind storage in set 3. */
	private long emptySetLayout;
	/** Resources loaded from the pack's files, uploaded once when the pack loads. */
	private final Map<String, GpuImage> fileImages = new HashMap<>();
	private @Nullable TextureAtlasSprite atlasMarker;
	private boolean usesAtlas;
	/** Samplers of pack inputs by filter and wrap ({@link #samplerKey}); they reach every mip level. */
	private final Map<Integer, Long> inputSamplers = new HashMap<>();
	private final boolean jitter;
	/** What the upscale pass runs; null without one, and when it is a plain stretch. */
	private @Nullable Fsr fsr;
	private @Nullable TerrainDraw terrain;
	private @Nullable TerrainDraw shadow;
	/** Entity programs of the terrain and shadow passes. */
	private @Nullable EntityDraw entities;
	private @Nullable EntityDraw motionEntities;
	/** Of the hand the pack draws, if anything reads motion_vectors. */
	private @Nullable HandMotion handMotion;
	private @Nullable EntityDraw shadowEntities;
	/** Hand program of the terrain pass, drawn in the hand slot. */
	private @Nullable HandDraw hand;
	private @Nullable PassObjects terrainObjects;
	/** Programs of the translucent pass (docs/FORMAT.md §4.8). */
	private @Nullable TerrainDraw translucentTerrain;
	private @Nullable EntityDraw translucentEntities;
	/** The depth of translucent models in the terrain pass, when the translucent pass draws them (EntityDraw.Mode.DEPTH). */
	private @Nullable EntityDraw modelDepth;
	private @Nullable HandDraw translucentHand;
	private @Nullable PassObjects translucentObjects;
	/** With a hand program and a translucent pass: keeps the latter's world draws off the hand. */
	private @Nullable HandCover handCover;
	private long handCoverSet;
	/** The hand program drew something in this frame. */
	private boolean handDrawn;
	/** The sky pass's program and the translucent pass's particle, weather and cloud programs (docs/FORMAT.md §4.9). */
	private @Nullable GameDraw sky;
	private final Map<GameCategory, GameDraw> gameDraws = new EnumMap<>(GameCategory.class);
	/** The game's opaque models of this frame, set before {@link #recordWorld}. */
	private List<EntityCapture.Draw> entityDraws = List.of();
	/** More models for the shadow pass only: those the camera does not see, and the player skins it does. */
	private List<EntityCapture.Draw> shadowOnlyDraws = List.of();
	private List<EntityCapture.Draw> shadowSkinDraws = List.of();
	/** For rays: all models of the frame, seen or not, and the camera's own entity in first person. */
	private List<EntityCapture.Draw> rayDraws = List.of();
	private List<EntityCapture.Draw> raySelfDraws = List.of();
	/** Sets 0 the GPU is done with: with models in the scene for rays every frame has its own, for their textures. */
	private final ArrayDeque<Long> freeFrameSets = new ArrayDeque<>();
	/** The scene for rays that set 0 names, 0 if it has to be made anew. */
	private long frameSetScene;
	/** The game's translucent models of this frame (level, hand), drawn by the translucent pass. */
	private List<EntityCapture.Draw> translucentDraws = List.of();
	private List<EntityCapture.Draw> handDraws = List.of();
	private List<EntityCapture.Draw> handTranslucentDraws = List.of();
	private final int depthFormat;
	private long sceneDepthImage;
	private long sceneColorImage;
	private long displayColorView;
	/** Views of the game-side hand depth and sky images, bound for a frame. */
	private long handDepthView;
	private long skyView;
	private boolean entitiesDrawn;
	/** Shadow map size in texels and reach in blocks, resolved from the pass and the options; 0 without a shadow pass. */
	private int shadowResolution;
	private float shadowDistance;
	private float shadowEntityDistance;
	/** Cascades as the pass and the options ask for them; null without a shadow pass. */
	private ShadowFrustum.@Nullable Settings shadowSettings;
	/** The same for a world that is seen {@link #shadowVisible} blocks far, see {@link #updateShadowFrustum}. */
	private ShadowFrustum.@Nullable Layout shadowLayout;
	private float shadowVisible;
	/** Null when every cascade is drawn in every frame. */
	private @Nullable ShadowCascades shadowCascades;
	private final float sunTilt;
	/** True if shadow_depth is a 2D array (the pass has {@code cascades}). */
	private boolean shadowLayered;
	/** Step of the shadow light's angle in radians, 0 for continuous. */
	private float shadowLightStep;

	private final List<Runnable> staticDestroyers = new ArrayList<>();
	private final List<Runnable> sizedDestroyers = new ArrayList<>();

	private final GpuLimits limits;
	/** Optional GPU features the game's device has turned on (docs/FORMAT.md §6.5). */
	private final Set<GpuFeatures.Feature> features;
	private final long samplerLinear;
	private final long samplerNearest;
	/** Depth comparison sampler for {@code compare} inputs of shadow_depth. */
	private final long samplerShadow;
	private final long frameSetLayout;
	private final long uniformBuffer;
	private final long descriptorPool;
	private final List<PassObjects> passes = new ArrayList<>();
	private final ByteBuffer frameBytes;
	private final int dynamicOffset;
	/** Where {@code frame.age} starts in {@link #frameBytes}: frames since each pass with {@code update} ran (docs/FORMAT.md §4.17). */
	private final int agesOffset;
	/** Passes with {@code update}, in the order they run. */
	private final List<PassObjects> cachedPasses = new ArrayList<>();
	/** Counts frames for {@link Cache#lastRun}. */
	private long cacheFrame;
	private final Vector3f cacheLook = new Vector3f();
	private int cacheWorld;

	// size-dependent state. A resource with history has two images that swap roles every frame (ping-pong).
	private final Map<String, GpuImage[]> images = new LinkedHashMap<>();
	private long frameSet;
	/** The size the world is drawn at, and the window's: with upscaling the first is smaller (docs/FORMAT.md §4.18). */
	private int screenWidth = -1;
	private int screenHeight = -1;
	private int displayWidth = -1;
	private int displayHeight = -1;
	private @Nullable GpuTextureView boundSceneColor;
	private @Nullable GpuTextureView boundDisplayColor;
	private @Nullable GpuTextureView boundSceneDepth;
	private @Nullable GpuTextureView boundHandDepth;
	private @Nullable GpuTextureView boundSky;
	/** The game draws its sky into this when a pass reads sky_color; created with the screen-sized resources. */
	private @Nullable TextureTarget skyTarget;
	private boolean needsInit;
	/** The terrain pass drew this frame's terrain, so the game must not draw its own. */
	private boolean terrainDrawn;
	private boolean hasHistory;
	/** Which image of each history pair is "current" this frame. */
	private int parity;

	private final Barriers barriers = new Barriers();
	/** The shader stages of graphics passes on this GPU, for barriers. */
	private final int graphicsStages;
	private final Barriers.State sceneColorSync = new Barriers.State();
	/** The game's full size image, which passes that write scene_color draw into; {@link #sceneColorSync} unless the world is drawn smaller. */
	private Barriers.State displayColorSync = this.sceneColorSync;
	private final Barriers.State sceneDepthSync = new Barriers.State();
	private final Barriers.State handDepthSync = new Barriers.State();
	private final Barriers.State skySync = new Barriers.State();
	private boolean loggedSchedule;

	/** When a pass with {@code update} runs, and what the frame looked like the last time it did. */
	private static final class Cache {
		final PackDefinition.Update update;
		final int ageIndex;
		int every;
		double moved;
		double turned;
		double sun;
		double weather;
		/** Runs at the next chance whatever the triggers say: what it wrote is gone or out of date. */
		boolean stale = true;
		boolean due;
		long lastRun = -1;
		double x, y, z;
		final Vector3f look = new Vector3f();
		final Vector3f sunDirection = new Vector3f();
		float rain, thunder;
		int world;

		Cache(PackDefinition.Update update, int ageIndex) {
			this.update = update;
			this.ageIndex = ageIndex;
		}
	}

	private static final class PassObjects {
		final Pass def;
		long inputSetLayout;
		long outputSetLayout;
		long pipelineLayout;
		long pipeline;
		long renderPass;
		/** Shadow pass: the same attachments loaded, for the translucent layer after shadow_depth_translucent was copied. */
		long loadRenderPass;
		/** Shadow pass: loads the colour targets and clears the depth, for the translucent layer's own depth map. */
		long translucentRenderPass;
		int[] localSize = {1, 1, 1};
		/** What one workgroup covers of {@link #invocations} and of counts from the GPU: local_size, or 1 with {@code workgroups}. */
		int[] perGroup = {1, 1, 1};
		/** {@code update}; null when the pass runs every frame. */
		@Nullable Cache cache;
		/** A compute pass's {@code invocations}, resolved; null when its dispatch covers its first output. */
		int @Nullable [] invocations;
		/** Slots in {@link #indirect} of the pass's own dispatch or draw and of its generated program's draw, -1 for none, and their limits. */
		int indirectSlot = -1;
		int generatedSlot = -1;
		int[] indirectMax = {};
		int[] generatedMax = {};
		long storageSetLayout;
		/** Shadow pass: one framebuffer per cascade (layer of shadow_depth), per parity. */
		final long[][] layerFramebuffers = new long[2][];
		/** The same with the translucent layer's depth map; null without one. */
		final long[][] translucentFramebuffers = new long[2][];
		final Bindings[] bindings;

		PassObjects(Pass def) {
			this.def = def;
			this.bindings = new Bindings[def.varyingMips() ? def.iterations() : 1];
			Arrays.setAll(this.bindings, i -> new Bindings());
		}

		Bindings bindings(int iteration) {
			return this.bindings[this.bindings.length == 1 ? 0 : iteration];
		}
	}

	/** Fixed for the window size. Repetitions share these unless a mip changes, and always share their pipeline. */
	private static final class Bindings {
		final long[] framebuffer = new long[2];
		final long[] inputSet = new long[2];
		final long[] outputSet = new long[2];
		/** Set 3: the pass's storage images and buffers; 0 without storage. */
		final long[] storageSet = new long[2];
		int width;
		int height;
		int depth;
		/** This repetition would write a mip level the resource does not have at this window size: it does not run. */
		boolean skipped;
	}

	/** A storage buffer of the pack, allocated when the pack loads or, if its size follows the picture, with the images. */
	private record StorageBuffer(long buffer, long allocation, long size, boolean clear, Barriers.State sync) {}

	/** The built-in {@code <lumaris_terrain.glsl>} for the running game version. */
	public static String terrainHeader() {
		return TerrainDraw.header();
	}

	public PackRuntime(VulkanDevice device, PackDefinition pack, ShaderCompiler compiler, List<Object> optionValues, RenderTarget sceneTarget,
		RenderTarget handTarget) throws PackError {
		this.device = device;
		this.vk = device.vkDevice();
		this.pack = pack;
		this.optionValues = List.copyOf(optionValues);
		this.specData = MemoryUtil.memCalloc(Math.max(4, optionValues.size() * 4));
		this.dynamicOffset = FrameData.SIZE + (pack.reads(PackDefinition.MOTION) && pack.drawsEntities() ? EntityMotion.BYTES : 0);
		int dynamicCount = (int) pack.options().stream().filter(PackDefinition.Option::dynamic).count();
		this.agesOffset = this.dynamicOffset + (dynamicCount + 3) / 4 * 16;
		List<String> aged = pack.agedPasses();
		this.frameBytes = MemoryUtil.memCalloc(this.agesOffset + (aged.size() + 3) / 4 * 16);
		for (int i = 0; i < aged.size(); i++) {
			// passes that never run, turned off by their 'enabled' or unused
			this.frameBytes.putInt(this.agesOffset + 4 * i, -1);
		}
		this.staticDestroyers.add(() -> {
			MemoryUtil.memFree(this.specData);
			MemoryUtil.memFree(this.frameBytes);
		});
		boolean ok = false;
		PipelineBuilds builds = new PipelineBuilds(this.vk, this.staticDestroyers);
		try {
			writeOptions(optionValues);
			for (Pass pass : pack.schedule()) {
				if (pass.type() == PassType.COMPUTE || pass.type() == PassType.UPSCALE) {
					this.storageResources.addAll(pass.outputs());
				} else {
					this.attachmentResources.addAll(pass.colorOutputs());
					for (String out : pass.colorOutputs()) {
						if (Blending.blendsInto(pass, out)) {
							this.blendedResources.add(out);
						}
					}
				}
				for (Input input : pass.inputs()) {
					this.usedResources.add(input.baseName());
					requireLevel(pass, input.baseName(), input.mip());
				}
				pass.outputMips().forEach((name, mip) -> requireLevel(pass, name, mip));
				this.usedResources.addAll(pass.outputs());
				for (PackDefinition.Storage storage : pass.storage()) {
					requireLevel(pass, storage.resource(), storage.mip());
					this.usedResources.add(storage.resource());
					if (pack.resource(storage.resource()) != null) {
						this.storageResources.add(storage.resource());
					}
				}
			}
			if (pack.finalResource() != null) {
				this.usedResources.add(pack.finalResource());
			}
			String jitterOption = pack.jitter();
			if (jitterOption == null) {
				this.jitter = false;
			} else if (jitterOption.isEmpty()) {
				this.jitter = true;
			} else {
				this.jitter = Boolean.TRUE.equals(optionValues.get(pack.options().indexOf(pack.option(jitterOption))));
			}
			this.limits = GpuLimits.of(this.vk);
			this.features = GpuFeatures.enabled(device);
			this.graphicsStages = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
				| (this.features.contains(GpuFeatures.Feature.GEOMETRY_SHADERS) ? VK_PIPELINE_STAGE_GEOMETRY_SHADER_BIT : 0)
				| (this.features.contains(GpuFeatures.Feature.TESSELLATION)
					? VK_PIPELINE_STAGE_TESSELLATION_CONTROL_SHADER_BIT | VK_PIPELINE_STAGE_TESSELLATION_EVALUATION_SHADER_BIT : 0);
			checkRequired();
			this.limits.checkPasses(pack);
			if (!this.features.contains(GpuFeatures.Feature.INDEPENDENT_BLEND)) {
				for (Pass pass : pack.schedule()) {
					Blending.checkUniform(pass);
				}
			}
			resolveFixedSizes(optionValues);
			checkSizes(sceneTarget.width, sceneTarget.height);
			chooseFormats();
			this.sunTilt = pack.sunTilt() == null ? 0.0F
				: (float) Math.toRadians(Math.clamp(settingValue(pack.sunTilt(), optionValues), -PackParser.MAX_SUN_TILT, PackParser.MAX_SUN_TILT));
			Pass shadowPass = pack.scheduled(PassType.SHADOW);
			if (shadowPass != null) {
				resolveShadowSettings(shadowPass, optionValues);
			} else if (pack.disabledShadow() != null) {
				// what reads the shadow map gets a texel per cascade that shadows nothing
				resolveShadowSettings(pack.disabledShadow(), optionValues);
				this.shadowResolution = 1;
			}

			this.samplerLinear = VkBridge.createSampler(this.vk, false);
			this.staticDestroyers.add(() -> vkDestroySampler(this.vk, this.samplerLinear, null));
			this.samplerNearest = VkBridge.createSampler(this.vk, true);
			this.staticDestroyers.add(() -> vkDestroySampler(this.vk, this.samplerNearest, null));
			for (Pass pass : pack.schedule()) {
				for (Input input : pass.inputs()) {
					boolean nearest = input.nearest() || this.nearestOnly.contains(input.baseName());
					this.inputSamplers.computeIfAbsent(samplerKey(nearest, input.wrap()), k -> {
						long sampler = VkBridge.createSampler(this.vk, nearest, switch (input.wrap()) {
							case CLAMP -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
							case REPEAT -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
							case MIRROR -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
						}, VK_LOD_CLAMP_NONE);
						this.staticDestroyers.add(() -> vkDestroySampler(this.vk, sampler, null));
						return sampler;
					});
				}
			}
			compiler.compileAhead(pack, builds.threads);
			loadFiles(compiler);
			createBuffers();
			this.samplerShadow = VkBridge.createShadowSampler(this.vk,
				!VkBridge.hasFormatFeatures(this.vk, VK_FORMAT_D32_SFLOAT, VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT));
			this.staticDestroyers.add(() -> vkDestroySampler(this.vk, this.samplerShadow, null));

			this.uniformBuffer = createUniformBuffer();
			this.frameSetLayout = createFrameSetLayout();

			int samplerCount = 0;
			int storageCount = 0;
			int bufferCount = 0;
			int setCount = 1;
			int sceneFormat = VulkanConst.toVk(sceneTarget.getColorTexture().getFormat());
			int depthFormat = VulkanConst.toVk(sceneTarget.getDepthTexture().getFormat());
			this.depthFormat = depthFormat;
			int handDepthFormat = VulkanConst.toVk(handTarget.getDepthTexture().getFormat());
			for (Pass pass : pack.schedule()) {
				PassObjects objects = new PassObjects(pass);
				this.passes.add(objects);
				if (pass.type() == PassType.UPSCALE) {
					pass.inputs().forEach(input -> this.texelResources.add(input.baseName()));
					if (pack.upscaler() == Upscaler.FSR) {
						this.fsr = new Fsr(device, format(pass.outputs().getFirst()).glsl(), this.staticDestroyers, builds);
					}
					continue;
				}
				if (pass.update() != null) {
					objects.cache = new Cache(pass.update(), aged.indexOf(pass.name()));
					resolveCache(objects.cache, optionValues);
					this.cachedPasses.add(objects);
				}
				int copies = 2 * objects.bindings.length;
				objects.inputSetLayout = createSetLayout(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, pass.inputs().size(), VK_SHADER_STAGE_ALL);
				samplerCount += copies * pass.inputs().size();
				setCount += copies;
				if (!pass.storage().isEmpty()) {
					objects.storageSetLayout = createStorageSetLayout(pass);
					for (PackDefinition.Storage storage : pass.storage()) {
						if (this.buffers.containsKey(storage.resource())) {
							bufferCount += copies;
						} else {
							storageCount += copies;
						}
					}
					setCount += copies;
				}
				compiler.storageFormats(storageFormatChanges(pass));
				if (pass.type() == PassType.COMPUTE) {
					objects.outputSetLayout = createSetLayout(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, pass.outputs().size(), VK_SHADER_STAGE_COMPUTE_BIT);
					storageCount += copies * pass.outputs().size();
					setCount += copies;
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSetLayout, objects.inputSetLayout, objects.outputSetLayout);
					createComputePipeline(objects, compiler, builds);
				} else if (pass.type() == PassType.TERRAIN) {
					TerrainDraw draw = new TerrainDraw(device, this.staticDestroyers, TerrainDraw.Mode.TERRAIN);
					this.terrain = draw;
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSetLayout, objects.inputSetLayout, draw.setLayout);
					List<Integer> formats = new ArrayList<>();
					for (String out : pass.outputs()) {
						formats.add(format(out).vkFormat());
					}
					objects.renderPass = draw.renderPass(formats, cleared(pass), depthFormat, rp -> this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
					draw.createPipelines(pass, compiler, passInterface(pass), objects.pipelineLayout, objects.renderPass, this.specData, pack.options().size(), builds);
					this.terrainObjects = objects;
					if (pass.hand() != null) {
						this.hand = new HandDraw(device, this.staticDestroyers, pass, pass.hand(), compiler, passInterface(pass), this.frameSetLayout, objects.inputSetLayout,
							objects.storageSetLayout, formats,
							sceneFormat, handDepthFormat, this.specData, pack.options().size(), false, builds);
					}
					if (pass.entities() != null) {
						this.entities = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.GBUFFER, this.frameSetLayout, objects.inputSetLayout,
							objects.storageSetLayout);
						this.entities.createPipelines(pass, pass.entities(), compiler, passInterface(pass), objects.renderPass, this.specData, pack.options().size(), builds);
					}
				} else if (pass.type() == PassType.SHADOW) {
					TerrainDraw draw = new TerrainDraw(device, this.staticDestroyers, TerrainDraw.Mode.SHADOW, pass.shadow().translucent() != null);
					this.shadow = draw;
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSetLayout, objects.inputSetLayout, draw.setLayout);
					List<Integer> formats = new ArrayList<>();
					for (String out : pass.colorOutputs()) {
						formats.add(format(out).vkFormat());
					}
					objects.renderPass = draw.renderPass(formats, cleared(pass), VK_FORMAT_D32_SFLOAT,
						rp -> this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
					objects.loadRenderPass = TerrainDraw.loadRenderPass(this.vk, formats, VK_FORMAT_D32_SFLOAT, false,
						rp -> this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
					objects.translucentRenderPass = TerrainDraw.loadRenderPass(this.vk, formats, VK_FORMAT_D32_SFLOAT, true,
						rp -> this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
					draw.createPipelines(pass, compiler, passInterface(pass), objects.pipelineLayout, objects.renderPass, this.specData, pack.options().size(), builds);
					if (pass.entities() != null) {
						this.shadowEntities = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.SHADOW, this.frameSetLayout, objects.inputSetLayout,
							objects.storageSetLayout);
						this.shadowEntities.createPipelines(pass, pass.entities(), compiler, passInterface(pass), objects.renderPass, this.specData, pack.options().size(), builds);
					}
				} else if (pass.type() == PassType.TRANSLUCENT) {
					if (depthFormat != VK_FORMAT_D32_SFLOAT) {
						throw new PackError("pack.json", "pass '" + pass.name() + "': translucent passes need the game's depth buffer in a 32-bit float format");
					}
					TerrainDraw draw = new TerrainDraw(device, this.staticDestroyers, TerrainDraw.Mode.TRANSLUCENT);
					this.translucentTerrain = draw;
					this.translucentObjects = objects;
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSetLayout, objects.inputSetLayout, draw.setLayout);
					List<Integer> formats = new ArrayList<>();
					for (String out : pass.colorOutputs()) {
						formats.add(format(out).vkFormat());
					}
					objects.renderPass = draw.renderPass(formats, cleared(pass), depthFormat, rp -> this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, rp, null)));
					draw.createPipelines(pass, compiler, passInterface(pass), objects.pipelineLayout, objects.renderPass, this.specData, pack.options().size(), builds);
					if (pass.entities() != null) {
						this.translucentEntities = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.TRANSLUCENT, this.frameSetLayout,
							objects.inputSetLayout, objects.storageSetLayout);
						this.translucentEntities.createPipelines(pass, pass.entities(), compiler, passInterface(pass), objects.renderPass, this.specData, pack.options().size(), builds);
					}
					if (pass.hand() != null) {
						this.translucentHand = new HandDraw(device, this.staticDestroyers, pass, pass.hand(), compiler, passInterface(pass), this.frameSetLayout,
							objects.inputSetLayout, objects.storageSetLayout, formats, sceneFormat, handDepthFormat, this.specData, pack.options().size(), true, builds);
					}
					for (GameCategory category : List.of(GameCategory.PARTICLES, GameCategory.CLOUDS, GameCategory.WEATHER)) {
						Program program = pass.gamePrograms().get(category);
						if (program != null) {
							GameDraw game = new GameDraw(device, this.staticDestroyers, GameDraw.Mode.TRANSLUCENT, category.key, this.frameSetLayout,
								objects.inputSetLayout, objects.storageSetLayout);
							game.prepare(pass, program, compiler, passInterface(pass), objects.renderPass, this.specData, pack.options().size(),
								GameCapture.known(category), builds);
							this.gameDraws.put(category, game);
						}
					}
				} else if (pass.type() == PassType.SKY) {
					objects.renderPass = createRenderPass(pass, sceneFormat, true);
					GameDraw game = new GameDraw(device, this.staticDestroyers, GameDraw.Mode.SKY, "sky", this.frameSetLayout, objects.inputSetLayout, 0L);
					game.prepare(pass, pass.program(), compiler, shaderInterface(pass), objects.renderPass, this.specData,
						pack.options().size(), GameCapture.known(GameCategory.SKY), builds);
					this.sky = game;
				} else {
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSetLayout, objects.inputSetLayout);
					objects.renderPass = createRenderPass(pass, sceneFormat, false);
					createFullscreenPipeline(objects, compiler, builds);
					if (pass.name().equals(PackDefinition.MOTION_PASS) && pack.drawsHand()) {
						this.handMotion = new HandMotion(device, this.staticDestroyers, pass, compiler, passInterface(pass), objects.renderPass, this.frameSetLayout,
							objects.inputSetLayout, this.specData, pack.options().size(), builds);
					}
					if (pass.name().equals(PackDefinition.MOTION_PASS) && pack.drawsEntities()) {
						this.motionEntities = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.MOTION, this.frameSetLayout, objects.inputSetLayout, 0L);
						var program = new PackDefinition.Program(MotionShaders.ENTITY_VERTEX, null, null, null, MotionShaders.ENTITY_FRAGMENT, null, Map.of());
						this.motionEntities.createPipelines(pass, program, compiler, passInterface(pass), objects.renderPass, this.specData, pack.options().size(), builds);
					}
				}
				compiler.storageFormats(Map.of());
			}
			if (this.terrainObjects != null && this.translucentEntities != null) {
				PassObjects objects = this.terrainObjects;
				this.modelDepth = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.DEPTH, this.frameSetLayout, objects.inputSetLayout, 0L);
				this.modelDepth.createDepthPipelines(objects.renderPass, objects.def.outputs().size(),
					pipeline -> this.staticDestroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null)));
			}
			if (this.hand != null && this.translucentObjects != null) {
				PassObjects objects = this.translucentObjects;
				this.handCover = new HandCover(this.vk, this.staticDestroyers, objects.renderPass, objects.def.colorOutputs().size());
				setCount++;
				samplerCount++;
			}
			createIndirect(device);
			resolveCounts(new PackDefinition.Screen(sceneTarget.width, sceneTarget.height, sceneTarget.width, sceneTarget.height));
			this.descriptorPool = createDescriptorPool(setCount, samplerCount, storageCount, bufferCount);
			builds.finish();
			ok = true;
		} finally {
			builds.close();
			if (!ok) {
				destroyAll(this.staticDestroyers);
			}
		}
	}

	public PackDefinition pack() {
		return this.pack;
	}

	/** Angle step of the shadow light direction in radians: 0 without a shadow pass or when the pack wants it continuous. */
	public float shadowLightStep() {
		return this.shadowLightStep;
	}

	/** World mode: the pack draws the opaque world before the game's main pass (docs/FORMAT.md §4.3). */
	public boolean worldMode() {
		return this.pack.worldMode();
	}

	/** True if the pack has passes that run before the game's main pass (terrain, shadow). */
	public boolean hasWorldSlot() {
		for (PassObjects p : this.passes) {
			if (this.pack.inWorldSlot(p.def)) {
				return true;
			}
		}
		return false;
	}

	/** True if a pass reads sky_color, so the game's sky must be drawn into {@link #skyTarget}. */
	public boolean needsSky() {
		return this.pack.reads(PackDefinition.SKY_COLOR);
	}

	/** The target for the game's sky this frame, sized like the screen; null unless {@link #needsSky()}. */
	public @Nullable TextureTarget skyTarget(int width, int height) {
		if (!needsSky()) {
			return null;
		}
		if (this.skyTarget == null) {
			this.skyTarget = new TextureTarget("lumaris_sky", width, height, GpuFormat.RGBA8_UNORM, null);
		} else if (this.skyTarget.width != width || this.skyTarget.height != height) {
			this.skyTarget.resize(width, height);
		}
		return this.skyTarget;
	}

	/** What to record from the level's models: opaque ones for entity programs of the terrain or shadow pass, translucent ones for the translucent pass. */
	public Takes worldTakes() {
		return new Takes(this.entities != null || this.shadowEntities != null, false, this.translucentEntities != null);
	}

	/** What to record from the hand's models: the hand programs of the terrain pass (with player skins) and of the translucent pass. */
	public Takes handTakes() {
		return new Takes(this.hand != null, this.hand != null, this.translucentHand != null);
	}

	/** The pack has a sky pass: the game's sky draws are recorded for it each frame. */
	public boolean drawsSky() {
		return this.sky != null;
	}

	/** The translucent pass has a terrain program: it draws the translucent terrain whenever the terrain pass drew the opaque one. */
	public boolean takesTranslucentTerrain() {
		return this.translucentTerrain != null;
	}

	/** The game's models of this frame recorded with {@link #worldTakes()}; call before {@link #recordWorld}. */
	public void setEntityDraws(List<EntityCapture.Draw> draws) {
		List<EntityCapture.Draw> opaque = new ArrayList<>();
		List<EntityCapture.Draw> translucent = new ArrayList<>();
		for (EntityCapture.Draw draw : draws) {
			(draw.kind().translucent ? translucent : opaque).add(draw);
		}
		this.entityDraws = opaque;
		this.translucentDraws = translucent;
	}

	/** The shadow pass has an entity program. */
	public boolean drawsShadowEntities() {
		return this.shadowEntities != null;
	}

	/** How far from the camera entities outside its view are added to the shadow map. */
	public float shadowEntityDistance() {
		return this.shadowEntityDistance;
	}

	/** How far from the camera models outside its view are in the scene for rays, 0 if the scene has no models. */
	public int rayEntityDistance() {
		return this.rays != null ? this.pack.rays().entities() : 0;
	}

	/** Models of this frame that the camera does not see (ShadowEntities); call before {@link #beginFrame}. */
	public void setUnseenDraws(ShadowEntities.Models models) {
		this.shadowOnlyDraws = models.shadow();
		this.rayDraws = models.rays();
		this.raySelfDraws = models.self();
	}

	/** The level's models for rays; call after {@link #setUnseenDraws} and before {@link #beginFrame}. */
	public void addRayDraws(List<EntityCapture.Draw> draws) {
		List<EntityCapture.Draw> all = new ArrayList<>(this.rayDraws);
		all.addAll(draws);
		this.rayDraws = all;
	}

	/** Player skins among the level's models, which the game draws as translucent: opaque casters in the shadow map. */
	public void setShadowSkinDraws(List<EntityCapture.Draw> draws) {
		this.shadowSkinDraws = draws;
	}

	/** The game draws this frame's translucent models after all (the world slot did not take the frame): the pack must not. */
	public void dropTranslucentDraws() {
		this.translucentDraws = List.of();
	}

	/** Whether the terrain pass's entity program drew this frame's models (the game then skips them). */
	public boolean entitiesDrawn() {
		return this.entitiesDrawn;
	}

	/** Whether the pack's terrain pass drew this frame's opaque terrain (the game then skips its own). */
	public boolean terrainDrawn() {
		return this.terrainDrawn;
	}

	/** True if the terrain or translucent pass has a hand program: the hand slot runs (docs/FORMAT.md §4.7, §4.8). */
	public boolean drawsHand() {
		return this.hand != null || this.translucentHand != null;
	}

	/**
	 * The hand's models recorded with {@link #handTakes()}: the opaque ones for {@link #recordHand}, the translucent ones for the
	 * translucent pass. Returns true if there are opaque ones.
	 */
	public boolean setHandDraws(List<EntityCapture.Draw> draws) {
		List<EntityCapture.Draw> opaque = new ArrayList<>();
		List<EntityCapture.Draw> translucent = new ArrayList<>();
		for (EntityCapture.Draw draw : draws) {
			(draw.kind().translucent ? translucent : opaque).add(draw);
		}
		this.handDraws = opaque;
		this.handTranslucentDraws = translucent;
		return !opaque.isEmpty() && this.hand != null;
	}

	/** Whether the world is drawn with a sub-pixel jitter: the pack asked for it (with its options as configured), or FSR needs it. */
	public boolean jitter() {
		return this.jitter || this.fsr != null;
	}

	/** The upscale pass runs FSR: the hand is jittered too, and the jitter has more phases. */
	public boolean fsr() {
		return this.fsr != null;
	}

	/** How far the path of sun and moon is tilted, in radians (sun_tilt). */
	public float sunTilt() {
		return this.sunTilt;
	}

	// ---------------------------------------------------------------- creation

	private static int optionBits(Object value) {
		if (value instanceof Boolean b) {
			return b ? 1 : 0;
		}
		return value instanceof Float f ? Float.floatToRawIntBits(f) : (Integer) value;
	}

	private void writeOptions(List<Object> values) {
		int offset = this.dynamicOffset;
		for (int i = 0; i < values.size(); i++) {
			int bits = optionBits(values.get(i));
			if (this.pack.options().get(i).dynamic()) {
				this.frameBytes.putInt(offset, bits);
				offset += 4;
			} else {
				this.specData.putInt(i * 4, bits);
			}
		}
	}

	/** Check the whole batch against the live pipelines before updating any frame data. */
	public boolean applyDynamicOptions(List<Object> values) {
		for (int i = 0; i < values.size(); i++) {
			if (!this.pack.options().get(i).dynamic() && this.specData.getInt(i * 4) != optionBits(values.get(i))) {
				return false;
			}
		}
		writeOptions(values);
		for (PassObjects p : this.cachedPasses) {
			resolveCache(p.cache, values);
			p.cache.stale = true;
		}
		return true;
	}

	private void resolveCache(Cache cache, List<Object> values) {
		PackDefinition.Update u = cache.update;
		cache.every = u.every() == null ? 0 : (int) Math.clamp(Math.round(settingValue(u.every(), values)), 1, PackParser.MAX_UPDATE_FRAMES);
		cache.moved = u.moved() == null ? -1.0 : settingValue(u.moved(), values);
		cache.turned = u.turned() == null ? -1.0 : Math.toRadians(settingValue(u.turned(), values));
		cache.sun = u.sun() == null ? -1.0 : Math.toRadians(settingValue(u.sun(), values));
		cache.weather = u.weather() == null ? -1.0 : settingValue(u.weather(), values);
	}

	/**
	 * Decides which passes with {@code update} run this frame and writes their ages. {@code reset}: what earlier frames left is gone (first
	 * frame, resize, teleport, other dimension). A pass also runs when a cached pass it reads from runs this frame.
	 */
	private void decideUpdates(FrameData frame, boolean reset) {
		if (this.cachedPasses.isEmpty()) {
			return;
		}
		this.cacheFrame++;
		this.cacheLook.set(-frame.view.m02(), -frame.view.m12(), -frame.view.m22()).normalize();
		this.cacheWorld = this.voxels != null ? this.voxels.generation() : 0;
		Set<String> fresh = new HashSet<>();
		for (PassObjects p : this.cachedPasses) {
			Cache c = p.cache;
			if (reset) {
				c.stale = true;
			}
			c.due = c.stale || c.lastRun < 0 || triggered(c, frame) || p.def.reads().stream().anyMatch(input -> fresh.contains(input.resource()));
			if (c.due) {
				fresh.addAll(p.def.writes());
			}
			int age = c.due ? 0 : (int) Math.min(Integer.MAX_VALUE, this.cacheFrame - c.lastRun);
			this.frameBytes.putInt(this.agesOffset + 4 * c.ageIndex, age);
		}
	}

	private boolean triggered(Cache c, FrameData frame) {
		if (c.every > 0 && this.cacheFrame - c.lastRun >= c.every) {
			return true;
		}
		if (c.moved >= 0.0) {
			double dx = frame.cameraX - c.x, dy = frame.cameraY - c.y, dz = frame.cameraZ - c.z;
			if (dx * dx + dy * dy + dz * dz >= c.moved * c.moved && (dx != 0.0 || dy != 0.0 || dz != 0.0)) {
				return true;
			}
		}
		if (c.turned >= 0.0 && this.cacheLook.angle(c.look) >= c.turned && !this.cacheLook.equals(c.look)) {
			return true;
		}
		if (c.sun >= 0.0 && frame.sunDirection.angle(c.sunDirection) >= c.sun && !frame.sunDirection.equals(c.sunDirection)) {
			return true;
		}
		if (c.weather >= 0.0 && Math.max(Math.abs(frame.rain - c.rain), Math.abs(frame.thunder - c.thunder)) >= Math.max(c.weather, 1e-4)) {
			return true;
		}
		return c.update.world() && c.world != this.cacheWorld;
	}

	/** After a pass with {@code update} ran: the frame it ran in is what later triggers compare with. */
	private void ranCached(Cache c, FrameData frame) {
		c.stale = false;
		c.lastRun = this.cacheFrame;
		c.x = frame.cameraX;
		c.y = frame.cameraY;
		c.z = frame.cameraZ;
		c.look.set(this.cacheLook);
		c.sunDirection.set(frame.sunDirection);
		c.rain = frame.rain;
		c.thunder = frame.thunder;
		c.world = this.cacheWorld;
	}

	private void resolveShadowSettings(Pass pass, List<Object> optionValues) {
		PackDefinition.ShadowSettings settings = pass.shadow();
		double resolution = settingValue(settings.resolution(), optionValues);
		double distance = settingValue(settings.distance(), optionValues);
		this.shadowResolution = (int) Math.clamp(Math.round(resolution), PackParser.MIN_SHADOW_RESOLUTION, Math.min(PackParser.MAX_SHADOW_RESOLUTION, this.limits.imageSize()));
		this.shadowDistance = (float) Math.clamp(distance, PackParser.MIN_SHADOW_DISTANCE, PackParser.MAX_SHADOW_DISTANCE);
		this.shadowEntityDistance = settings.entityDistance() == null ? this.shadowDistance
			: (float) Math.clamp(settingValue(settings.entityDistance(), optionValues), 0.0, this.shadowDistance);
		double step = settingValue(settings.lightStep(), optionValues);
		this.shadowLightStep = (float) Math.toRadians(Math.clamp(step, 0.0, PackParser.MAX_SHADOW_LIGHT_STEP));
		this.shadowLayered = settings.layered();
		if (settings.cascades() == null) {
			// without cascades: one map, a square of 2 x distance around the camera
			this.shadowSettings = new ShadowFrustum.Settings(this.shadowResolution, this.shadowDistance, false, 1, 0.0, new double[0]);
		} else {
			int count = (int) Math.clamp(Math.round(settingValue(settings.cascades(), optionValues)), 1, PackParser.MAX_SHADOW_CASCADES);
			String fit = settings.cascadeFit().value();
			if (settings.cascadeFit().option() != null) {
				// enum options hold the index of their value
				PackDefinition.Option option = this.pack.option(settings.cascadeFit().option());
				fit = option.values().get(((Number) optionValues.get(this.pack.options().indexOf(option))).intValue());
			}
			double[] given = new double[settings.cascadeDistances().size()];
			for (int i = 0; i < given.length; i++) {
				given[i] = settingValue(settings.cascadeDistances().get(i), optionValues);
			}
			double split = Math.clamp(settingValue(settings.cascadeSplit(), optionValues), 0.0, 1.0);
			this.shadowSettings = new ShadowFrustum.Settings(this.shadowResolution, this.shadowDistance, !fit.equals(PackDefinition.CASCADE_FIT_CAMERA),
				count, split, given);
			int[] intervals = new int[count];
			Arrays.fill(intervals, 1);
			for (int i = 0; i < Math.min(count, settings.cascadeIntervals().size()); i++) {
				intervals[i] = (int) Math.clamp(Math.round(settingValue(settings.cascadeIntervals().get(i), optionValues)), 1, PackParser.MAX_CASCADE_INTERVAL);
			}
			if (Arrays.stream(intervals).anyMatch(n -> n > 1)) {
				String reason = needsEveryCascade(pass);
				if (reason == null) {
					this.shadowCascades = new ShadowCascades(intervals);
				} else {
					LumarisClient.LOGGER.info("[Lumaris] Pack '{}': every cascade is drawn in every frame, cascade_intervals has no effect: {}", this.pack.id(), reason);
				}
			}
		}
	}

	/** Why a cascade of the shadow pass cannot keep what was drawn into it in an earlier frame, or null if it can. */
	private @Nullable String needsEveryCascade(Pass shadowPass) {
		if (shadowPass.storage().stream().anyMatch(PackDefinition.Storage::write)) {
			return "the shadow pass writes storage";
		}
		for (String out : shadowPass.outputs()) {
			Resource r = this.pack.resource(out);
			if (r != null && (r.history() || r.clear() != null)) {
				return "'" + out + "' has " + (r.history() ? "history" : "a clear value");
			}
			for (Pass other : this.pack.schedule()) {
				if (other != shadowPass && other.writes().contains(out)) {
					return "pass '" + other.name() + "' writes '" + out + "' too";
				}
			}
		}
		return null;
	}

	/** Cascades of the shadow pass: 1 without cascades, 0 without a shadow pass. */
	private int shadowCascades() {
		return this.shadowSettings != null ? this.shadowSettings.cascades() : 0;
	}

	private double settingValue(PackDefinition.Setting setting, List<Object> optionValues) {
		return setting.resolve(this.pack.options(), optionValues, this::hasFeature, null);
	}

	/** What compute passes cover, the limits of counts from buffers and the sizes of buffers, checked against the GPU, for a picture of this size. */
	private void resolveCounts(PackDefinition.Screen screen) throws PackError {
		for (PassObjects p : this.passes) {
			if (p.def.invocations() != null) {
				p.invocations = counts(p.def.invocations(), screen);
				checkGroups(p, p.invocations);
			}
			if (p.def.indirect() != null) {
				p.indirectMax = p.def.type() == PassType.COMPUTE ? counts(p.def.indirect().max(), screen) : drawCounts(p.def.indirect(), screen);
			}
			if (p.def.generated() != null && p.def.generated().indirect() != null) {
				p.generatedMax = drawCounts(p.def.generated().indirect(), screen);
			}
		}
		for (PackDefinition.Buffer b : this.screenBuffers) {
			this.screenBytes.put(b.name(), bufferBytes(b, screen));
		}
	}

	private int[] counts(List<PackDefinition.Setting> settings, PackDefinition.Screen screen) {
		return settings.stream().mapToInt(setting -> (int) Math.clamp(
			Math.round(setting.resolve(this.pack.options(), this.optionValues, this::hasFeature, screen)), 1, PackParser.MAX_INVOCATIONS)).toArray();
	}

	/** The parser has checked plain numbers; those that follow the picture stay within the same limit here. */
	private int[] drawCounts(PackDefinition.Indirect indirect, PackDefinition.Screen screen) {
		int[] max = counts(indirect.max(), screen);
		if (max.length > 1) {
			max[1] = Math.min(max[1], PackParser.MAX_INVOCATIONS / max[0]);
		}
		return max;
	}

	private void checkGroups(PassObjects p, int[] invocations) throws PackError {
		for (int i = 0; i < 3; i++) {
			long groups = (invocations[i] + (long) p.perGroup[i] - 1) / Math.max(1, p.perGroup[i]);
			if (groups > this.limits.workgroupCount()[i]) {
				throw new PackError(PackParser.PACK_JSON, p.def.line(), "pass '" + p.def.name() + "': " + (p.def.workgroups()
					? groups + " workgroups in " + "xyz".charAt(i) + ", this GPU allows " + this.limits.workgroupCount()[i]
					: invocations[i] + " invocations in " + "xyz".charAt(i) + " are " + groups + " workgroups of local_size " + p.localSize[i]
						+ ", this GPU allows " + this.limits.workgroupCount()[i] + " (use a larger local_size)"));
			}
		}
	}

	private long bufferBytes(PackDefinition.Buffer b, PackDefinition.@Nullable Screen screen) throws PackError {
		double bytes = b.size().resolve(this.pack.options(), this.optionValues, this::hasFeature, screen);
		long size = Math.max(Math.clamp(Math.round(bytes), 4L, PackParser.MAX_BUFFER_BYTES), this.leastBytes.getOrDefault(b.name(), 0L)) + 3 & ~3L;
		if (size > this.limits.storageBufferRange()) {
			throw new PackError(PackParser.PACK_JSON, b.line(), "buffer '" + b.name() + "' has " + size + " bytes, this GPU allows " + this.limits.storageBufferRange());
		}
		return size;
	}

	private boolean hasFeature(String id) {
		GpuFeatures.Feature feature = GpuFeatures.Feature.byId(id);
		return feature != null ? this.features.contains(feature) : id.equals(Fsr.FEATURE) && Fsr.supported(this.device);
	}

	private void checkRequired() throws PackError {
		List<String> missing = new ArrayList<>();
		for (String id : this.pack.requires()) {
			if (!hasFeature(id)) {
				missing.add(id);
			}
		}
		if (!missing.isEmpty()) {
			throw new PackError(PackParser.PACK_JSON, "the pack requires " + String.join(", ", missing) + ", which this GPU or its driver does not offer"
				+ (this.features.isEmpty() ? "" : " (it offers " + GpuFeatures.names(this.features) + ")"));
		}
	}

	/**
	 * Picks each used resource's format on this GPU: the declared one if it can do everything the pack does with it, otherwise the first
	 * substitute that can (logged). A resource this GPU cannot filter linearly is read with nearest filtering instead.
	 */
	private void chooseFormats() throws PackError {
		Pass stretch = this.pack.upscaler() == Upscaler.SIMPLE ? this.pack.scheduled(PassType.UPSCALE) : null;
		for (Resource r : this.pack.resources()) {
			if (!this.usedResources.contains(r.name())) {
				continue;
			}
			int features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
			if (this.attachmentResources.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT;
			}
			if (this.blendedResources.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT;
			}
			if (this.storageResources.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT;
			}
			if (r.name().equals(this.pack.finalResource()) || stretch != null && r.name().equals(stretch.inputs().getFirst().resource())) {
				features |= VK_FORMAT_FEATURE_BLIT_SRC_BIT;
			}
			if (stretch != null && stretch.outputs().contains(r.name())) {
				features |= VK_FORMAT_FEATURE_BLIT_DST_BIT;
			}
			if (r.mipmaps() == Mipmaps.AUTO) {
				features |= VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
			}
			TextureFormat chosen = null;
			List<TextureFormat> candidates = new ArrayList<>();
			candidates.add(r.format());
			if (r.file() == null) {
				// a file's texels are in the declared format
				candidates.addAll(r.format().substitutes());
			}
			for (TextureFormat candidate : candidates) {
				if (VkBridge.hasFormatFeatures(this.vk, candidate.vkFormat(), features)) {
					chosen = candidate;
					break;
				}
			}
			if (chosen == null) {
				throw new PackError(PackParser.PACK_JSON, "resource '" + r.name() + "': this GPU cannot use format " + r.format().id()
					+ " for what the pack does with it (" + formatUses(r.name()) + ")" + (candidates.size() > 1 ? ", nor its substitutes" : ""));
			}
			if (chosen != r.format()) {
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': resource '{}' is {} on this GPU, which cannot use {} for {}", this.pack.id(), r.name(), chosen.id(),
					r.format().id(), formatUses(r.name()));
			}
			this.formats.put(r.name(), chosen);
			if (!chosen.integer() && !VkBridge.hasFormatFeatures(this.vk, chosen.vkFormat(), VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)) {
				this.nearestOnly.add(r.name());
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': this GPU cannot filter {} linearly, resource '{}' is read with nearest filtering", this.pack.id(),
					chosen.id(), r.name());
			}
		}
	}

	private String formatUses(String name) {
		List<String> uses = new ArrayList<>(List.of("sampling"));
		if (this.attachmentResources.contains(name)) {
			uses.add(this.blendedResources.contains(name) ? "blended rendering" : "rendering");
		}
		if (this.storageResources.contains(name)) {
			uses.add("compute writes");
		}
		if (name.equals(this.pack.finalResource())) {
			uses.add("the copy to the screen");
		}
		if (this.pack.resource(name).mipmaps() != Mipmaps.NONE) {
			uses.add("mipmaps");
		}
		return String.join(", ", uses);
	}

	/** The format of a pack resource on this GPU. */
	private TextureFormat format(String name) {
		TextureFormat format = this.formats.get(name);
		return format != null ? format : this.pack.resource(name).format();
	}

	public boolean atlasChanged() {
		return this.usesAtlas && this.atlasMarker != MaterialAtlas.marker();
	}

	private void loadFiles(ShaderCompiler compiler) throws PackError {
		for (Resource r : this.pack.resources()) {
			if (r.file() == null || !this.usedResources.contains(r.name())) {
				continue;
			}
			if (compiler.source() == null) {
				throw new PackError(PackParser.PACK_JSON, r.line(), "resource '" + r.name() + "': no pack files to load it from");
			}
			TextureFiles.Texels texels;
			if (r.file().kind() == PackDefinition.FileKind.ATLAS) {
				this.usesAtlas = true;
				this.atlasMarker = MaterialAtlas.marker();
				texels = MaterialAtlas.read(r.file().path());
			} else {
				texels = TextureFiles.read(compiler.source(), r);
			}
			try {
				int w = texels.width();
				int h = texels.height();
				int d = texels.depth();
				this.limits.checkSize(r, r.volume() ? new int[] {w, h, d} : new int[] {w, h});
				checkLevels(r, w, h, d);
				int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
					| (this.storageResources.contains(r.name()) ? VK_IMAGE_USAGE_STORAGE_BIT : 0);
				GpuImage image = GpuImage.create(this.device, w, h, d, r.volume(), format(r.name()).vkFormat(), usage, 0,
					r.mipmaps() != Mipmaps.NONE ? GpuImage.fullMipChain(w, h, d) : 1);
				this.staticDestroyers.add(() -> image.destroy(this.device));
				TextureFiles.upload(this.device, image, texels);
				this.fileImages.put(r.name(), image);
			} finally {
				MemoryUtil.memFree(texels.data());
			}
		}
	}

	private void resolveFixedSizes(List<Object> optionValues) {
		for (Resource r : this.pack.resources()) {
			this.scales.put(r.name(), (float) Math.clamp(settingValue(r.scale(), optionValues), PackParser.MIN_SCALE, PackParser.MAX_SCALE));
			if (r.size() != null) {
				int[] size = new int[r.size().size()];
				for (int i = 0; i < size.length; i++) {
					size[i] = (int) Math.clamp(Math.round(settingValue(r.size().get(i), optionValues)), 1, PackParser.MAX_FIXED_SIZE);
				}
				this.fixedSizes.put(r.name(), size);
			}
		}
	}

	private void requireLevel(Pass pass, String name, Mip mip) {
		int level = mip.highest(pass.iterations());
		if (level > 0) {
			this.highestMip.merge(name, level, Math::max);
		}
	}

	/** Only for sizes that do not follow the window: a small window has fewer levels, which is no fault of the pack ({@link #missesLevel}). */
	private void checkLevels(Resource r, int w, int h, int d) throws PackError {
		int level = this.highestMip.getOrDefault(r.name(), 0);
		int levels = GpuImage.fullMipChain(w, h, d);
		if (level >= levels) {
			throw new PackError(PackParser.PACK_JSON, r.line(), "resource '" + r.name() + "' needs mip " + level + " but its size "
				+ w + "x" + h + (r.volume() ? "x" + d : "") + " only allows levels 0 to " + (levels - 1));
		}
	}

	private void checkSizes(int screenWidth, int screenHeight) throws PackError {
		for (Resource r : this.pack.resources()) {
			if (!this.usedResources.contains(r.name()) || r.shadowSize() || r.file() != null) {
				continue;
			}
			int[] fixed = this.fixedSizes.get(r.name());
			int[] size = fixed != null ? fixed : new int[] {scaled(screenWidth, scale(r)), scaled(screenHeight, scale(r))};
			this.limits.checkSize(r, size);
			if (fixed != null) {
				checkLevels(r, size[0], size[1], size.length > 2 ? size[2] : 1);
			}
		}
	}

	private long createUniformBuffer() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default()
				.size(this.frameBytes.capacity())
				.usage(VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(this.device.vma(), info, alloc, buffer, allocation, null), "vmaCreateBuffer");
			long b = buffer.get(0);
			long a = allocation.get(0);
			this.staticDestroyers.add(() -> vmaDestroyBuffer(this.device.vma(), b, a));
			return b;
		}
	}

	private long createSetLayout(int type, int count, int stages) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(Math.max(count, 1), stack);
			for (int i = 0; i < count; i++) {
				bindings.get(i).binding(i).descriptorType(type).descriptorCount(1).stageFlags(stages);
			}
			VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default();
			if (count > 0) {
				info.pBindings(bindings);
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, info, null, out), "vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));
			return layout;
		}
	}

	/** Set 0: the frame uniforms, for a pack that traces rays also the scene and the block atlas. */
	private long createFrameSetLayout() {
		if (this.rays == null) {
			return createSetLayout(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_ALL);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int[] types = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR,
				VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, VK_DESCRIPTOR_TYPE_SAMPLER};
			int count = rayEntityDistance() > 0 ? types.length : 3;
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
			for (int i = 0; i < count; i++) {
				bindings.get(i).binding(i).descriptorType(types[i]).descriptorCount(types[i] == VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE ? RayVolume.TEXTURES : 1)
					.stageFlags(VK_SHADER_STAGE_ALL);
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));
			return layout;
		}
	}

	private void writeFrameSet(MemoryStack stack) {
		VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack).buffer(this.uniformBuffer).offset(0).range(this.frameBytes.capacity());
		VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
		write.get(0).sType$Default().dstSet(this.frameSet).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(bufferInfo);
		vkUpdateDescriptorSets(this.vk, write, null);
		if (this.rays != null) {
			writeRays(stack);
		}
	}

	/**
	 * Another set 0, for a pack that traces rays: the scene may be another one, and with models in it every frame has their textures. Unused
	 * places in the array hold the block atlas: none may be empty.
	 */
	private void nextFrameSet(MemoryStack stack) {
		long old = this.frameSet;
		if (old != 0L) {
			this.rays.later(() -> this.freeFrameSets.add(old));
		}
		this.frameSetScene = this.rays.handle();
		Long free = this.freeFrameSets.poll();
		long set;
		if (free != null) {
			set = free;
		} else {
			VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(5, stack);
			sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
			sizes.get(1).type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
			sizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
			sizes.get(3).type(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).descriptorCount(RayVolume.TEXTURES);
			sizes.get(4).type(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(1);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorPool(this.vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null, out),
				"vkCreateDescriptorPool");
			long pool = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyDescriptorPool(this.vk, pool, null));
			VkBridge.check(vkAllocateDescriptorSets(this.vk, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool)
				.pSetLayouts(stack.longs(this.frameSetLayout)), out), "vkAllocateDescriptorSets");
			set = out.get(0);
		}
		this.frameSet = set;
		writeFrameSet(stack);
		if (rayEntityDistance() == 0) {
			return;
		}
		List<Long> textures = this.rays.modelTextures();
		VkDescriptorImageInfo.Buffer images = VkDescriptorImageInfo.calloc(RayVolume.TEXTURES, stack);
		for (int i = 0; i < RayVolume.TEXTURES; i++) {
			images.get(i).imageView(i < textures.size() ? textures.get(i) : RayScene.atlasView()).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
		}
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
		writes.get(0).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).descriptorCount(RayVolume.TEXTURES).pImageInfo(images);
		writes.get(1).sType$Default().dstSet(set).dstBinding(4).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(this.raySampler));
		vkUpdateDescriptorSets(this.vk, writes, null);
	}

	private void writeRays(MemoryStack stack) {
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
		writes.get(0).sType$Default().dstSet(this.frameSet).dstBinding(1).descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
			.descriptorCount(1).pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default()
				.pAccelerationStructures(stack.longs(this.rays.handle())));
		writes.get(1).sType$Default().dstSet(this.frameSet).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(this.raySampler).imageView(RayScene.atlasView()).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
		vkUpdateDescriptorSets(this.vk, writes, null);
	}

	private static final int REPEAT_BYTES = 2 * Integer.BYTES;

	private static int repeatStages(Pass pass) {
		return pass.type() == PassType.COMPUTE ? VK_SHADER_STAGE_COMPUTE_BIT : VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
	}

	private long createPipelineLayout(Pass pass, long... setLayouts) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayouts));
			if (pass.repeat() != null) {
				info.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(repeatStages(pass)).size(REPEAT_BYTES));
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreatePipelineLayout(this.vk, info, null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyPipelineLayout(this.vk, layout, null));
			return layout;
		}
	}

	private long createDescriptorPool(int sets, int samplers, int storage, int buffers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(4, stack);
			sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
			sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(Math.max(1, samplers));
			sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(Math.max(1, storage));
			sizes.get(3).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(Math.max(1, buffers));
			VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(sets).pPoolSizes(sizes);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorPool(this.vk, info, null, out), "vkCreateDescriptorPool");
			long pool = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyDescriptorPool(this.vk, pool, null));
			return pool;
		}
	}


	private VkSpecializationInfo specialization(MemoryStack stack) {
		int count = this.pack.options().size();
		VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(Math.max(1, count), stack);
		for (int i = 0; i < count; i++) {
			entries.get(i).constantID(i).offset(i * 4).size(4);
		}
		VkSpecializationInfo info = VkSpecializationInfo.calloc(stack);
		if (count > 0) {
			info.pMapEntries(entries).pData(this.specData);
		}
		return info;
	}

	/** What the shaders of a pass can use whatever draws with them: the frame uniforms, its inputs and its colour outputs. */
	private ShaderInterface shaderInterface(Pass pass) {
		ShaderInterface out = new ShaderInterface(pass.name(), VkBridge.subgroupOperations(this.vk, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
			| VK_SHADER_STAGE_COMPUTE_BIT), this.limits.varyingLocations(), this.limits.stages(),
			GpuFeatures.capabilities(this.features), this.features.stream().map(GpuFeatures.Feature::id).collect(java.util.stream.Collectors.toSet()))
			.names(new ShaderNames(this.pack, pass))
			.texels(binding -> this.texelResources.add(pass.inputs().get(binding).baseName()))
			.uniforms(0, 0, "the frame uniforms", this.frameBytes.capacity())
			.outputs(pass.colorOutputs(), pass.colorOutputs().stream().map(this::numbers).toList());
		if (this.rays != null) {
			out.accelerationStructure(0, 1, "the scene of world_rays").texture(0, 2, "the block atlas", false, false);
			if (rayEntityDistance() > 0) {
				out.textures(0, 3, "the textures of the models rays meet");
			}
		}
		for (int i = 0; i < pass.inputs().size(); i++) {
			Input input = pass.inputs().get(i);
			out.texture(1, i, "'" + input.resource() + "'", dims(input.baseName()), input.compare(), numbers(input.baseName()));
		}
		return out;
	}

	/** {@link #shaderInterface} with the pass's storage in set 3. */
	private ShaderInterface passInterface(Pass pass) {
		ShaderInterface out = shaderInterface(pass);
		if (pass.repeat() != null) {
			out.pushConstants(REPEAT_BYTES);
		}
		for (int i = 0; i < pass.storage().size(); i++) {
			PackDefinition.Storage storage = pass.storage().get(i);
			String name = storage.resource();
			StorageBuffer buffer = this.buffers.get(name);
			if (buffer != null) {
				if (buffer.buffer() == 0L) {
					out.blocks((binding, bytes) -> {
						String declared = pass.storage().get(binding).resource();
						if (this.screenBuffers.stream().anyMatch(b -> b.name().equals(declared))) {
							this.leastBytes.merge(declared, bytes, Math::max);
						}
					});
				}
				out.storageBuffer(3, i, "buffer '" + name + "'", buffer.size(), storage.write());
			} else {
				out.storage(3, i, "'" + name + "'", dims(name), this.pack.resource(name).format(), format(name), storage.write());
			}
		}
		return out;
	}

	private static int samplerKey(boolean nearest, PackDefinition.Wrap wrap) {
		return (nearest ? 1 : 0) | wrap.ordinal() << 1;
	}

	/** What shaders read from and write to a resource; built-in ones hold floats. */
	private TextureFormat.Numbers numbers(String name) {
		Resource resource = this.pack.resource(name);
		return resource != null ? resource.format().numbers() : TextureFormat.Numbers.FLOAT;
	}

	/** The GLSL dimensions of a resource's sampler and image types: 2D, 2DArray or 3D. */
	private String dims(String name) {
		Resource resource = this.pack.resource(name);
		return resource != null && resource.volume() ? "3D" : layered(name) ? "2DArray" : "2D";
	}

	/** True if the resource is a 2D array, one layer per shadow cascade. */
	private boolean layered(String name) {
		Resource resource = this.pack.resource(name);
		return this.shadowLayered && (resource != null ? resource.shadowSize()
			: name.equals(PackDefinition.SHADOW_DEPTH) || name.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT));
	}

	private void createComputePipeline(PassObjects objects, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		String path = objects.def.compute();
		ShaderInterface shaders = passInterface(objects.def);
		ByteBuffer spirv = compiler.compile(path, ShaderCompiler.Stage.COMPUTE, shaders.names().program(null));
		try {
			SpirvInfo contents = new SpirvInfo(spirv, this.specData);
			if (contents.workgroupSize == null) {
				throw new PackError(path, "compute shader has no local_size (use layout(local_size_x = ..., local_size_y = ...) in;)");
			}
			objects.localSize = contents.workgroupSize;
			objects.perGroup = objects.def.workgroups() ? new int[] {1, 1, 1} : objects.localSize;
			List<String> outputs = objects.def.outputs();
			for (int i = 0; i < outputs.size(); i++) {
				shaders.storageImage(2, i, "'" + outputs.get(i) + "'", dims(outputs.get(i)), this.pack.resource(outputs.get(i)).format(), format(outputs.get(i)));
			}
			shaders.checkCompute(compiler, path, contents);
			shaders.checkWorkgroup(compiler, path, contents, this.limits.workgroupSize(), this.limits.workgroupInvocations(), this.limits.sharedBytes(),
				objects.def.invocations() != null || this.pack.resource(outputs.getFirst()).volume());
			long module = Pipelines.module(this.vk, spirv);
			builds.afterwards(() -> Pipelines.destroyModule(this.vk, module));
			builds.add(() -> computePipeline(objects.def, objects.pipelineLayout, module), pipeline -> objects.pipeline = pipeline);
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	private long computePipeline(Pass pass, long layout, long module) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default().layout(layout).stage(
				VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
					.stage(VK_SHADER_STAGE_COMPUTE_BIT)
					.module(module)
					.pName(stack.UTF8("main"))
					.pSpecializationInfo(specialization(stack))
			);
			LongBuffer out = stack.mallocLong(1);
			int result = Pipelines.compute(this.vk, info, out);
			if (result != VK_SUCCESS) {
				throw new PackError(pass.compute(), "pass '" + pass.name() + "': vkCreateComputePipelines failed (VkResult " + result + ")");
			}
			return out.get(0);
		}
	}

	/**
	 * The storage image formats this GPU uses instead of the pack's for the images a pass writes or binds as storage (SPIR-V image formats,
	 * pack's to used), for the compiler to change in the pass's shaders. Images that share a declared format share a type in SPIR-V, so
	 * they must share the substitute too.
	 */
	private Map<Integer, Integer> storageFormatChanges(Pass pass) throws PackError {
		List<String> images = new ArrayList<>();
		if (pass.type() == PassType.COMPUTE) {
			images.addAll(pass.outputs());
		}
		for (PackDefinition.Storage storage : pass.storage()) {
			if (this.pack.resource(storage.resource()) != null) {
				images.add(storage.resource());
			}
		}
		Map<Integer, Integer> changes = new HashMap<>();
		Map<Integer, String> owners = new HashMap<>();
		for (String name : images) {
			TextureFormat declared = this.pack.resource(name).format();
			TextureFormat used = format(name);
			Integer earlier = changes.putIfAbsent(declared.spirvFormat(), used.spirvFormat());
			if (earlier != null && earlier != used.spirvFormat()) {
				throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': this GPU needs different formats for '"
					+ owners.get(declared.spirvFormat()) + "' and '" + name + "' (both " + declared.id() + "); give one of them the format it gets here, " + used.id());
			}
			owners.putIfAbsent(declared.spirvFormat(), name);
		}
		changes.entrySet().removeIf(e -> e.getKey().equals(e.getValue()));
		return changes;
	}

	/** Set 3 of a pass: its storage, in the listed order, images and buffers, for every stage. */
	private long createStorageSetLayout(Pass pass) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(pass.storage().size(), stack);
			for (int i = 0; i < pass.storage().size(); i++) {
				boolean buffer = this.buffers.containsKey(pass.storage().get(i).resource());
				bindings.get(i).binding(i).descriptorType(buffer ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
					.stageFlags(VK_SHADER_STAGE_ALL);
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, layout, null));
			return layout;
		}
	}

	/** Allocates the storage buffers scheduled passes use; they are filled with zeros before the first frame. */
	private void createBuffers() throws PackError {
		Set<String> used = new HashSet<>();
		for (Pass pass : this.pack.schedule()) {
			for (PackDefinition.Storage storage : pass.storage()) {
				used.add(storage.resource());
			}
			pass.indirectSources().forEach(source -> used.add(source.buffer()));
			if (pass.update() != null && pass.update().world()) {
				used.add(PackDefinition.WORLD_VOXELS);
			}
		}
		if (used.contains(PackDefinition.WORLD_CHANGES)) {
			// the voxels see the changes
			used.add(PackDefinition.WORLD_VOXELS);
		}
		for (PackDefinition.Buffer b : this.pack.buffers()) {
			if (!used.contains(b.name())) {
				continue;
			}
			if (b.size().followsScreen(this.pack.options())) {
				this.screenBuffers.add(b);
				this.buffers.put(b.name(), new StorageBuffer(0L, 0L, this.limits.storageBufferRange(), b.clear(), new Barriers.State()));
				continue;
			}
			StorageBuffer created = createBuffer(b, bufferBytes(b, null), this.staticDestroyers);
			if (b.name().equals(PackDefinition.WORLD_RAYS)) {
				this.rays = new RayScene(this.device, this.pack.rays(), created.buffer(), this.staticDestroyers);
				this.raySampler = VkBridge.createSampler(this.vk, true, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, VK_LOD_CLAMP_NONE);
				this.staticDestroyers.add(() -> vkDestroySampler(this.vk, this.raySampler, null));
			} else if (b.name().equals(PackDefinition.WORLD_VOXELS)) {
				this.voxels = new WorldVoxels(this.pack.voxels(), created.buffer());
			} else if (b.name().equals(PackDefinition.WORLD_ENTITIES)) {
				this.worldEntities = new WorldEntities(created.buffer(), (int) created.size());
			} else if (b.name().equals(PackDefinition.WORLD_PARTICLES)) {
				this.worldParticles = new WorldParticles(created.buffer(), (int) created.size());
			}
		}
		StorageBuffer changes = this.buffers.get(PackDefinition.WORLD_CHANGES);
		if (changes != null) {
			this.voxels.changes(new WorldChanges(changes.buffer(), (int) ((changes.size() - WorldChanges.HEADER_BYTES) / 16)));
		}
	}

	private StorageBuffer createBuffer(PackDefinition.Buffer b, long size, List<Runnable> destroyers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size)
				.usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer buffer = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(this.device.vma(), info, alloc, buffer, allocation, null), "vmaCreateBuffer");
			StorageBuffer created = new StorageBuffer(buffer.get(0), allocation.get(0), size, b.clear(), new Barriers.State());
			destroyers.add(() -> vmaDestroyBuffer(this.device.vma(), created.buffer(), created.allocation()));
			this.buffers.put(b.name(), created);
			return created;
		}
	}

	/** One slot of {@link #indirect} per pass that takes counts from a buffer, checked against the buffer's size. */
	private void createIndirect(VulkanDevice device) throws PackError {
		List<String> sources = this.indirectSources;
		for (PassObjects p : this.passes) {
			if (p.def.indirect() != null) {
				p.indirectSlot = indirectSlot(sources, p.def, p.def.indirect());
			}
			if (p.def.generated() != null && p.def.generated().indirect() != null) {
				p.generatedSlot = indirectSlot(sources, p.def, p.def.generated().indirect());
			}
		}
		if (!sources.isEmpty()) {
			this.indirect = new IndirectCommands(device, sources.size(), this.staticDestroyers);
		}
	}

	private int indirectSlot(List<String> sources, Pass pass, PackDefinition.Indirect source) throws PackError {
		StorageBuffer buffer = this.buffers.get(source.buffer());
		long end = source.offset() + 4L * source.max().size();
		if (buffer == null || end > buffer.size()) {
			throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "': its counts end at byte " + end + " of buffer '" + source.buffer()
				+ "'" + (buffer == null ? ", which no pass uses" : ", which has " + buffer.size()));
		}
		if (buffer.buffer() == 0L) {
			this.leastBytes.merge(source.buffer(), end, Math::max);
		}
		sources.add(source.buffer());
		return sources.size() - 1;
	}

	/** Before a pass that takes counts from a buffer: the clamped commands, once the counts are written (outside any render pass). */
	private void recordIndirect(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, int parity) {
		if (p.indirectSlot >= 0) {
			clampCounts(cmd, stack, p.def.indirect(), p.indirectSlot, p.indirectMax, p.def.type() == PassType.COMPUTE ? p.perGroup : null, parity);
		}
		if (p.generatedSlot >= 0) {
			clampCounts(cmd, stack, p.def.generated().indirect(), p.generatedSlot, p.generatedMax, null, parity);
		}
	}

	private void clampCounts(VkCommandBuffer cmd, MemoryStack stack, PackDefinition.Indirect source, int slot, int[] max, int @Nullable [] local, int parity) {
		this.barriers.read(syncOf(source.buffer(), parity, 0), VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
		this.barriers.flush(cmd, stack);
		this.indirect.record(cmd, stack, slot, source.offset(), max, local);
	}

	/** A pipeline layout with the given sets and, if the pass binds storage, set 3 after them (an empty set 2 in between if needed). */
	private long createPipelineLayout(PassObjects objects, long... setLayouts) {
		if (objects.storageSetLayout == 0L) {
			return createPipelineLayout(objects.def, setLayouts);
		}
		long[] sets = Arrays.copyOf(setLayouts, 4);
		for (int i = setLayouts.length; i < 3; i++) {
			if (this.emptySetLayout == 0L) {
				this.emptySetLayout = createSetLayout(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 0, VK_SHADER_STAGE_ALL);
			}
			sets[i] = this.emptySetLayout;
		}
		sets[3] = objects.storageSetLayout;
		return createPipelineLayout(objects.def, sets);
	}

	/** Binds set 3 of a pass that has storage, with its pipeline layout. */
	private void bindStorage(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, Bindings bindings, int parity, int bindPoint) {
		if (p.storageSetLayout != 0L) {
			vkCmdBindDescriptorSets(cmd, bindPoint, p.pipelineLayout, 3, stack.longs(bindings.storageSet[parity]), null);
		}
	}

	/** The colour outputs a pass that draws geometry starts with a clear: those no earlier pass wrote this frame. */
	private boolean[] cleared(Pass pass) {
		List<String> outputs = pass.colorOutputs();
		boolean[] clear = new boolean[outputs.size()];
		for (int i = 0; i < clear.length; i++) {
			clear[i] = this.pack.firstWriter(pass, outputs.get(i));
		}
		return clear;
	}

	private long createRenderPass(Pass pass, int sceneFormat, boolean clear) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int count = pass.outputs().size();
			VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(count, stack);
			VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(count, stack);
			for (int i = 0; i < count; i++) {
				String out = pass.outputs().get(i);
				int format = out.equals(PackDefinition.SCENE_COLOR) ? sceneFormat : format(out).vkFormat();
				attachments.get(i)
					.format(format)
					.samples(VK_SAMPLE_COUNT_1_BIT)
					.loadOp(clear && this.pack.firstWriter(pass, out) ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
					.storeOp(VK_ATTACHMENT_STORE_OP_STORE)
					.stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
					.stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
					.initialLayout(VK_IMAGE_LAYOUT_GENERAL)
					.finalLayout(VK_IMAGE_LAYOUT_GENERAL);
				refs.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_GENERAL);
			}
			VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
			subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(count).pColorAttachments(refs);
			VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments).pSubpasses(subpass);
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateRenderPass(this.vk, info, null, out), "vkCreateRenderPass");
			long renderPass = out.get(0);
			this.staticDestroyers.add(() -> vkDestroyRenderPass(this.vk, renderPass, null));
			return renderPass;
		}
	}

	private void createFullscreenPipeline(PassObjects objects, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		ProgramStages stages = builds.stages(objects.def.program(), compiler, passInterface(objects.def));
		builds.add(() -> fullscreenPipeline(objects.def, stages, objects.pipelineLayout, objects.renderPass), pipeline -> objects.pipeline = pipeline);
	}

	private long fullscreenPipeline(Pass pass, ProgramStages stages, long layout, long renderPass) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
			VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL)
				.cullMode(VK_CULL_MODE_NONE)
				.frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
				.lineWidth(1.0F);
			VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
				.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
				.pAttachments(Blending.states(stack, pass, pass.program(), PackDefinition.Blend.OFF));
			VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
				.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

			VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default()
				.pVertexInputState(vertexInput)
				.pViewportState(viewport)
				.pRasterizationState(raster)
				.pMultisampleState(multisample)
				.pColorBlendState(blend)
				.pDynamicState(dynamic)
				.layout(layout)
				.renderPass(renderPass)
				.subpass(0);
			stages.apply(info.get(0), stack, specialization(stack), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			LongBuffer out = stack.mallocLong(1);
			int result = Pipelines.graphics(this.vk, info, out);
			if (result != VK_SUCCESS) {
				throw new PackError(pass.fragment(), "pass '" + pass.name() + "': vkCreateGraphicsPipelines failed (VkResult " + result + ")");
			}
			return out.get(0);
		}
	}

	// ---------------------------------------------------------------- size-dependent state

	/** A resource's scale with the pack's option values. */
	private float scale(Resource r) {
		return this.scales.getOrDefault(r.name(), 1.0F);
	}

	/** Nothing writes it now, so it is all of one colour: a single texel does, unless a shader looks at texels or at the size. */
	private boolean oneTexel(String resource) {
		return this.pack.unwritten().contains(resource) && !this.texelResources.contains(resource) && !this.storageResources.contains(resource)
			&& !resource.equals(this.pack.finalResource());
	}

	private static int scaled(int size, float scale) {
		return Math.max(1, (int) Math.floor(size * scale));
	}

	/** (Re)creates the screen-sized resources when the window size or the game's main target changed. */
	private void ensureSized(RenderTarget scene, RenderTarget hand, RenderTarget display) {
		GpuTextureView sceneColor = scene.getColorTextureView();
		GpuTextureView sceneDepth = scene.getDepthTextureView();
		GpuTextureView displayColor = display.getColorTextureView();
		GpuTextureView handDepth = hand.getDepthTextureView();
		GpuTextureView sky = this.skyTarget != null ? this.skyTarget.getColorTextureView() : null;
		GpuTextureView atlas = this.rays != null ? RayScene.atlas() : null;
		if (atlas == this.boundAtlas && sceneColor == this.boundSceneColor && sceneDepth == this.boundSceneDepth && handDepth == this.boundHandDepth && sky == this.boundSky
			&& displayColor == this.boundDisplayColor && scene.width == this.screenWidth && scene.height == this.screenHeight
			&& display.width == this.displayWidth && display.height == this.displayHeight) {
			return;
		}
		PackDefinition.Screen screen = new PackDefinition.Screen(scene.width, scene.height, display.width, display.height);
		try {
			checkSizes(display.width, display.height);
			resolveCounts(screen);
		} catch (PackError e) {
			throw new IllegalStateException(e.getMessage(), e);
		}
		if (this.boundSceneColor != null) {
			vkDeviceWaitIdle(this.vk);
		}
		destroyAll(this.sizedDestroyers);
		this.images.clear();
		this.boundSceneColor = null;
		this.boundDisplayColor = null;
		this.boundSceneDepth = null;
		this.boundHandDepth = null;
		this.boundSky = null;
		this.boundAtlas = null;
		this.hasHistory = false;

		int w = scene.width;
		int h = scene.height;
		this.displayColorSync = scene == display ? this.sceneColorSync : new Barriers.State();
		for (PackDefinition.Buffer b : this.screenBuffers) {
			createBuffer(b, this.screenBytes.get(b.name()), this.sizedDestroyers);
		}
		for (int slot = 0; slot < this.indirectSources.size(); slot++) {
			this.indirect.source(slot, this.buffers.get(this.indirectSources.get(slot)).buffer());
		}
		for (Resource r : this.pack.resources()) {
			if (!this.usedResources.contains(r.name()) || r.file() != null) {
				continue;
			}
			int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
			if (this.attachmentResources.contains(r.name())) {
				usage |= VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
			}
			if (this.storageResources.contains(r.name())) {
				usage |= VK_IMAGE_USAGE_STORAGE_BIT;
			}
			int vkFormat = format(r.name()).vkFormat();
			int[] fixed = this.fixedSizes.get(r.name());
			boolean full = this.pack.displaySized().contains(r.name());
			int[] size = fixed != null ? fixed.clone() : new int[] {scaled(full ? display.width : w, scale(r)), scaled(full ? display.height : h, scale(r))};
			if (oneTexel(r.name())) {
				Arrays.fill(size, 1);
			}
			int depth = size.length > 2 ? size[2] : 1;
			int mips = r.mipmaps() != Mipmaps.NONE ? GpuImage.fullMipChain(size[0], size[1], depth) : 1;
			GpuImage[] pair = new GpuImage[r.history() ? 2 : 1];
			for (int i = 0; i < pair.length; i++) {
				GpuImage image = r.shadowSize()
					? GpuImage.create(this.device, this.shadowResolution, this.shadowResolution, vkFormat, usage, this.shadowLayered ? shadowCascades() : 0)
					: GpuImage.create(this.device, size[0], size[1], depth, r.volume(), vkFormat, usage, 0, mips);
				pair[i] = image;
				this.sizedDestroyers.add(() -> image.destroy(this.device));
				if (r.mipmaps() == Mipmaps.MANUAL) {
					image.trackLevels();
				}
			}
			this.images.put(r.name(), pair);
			this.hasHistory |= r.history();
		}
		if (this.shadow != null || this.usedResources.contains(PackDefinition.SHADOW_DEPTH) || this.usedResources.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)) {
			GpuImage depth = GpuImage.create(this.device, this.shadowResolution, this.shadowResolution, VK_FORMAT_D32_SFLOAT,
				VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
					| VK_IMAGE_USAGE_TRANSFER_DST_BIT,
				this.shadowLayered ? shadowCascades() : 0);
			this.sizedDestroyers.add(() -> depth.destroy(this.device));
			this.images.put(PackDefinition.SHADOW_DEPTH, new GpuImage[] {depth});
			// a translucent layer that does not blend needs a depth map to sort itself out, whether or not the pack reads it
			if (this.usedResources.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)
				|| this.shadow != null && this.shadow.hasTranslucentLayer() && !this.shadow.translucentTints()) {
				GpuImage translucent = GpuImage.create(this.device, this.shadowResolution, this.shadowResolution, VK_FORMAT_D32_SFLOAT,
					VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
					this.shadowLayered ? shadowCascades() : 0);
				this.sizedDestroyers.add(() -> translucent.destroy(this.device));
				this.images.put(PackDefinition.SHADOW_DEPTH_TRANSLUCENT, new GpuImage[] {translucent});
			}
		}
		if (this.translucentObjects != null) {
			GpuImage depth = GpuImage.create(this.device, w, h, this.depthFormat,
				VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
			this.sizedDestroyers.add(() -> depth.destroy(this.device));
			this.images.put(PackDefinition.TRANSLUCENT_DEPTH, new GpuImage[] {depth});
		}
		this.sceneDepthImage = ((VulkanGpuTexture) scene.getDepthTexture()).vkImage();

		long sceneColorView = ((VulkanGpuTextureView) sceneColor).vkImageView();
		long sceneDepthView = ((VulkanGpuTextureView) sceneDepth).vkImageView();
		this.displayColorView = ((VulkanGpuTextureView) displayColor).vkImageView();
		long handDepthView = ((VulkanGpuTextureView) handDepth).vkImageView();
		this.handDepthView = handDepthView;
		this.skyView = sky != null ? ((VulkanGpuTextureView) sky).vkImageView() : 0L;
		VkBridge.check(vkResetDescriptorPool(this.vk, this.descriptorPool, 0), "vkResetDescriptorPool");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (this.rays != null) {
				// beginFrame makes one, with the block atlas there is now
				this.frameSetScene = 0L;
			} else {
				this.frameSet = allocateSet(stack, this.frameSetLayout);
				writeFrameSet(stack);
			}
		}

		if (this.handCover != null) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				this.handCoverSet = allocateSet(stack, this.handCover.setLayout);
				VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack).sampler(this.samplerNearest).imageView(handDepthView)
					.imageLayout(VK_IMAGE_LAYOUT_GENERAL);
				VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
				write.get(0).sType$Default().dstSet(this.handCoverSet).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
					.pImageInfo(image);
				vkUpdateDescriptorSets(this.vk, write, null);
			}
		}

		for (PassObjects p : this.passes) {
			if (p.def.type() == PassType.UPSCALE) {
				if (this.fsr != null) {
					Fsr.Views[] views = {upscaleViews(p.def, 0, sceneColorView, sceneDepthView), upscaleViews(p.def, 1, sceneColorView, sceneDepthView)};
					this.fsr.resize(w, h, display.width, display.height, views, this.sizedDestroyers);
				}
				continue;
			}
			for (int i = 0; i < p.bindings.length; i++) {
				Bindings b = p.bindings[i];
				b.skipped = missesLevel(p.def, i);
				if (b.skipped) {
					if (this.loggedLevels.add(p.def.name())) {
						LumarisClient.LOGGER.info("[Lumaris] Pack '{}': pass '{}' uses mip levels that its resources do not have at {}x{}, those repetitions are skipped",
							this.pack.id(), p.def.name(), w, h);
					}
					continue;
				}
				if (p.invocations != null) {
					b.width = p.invocations[0];
					b.height = p.invocations[1];
					b.depth = p.invocations[2];
				} else {
					String first = p.def.outputs().getFirst();
					GpuImage target = first.equals(PackDefinition.SCENE_COLOR) ? null : this.images.get(first)[0];
					int level = p.def.outputMip(first).at(i);
					b.width = target == null ? display.width : Math.max(1, target.width >> level);
					b.height = target == null ? display.height : Math.max(1, target.height >> level);
					b.depth = target == null ? 1 : target.volume ? Math.max(1, target.depth >> level) : target.layers;
				}
				for (int parity = 0; parity < 2; parity++) {
					createPassBindings(p, i, parity, sceneColorView, sceneDepthView);
				}
			}
		}
		if (this.hand != null && this.terrainObjects != null) {
			List<String> outputs = this.terrainObjects.def.outputs();
			long[][] views = new long[2][outputs.size()];
			for (int parity = 0; parity < 2; parity++) {
				for (int i = 0; i < outputs.size(); i++) {
					views[parity][i] = image(outputs.get(i), parity).targetView;
				}
			}
			this.hand.createFramebuffers(views, sceneColorView, handDepthView, w, h, this.sizedDestroyers);
		}
		if (this.translucentHand != null && this.translucentObjects != null) {
			List<String> outputs = this.translucentObjects.def.colorOutputs();
			long[][] views = new long[2][outputs.size()];
			for (int parity = 0; parity < 2; parity++) {
				for (int i = 0; i < outputs.size(); i++) {
					views[parity][i] = image(outputs.get(i), parity).targetView;
				}
			}
			this.translucentHand.createFramebuffers(views, sceneColorView, handDepthView, w, h, this.sizedDestroyers);
		}

		float mipBias = this.fsr != null ? Fsr.mipBias(w, display.width) : 0.0F;
		for (TerrainDraw draw : new TerrainDraw[] {this.terrain, this.translucentTerrain}) {
			if (draw != null) {
				draw.mipBias = mipBias;
			}
		}
		this.screenWidth = w;
		this.screenHeight = h;
		this.displayWidth = display.width;
		this.displayHeight = display.height;
		this.boundSceneColor = sceneColor;
		this.boundDisplayColor = displayColor;
		this.boundSceneDepth = sceneDepth;
		this.boundHandDepth = handDepth;
		this.boundSky = sky;
		this.boundAtlas = atlas;
		this.needsInit = true;
		this.parity = 0;
	}

	/**
	 * True if this repetition cannot run at the current window size: it writes a level that does not exist, or it reads one that does not
	 * exist and would get the level it writes instead (reads stop at the smallest level, see {@link GpuImage#view}).
	 */
	private boolean missesLevel(Pass pass, int iteration) {
		Map<String, Integer> written = new HashMap<>();
		for (String out : pass.outputs()) {
			if (this.images.containsKey(out)) {
				written.put(out, pass.outputMip(out).at(iteration));
			}
		}
		for (PackDefinition.Storage storage : pass.storage()) {
			if (storage.write() && this.images.containsKey(storage.resource())) {
				written.put(storage.resource(), storage.mip().at(iteration));
			}
		}
		for (Map.Entry<String, Integer> write : written.entrySet()) {
			if (write.getValue() >= image(write.getKey(), 0).mipLevels) {
				return true;
			}
		}
		for (Input input : pass.inputs()) {
			Integer level = written.get(input.resource());
			if (level != null && input.mip().at(iteration) > level && level == image(input.resource(), 0).mipLevels - 1) {
				return true;
			}
		}
		return false;
	}

	/** The image a pass sees under {@code name} in a frame of the given parity ({@code prev:x} is the other image of x's pair). */
	private GpuImage image(String name, int parity) {
		GpuImage file = this.fileImages.get(name);
		if (file != null) {
			return file;
		}
		boolean previous = name.startsWith(PackDefinition.PREV_PREFIX);
		GpuImage[] pair = this.images.get(previous ? name.substring(PackDefinition.PREV_PREFIX.length()) : name);
		return pair[(parity + (previous ? 1 : 0)) % pair.length];
	}

	private void createPassBindings(PassObjects p, int iteration, int parity, long sceneColorView, long sceneDepthView) {
		Pass pass = p.def;
		Bindings b = p.bindings[iteration];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			b.inputSet[parity] = allocateSet(stack, p.inputSetLayout);
			int inputCount = pass.inputs().size();
			if (inputCount > 0) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(inputCount, stack);
				for (int i = 0; i < inputCount; i++) {
					Input input = pass.inputs().get(i);
					long view = inputView(stack, input, iteration, parity, sceneColorView, sceneDepthView);
					long sampler = input.compare() ? this.samplerShadow
						: this.inputSamplers.get(samplerKey(input.nearest() || this.nearestOnly.contains(input.baseName()), input.wrap()));
					VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack)
						.sampler(sampler)
						.imageView(view)
						.imageLayout(VK_IMAGE_LAYOUT_GENERAL);
					writes.get(i).sType$Default().dstSet(b.inputSet[parity]).dstBinding(i)
						.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(imageInfo);
				}
				vkUpdateDescriptorSets(this.vk, writes, null);
			}

			if (p.storageSetLayout != 0L) {
				b.storageSet[parity] = allocateSet(stack, p.storageSetLayout);
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(pass.storage().size(), stack);
				for (int i = 0; i < pass.storage().size(); i++) {
					PackDefinition.Storage storage = pass.storage().get(i);
					String name = storage.resource();
					StorageBuffer buffer = this.buffers.get(name);
					VkWriteDescriptorSet write = writes.get(i).sType$Default().dstSet(b.storageSet[parity]).dstBinding(i).descriptorCount(1);
					if (buffer != null) {
						write.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
							.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.buffer()).offset(0).range(VK_WHOLE_SIZE));
					} else {
						long view = image(name, parity).view(this.device, stack, storage.mip().at(iteration));
						write.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
							.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
					}
				}
				vkUpdateDescriptorSets(this.vk, writes, null);
			}

			if (pass.type() == PassType.COMPUTE) {
				b.outputSet[parity] = allocateSet(stack, p.outputSetLayout);
				int outputCount = pass.outputs().size();
				if (outputCount > 0) {
					VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(outputCount, stack);
					for (int i = 0; i < outputCount; i++) {
						String out = pass.outputs().get(i);
						VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack)
							.imageView(image(out, parity).view(this.device, stack, pass.outputMip(out).at(iteration)))
							.imageLayout(VK_IMAGE_LAYOUT_GENERAL);
						writes.get(i).sType$Default().dstSet(b.outputSet[parity]).dstBinding(i)
							.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).pImageInfo(imageInfo);
					}
					vkUpdateDescriptorSets(this.vk, writes, null);
				}
			} else {
				boolean terrainPass = pass.type() == PassType.TERRAIN;
				boolean translucentPass = pass.type() == PassType.TRANSLUCENT;
				List<String> colors = pass.colorOutputs();
				boolean shadowPass = pass.type() == PassType.SHADOW;
				LongBuffer attachments = stack.mallocLong(colors.size() + (terrainPass || translucentPass || shadowPass ? 1 : 0));
				for (int i = 0; i < colors.size(); i++) {
					String out = colors.get(i);
					attachments.put(i, out.equals(PackDefinition.SCENE_COLOR) ? this.displayColorView
						: image(out, parity).view(this.device, stack, pass.outputMip(out).at(iteration)));
				}
				if (terrainPass) {
					attachments.put(colors.size(), sceneDepthView);
				} else if (translucentPass) {
					attachments.put(colors.size(), image(PackDefinition.TRANSLUCENT_DEPTH, parity).view);
				}
				if (shadowPass) {
					// one framebuffer per cascade, each on its own layer of shadow_depth and the shadow colour targets
					GpuImage depth = image(PackDefinition.SHADOW_DEPTH, parity);
					GpuImage translucent = this.images.containsKey(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)
						? image(PackDefinition.SHADOW_DEPTH_TRANSLUCENT, parity) : null;
					p.layerFramebuffers[parity] = new long[shadowCascades()];
					p.translucentFramebuffers[parity] = translucent != null ? new long[shadowCascades()] : null;
					for (int c = 0; c < shadowCascades(); c++) {
						for (int i = 0; i < colors.size(); i++) {
							GpuImage color = image(colors.get(i), parity);
							attachments.put(i, color.layerViews.length > 0 ? color.layerViews[c] : color.view);
						}
						attachments.put(colors.size(), depth.layerViews.length > 0 ? depth.layerViews[c] : depth.view);
						p.layerFramebuffers[parity][c] = createFramebuffer(stack, p, b, attachments);
						if (translucent != null) {
							attachments.put(colors.size(), translucent.layerViews.length > 0 ? translucent.layerViews[c] : translucent.view);
							p.translucentFramebuffers[parity][c] = createFramebuffer(stack, p, b, attachments);
						}
					}
					b.framebuffer[parity] = p.layerFramebuffers[parity][0];
				} else {
					b.framebuffer[parity] = createFramebuffer(stack, p, b, attachments);
				}
			}
		}
	}

	private long createFramebuffer(MemoryStack stack, PassObjects p, Bindings b, LongBuffer attachments) {
		VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack).sType$Default()
			.renderPass(p.renderPass)
			.pAttachments(attachments)
			.width(b.width)
			.height(b.height)
			.layers(1);
		LongBuffer fb = stack.mallocLong(1);
		VkBridge.check(vkCreateFramebuffer(this.vk, info, null, fb), "vkCreateFramebuffer");
		long framebuffer = fb.get(0);
		this.sizedDestroyers.add(() -> vkDestroyFramebuffer(this.vk, framebuffer, null));
		return framebuffer;
	}

	private long allocateSet(MemoryStack stack, long layout) {
		VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
			.descriptorPool(this.descriptorPool)
			.pSetLayouts(stack.longs(layout));
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(vkAllocateDescriptorSets(this.vk, info, out), "vkAllocateDescriptorSets");
		return out.get(0);
	}

	// ---------------------------------------------------------------- per frame

	private Barriers.State syncOf(String name, int parity, int level) {
		return switch (name) {
			case PackDefinition.SCENE_COLOR -> this.sceneColorSync;
			case PackDefinition.SCENE_DEPTH -> this.sceneDepthSync;
			case PackDefinition.HAND_DEPTH -> this.handDepthSync;
			case PackDefinition.SKY_COLOR -> this.skySync;
			default -> this.buffers.containsKey(name) ? this.buffers.get(name).sync() : image(name, parity).sync(level);
		};
	}

	/**
	 * First Lumaris work of a frame, at the start of {@code cmd}: (re)creates sized resources, clears what must be cleared and uploads the
	 * frame uniforms. Then {@link #recordWorld} and/or {@link #recordPost} follow, in the same or in later command buffers.
	 *
	 * @param scene what the game draws the world into this frame
	 * @param display the game's image of the window's size, where the result goes; {@code scene} itself unless the world is drawn smaller
	 */
	public void beginFrame(VkCommandBuffer cmd, RenderTarget scene, RenderTarget hand, RenderTarget display, FrameData frame) {
		ensureSized(scene, hand, display);
		int parity = this.parity;
		this.terrainDrawn = false;
		this.entitiesDrawn = false;
		if (this.handMotion != null) {
			this.handMotion.beginFrame();
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			// waits for the game's work so far and for our own work of the previous frames
			VkBridge.fullBarrier(cmd);
			if (frame.historyReset) {
				// what earlier frames left is about another place: prev: starts from zeros again
				this.needsInit = true;
				frame.historyReset = false;
			}
			frame.historyValid = !this.needsInit;
			boolean reset = this.needsInit;
			if (this.needsInit) {
				initImages(cmd, stack);
				if (this.shadowCascades != null) {
					this.shadowCascades.invalidate();
				}
				this.needsInit = false;
			}
			resetSyncs();
			if (this.rays != null) {
				GpuProfiler.mark(cmd, GpuProfiler.RAYS);
				this.rays.update(cmd, frame, this.rayDraws, this.raySelfDraws);
				GpuProfiler.mark(cmd, GpuProfiler.RAYS_END);
				// the game's buffers behind them are only good for this frame
				this.rayDraws = List.of();
				this.raySelfDraws = List.of();
				if (rayEntityDistance() > 0 || this.frameSetScene != this.rays.handle()) {
					nextFrameSet(stack);
				}
			}
			if (this.voxels != null) {
				this.voxels.update(cmd, frame);
			}
			if (this.worldEntities != null) {
				this.worldEntities.update(cmd, frame);
			}
			if (this.worldParticles != null) {
				this.worldParticles.update(cmd, frame);
			}
			frame.width = this.screenWidth;
			frame.height = this.screenHeight;
			frame.displayWidth = this.displayWidth;
			frame.displayHeight = this.displayHeight;
			updateShadowFrustum(frame);
			decideUpdates(frame, reset);
			frame.write(this.frameBytes);
			if (this.motionEntities != null) {
				EntityMotion.write(this.frameBytes, FrameData.SIZE);
			}
			vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, this.frameBytes);
			if (this.terrain != null) {
				this.terrain.updateUniforms(cmd, frame.drawProjection, frame.view, frame);
			}
			if (this.shadow != null) {
				for (int c = 0; c < shadowCascades(); c++) {
					this.shadow.updateUniforms(cmd, frame.shadowCascadeProjection[c], frame.shadowCascadeView[c], frame, c);
				}
			}
			if (this.hand != null) {
				this.hand.updateUniforms(cmd, frame);
			}
			if (this.translucentTerrain != null) {
				this.translucentTerrain.updateUniforms(cmd, frame.drawProjection, frame.view, frame);
			}
			if (this.translucentHand != null) {
				this.translucentHand.updateUniforms(cmd, frame);
			}
			if (this.sky != null) {
				this.sky.updateUniforms(cmd, frame.drawProjection, frame.view);
			}
			for (GameDraw game : this.gameDraws.values()) {
				game.updateUniforms(cmd, frame.drawProjection, frame.view);
			}
			for (Resource r : this.pack.resources()) {
				if (r.clear() != null && this.usedResources.contains(r.name()) && !this.pack.unwritten().contains(r.name())) {
					clearImage(cmd, stack, image(r.name(), parity).image, r.clear(), format(r.name()).numbers());
				}
			}
			for (StorageBuffer buffer : this.buffers.values()) {
				if (buffer.clear()) {
					vkCmdFillBuffer(cmd, buffer.buffer(), 0, VK_WHOLE_SIZE, 0);
				}
			}
			VkBridge.fullBarrier(cmd);
		}
	}

	/** Fills the shadow matrices of {@code frame} from its camera and light. */
	public void updateShadowFrustum(FrameData frame) {
		Minecraft mc = Minecraft.getInstance();
		if (this.shadow == null || this.shadowSettings == null || mc.level == null) {
			ShadowFrustum.disable(frame);
			return;
		}
		float visible = ShadowFrustum.visibleDistance(mc.options.getEffectiveRenderDistance(), frame.cameraY - mc.level.getSeaLevel());
		// in steps, and down only by more than one: another scale of the maps moves the edges of all shadows a little
		if (this.shadowLayout == null || visible > this.shadowVisible || visible < this.shadowVisible - 32.0F) {
			this.shadowVisible = (float) Math.ceil(visible / 16.0F) * 16.0F;
			this.shadowLayout = this.shadowSettings.within(this.shadowVisible);
		}
		ShadowFrustum.update(frame, this.shadowLayout, this.shadowCascades);
	}

	/** The world slot, inside the game's frame before its main pass: shadow and terrain passes. Ends with a full barrier. */
	public void recordWorld(VkCommandBuffer cmd, FrameData frame) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			GpuProfiler.mark(cmd, GpuProfiler.WORLD);
			resetSyncs();
			for (PassObjects p : this.passes) {
				if (this.pack.inWorldSlot(p.def)) {
					runPass(cmd, stack, p, frame);
				}
			}
			GpuProfiler.mark(cmd, GpuProfiler.WORLD_END);
			// hands the game's depth (and our targets) over to the game's main pass
			VkBridge.fullBarrier(cmd);
		}
	}

	/**
	 * The hand slot, after {@link #recordWorld} and the game's main pass, before the game draws the first-person hand: the hand
	 * program draws {@code draws} into the terrain pass's outputs and hand_depth. Only when {@link #drawsHand()}.
	 */
	public void recordHand(VkCommandBuffer cmd) {
		HandDraw hand = this.hand;
		PassObjects terrain = this.terrainObjects;
		List<EntityCapture.Draw> draws = this.handDraws;
		if (hand == null || terrain == null) {
			return;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			// the game's work so far: the hand's vertex upload, its depth clear
			VkBridge.fullBarrier(cmd);
			GpuProfiler.mark(cmd, GpuProfiler.HAND);
			if (this.handMotion != null) {
				this.handMotion.remember(cmd, stack, draws);
			}
			hand.record(cmd, stack, draws, this.frameSet, terrain.bindings[0].inputSet[this.parity], this.parity, this.samplerLinear, this.samplerNearest);
			GpuProfiler.mark(cmd, GpuProfiler.HAND_END);
			this.handDraws = List.of();
			this.handDrawn = true;
			VkBridge.fullBarrier(cmd);
			// the hand drew over the terrain pass's outputs
			boolean mipmaps = false;
			for (String out : terrain.def.outputs()) {
				if (this.pack.resource(out).mipmaps() == Mipmaps.AUTO) {
					resetSyncs();
					generateMipmaps(cmd, stack, image(out, this.parity));
					mipmaps = true;
				}
			}
			if (mipmaps) {
				VkBridge.fullBarrier(cmd);
			}
		}
	}

	/** The post slot, after the game's world and hand: every other pass and the final copy into {@code display}. */
	public void recordPost(VkCommandBuffer cmd, RenderTarget scene, RenderTarget display, FrameData frame) {
		this.sceneColorImage = ((VulkanGpuTexture) scene.getColorTexture()).vkImage();
		long displayImage = ((VulkanGpuTexture) display.getColorTexture()).vkImage();
		int parity = this.parity;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBridge.fullBarrier(cmd);
			GpuProfiler.mark(cmd, GpuProfiler.PACK);
			resetSyncs();
			String finalName = this.pack.finalResource();
			if (finalName == null && scene != display) {
				// the pass that writes scene_color may leave some of the game's picture
				blit(cmd, stack, this.sceneColorSync, this.sceneColorImage, scene.width, scene.height, this.displayColorSync, displayImage, false);
			}
			for (PassObjects p : this.passes) {
				if (!this.pack.inWorldSlot(p.def)) {
					runPass(cmd, stack, p, frame);
				}
			}

			if (finalName != null) {
				GpuImage src = image(finalName, parity);
				blit(cmd, stack, src.sync, src.image, src.width, src.height, this.displayColorSync, displayImage, this.nearestOnly.contains(finalName));
			}

			GpuProfiler.mark(cmd, GpuProfiler.PACK_END);
			// hands scene_color back to the game for its outlines, post effects and the GUI
			VkBridge.fullBarrier(cmd);
		}

		int barrierCount = this.barriers.takeEmittedCount();
		if (!this.loggedSchedule) {
			this.loggedSchedule = true;
			List<String> world = new ArrayList<>();
			List<String> post = new ArrayList<>();
			for (PassObjects p : this.passes) {
				(this.pack.inWorldSlot(p.def) ? world : post).add(p.def.name());
			}
			LumarisClient.LOGGER.info("[Lumaris] Pack '{}': {}pass order {}, {} barriers between passes", this.pack.id(),
				world.isEmpty() ? "" : "before the game's main pass " + world + ", after the frame ", post, barrierCount);
		}
		this.translucentDraws = List.of();
		this.handTranslucentDraws = List.of();
		this.handDrawn = false;
		if (this.hasHistory) {
			this.parity ^= 1;
		}
	}

	/** Copies a whole image into one of the display's size. */
	private void blit(VkCommandBuffer cmd, MemoryStack stack, Barriers.State srcSync, long src, int width, int height, Barriers.State dstSync, long dst,
		boolean nearest) {
		this.barriers.read(srcSync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
		this.barriers.write(dstSync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
		this.barriers.flush(cmd, stack);
		VkBridge.blit(cmd, stack, src, width, height, dst, this.displayWidth, this.displayHeight, nearest);
	}

	private Fsr.Views upscaleViews(Pass pass, int parity, long sceneColorView, long sceneDepthView) {
		Input color = pass.inputs().getFirst();
		Input reactive = pass.upscaleInput("reactive");
		Input motion = pass.upscaleInput("motion");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			return new Fsr.Views(inputView(stack, color, 0, parity, sceneColorView, sceneDepthView), sceneDepthView, this.handDepthView,
				motion != null ? inputView(stack, motion, 0, parity, sceneColorView, sceneDepthView) : image(PackDefinition.MOTION, parity).view,
				reactive != null ? inputView(stack, reactive, 0, parity, sceneColorView, sceneDepthView) : 0L,
				image(pass.outputs().getFirst(), parity).targetView);
		}
	}

	private long inputView(MemoryStack stack, Input input, int iteration, int parity, long sceneColorView, long sceneDepthView) {
		return switch (input.resource()) {
			case PackDefinition.SCENE_COLOR -> sceneColorView;
			case PackDefinition.SCENE_DEPTH -> sceneDepthView;
			case PackDefinition.HAND_DEPTH -> this.handDepthView;
			case PackDefinition.SKY_COLOR -> this.skyView;
			default -> image(input.resource(), parity).view(this.device, stack, input.mip().at(iteration));
		};
	}

	private void recordUpscale(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, FrameData frame) {
		if (this.fsr == null) {
			String from = p.def.inputs().getFirst().resource();
			GpuImage src = image(from, this.parity);
			GpuImage dst = image(p.def.outputs().getFirst(), this.parity);
			blit(cmd, stack, src.sync, src.image, src.width, src.height, dst.sync, dst.image, this.nearestOnly.contains(from));
			return;
		}
		for (Input input : p.def.inputs()) {
			this.barriers.read(syncOf(input.resource(), this.parity, 0), VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
		}
		this.barriers.write(syncOf(p.def.outputs().getFirst(), this.parity, 0), VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
		this.barriers.flush(cmd, stack);
		this.fsr.record(cmd, frame, this.parity, !frame.historyValid);
	}

	/** Every command buffer of ours starts after a full barrier, so nothing written before it needs tracking. */
	private void resetSyncs() {
		this.sceneColorSync.reset();
		this.displayColorSync.reset();
		this.sceneDepthSync.reset();
		this.handDepthSync.reset();
		this.skySync.reset();
		for (GpuImage[] pair : this.images.values()) {
			for (GpuImage image : pair) {
				image.resetSync();
			}
		}
		for (StorageBuffer buffer : this.buffers.values()) {
			buffer.sync().reset();
		}
	}

	private void runPass(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, FrameData frame) {
		if (p.cache != null) {
			if (!p.cache.due) {
				// what it wrote last time stays, mipmaps included
				GpuProfiler.mark(cmd, GpuProfiler.PASS_PREFIX + p.def.name());
				return;
			}
			p.cache.due = false;
			ranCached(p.cache, frame);
		}
		if (p.def.type() == PassType.UPSCALE) {
			recordUpscale(cmd, stack, p, frame);
			GpuProfiler.mark(cmd, GpuProfiler.PASS_PREFIX + p.def.name());
			return;
		}
		for (int i = 0; i < p.def.iterations(); i++) {
			if (p.bindings(i).skipped) {
				continue;
			}
			try (MemoryStack iteration = stack.push()) {
				runIteration(cmd, iteration, p, i, frame);
			}
		}
		for (String out : p.def.writes()) {
			Resource r = this.pack.resource(out);
			if (r != null && r.mipmaps() == Mipmaps.AUTO && this.pack.readAfter(p.def, out)) {
				generateMipmaps(cmd, stack, image(out, this.parity));
			}
		}
		GpuProfiler.mark(cmd, GpuProfiler.PASS_PREFIX + p.def.name());
	}

	private void runIteration(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, int iteration, FrameData frame) {
		int parity = this.parity;
		recordIndirect(cmd, stack, p, parity);
		boolean compute = p.def.type() == PassType.COMPUTE;
		boolean shadowPass = p.def.type() == PassType.SHADOW;
		if (p.def.type() == PassType.TERRAIN) {
			this.barriers.write(this.sceneDepthSync, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
				VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
		}
		boolean translucentPass = p.def.type() == PassType.TRANSLUCENT;
		if (translucentPass) {
			copySceneDepth(cmd, stack, image(PackDefinition.TRANSLUCENT_DEPTH, parity));
			if (coversHand()) {
				this.barriers.read(this.handDepthSync, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
			}
		}
		int readStages = compute ? VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT : this.graphicsStages;
		for (Input input : p.def.inputs()) {
			if (PackDefinition.isGameResource(input.resource())) {
				this.barriers.read(syncOf(input.resource(), parity, 0), readStages, VK_ACCESS_SHADER_READ_BIT);
			} else {
				image(input.resource(), parity).read(this.barriers, input.mip().at(iteration), readStages);
			}
		}
		for (PackDefinition.Storage storage : p.def.storage()) {
			Barriers.State state = syncOf(storage.resource(), parity, storage.mip().at(iteration));
			if (storage.write()) {
				this.barriers.write(state, readStages, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
			} else {
				this.barriers.read(state, readStages, VK_ACCESS_SHADER_READ_BIT);
			}
		}
		for (String out : p.def.outputs()) {
			if (out.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
				continue;
			}
			Barriers.State state = out.equals(PackDefinition.SCENE_COLOR) ? this.displayColorSync : syncOf(out, parity, p.def.outputMip(out).at(iteration));
			if (compute) {
				this.barriers.write(state, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
			} else if (shadowPass && (out.equals(PackDefinition.SHADOW_DEPTH) || out.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT))) {
				this.barriers.write(state, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
					VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
			} else {
				this.barriers.write(state, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
					VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
			}
		}
		this.barriers.flush(cmd, stack);
		if (p.def.repeat() != null) {
			vkCmdPushConstants(cmd, p.pipelineLayout, repeatStages(p.def), 0, stack.ints(iteration, p.def.iterations()));
		}
		Bindings b = p.bindings(iteration);
		recordPass(cmd, stack, p, b, parity, frame);
		if (translucentPass && this.translucentHand != null && !this.handTranslucentDraws.isEmpty()) {
			this.barriers.read(this.handDepthSync, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
				VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
			for (String out : p.def.colorOutputs()) {
				this.barriers.write(syncOf(out, parity, 0), VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
					VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
			}
			this.barriers.flush(cmd, stack);
			this.translucentHand.record(cmd, stack, this.handTranslucentDraws, this.frameSet, b.inputSet[parity], parity, this.samplerLinear,
				this.samplerNearest);
		}
	}

	private boolean coversHand() {
		return this.handCover != null && this.handDrawn;
	}

	/** translucent_depth starts each frame as a copy of scene_depth (the opaque world, the game's overlay geometry and the hand). */
	private void copySceneDepth(VkCommandBuffer cmd, MemoryStack stack, GpuImage target) {
		this.barriers.read(this.sceneDepthSync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
		this.barriers.write(target.sync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
		this.barriers.flush(cmd, stack);
		VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
		region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
		region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
		region.extent().set(target.width, target.height, 1);
		vkCmdCopyImage(cmd, this.sceneDepthImage, VK_IMAGE_LAYOUT_GENERAL, target.image, VK_IMAGE_LAYOUT_GENERAL, region);
		this.barriers.write(target.sync, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
	}

	/** Tells the draws of a world pass which set 3 (the pass's storage) to bind in this frame. */
	private void useStorage(PassObjects p, int parity) {
		long set = p.bindings[0].storageSet[parity];
		switch (p.def.type()) {
			case TERRAIN -> {
				this.terrain.storageSet = set;
				if (this.entities != null) {
					this.entities.storageSet = set;
				}
				if (this.hand != null) {
					this.hand.storageSet(set);
				}
			}
			case SHADOW -> {
				this.shadow.storageSet = set;
				if (this.shadowEntities != null) {
					this.shadowEntities.storageSet = set;
				}
			}
			case TRANSLUCENT -> {
				this.translucentTerrain.storageSet = set;
				if (this.translucentEntities != null) {
					this.translucentEntities.storageSet = set;
				}
				if (this.translucentHand != null) {
					this.translucentHand.storageSet(set);
				}
				for (GameDraw game : this.gameDraws.values()) {
					game.storageSet = set;
				}
			}
			default -> {
			}
		}
	}

	private void recordPass(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, Bindings b, int parity, FrameData frame) {
		useStorage(p, parity);
		if (p.def.type() == PassType.COMPUTE) {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.pipeline);
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.pipelineLayout, 0,
				p.storageSetLayout != 0L ? stack.longs(this.frameSet, b.inputSet[parity], b.outputSet[parity], b.storageSet[parity])
					: stack.longs(this.frameSet, b.inputSet[parity], b.outputSet[parity]), null);
			if (p.indirectSlot >= 0) {
				vkCmdDispatchIndirect(cmd, this.indirect.buffer(), IndirectCommands.offset(p.indirectSlot));
				return;
			}
			int[] per = p.invocations != null ? p.perGroup : p.localSize;
			int gx = (b.width + per[0] - 1) / per[0];
			int gy = (b.height + per[1] - 1) / per[1];
			int gz = (b.depth + per[2] - 1) / per[2];
			vkCmdDispatch(cmd, gx, gy, gz);
			return;
		}
		if (p.def.type() == PassType.SHADOW) {
			recordShadow(cmd, stack, p, parity, frame);
			return;
		}
		boolean terrainPass = p.def.type() == PassType.TERRAIN;
		boolean translucentPass = p.def.type() == PassType.TRANSLUCENT;
		boolean skyPass = p.def.type() == PassType.SKY;
		TerrainDraw.PreparedExternal preparedExternal = null;
		if (terrainPass && this.terrain != null && this.terrain.usesExternal()) {
			preparedExternal = this.terrain.prepareExternal(frame, null);
		}
		// translucent terrain only where the terrain pass took the opaque terrain this frame: the game skips its own then
		boolean translucentTerrain = translucentPass && this.translucentTerrain != null && this.terrainDrawn;
		if (translucentTerrain && this.translucentTerrain.usesExternal()) {
			preparedExternal = this.translucentTerrain.prepareExternal(frame, null);
		}
		VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack).sType$Default()
			.renderPass(p.renderPass)
			.framebuffer(b.framebuffer[parity]);
		begin.renderArea().extent().set(b.width, b.height);
		if (terrainPass || translucentPass) {
			// terrain targets start empty every frame (0 means "no terrain here"), and so does the game's depth (0 is the far plane);
			// translucent layers start transparent, their depth is loaded
			begin.pClearValues(VkClearValue.calloc(p.def.outputs().size() + 1, stack));
		} else if (skyPass) {
			begin.pClearValues(VkClearValue.calloc(p.def.outputs().size(), stack));
		}
		vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
		VkViewport.Buffer viewport = VkViewport.calloc(1, stack).x(0).y(0).width(b.width).height(b.height).minDepth(0).maxDepth(1);
		vkCmdSetViewport(cmd, 0, viewport);
		VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
		scissor.get(0).extent().set(b.width, b.height);
		vkCmdSetScissor(cmd, 0, scissor);
		if (!skyPass) {
			// the sky pass's program binds its own sets
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(this.frameSet, b.inputSet[parity]), null);
		}
		if (terrainPass && this.terrain != null) {
			boolean drawn;
			if (this.terrain.usesExternal()) {
				drawn = preparedExternal != null;
				if (drawn) {
					this.terrain.drawExternal(cmd, stack, p.pipelineLayout, this.samplerLinear, preparedExternal);
				}
			} else {
				drawn = this.terrain.drawCaptured(cmd, stack, p.pipelineLayout, this.samplerLinear);
			}
			this.terrainDrawn = drawn;
			if (this.entities != null) {
				this.entities.draw(cmd, stack, this.entityDraws, this.frameSet, b.inputSet[parity], this.terrain.uniformBuffer, TerrainDraw.UNIFORM_SIZE,
					this.samplerLinear, this.samplerNearest);
				this.entitiesDrawn = true;
			}
			drawGenerated(cmd, stack, p, this.terrain, b.inputSet[parity], 0);
			if (this.modelDepth != null) {
				this.modelDepth.draw(cmd, stack, this.translucentDraws, this.frameSet, b.inputSet[parity], this.terrain.uniformBuffer, TerrainDraw.UNIFORM_SIZE,
					this.samplerLinear, this.samplerNearest);
			}
		} else if (skyPass) {
			if (this.sky != null) {
				this.sky.draw(cmd, stack, GameCapture.draws(GameCategory.SKY), this.frameSet, b.inputSet[parity], this.samplerLinear, this.samplerNearest);
			}
		} else if (translucentPass) {
			// the game's order: opaque particles, translucent models, translucent terrain back to front, translucent particles, clouds, weather
			if (coversHand()) {
				this.handCover.cover(cmd, stack, this.handCoverSet);
			}
			List<GameCapture.Draw> particles = GameCapture.draws(GameCategory.PARTICLES);
			GameDraw particleDraw = this.gameDraws.get(GameCategory.PARTICLES);
			if (particleDraw != null) {
				particleDraw.draw(cmd, stack, particles.stream().filter(d -> !GameDraw.blended(d.pipeline())).toList(), this.frameSet, b.inputSet[parity],
					this.samplerLinear, this.samplerNearest);
			}
			if (this.translucentEntities != null && this.translucentTerrain != null) {
				this.translucentEntities.draw(cmd, stack, this.translucentDraws, this.frameSet, b.inputSet[parity], this.translucentTerrain.uniformBuffer,
					TerrainDraw.UNIFORM_SIZE, this.samplerLinear, this.samplerNearest);
			}
			if (translucentTerrain) {
				vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(this.frameSet, b.inputSet[parity]), null);
				if (this.translucentTerrain.usesExternal()) {
					if (preparedExternal != null) {
						this.translucentTerrain.drawExternal(cmd, stack, p.pipelineLayout, this.samplerLinear, preparedExternal);
					}
				} else {
					this.translucentTerrain.drawCaptured(cmd, stack, p.pipelineLayout, this.samplerLinear);
				}
			}
			if (this.translucentTerrain != null) {
				drawGenerated(cmd, stack, p, this.translucentTerrain, b.inputSet[parity], 0);
			}
			if (particleDraw != null) {
				particleDraw.draw(cmd, stack, particles.stream().filter(d -> GameDraw.blended(d.pipeline())).toList(), this.frameSet, b.inputSet[parity],
					this.samplerLinear, this.samplerNearest);
			}
			for (GameCategory category : List.of(GameCategory.CLOUDS, GameCategory.WEATHER)) {
				GameDraw game = this.gameDraws.get(category);
				if (game != null) {
					game.draw(cmd, stack, GameCapture.draws(category), this.frameSet, b.inputSet[parity], this.samplerLinear, this.samplerNearest);
				}
			}
			if (coversHand() && this.pack.readAfter(p.def, PackDefinition.TRANSLUCENT_DEPTH)) {
				this.handCover.restore(cmd, stack, this.handCoverSet);
			}
		} else {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipeline);
			bindStorage(cmd, stack, p, b, parity, VK_PIPELINE_BIND_POINT_GRAPHICS);
			if (p.indirectSlot >= 0) {
				vkCmdDrawIndirect(cmd, this.indirect.buffer(), IndirectCommands.offset(p.indirectSlot), 1, IndirectCommands.STRIDE);
			} else {
				vkCmdDraw(cmd, p.def.draw().vertices(), p.def.draw().instances(), 0, 0);
			}
			if (this.motionEntities != null && p.def.name().equals(PackDefinition.MOTION_PASS) && this.entitiesDrawn) {
				this.motionEntities.draw(cmd, stack, this.entityDraws, this.frameSet, b.inputSet[parity], this.terrain.uniformBuffer, TerrainDraw.UNIFORM_SIZE,
					this.samplerLinear, this.samplerNearest);
			}
			if (this.handMotion != null && this.handDrawn && p.def.name().equals(PackDefinition.MOTION_PASS)) {
				this.handMotion.record(cmd, stack, this.frameSet, b.inputSet[parity], this.hand.uniformBuffer(), this.samplerLinear, this.samplerNearest);
			}
		}
		vkCmdEndRenderPass(cmd);
	}

	/**
	 * The shadow pass: per cascade, the sections inside its box are collected first (outside any render pass), then each cascade is
	 * drawn into its own layer of shadow_depth (cleared to 1) with its own matrices. Cascades that keep their map are left out.
	 */
	private void recordShadow(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, int parity, FrameData frame) {
		TerrainDraw shadow = this.shadow;
		int cascades = shadowCascades();
		if (shadow == null || cascades == 0) {
			return;
		}
		TerrainDraw.PreparedShadow[] preparedShadow = new TerrainDraw.PreparedShadow[cascades];
		TerrainDraw.PreparedExternal[] preparedExternal = new TerrainDraw.PreparedExternal[cascades];
		shadow.beginShadowFrame();
		for (int c = 0; c < cascades; c++) {
			if (frame.shadowCascadeKept[c]) {
				continue;
			}
			ShadowVolume volume = frame.shadowVolumes[c];
			if (shadow.usesExternal()) {
				preparedExternal[c] = shadow.prepareExternal(frame, volume);
			} else {
				preparedShadow[c] = shadow.prepareShadow(volume, frame);
			}
		}
		int colorCount = p.def.colorOutputs().size();
		// colour targets start white ("no tint"), depth at the far plane
		VkClearValue.Buffer clear = VkClearValue.calloc(colorCount + 1, stack);
		for (int i = 0; i < colorCount; i++) {
			clear.get(i).color().float32(0, 1.0F).float32(1, 1.0F).float32(2, 1.0F).float32(3, 1.0F);
		}
		clear.get(colorCount).depthStencil().depth(1.0F);
		VkViewport.Buffer viewport = VkViewport.calloc(1, stack).x(0).y(0).width(p.bindings[0].width).height(p.bindings[0].height).minDepth(0).maxDepth(1);
		VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
		scissor.get(0).extent().set(p.bindings[0].width, p.bindings[0].height);
		boolean translucent = shadow.hasTranslucentLayer();
		List<EntityCapture.Draw> entityDraws = new ArrayList<>(this.entityDraws);
		entityDraws.addAll(this.shadowSkinDraws);
		entityDraws.addAll(this.shadowOnlyDraws);
		VkClearValue.Buffer clearDepth = VkClearValue.calloc(colorCount + 1, stack);
		clearDepth.get(colorCount).depthStencil().depth(1.0F);
		boolean translucentDepth = this.pack.reads(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
		for (int c = 0; c < cascades; c++) {
			if (frame.shadowCascadeKept[c]) {
				continue;
			}
			beginShadowPass(cmd, stack, p, p.renderPass, p.layerFramebuffers[parity][c], clear, viewport, scissor, parity);
			drawShadowPhase(cmd, stack, p, shadow, preparedShadow[c], preparedExternal[c], c, translucent ? TerrainDraw.Phase.OPAQUE : TerrainDraw.Phase.ALL);
			if (this.shadowEntities != null) {
				this.shadowEntities.draw(cmd, stack, entityDraws, this.frameSet, p.bindings[0].inputSet[parity], shadow.uniformBuffer, TerrainDraw.uniformOffset(c),
					TerrainDraw.UNIFORM_SIZE, this.samplerLinear, this.samplerNearest);
			}
			drawGenerated(cmd, stack, p, shadow, p.bindings[0].inputSet[parity], c);
			vkCmdEndRenderPass(cmd);
			if (!translucent) {
				continue;
			}
			if (shadow.translucentTints()) {
				// colours behind something opaque stay out: tested against shadow_depth, which is not written
				afterShadowDraws(cmd, stack);
				beginShadowPass(cmd, stack, p, p.loadRenderPass, p.layerFramebuffers[parity][c], null, viewport, scissor, parity);
				drawShadowPhase(cmd, stack, p, shadow, preparedShadow[c], preparedExternal[c], c, TerrainDraw.Phase.TRANSLUCENT);
				vkCmdEndRenderPass(cmd);
				if (!translucentDepth) {
					continue;
				}
			}
			afterShadowDraws(cmd, stack);
			beginShadowPass(cmd, stack, p, p.translucentRenderPass, p.translucentFramebuffers[parity][c], clearDepth, viewport, scissor, parity);
			drawShadowPhase(cmd, stack, p, shadow, preparedShadow[c], preparedExternal[c], c,
				shadow.translucentTints() ? TerrainDraw.Phase.TRANSLUCENT_DEPTH : TerrainDraw.Phase.TRANSLUCENT);
			vkCmdEndRenderPass(cmd);
		}
		if (this.shadowCascades != null) {
			this.shadowCascades.recorded(frame);
		}
	}

	private void drawGenerated(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, TerrainDraw draw, long inputSet, int cascade) {
		long indirectBuffer = p.generatedSlot >= 0 ? this.indirect.buffer() : 0L;
		draw.drawGenerated(cmd, stack, p.pipelineLayout, this.frameSet, inputSet, this.samplerLinear, cascade, indirectBuffer,
			IndirectCommands.offset(Math.max(0, p.generatedSlot)));
	}

	/** Between two render passes of a cascade: the next one loads what the last one wrote into the same layers. */
	private static void afterShadowDraws(VkCommandBuffer cmd, MemoryStack stack) {
		VkMemoryBarrier.Buffer between = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
				| VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			0, between, null, null);
	}

	private void beginShadowPass(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, long renderPass, long framebuffer,
		VkClearValue.@Nullable Buffer clear, VkViewport.Buffer viewport, VkRect2D.Buffer scissor, int parity) {
		VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack).sType$Default()
			.renderPass(renderPass)
			.framebuffer(framebuffer);
		if (clear != null) {
			begin.pClearValues(clear);
		}
		begin.renderArea().extent().set(p.bindings[0].width, p.bindings[0].height);
		vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
		vkCmdSetViewport(cmd, 0, viewport);
		vkCmdSetScissor(cmd, 0, scissor);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(this.frameSet, p.bindings[0].inputSet[parity]), null);
	}

	private void drawShadowPhase(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, TerrainDraw shadow, TerrainDraw.@Nullable PreparedShadow prepared,
		TerrainDraw.@Nullable PreparedExternal external, int cascade, TerrainDraw.Phase phase) {
		if (external != null) {
			shadow.drawExternal(cmd, stack, p.pipelineLayout, this.samplerLinear, external, cascade, phase);
		} else if (prepared != null) {
			shadow.drawShadow(cmd, stack, p.pipelineLayout, this.samplerLinear, prepared, cascade, phase);
		}
	}

	private void initImages(VkCommandBuffer cmd, MemoryStack stack) {
		for (var entry : this.buffers.entrySet()) {
			if (!PackDefinition.isWorldBuffer(entry.getKey())) {
				vkCmdFillBuffer(cmd, entry.getValue().buffer(), 0, VK_WHOLE_SIZE, 0);
			}
		}
		List<GpuImage> all = new ArrayList<>();
		for (GpuImage[] pair : this.images.values()) {
			all.addAll(List.of(pair));
		}
		if (all.isEmpty()) {
			return;
		}
		VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(all.size(), stack);
		for (int i = 0; i < all.size(); i++) {
			barriers.get(i).sType$Default()
				.srcAccessMask(0)
				.dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
				.oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
				.newLayout(VK_IMAGE_LAYOUT_GENERAL)
				.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.image(all.get(i).image);
			int aspect = all.get(i).aspect;
			barriers.get(i).subresourceRange(r -> r.aspectMask(aspect).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS));
		}
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barriers);
		for (GpuImage image : all) {
			if (image.aspect == VK_IMAGE_ASPECT_DEPTH_BIT) {
				VkClearDepthStencilValue depth = VkClearDepthStencilValue.calloc(stack).depth(1.0F);
				VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).levelCount(1)
					.layerCount(VK_REMAINING_ARRAY_LAYERS);
				vkCmdClearDepthStencilImage(cmd, image.image, VK_IMAGE_LAYOUT_GENERAL, depth, range);
			} else {
				clearImage(cmd, stack, image.image, null, TextureFormat.Numbers.FLOAT);
			}
		}
		// nothing writes these: their clear value is what readers see (a shadow map's colours: white, nothing in the way)
		for (Resource r : this.pack.resources()) {
			List<Double> value = r.clear() != null ? r.clear() : r.shadowSize() ? List.of(1.0, 1.0, 1.0, 1.0) : null;
			if (value != null && this.pack.unwritten().contains(r.name()) && this.images.containsKey(r.name())) {
				VkBridge.fullBarrier(cmd);
				for (GpuImage image : this.images.get(r.name())) {
					clearImage(cmd, stack, image.image, value, format(r.name()).numbers());
				}
			}
		}
		VkBridge.fullBarrier(cmd);
	}

	/** Clears every level and layer to {@code value} (4 channels), or to zero if it is null. */
	private static void clearImage(VkCommandBuffer cmd, MemoryStack stack, long image, @Nullable List<Double> value, TextureFormat.Numbers numbers) {
		VkClearColorValue color = VkClearColorValue.calloc(stack);
		if (value != null) {
			for (int i = 0; i < 4; i++) {
				double v = value.get(i);
				switch (numbers) {
					case FLOAT -> color.float32(i, (float) v);
					case UINT -> color.uint32(i, (int) (long) v);
					case INT -> color.int32(i, (int) v);
				}
			}
		}
		VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS)
			.layerCount(VK_REMAINING_ARRAY_LAYERS);
		vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_GENERAL, color, range);
	}

	/**
	 * Rebuilds the mip chain of an image from level 0, each level a linear blit of the one before. Waits for the pass that wrote level 0;
	 * later readers wait for the blits.
	 */
	private void generateMipmaps(VkCommandBuffer cmd, MemoryStack stack, GpuImage image) {
		this.barriers.read(image.sync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
		this.barriers.write(image.sync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
		this.barriers.flush(cmd, stack);
		VkMemoryBarrier.Buffer between = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
		VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
		int w = image.width;
		int h = image.height;
		int d = image.depth;
		for (int level = 1; level < image.mipLevels; level++) {
			if (level > 1) {
				vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, between, null, null);
			}
			int nw = Math.max(1, w / 2);
			int nh = Math.max(1, h / 2);
			int nd = Math.max(1, d / 2);
			region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1).layerCount(image.layers);
			region.srcOffsets(1).set(w, h, d);
			region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(image.layers);
			region.dstOffsets(1).set(nw, nh, nd);
			vkCmdBlitImage(cmd, image.image, VK_IMAGE_LAYOUT_GENERAL, image.image, VK_IMAGE_LAYOUT_GENERAL, region, VK_FILTER_LINEAR);
			w = nw;
			h = nh;
			d = nd;
		}
	}

	// ---------------------------------------------------------------- teardown

	/** Waits for the GPU and frees every Vulkan object of the pack. */
	public void destroy() {
		vkDeviceWaitIdle(this.vk);
		destroyAll(this.sizedDestroyers);
		destroyAll(this.staticDestroyers);
		if (this.skyTarget != null) {
			this.skyTarget.destroyBuffers();
			this.skyTarget = null;
		}
	}

	private static void destroyAll(List<Runnable> destroyers) {
		for (int i = destroyers.size() - 1; i >= 0; i--) {
			destroyers.get(i).run();
		}
		destroyers.clear();
	}
}
