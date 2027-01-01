package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.PlayerState;
import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.game.BlockOutlines;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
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
import io.github.sn4rmy.lumaris.vk.StorageBuffers.StorageBuffer;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Kind;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Takes;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Vulkan objects for one loaded pack and the per-frame recording of its passes.
 * Everything here runs on the render thread. All images stay in VK_IMAGE_LAYOUT_GENERAL, like Mojang's.
 */
public final class PackRuntime {
	private final VulkanDevice device;
	private final VkDevice vk;
	private final PackDefinition pack;
	private final OptionConstants constants;
	private final PackImages images;
	/** Passes whose skipped repetitions have been logged. */
	private final Set<String> loggedLevels = new HashSet<>();
	private final StorageBuffers buffers;
	/** For what is worked out again when the size of the picture changes. The options in such calculations are never dynamic. */
	private final List<Object> optionValues;
	private @Nullable WorldVoxels voxels;
	private @Nullable RayScene rays;
	private @Nullable GpuTextureView boundAtlas;
	private @Nullable WorldEntities worldEntities;
	private @Nullable WorldParticles worldParticles;
	/** Commands of indirect dispatches and draws (docs/FORMAT.md §4.16); null when no pass takes its counts from a buffer. */
	private @Nullable IndirectCommands indirect;
	/** The buffer each slot of {@link #indirect} takes its counts from. */
	private final List<String> indirectSources = new ArrayList<>();
	/** Set 2 of passes that have nothing there but bind storage in set 3. */
	private long emptySetLayout;
	/** Samplers of pack inputs by filter and wrap ({@link #samplerKey}); they reach every mip level. */
	private final Map<Integer, Long> inputSamplers = new HashMap<>();
	private final boolean jitter;
	/** What the upscale pass runs; null without one, and when it is a plain stretch. */
	private @Nullable Fsr fsr;
	private @Nullable TerrainDraw terrain;
	/** The land beyond the chunks, opaque and translucent. */
	private FarDraw.@Nullable Sections farSections;
	private @Nullable FarDraw far;
	private @Nullable FarDraw farTranslucent;
	private final ShadowMap shadow;
	/** Entity program of the terrain pass. */
	private @Nullable EntityDraw entities;
	private @Nullable EntityDraw motionEntities;
	/** Of the hand the pack draws, if anything reads motion_vectors. */
	private @Nullable HandMotion handMotion;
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
	/** With a program for the outline of the block the player aims at. */
	private @Nullable OutlineMesh outlines;
	private final FrameModels models = new FrameModels();
	private final int depthFormat;
	private long sceneDepthImage;
	private long sceneColorImage;
	private long displayColorView;
	/** Views of the game-side hand depth and sky images, bound for a frame. */
	private long handDepthView;
	private long skyView;
	private boolean entitiesDrawn;
	/** The terrain pass ran with programs for models or parts of them. */
	private boolean opaqueModelsDrawn;
	/** The kinds of models with programs of their own. */
	private final Set<Kind> parts;
	private boolean readsPlayer;
	private final ByteBuffer playerBytes = MemoryUtil.memCalloc(PlayerState.SIZE);
	private final float sunTilt;

	private final List<Runnable> staticDestroyers = new ArrayList<>();
	private final List<Runnable> sizedDestroyers = new ArrayList<>();

	private final GpuLimits limits;
	/** Optional GPU features the game's device has turned on (docs/FORMAT.md §6.5). */
	private final Set<GpuFeatures.Feature> features;
	private final List<String> mapFeatures = MaterialMaps.features();
	private final boolean farFeature = farFeature();
	private final @Nullable Object mapVersion = MaterialMaps.version();
	private final boolean readsMaps;
	private final long samplerLinear;
	private final long samplerNearest;
	/** Depth comparison sampler for {@code compare} inputs of shadow_depth. */
	private final long samplerShadow;
	private final FrameSet frameSet;
	private final long descriptorPool;
	private final List<PassObjects> passes = new ArrayList<>();
	private final ByteBuffer frameBytes;
	private final int dynamicOffset;
	private final PassUpdates updates;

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
	/** Never written by us, so it never asks for a barrier. */
	private final Barriers.State lightmapSync = new Barriers.State();
	private boolean loggedSchedule;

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
		this.parts = parts(pack);
		this.constants = new OptionConstants(MemoryUtil.memCalloc(Math.max(4, optionValues.size() * 4)), optionValues.size());
		this.dynamicOffset = FrameData.SIZE + (pack.foreign() != null ? pack.foreign().frameBytes() : 0) + (pack.reads(PackDefinition.MOTION) && pack.drawsEntities() ? EntityMotion.BYTES : 0);
		int dynamicCount = (int) pack.options().stream().filter(PackDefinition.Option::dynamic).count();
		int agesOffset = this.dynamicOffset + (dynamicCount + 3) / 4 * 16;
		List<String> aged = pack.agedPasses();
		this.frameBytes = MemoryUtil.memCalloc(agesOffset + (aged.size() + 3) / 4 * 16);
		this.updates = new PassUpdates(this.frameBytes, agesOffset, aged);
		this.staticDestroyers.add(() -> {
			MemoryUtil.memFree(this.constants.data());
			MemoryUtil.memFree(this.frameBytes);
			MemoryUtil.memFree(this.playerBytes);
		});
		boolean ok = false;
		PipelineBuilds builds = new PipelineBuilds(this.vk, this.staticDestroyers);
		try {
			writeOptions(optionValues);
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
			this.images = new PackImages(device, pack, this.limits, setting -> settingValue(setting, optionValues), sceneTarget.width, sceneTarget.height);
			this.sunTilt = pack.sunTilt() == null ? 0.0F
				: (float) Math.toRadians(Math.clamp(settingValue(pack.sunTilt(), optionValues), -PackParser.MAX_SUN_TILT, PackParser.MAX_SUN_TILT));
			this.shadow = new ShadowMap(pack, this.limits.imageSize(), optionValues, setting -> settingValue(setting, optionValues));

			this.samplerLinear = freeLater(VkBridge.createSampler(this.vk, false));
			this.samplerNearest = freeLater(VkBridge.createSampler(this.vk, true));
			for (Pass pass : pack.schedule()) {
				for (Input input : pass.inputs()) {
					boolean nearest = input.nearest() || this.images.nearestOnly(input.baseName());
					this.inputSamplers.computeIfAbsent(samplerKey(nearest, input.wrap()), k -> freeLater(VkBridge.createSampler(this.vk, nearest, switch (input.wrap()) {
						case CLAMP -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
						case REPEAT -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
						case MIRROR -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
					}, VK_LOD_CLAMP_NONE)));
				}
			}
			compiler.compileAhead(pack, builds.threads);
			this.images.loadFiles(compiler, this.staticDestroyers);
			this.buffers = new StorageBuffers(device, pack, this.limits, this::sizeValue, this.staticDestroyers);
			createWorld();
			this.samplerShadow = freeLater(VkBridge.createShadowSampler(this.vk,
				!VkBridge.hasFormatFeatures(this.vk, VK_FORMAT_D32_SFLOAT, VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)));

			this.frameSet = new FrameSet(device, this.staticDestroyers, this.frameBytes.capacity(), this.rays, rayEntityDistance() > 0);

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
					pass.inputs().forEach(input -> this.images.readsTexels(input.baseName()));
					if (pack.upscaler() == Upscaler.FSR) {
						this.fsr = new Fsr(device, this.images.format(pass.outputs().getFirst()).glsl(), this.staticDestroyers, builds);
					}
					continue;
				}
				if (pass.update() != null) {
					objects.cache = this.updates.add(pass, setting -> settingValue(setting, optionValues));
				}
				int copies = 2 * objects.bindings.length;
				objects.inputSetLayout = createSetLayout(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, pass.inputs().size(), VK_SHADER_STAGE_ALL);
				samplerCount += copies * pass.inputs().size();
				setCount += copies;
				if (!pass.storage().isEmpty()) {
					objects.storageSetLayout = createStorageSetLayout(pass);
					for (PackDefinition.Storage storage : pass.storage()) {
						if (this.buffers.get(storage.resource()) != null) {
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
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSet.layout, objects.inputSetLayout, objects.outputSetLayout);
					createComputePipeline(objects, compiler, builds);
				} else if (pass.type() == PassType.TERRAIN) {
					this.terrain = createTerrain(objects, TerrainDraw.Mode.TERRAIN, depthFormat, compiler, builds);
					this.terrainObjects = objects;
					this.far = createFar(objects, compiler, builds);
					if (this.rays != null && pack.rays().moving() != null) {
						this.rays.mover(this.terrain.createMover(objects, compiler, passInterface(pass), this.frameSet.layout, this.constants, builds, this.staticDestroyers));
					}
					if (pass.hand() != null) {
						this.hand = new HandDraw(device, this.staticDestroyers, pass, pass.hand(), compiler, passInterface(pass), this.frameSet.layout, objects.inputSetLayout,
							objects.storageSetLayout, colorFormats(pass, sceneFormat), sceneFormat, handDepthFormat, this.constants, false, builds);
					}
					if (pass.entities() != null || !pass.parts().isEmpty()) {
						this.entities = createEntities(objects, EntityDraw.Mode.GBUFFER, pass.entities(), compiler, builds);
					}
				} else if (pass.type() == PassType.SHADOW) {
					this.shadow.terrain = createTerrain(objects, TerrainDraw.Mode.SHADOW, VK_FORMAT_D32_SFLOAT, compiler, builds);
					this.shadow.createRenderPasses(this.vk, this.staticDestroyers, colorFormats(pass, sceneFormat));
					if (pass.entities() != null) {
						this.shadow.entities = createEntities(objects, EntityDraw.Mode.SHADOW, pass.entities(), compiler, builds);
					}
				} else if (pass.type() == PassType.TRANSLUCENT) {
					if (depthFormat != VK_FORMAT_D32_SFLOAT) {
						throw new PackError("pack.json", "pass '" + pass.name() + "': translucent passes need the game's depth buffer in a 32-bit float format");
					}
					this.translucentTerrain = createTerrain(objects, TerrainDraw.Mode.TRANSLUCENT, depthFormat, compiler, builds);
					this.translucentObjects = objects;
					this.farTranslucent = createFar(objects, compiler, builds);
					if (pass.entities() != null || !pass.parts().isEmpty()) {
						this.translucentEntities = createEntities(objects, EntityDraw.Mode.TRANSLUCENT, pass.entities(), compiler, builds);
					}
					if (pass.hand() != null) {
						this.translucentHand = new HandDraw(device, this.staticDestroyers, pass, pass.hand(), compiler, passInterface(pass), this.frameSet.layout,
							objects.inputSetLayout, objects.storageSetLayout, colorFormats(pass, sceneFormat), sceneFormat, handDepthFormat, this.constants, true, builds);
					}
					for (GameCategory category : List.of(GameCategory.PARTICLES, GameCategory.CLOUDS, GameCategory.WEATHER, GameCategory.OUTLINE)) {
						Program program = pass.gamePrograms().get(category);
						if (program != null) {
							GameDraw game = new GameDraw(device, this.staticDestroyers, GameDraw.Mode.TRANSLUCENT, category.key, this.frameSet.layout,
								objects.inputSetLayout, objects.storageSetLayout);
							game.prepare(pass, program, compiler, passInterface(pass), objects.renderPass, this.constants,
								GameCapture.known(category), builds);
							this.gameDraws.put(category, game);
							if (category == GameCategory.OUTLINE) {
								this.outlines = new OutlineMesh(device, this.staticDestroyers);
							}
						}
					}
				} else if (pass.type() == PassType.SKY) {
					objects.renderPass = RenderPasses.create(this.vk, this.staticDestroyers, colorFormats(pass, sceneFormat), cleared(pass), VK_FORMAT_UNDEFINED, false);
					GameDraw game = new GameDraw(device, this.staticDestroyers, GameDraw.Mode.SKY, "sky", this.frameSet.layout, objects.inputSetLayout, objects.storageSetLayout);
					game.prepare(pass, pass.program(), compiler, passInterface(pass), objects.renderPass, this.constants, GameCapture.known(GameCategory.SKY), builds);
					this.sky = game;
				} else {
					objects.pipelineLayout = createPipelineLayout(objects, this.frameSet.layout, objects.inputSetLayout);
					objects.renderPass = RenderPasses.create(this.vk, this.staticDestroyers, colorFormats(pass, sceneFormat), new boolean[pass.outputs().size()],
						VK_FORMAT_UNDEFINED, false);
					createFullscreenPipeline(objects, compiler, builds);
					if (pass.name().equals(PackDefinition.MOTION_PASS) && pack.drawsHand()) {
						this.handMotion = new HandMotion(device, this.staticDestroyers, pass, compiler, passInterface(pass), objects.renderPass, this.frameSet.layout,
							objects.inputSetLayout, this.constants, builds);
					}
					if (pass.name().equals(PackDefinition.MOTION_PASS) && pack.drawsEntities()) {
						this.motionEntities = createEntities(objects, EntityDraw.Mode.MOTION,
							new Program(MotionShaders.ENTITY_VERTEX, null, null, null, MotionShaders.ENTITY_FRAGMENT, null, Map.of()), compiler, builds);
					}
				}
				compiler.storageFormats(Map.of());
			}
			// old packs move their vertices on their own, and take what is translucent out of the depth
			if (this.terrainObjects != null && this.pack.drawsTranslucentEntities() && this.pack.foreign() == null) {
				PassObjects objects = this.terrainObjects;
				this.modelDepth = new EntityDraw(device, this.staticDestroyers, EntityDraw.Mode.DEPTH, this.frameSet.layout, objects.inputSetLayout, 0L);
				this.modelDepth.createDepthPipelines(objects.renderPass, objects.def.outputs().size(), this.staticDestroyers);
			}
			if (this.hand != null && this.translucentObjects != null) {
				PassObjects objects = this.translucentObjects;
				this.handCover = new HandCover(this.vk, this.staticDestroyers, objects.renderPass, objects.def.colorOutputs().size());
				setCount++;
				samplerCount++;
			}
			boolean models = this.hand != null && this.hand.readsMaps() || this.translucentHand != null && this.translucentHand.readsMaps();
			for (EntityDraw draw : new EntityDraw[] {this.entities, this.translucentEntities, this.shadow.entities}) {
				models |= draw != null && draw.readsMaps();
			}
			MaterialMaps.readModels(models);
			this.readsMaps = models || this.images.readsMaps();
			createIndirect(device);
			resolveCounts(new PackDefinition.Screen(sceneTarget.width, sceneTarget.height, sceneTarget.width, sceneTarget.height));
			this.descriptorPool = Descriptors.pool(this.vk, this.staticDestroyers, setCount, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, FrameSet.UNIFORM_BLOCKS,
				VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, Math.max(1, samplerCount), VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, Math.max(1, storageCount),
				VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, Math.max(1, bufferCount));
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
		return this.shadow.lightStep;
	}

	/** World mode: the pack draws the opaque world before the game's main pass (docs/FORMAT.md §4.3). */
	public boolean worldMode() {
		return this.pack.worldMode();
	}

	/** The pack draws the land beyond the chunks. */
	public boolean drawsFar() {
		return this.far != null;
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
		return new Takes(this.pack.drawsEntities() || this.shadow.entities != null, false, this.pack.drawsTranslucentEntities(), false, this.parts);
	}

	/** Whose vertices carry entity ids. Old packs never had one for eyes, which is what they were checked with. */
	public Takes taggedTakes() {
		return new Takes(this.pack.drawsEntities(), false, this.pack.drawsTranslucentEntities(), false, this.pack.foreign() == null ? this.parts : Set.of());
	}

	/**
	 * What the pack draws of {@link #worldTakes} in this frame, after the world slot; the game draws the rest. {@code overlay}: the game
	 * draws on top of the pack's picture, and the translucent pass comes later. Eyes lie on the opaque models, so they follow them.
	 */
	public Takes drawnTakes(boolean overlay) {
		Set<Kind> drawn = EnumSet.noneOf(Kind.class);
		for (Kind kind : this.parts) {
			if (kind.translucent ? overlay && (kind.part != ModelPart.EYES || this.entitiesDrawn) : this.opaqueModelsDrawn) {
				drawn.add(kind);
			}
		}
		return new Takes(this.entitiesDrawn, false, overlay && this.pack.drawsTranslucentEntities(), false, drawn);
	}

	/** The pack has a program of its own for the cracks of blocks being broken. */
	public boolean drawsCracks() {
		return this.parts.stream().anyMatch(Kind::cracks);
	}

	private static Set<Kind> parts(PackDefinition pack) {
		Set<Kind> out = EnumSet.noneOf(Kind.class);
		for (Kind kind : Kind.values()) {
			Pass pass = pack.scheduled(kind.translucent ? PassType.TRANSLUCENT : PassType.TERRAIN);
			// whether Iris gives what wardens have to the program for eyes is not checked: with old packs it stays with the game
			if (kind.part != null && pass != null && pass.parts().containsKey(kind.part) && (kind != Kind.EMISSIVE || pack.foreign() == null)) {
				out.add(kind);
			}
		}
		return out;
	}

	/** Some shader includes {@code <lumaris_player.glsl>} and uses it. */
	public boolean readsPlayer() {
		return this.readsPlayer;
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

	/** The game's models of this frame. */
	public FrameModels models() {
		return this.models;
	}

	/** The shadow pass has an entity program. */
	public boolean drawsShadowEntities() {
		return this.shadow.entities != null;
	}

	/** How far from the camera entities outside its view are added to the shadow map. */
	public float shadowEntityDistance() {
		return this.shadow.entityDistance;
	}

	/** How far from the camera models outside its view are in the scene for rays, 0 if the scene has no models. */
	public int rayEntityDistance() {
		return this.rays != null ? this.pack.rays().entities() : 0;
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

	public boolean tracesRays() {
		return this.rays != null;
	}

	/** How far from the camera chunk sections it does not see matter, in blocks: they cast shadows or are hit by rays. 0 if they don't. */
	public float meshDistance() {
		return Math.max(this.shadow.reach(), this.rays != null ? this.pack.rays().distance() : 0.0F);
	}

	/** Sections, quads and bytes of the ray tracing scene, and whether it is complete; null without one. For tests. */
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
				this.constants.data().putInt(i * 4, bits);
			}
		}
	}

	/** Check the whole batch against the live pipelines before updating any frame data. */
	public boolean applyDynamicOptions(List<Object> values) {
		for (int i = 0; i < values.size(); i++) {
			if (!this.pack.options().get(i).dynamic() && this.constants.data().getInt(i * 4) != optionBits(values.get(i))) {
				return false;
			}
		}
		writeOptions(values);
		this.updates.optionsChanged(setting -> settingValue(setting, values));
		return true;
	}

	private double settingValue(PackDefinition.Setting setting, List<Object> optionValues) {
		return setting.resolve(this.pack.options(), optionValues, this::hasFeature, null);
	}

	private double sizeValue(PackDefinition.Setting setting, PackDefinition.@Nullable Screen screen) {
		return setting.resolve(this.pack.options(), this.optionValues, this::hasFeature, screen);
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
		this.buffers.resolve(screen);
	}

	private int[] counts(List<PackDefinition.Setting> settings, PackDefinition.Screen screen) {
		return settings.stream().mapToInt(setting -> (int) Math.clamp(Math.round(sizeValue(setting, screen)), 1, PackParser.MAX_INVOCATIONS)).toArray();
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

	private boolean hasFeature(String id) {
		GpuFeatures.Feature feature = GpuFeatures.Feature.byId(id);
		return feature != null ? this.features.contains(feature) : id.equals(Fsr.FEATURE) ? Fsr.supported(this.device)
			: id.equals(PackDefinition.FAR_TERRAIN) ? this.farFeature : this.mapFeatures.contains(id);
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

	/** The pack uses material maps from the resource packs. */
	public boolean readsMaps() {
		return this.readsMaps;
	}

	/** Another mod has land beyond the chunks, and the player has not turned it off there. */
	public static boolean farFeature() {
		FarTerrain far = FarTerrain.active();
		return far != null && far.enabled();
	}

	/** The resource packs have changed, and with them the maps this pack was loaded with, or the land beyond the chunks came or went. */
	public boolean surroundingsChanged() {
		return farFeature() != this.farFeature || !MaterialMaps.features().equals(this.mapFeatures) || this.readsMaps && MaterialMaps.version() != this.mapVersion;
	}

	private long createSetLayout(int type, int count, int stages) {
		int[] types = new int[count];
		Arrays.fill(types, type);
		return Descriptors.setLayout(this.vk, this.staticDestroyers, stages, types);
	}

	private static final int REPEAT_BYTES = 2 * Integer.BYTES;

	private static int repeatStages(Pass pass) {
		return pass.type() == PassType.COMPUTE ? VK_SHADER_STAGE_COMPUTE_BIT : VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
	}

	private long createPipelineLayout(Pass pass, long... setLayouts) {
		return Descriptors.pipelineLayout(this.vk, this.staticDestroyers, repeatStages(pass), pass.repeat() != null ? REPEAT_BYTES : 0, setLayouts);
	}

	/** What the shaders of a pass can use whatever draws with them: the frame uniforms, its inputs and its colour outputs. */
	private ShaderInterface shaderInterface(Pass pass) {
		ShaderInterface out = new ShaderInterface(pass.name(), VkBridge.subgroupOperations(this.vk, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
			| VK_SHADER_STAGE_COMPUTE_BIT), this.limits.varyingLocations(), this.limits.stages(),
			GpuFeatures.capabilities(this.features), this.features.stream().map(GpuFeatures.Feature::id).collect(java.util.stream.Collectors.toSet()))
			.names(new ShaderNames(this.pack, pass))
			.texels(binding -> this.images.readsTexels(pass.inputs().get(binding).baseName()))
			.uniforms(0, 0, "the frame uniforms", this.frameBytes.capacity())
			.player(() -> this.readsPlayer = true)
			.outputs(pass.colorOutputs(), pass.colorOutputs().stream().map(this::numbers).toList());
		if (this.rays != null) {
			out.accelerationStructure(0, 1, "the scene of world_rays").texture(0, 2, "the block atlas");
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
					out.blocks((binding, bytes) -> this.buffers.needs(pass.storage().get(binding).resource(), bytes));
				}
				out.storageBuffer(3, i, "buffer '" + name + "'", buffer.size(), storage.write());
			} else {
				out.storage(3, i, "'" + name + "'", dims(name), this.pack.resource(name).format(), this.images.format(name), storage.write());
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
		return this.shadow.layered && (resource != null ? resource.shadowSize()
			: name.equals(PackDefinition.SHADOW_DEPTH) || name.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT));
	}

	private void createComputePipeline(PassObjects objects, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		String path = objects.def.compute();
		ShaderInterface shaders = passInterface(objects.def);
		ByteBuffer spirv = compiler.compile(path, ShaderCompiler.Stage.COMPUTE, shaders.names().program(null));
		try {
			SpirvInfo contents = new SpirvInfo(spirv, this.constants.data());
			if (contents.workgroupSize == null) {
				throw new PackError(path, "compute shader has no local_size (use layout(local_size_x = ..., local_size_y = ...) in;)");
			}
			objects.localSize = contents.workgroupSize;
			objects.perGroup = objects.def.workgroups() ? new int[] {1, 1, 1} : objects.localSize;
			List<String> outputs = objects.def.outputs();
			for (int i = 0; i < outputs.size(); i++) {
				shaders.storageImage(2, i, "'" + outputs.get(i) + "'", dims(outputs.get(i)), this.pack.resource(outputs.get(i)).format(), this.images.format(outputs.get(i)));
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
			LongBuffer out = stack.mallocLong(1);
			int result = Pipelines.compute(this.vk, module, this.constants.info(stack), layout, out);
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
			TextureFormat used = this.images.format(name);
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
		return Descriptors.setLayout(this.vk, this.staticDestroyers, VK_SHADER_STAGE_ALL, pass.storage().stream()
			.mapToInt(storage -> this.buffers.get(storage.resource()) != null ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).toArray());
	}

	/** What fills the buffers that hold the world. */
	private void createWorld() throws PackError {
		StorageBuffer rays = this.buffers.get(PackDefinition.WORLD_RAYS);
		if (rays != null) {
			this.rays = new RayScene(this.device, this.pack.rays(), rays.buffer(), this.staticDestroyers);
		}
		StorageBuffer voxels = this.buffers.get(PackDefinition.WORLD_VOXELS);
		if (voxels != null) {
			this.voxels = new WorldVoxels(this.pack.voxels(), voxels.buffer());
		}
		StorageBuffer entities = this.buffers.get(PackDefinition.WORLD_ENTITIES);
		if (entities != null) {
			this.worldEntities = new WorldEntities(entities.buffer(), (int) entities.size());
		}
		StorageBuffer particles = this.buffers.get(PackDefinition.WORLD_PARTICLES);
		if (particles != null) {
			this.worldParticles = new WorldParticles(particles.buffer(), (int) particles.size());
		}
		StorageBuffer changes = this.buffers.get(PackDefinition.WORLD_CHANGES);
		if (changes != null) {
			this.voxels.changes(new WorldChanges(changes.buffer(), (int) ((changes.size() - WorldChanges.HEADER_BYTES) / 16)));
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
		this.buffers.needs(source.buffer(), end);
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
	private void bindStorage(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, PassObjects.Bindings bindings, int parity) {
		if (p.storageSetLayout != 0L) {
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 3, stack.longs(bindings.storageSet[parity]), null);
		}
	}

	/** The colour outputs a pass that draws geometry starts with a clear: those no earlier pass wrote this frame. */
	private boolean[] cleared(Pass pass) {
		List<String> outputs = pass.colorOutputs();
		boolean[] clear = new boolean[outputs.size()];
		for (int i = 0; i < clear.length && this.pack.foreign() == null; i++) {
			clear[i] = this.pack.firstWriter(pass, outputs.get(i));
		}
		return clear;
	}

	private List<Integer> colorFormats(Pass pass, int sceneFormat) {
		return pass.colorOutputs().stream().map(out -> out.equals(PackDefinition.SCENE_COLOR) ? sceneFormat : this.images.format(out).vkFormat()).toList();
	}

	/** The sampler is freed with the pack. */
	private long freeLater(long sampler) {
		this.staticDestroyers.add(() -> vkDestroySampler(this.vk, sampler, null));
		return sampler;
	}

	/** The terrain of a pass that draws the world, with the layout and render pass that the pass's other programs share. */
	private TerrainDraw createTerrain(PassObjects objects, TerrainDraw.Mode mode, int depthFormat, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		Pass pass = objects.def;
		TerrainDraw draw = new TerrainDraw(this.device, this.staticDestroyers, mode, pass.shadow() != null && pass.shadow().translucent() != null,
			this.pack.foreign() != null);
		objects.pipelineLayout = createPipelineLayout(objects, this.frameSet.layout, objects.inputSetLayout, draw.setLayout);
		// the terrain pass clears the game's depth (to 0, reverse-Z), the shadow pass its own (to 1), the translucent pass loads a copy of the scene's
		objects.renderPass = RenderPasses.create(this.vk, this.staticDestroyers, colorFormats(pass, VK_FORMAT_UNDEFINED), cleared(pass), depthFormat,
			mode != TerrainDraw.Mode.TRANSLUCENT);
		draw.createPipelines(pass, compiler, passInterface(pass), objects.pipelineLayout, objects.renderPass, this.constants, builds);
		return draw;
	}

	private @Nullable FarDraw createFar(PassObjects objects, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		if (objects.def.far() == null || FarTerrain.active() == null) {
			return null;
		}
		if (this.farSections == null && !this.pack.farApart()) {
			this.farSections = new FarDraw.Sections(this.device, this.staticDestroyers);
		}
		FarDraw draw = new FarDraw(this.device, this.staticDestroyers, objects.def.type() == PassType.TRANSLUCENT, this.farSections, this.frameSet.layout,
			objects.inputSetLayout, objects.storageSetLayout);
		draw.createPipelines(objects.def, compiler, passInterface(objects.def), objects.renderPass, this.constants, builds);
		return draw;
	}

	private EntityDraw createEntities(PassObjects objects, EntityDraw.Mode mode, @Nullable Program program, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		EntityDraw draw = new EntityDraw(this.device, this.staticDestroyers, mode, this.frameSet.layout, objects.inputSetLayout, objects.storageSetLayout);
		draw.createPipelines(objects.def, program, objects.def.parts(), this.parts, compiler, passInterface(objects.def), objects.renderPass, this.constants, builds);
		return draw;
	}

	private void createFullscreenPipeline(PassObjects objects, ShaderCompiler compiler, PipelineBuilds builds) throws PackError {
		ProgramStages stages = builds.stages(objects.def.program(), compiler, passInterface(objects.def));
		builds.add(() -> fullscreenPipeline(objects.def, stages, objects.pipelineLayout, objects.renderPass), pipeline -> objects.pipeline = pipeline);
	}

	private long fullscreenPipeline(Pass pass, ProgramStages stages, long layout, long renderPass) throws PackError {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = Pipelines.describe(stack, null, VK_CULL_MODE_NONE, VK_FRONT_FACE_COUNTER_CLOCKWISE,
				Blending.states(stack, pass, pass.program(), PackDefinition.Blend.OFF), layout, renderPass);
			stages.apply(info.get(0), stack, this.constants.info(stack), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
			return Pipelines.graphics(this.vk, stack, info, pass.fragment(), "pass '" + pass.name() + "'");
		}
	}

	// ---------------------------------------------------------------- size-dependent state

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
			this.images.checkSizes(display.width, display.height);
			resolveCounts(screen);
		} catch (PackError e) {
			throw new IllegalStateException(e.getMessage(), e);
		}
		if (this.boundSceneColor != null) {
			vkDeviceWaitIdle(this.vk);
		}
		destroyAll(this.sizedDestroyers);
		this.boundSceneColor = null;
		this.boundDisplayColor = null;
		this.boundSceneDepth = null;
		this.boundHandDepth = null;
		this.boundSky = null;
		this.boundAtlas = null;

		int w = scene.width;
		int h = scene.height;
		this.displayColorSync = scene == display ? this.sceneColorSync : new Barriers.State();
		this.buffers.resize(this.sizedDestroyers);
		for (int slot = 0; slot < this.indirectSources.size(); slot++) {
			this.indirect.source(slot, this.buffers.get(this.indirectSources.get(slot)).buffer());
		}
		this.images.create(screen, this.shadow, this.translucentObjects != null ? this.depthFormat : VK_FORMAT_UNDEFINED, this.sizedDestroyers);
		this.sceneDepthImage = VkBridge.vkImage(scene.getDepthTexture());

		long sceneColorView = VkBridge.vkView(sceneColor);
		long sceneDepthView = VkBridge.vkView(sceneDepth);
		this.displayColorView = VkBridge.vkView(displayColor);
		long handDepthView = VkBridge.vkView(handDepth);
		this.handDepthView = handDepthView;
		this.skyView = sky != null ? VkBridge.vkView(sky) : 0L;
		VkBridge.check(vkResetDescriptorPool(this.vk, this.descriptorPool, 0), "vkResetDescriptorPool");
		this.frameSet.recreate(this.descriptorPool);
		if (this.handCover != null) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				this.handCoverSet = allocateSet(this.handCover.setLayout);
				VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
				Descriptors.texture(stack, write.get(0), this.handCoverSet, 0, handDepthView, this.samplerNearest);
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
				PassObjects.Bindings b = p.bindings[i];
				b.skipped = this.images.missesLevel(p.def, i);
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
					// a pass that only writes storage draws over the whole screen
					String first = p.def.outputs().isEmpty() ? PackDefinition.SCENE_COLOR : p.def.outputs().getFirst();
					GpuImage target = first.equals(PackDefinition.SCENE_COLOR) ? null : this.images.get(first, 0);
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
					views[parity][i] = this.images.get(outputs.get(i), parity).targetView;
				}
			}
			this.hand.createFramebuffers(views, sceneColorView, handDepthView, w, h, this.sizedDestroyers);
		}
		if (this.translucentHand != null && this.translucentObjects != null) {
			List<String> outputs = this.translucentObjects.def.colorOutputs();
			long[][] views = new long[2][outputs.size()];
			for (int parity = 0; parity < 2; parity++) {
				for (int i = 0; i < outputs.size(); i++) {
					views[parity][i] = this.images.get(outputs.get(i), parity).targetView;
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

	private void createPassBindings(PassObjects p, int iteration, int parity, long sceneColorView, long sceneDepthView) {
		Pass pass = p.def;
		PassObjects.Bindings b = p.bindings[iteration];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			b.inputSet[parity] = allocateSet(p.inputSetLayout);
			int inputCount = pass.inputs().size();
			if (inputCount > 0) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(inputCount, stack);
				for (int i = 0; i < inputCount; i++) {
					Input input = pass.inputs().get(i);
					long view = inputView(stack, input, iteration, parity, sceneColorView, sceneDepthView);
					long sampler = input.compare() ? this.samplerShadow
						: this.inputSamplers.get(samplerKey(input.nearest() || this.images.nearestOnly(input.baseName()), input.wrap()));
					Descriptors.texture(stack, writes.get(i), b.inputSet[parity], i, view, sampler);
				}
				vkUpdateDescriptorSets(this.vk, writes, null);
			}

			if (p.storageSetLayout != 0L) {
				b.storageSet[parity] = allocateSet(p.storageSetLayout);
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(pass.storage().size(), stack);
				for (int i = 0; i < pass.storage().size(); i++) {
					PackDefinition.Storage storage = pass.storage().get(i);
					String name = storage.resource();
					StorageBuffer buffer = this.buffers.get(name);
					if (buffer != null) {
						Descriptors.storageBuffer(stack, writes.get(i), b.storageSet[parity], i, buffer.buffer(), 0, VK_WHOLE_SIZE);
					} else {
						Descriptors.image(stack, writes.get(i), b.storageSet[parity], i, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
							this.images.get(name, parity).view(this.device, stack, storage.mip().at(iteration)));
					}
				}
				vkUpdateDescriptorSets(this.vk, writes, null);
			}

			if (pass.type() == PassType.COMPUTE) {
				b.outputSet[parity] = allocateSet(p.outputSetLayout);
				int outputCount = pass.outputs().size();
				if (outputCount > 0) {
					VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(outputCount, stack);
					for (int i = 0; i < outputCount; i++) {
						String out = pass.outputs().get(i);
						Descriptors.image(stack, writes.get(i), b.outputSet[parity], i, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
							this.images.get(out, parity).view(this.device, stack, pass.outputMip(out).at(iteration)));
					}
					vkUpdateDescriptorSets(this.vk, writes, null);
				}
			} else if (pass.type() == PassType.SHADOW) {
				GpuImage[] colors = pass.colorOutputs().stream().map(out -> this.images.get(out, parity)).toArray(GpuImage[]::new);
				this.shadow.createFramebuffers(this.vk, this.sizedDestroyers, p.renderPass, parity, colors, this.images.get(PackDefinition.SHADOW_DEPTH, parity),
					this.images.has(PackDefinition.SHADOW_DEPTH_TRANSLUCENT) ? this.images.get(PackDefinition.SHADOW_DEPTH_TRANSLUCENT, parity) : null);
			} else {
				List<String> colors = pass.colorOutputs();
				boolean depth = pass.type() == PassType.TERRAIN || pass.type() == PassType.TRANSLUCENT;
				long[] attachments = new long[depth ? colors.size() + 1 : colors.size()];
				for (int i = 0; i < colors.size(); i++) {
					String out = colors.get(i);
					attachments[i] = out.equals(PackDefinition.SCENE_COLOR) ? this.displayColorView
						: this.images.get(out, parity).view(this.device, stack, pass.outputMip(out).at(iteration));
				}
				if (depth) {
					attachments[colors.size()] = pass.type() == PassType.TERRAIN ? sceneDepthView : this.images.get(PackDefinition.TRANSLUCENT_DEPTH, parity).view;
				}
				b.framebuffer[parity] = RenderPasses.framebuffer(this.vk, this.sizedDestroyers, p.renderPass, b.width, b.height, attachments);
			}
		}
	}

	private long allocateSet(long layout) {
		return Descriptors.allocate(this.vk, this.descriptorPool, layout);
	}

	// ---------------------------------------------------------------- per frame

	private Barriers.State syncOf(String name, int parity, int level) {
		return switch (name) {
			case PackDefinition.SCENE_COLOR -> this.sceneColorSync;
			case PackDefinition.SCENE_DEPTH -> this.sceneDepthSync;
			case PackDefinition.HAND_DEPTH -> this.handDepthSync;
			case PackDefinition.SKY_COLOR -> this.skySync;
			case PackDefinition.GAME_LIGHTMAP -> this.lightmapSync;
			default -> {
				StorageBuffer buffer = this.buffers.get(name);
				yield buffer != null ? buffer.sync() : this.images.get(name, parity).sync(level);
			}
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
		this.opaqueModelsDrawn = false;
		if (this.handMotion != null) {
			this.handMotion.beginFrame();
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			// waits for the game's work so far and for our own work of the previous frames
			VkBridge.fullBarrier(cmd);
			if (this.readsMaps) {
				MaterialMaps.update(this.device, cmd);
			}
			if (frame.historyReset) {
				// what earlier frames left is about another place: prev: starts from zeros again
				this.needsInit = true;
				frame.historyReset = false;
			}
			frame.historyValid = !this.needsInit;
			boolean reset = this.needsInit;
			if (this.needsInit) {
				this.buffers.init(cmd);
				this.images.init(cmd, stack);
				this.shadow.invalidate();
				this.needsInit = false;
			}
			resetSyncs();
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
			this.shadow.updateFrustum(frame);
			this.updates.decide(frame, this.voxels != null ? this.voxels.generation() : 0, reset);
			frame.write(this.frameBytes);
			if (this.motionEntities != null) {
				EntityMotion.write(this.frameBytes, FrameData.SIZE);
			}
			if (this.pack.foreign() != null) {
				this.pack.foreign().frame().write(frame, this.frameBytes, FrameData.SIZE);
			}
			this.frameSet.upload(cmd, this.frameBytes);
			if (this.readsPlayer) {
				PlayerState.write(this.playerBytes);
				this.frameSet.uploadPlayer(cmd, this.playerBytes);
			}
			if (this.terrain != null) {
				this.terrain.updateUniforms(cmd, frame.drawProjection, frame.view, frame);
			}
			if (this.farSections != null) {
				this.farSections.update(cmd, frame);
			}
			this.shadow.updateUniforms(cmd, frame);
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
			this.images.clear(cmd, stack, parity);
			this.buffers.clear(cmd);
			VkBridge.fullBarrier(cmd);
			if (this.rays != null) {
				GpuProfiler.mark(cmd, GpuProfiler.RAYS);
				this.rays.update(cmd, frame, this.models.rays, this.models.raySelf);
				this.frameSet.beginFrame();
				this.rays.build(cmd, frame, moverSets(parity));
				GpuProfiler.mark(cmd, GpuProfiler.RAYS_END);
				VkBridge.fullBarrier(cmd);
			}
		}
	}

	/** What the terrain pass's vertex shader reads when it moves blocks for rays. */
	private long[] moverSets(int parity) {
		if (this.pack.rays().moving() == null) {
			return new long[0];
		}
		PassObjects p = this.terrainObjects;
		PassObjects.Bindings b = p.bindings(0);
		return Descriptors.drawSetLayouts(this.frameSet.handle(), b.inputSet[parity], this.terrain.moverSet(this.samplerLinear), p.storageSetLayout != 0L ? b.storageSet[parity] : 0L);
	}

	/** Once per frame, before anything else here: the camera and the world of {@code frame} are known. */
	public void prepare(FrameData frame) {
		if (this.pack.foreign() != null) {
			this.pack.foreign().frame().begin(frame);
		}
	}

	/** Fills the shadow matrices of {@code frame} from its camera and light. */
	public void updateShadowFrustum(FrameData frame) {
		this.shadow.updateFrustum(frame);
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
		List<EntityCapture.Draw> draws = this.models.hand;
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
			hand.record(cmd, stack, draws, this.frameSet.handle(), terrain.bindings[0].inputSet[this.parity], this.parity, this.samplerLinear, this.samplerNearest);
			GpuProfiler.mark(cmd, GpuProfiler.HAND_END);
			this.handDrawn = true;
			VkBridge.fullBarrier(cmd);
			// the hand drew over the terrain pass's outputs
			boolean mipmaps = false;
			for (String out : terrain.def.outputs()) {
				if (this.pack.resource(out).mipmaps() == Mipmaps.AUTO) {
					resetSyncs();
					PackImages.generateMipmaps(cmd, stack, this.barriers, this.images.get(out, this.parity));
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
		this.sceneColorImage = VkBridge.vkImage(scene.getColorTexture());
		long displayImage = VkBridge.vkImage(display.getColorTexture());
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
				GpuImage src = this.images.get(finalName, parity);
				blit(cmd, stack, src.sync, src.image, src.width, src.height, this.displayColorSync, displayImage, this.images.nearestOnly(finalName));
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
		this.handDrawn = false;
		if (this.images.hasHistory()) {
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
				motion != null ? inputView(stack, motion, 0, parity, sceneColorView, sceneDepthView) : this.images.get(PackDefinition.MOTION, parity).view,
				reactive != null ? inputView(stack, reactive, 0, parity, sceneColorView, sceneDepthView) : 0L,
				this.images.get(pass.outputs().getFirst(), parity).targetView);
		}
	}

	private long inputView(MemoryStack stack, Input input, int iteration, int parity, long sceneColorView, long sceneDepthView) {
		return switch (input.resource()) {
			case PackDefinition.SCENE_COLOR -> sceneColorView;
			case PackDefinition.SCENE_DEPTH -> sceneDepthView;
			case PackDefinition.HAND_DEPTH -> this.handDepthView;
			case PackDefinition.SKY_COLOR -> this.skyView;
			case PackDefinition.GAME_LIGHTMAP -> VkBridge.vkView(Minecraft.getInstance().gameRenderer.lightmap());
			default -> this.images.get(input.resource(), parity).view(this.device, stack, input.mip().at(iteration));
		};
	}

	private void recordUpscale(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, FrameData frame) {
		if (this.fsr == null) {
			String from = p.def.inputs().getFirst().resource();
			GpuImage src = this.images.get(from, this.parity);
			GpuImage dst = this.images.get(p.def.outputs().getFirst(), this.parity);
			blit(cmd, stack, src.sync, src.image, src.width, src.height, dst.sync, dst.image, this.images.nearestOnly(from));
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
		this.lightmapSync.reset();
		this.images.resetSyncs();
		this.buffers.resetSyncs();
	}

	private void runPass(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, FrameData frame) {
		if (p.cache != null) {
			if (!p.cache.due()) {
				// what it wrote last time stays, mipmaps included
				GpuProfiler.mark(cmd, GpuProfiler.PASS_PREFIX + p.def.name());
				return;
			}
			this.updates.ran(p.cache, frame);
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
			if (r != null && r.mipmaps() == Mipmaps.AUTO && this.pack.levelsReadAfter(p.def, out)) {
				PackImages.generateMipmaps(cmd, stack, this.barriers, this.images.get(out, this.parity));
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
			if (!depthFromWorld()) {
				copySceneDepth(cmd, stack, this.images.get(PackDefinition.TRANSLUCENT_DEPTH, parity));
			}
			if (coversHand()) {
				this.barriers.read(this.handDepthSync, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
			}
		}
		int readStages = compute ? VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT : this.graphicsStages;
		for (Input input : p.def.inputs()) {
			if (PackDefinition.isGameResource(input.resource())) {
				this.barriers.read(syncOf(input.resource(), parity, 0), readStages, VK_ACCESS_SHADER_READ_BIT);
			} else {
				this.images.get(input.resource(), parity).read(this.barriers, input.mip().at(iteration), readStages);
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
		PassObjects.Bindings b = p.bindings(iteration);
		recordPass(cmd, stack, p, b, parity, frame);
		if (p.def.type() == PassType.TERRAIN && this.translucentObjects != null && depthFromWorld()) {
			copySceneDepth(cmd, stack, this.images.get(PackDefinition.TRANSLUCENT_DEPTH, parity));
		}
		if (translucentPass && this.translucentHand != null && !this.models.translucentHand.isEmpty()) {
			this.barriers.read(this.handDepthSync, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
				VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
			for (String out : p.def.colorOutputs()) {
				this.barriers.write(syncOf(out, parity, 0), VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
					VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
			}
			this.barriers.flush(cmd, stack);
			this.translucentHand.record(cmd, stack, this.models.translucentHand, this.frameSet.handle(), b.inputSet[parity], parity, this.samplerLinear,
				this.samplerNearest);
		}
	}

	private boolean coversHand() {
		return this.handCover != null && this.handDrawn;
	}

	/** Old packs know only the depth of what they draw, so translucent_depth starts as the depth right after the terrain pass, before the game draws the rest. */
	private boolean depthFromWorld() {
		return this.pack.foreign() != null && this.terrain != null;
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
				if (this.far != null) {
					this.far.storageSet = set;
				}
				if (this.entities != null) {
					this.entities.storageSet = set;
				}
				if (this.hand != null) {
					this.hand.storageSet(set);
				}
			}
			case SKY -> {
				if (this.sky != null) {
					this.sky.storageSet = set;
				}
			}
			case SHADOW -> {
				this.shadow.terrain.storageSet = set;
				if (this.shadow.entities != null) {
					this.shadow.entities.storageSet = set;
				}
			}
			case TRANSLUCENT -> {
				this.translucentTerrain.storageSet = set;
				if (this.farTranslucent != null) {
					this.farTranslucent.storageSet = set;
				}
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

	private void drawFar(VkCommandBuffer cmd, MemoryStack stack, FarDraw far, PassObjects.Bindings b, int parity, long uniforms) {
		if (this.pack.farApart()) {
			RenderPasses.viewport(cmd, stack, b.width, b.height, (float) PackDefinition.FAR_BEHIND);
		}
		far.draw(cmd, stack, this.frameSet.handle(), b.inputSet[parity], uniforms, this.samplerLinear);
		if (this.pack.farApart()) {
			RenderPasses.viewport(cmd, stack, b.width, b.height, 1.0F);
		}
	}

	private void recordPass(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, PassObjects.Bindings b, int parity, FrameData frame) {
		useStorage(p, parity);
		if (p.def.type() == PassType.COMPUTE) {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.pipeline);
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, p.pipelineLayout, 0,
				p.storageSetLayout != 0L ? stack.longs(this.frameSet.handle(), b.inputSet[parity], b.outputSet[parity], b.storageSet[parity])
					: stack.longs(this.frameSet.handle(), b.inputSet[parity], b.outputSet[parity]), null);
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
			this.shadow.record(cmd, stack, p, parity, frame, this.models,
				new ShadowMap.Shared(this.frameSet.handle(), this.samplerLinear, this.samplerNearest, indirectBuffer()), this.images.get(PackDefinition.SHADOW_DEPTH, parity),
				this.images.has(PackDefinition.SHADOW_DEPTH_TRANSLUCENT) ? this.images.get(PackDefinition.SHADOW_DEPTH_TRANSLUCENT, parity) : null);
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
		FarDraw far = terrainPass ? this.far : translucentPass ? this.farTranslucent : null;
		boolean drawsFar = far != null && far.prepare(frame);
		VkClearValue.Buffer clear = null;
		if (terrainPass || translucentPass) {
			// terrain targets start empty every frame (0 means "no terrain here"), and so does the game's depth (0 is the far plane);
			// translucent layers start transparent, their depth is loaded
			clear = VkClearValue.calloc(p.def.outputs().size() + 1, stack);
		} else if (skyPass) {
			clear = VkClearValue.calloc(p.def.outputs().size(), stack);
		}
		RenderPasses.begin(cmd, p.renderPass, b.framebuffer[parity], b.width, b.height, clear);
		if (!skyPass) {
			// the sky pass's program binds its own sets
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(this.frameSet.handle(), b.inputSet[parity]), null);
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
				this.entities.draw(cmd, stack, this.models.opaque, this.frameSet.handle(), b.inputSet[parity], this.terrain.uniformBuffer,
					this.samplerLinear, this.samplerNearest);
				this.opaqueModelsDrawn = true;
				this.entitiesDrawn = this.pack.drawsEntities();
			}
			this.terrain.drawGenerated(cmd, stack, p, this.frameSet.handle(), b.inputSet[parity], this.samplerLinear, 0, indirectBuffer());
			if (drawsFar) {
				// after everything that hides it
				drawFar(cmd, stack, far, b, parity, this.terrain.uniformBuffer);
			}
			if (this.modelDepth != null) {
				this.modelDepth.draw(cmd, stack, this.models.translucent, this.frameSet.handle(), b.inputSet[parity], this.terrain.uniformBuffer,
					this.samplerLinear, this.samplerNearest);
			}
		} else if (skyPass) {
			if (this.sky != null) {
				this.sky.draw(cmd, stack, GameCapture.draws(GameCategory.SKY), this.frameSet.handle(), b.inputSet[parity], this.samplerLinear, this.samplerNearest);
			}
		} else if (translucentPass) {
			// the game's order: opaque particles, translucent models, translucent terrain back to front, translucent particles, clouds, weather;
			// the outline of a block before or after the terrain, as the block is opaque or translucent
			if (coversHand()) {
				this.handCover.cover(cmd, stack, this.handCoverSet);
			}
			if (drawsFar) {
				drawFar(cmd, stack, far, b, parity, this.translucentTerrain.uniformBuffer);
			}
			List<GameCapture.Draw> particles = GameCapture.draws(GameCategory.PARTICLES);
			GameDraw particleDraw = this.gameDraws.get(GameCategory.PARTICLES);
			if (particleDraw != null) {
				particleDraw.draw(cmd, stack, particles.stream().filter(d -> !GameDraw.blended(d.pipeline())).toList(), this.frameSet.handle(), b.inputSet[parity],
					this.samplerLinear, this.samplerNearest);
			}
			if (this.translucentEntities != null && this.translucentTerrain != null) {
				this.translucentEntities.draw(cmd, stack, this.models.translucent, this.frameSet.handle(), b.inputSet[parity], this.translucentTerrain.uniformBuffer,
					this.samplerLinear, this.samplerNearest);
			}
			drawOutline(cmd, stack, false, b.inputSet[parity], frame);
			if (translucentTerrain) {
				vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(this.frameSet.handle(), b.inputSet[parity]), null);
				if (this.translucentTerrain.usesExternal()) {
					if (preparedExternal != null) {
						this.translucentTerrain.drawExternal(cmd, stack, p.pipelineLayout, this.samplerLinear, preparedExternal);
					}
				} else {
					this.translucentTerrain.drawCaptured(cmd, stack, p.pipelineLayout, this.samplerLinear);
				}
			}
			if (this.translucentTerrain != null) {
				this.translucentTerrain.drawGenerated(cmd, stack, p, this.frameSet.handle(), b.inputSet[parity], this.samplerLinear, 0, indirectBuffer());
			}
			drawOutline(cmd, stack, true, b.inputSet[parity], frame);
			if (particleDraw != null) {
				particleDraw.draw(cmd, stack, particles.stream().filter(d -> GameDraw.blended(d.pipeline())).toList(), this.frameSet.handle(), b.inputSet[parity],
					this.samplerLinear, this.samplerNearest);
			}
			for (GameCategory category : List.of(GameCategory.CLOUDS, GameCategory.WEATHER)) {
				GameDraw game = this.gameDraws.get(category);
				if (game != null) {
					game.draw(cmd, stack, GameCapture.draws(category), this.frameSet.handle(), b.inputSet[parity], this.samplerLinear, this.samplerNearest);
				}
			}
			if (coversHand() && this.pack.readAfter(p.def, PackDefinition.TRANSLUCENT_DEPTH)) {
				this.handCover.restore(cmd, stack, this.handCoverSet);
			}
		} else {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipeline);
			bindStorage(cmd, stack, p, b, parity);
			if (p.indirectSlot >= 0) {
				vkCmdDrawIndirect(cmd, this.indirect.buffer(), IndirectCommands.offset(p.indirectSlot), 1, IndirectCommands.STRIDE);
			} else {
				vkCmdDraw(cmd, p.def.draw().vertices(), p.def.draw().instances(), 0, 0);
			}
			if (this.motionEntities != null && p.def.name().equals(PackDefinition.MOTION_PASS) && this.entitiesDrawn) {
				this.motionEntities.draw(cmd, stack, this.models.opaque, this.frameSet.handle(), b.inputSet[parity], this.terrain.uniformBuffer,
					this.samplerLinear, this.samplerNearest);
			}
			if (this.handMotion != null && this.handDrawn && p.def.name().equals(PackDefinition.MOTION_PASS)) {
				this.handMotion.record(cmd, stack, this.frameSet.handle(), b.inputSet[parity], this.hand.uniformBuffer(), this.samplerLinear, this.samplerNearest);
			}
		}
		vkCmdEndRenderPass(cmd);
	}

	private void drawOutline(VkCommandBuffer cmd, MemoryStack stack, boolean afterTerrain, long inputSet, FrameData frame) {
		if (this.outlines != null) {
			this.gameDraws.get(GameCategory.OUTLINE).draw(cmd, stack, this.outlines.draws(BlockOutlines.outlines(), afterTerrain, frame.view, this.displayHeight, frame.frameIndex),
				this.frameSet.handle(), inputSet, this.samplerLinear, this.samplerNearest);
		}
	}

	private long indirectBuffer() {
		return this.indirect != null ? this.indirect.buffer() : 0L;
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
