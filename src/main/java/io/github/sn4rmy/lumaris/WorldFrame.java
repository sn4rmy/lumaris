package io.github.sn4rmy.lumaris;

import io.github.sn4rmy.lumaris.mixin.ClientLevelAccessor;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.client.ClientClockManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** The part of the frame uniforms that describes the world around the camera and the player (docs/FORMAT.md §7). Render thread only. */
public final class WorldFrame {
	/** Seconds after which about two thirds of a change in the climate have arrived. */
	private static final float CLIMATE_SECONDS = 5.0F;
	private static final float LIGHT_SECONDS = 1.0F;
	private static float[] wetnessTime = PackDefinition.DEFAULT_WETNESS_TIME;

	private static final Map<Biome, Float> DOWNFALL = new WeakHashMap<>();
	private static List<BiomeMatcher> biomeGroups = List.of();

	private record BiomeMatcher(List<Identifier> biomes, List<TagKey<Biome>> tags, float seconds) {
		boolean matches(Holder<Biome> biome) {
			return this.biomes.stream().anyMatch(biome::is) || this.tags.stream().anyMatch(biome::is);
		}
	}

	private WorldFrame() {
	}

	static void install(List<PackDefinition.BiomeGroup> groups, float[] wetness) {
		wetnessTime = wetness;
		List<BiomeMatcher> matchers = new ArrayList<>();
		for (PackDefinition.BiomeGroup group : groups) {
			List<Identifier> biomes = new ArrayList<>();
			List<TagKey<Biome>> tags = new ArrayList<>();
			for (String entry : group.biomes()) {
				if (entry.startsWith("#")) {
					tags.add(TagKey.create(Registries.BIOME, Identifier.parse(entry.substring(1))));
				} else {
					biomes.add(Identifier.parse(entry));
				}
			}
			matchers.add(new BiomeMatcher(biomes, tags, group.fade()));
		}
		biomeGroups = matchers;
	}

	/** Always below 1: a camera a hair before the next block would round up to it, and packs would take that for a step of a whole block. */
	private static float fraction(double position, int block) {
		return Math.min((float) (position - block), Math.nextDown(1.0F));
	}

	/** {@code snap}: the view has jumped (a teleport, another world): smoothed values start at their targets. */
	static void update(FrameData frame, Minecraft mc, LevelRenderState state, boolean snap) {
		ClientLevel level = mc.level;
		CameraRenderState camera = state.cameraRenderState;
		SkyRenderState sky = state.skyRenderState;
		float partial = state.worldPartialTicks;

		frame.cameraFluid = switch (camera.fogType) {
			case WATER -> 1;
			case LAVA -> 2;
			case POWDER_SNOW -> 3;
			default -> 0;
		};
		frame.cameraView = camera.isFirstPerson ? 0 : 1;
		BlockPos pos = BlockPos.containing(camera.pos);
		frame.cameraBlock.set(pos.getX(), pos.getY(), pos.getZ(), 0);
		frame.cameraFract.set(fraction(camera.pos.x, pos.getX()), fraction(camera.pos.y, pos.getY()), fraction(camera.pos.z, pos.getZ()), 0.0F);
		frame.cloudHeight = state.cloudHeight;
		frame.gamma = mc.options.gamma().get().floatValue();
		frame.wetness = smooth(frame.wetness, frame.rain, wetnessTime[frame.rain > frame.wetness ? 0 : 1], frame.deltaTime, snap);

		float angleY = (float) Math.toRadians(180.0F - sky.endFlashYAngle);
		float angleX = (float) Math.toRadians(-90.0F - sky.endFlashXAngle);
		// as the game turns the flash's quad (SkyRenderer.renderEndFlash)
		Vector3f flash = new Matrix4f().rotateY(angleY).rotateX(angleX).transformDirection(new Vector3f(0.0F, 1.0F, 0.0F));
		frame.endFlash.set(flash, sky.skybox == DimensionType.Skybox.END ? sky.endFlashIntensity : 0.0F);
		if (level == null) {
			return;
		}
		updateLevel(frame, mc, level, sky, pos, partial, snap);
		updatePlayer(frame, mc, camera, partial);
	}

	private static void updateLevel(FrameData frame, Minecraft mc, ClientLevel level, SkyRenderState sky, BlockPos pos, float partial, boolean snap) {
		DimensionType type = level.dimensionType();
		frame.dimensionFlags = (type.hasSkyLight() ? FrameData.DIMENSION_SKY_LIGHT : 0)
			| (type.hasCeiling() ? FrameData.DIMENSION_CEILING : 0)
			| (sky.skybox == DimensionType.Skybox.OVERWORLD ? FrameData.DIMENSION_SUN : 0)
			| (sky.skybox == DimensionType.Skybox.END ? FrameData.DIMENSION_END_SKY : 0)
			| (type.hasFixedTime() ? FrameData.DIMENSION_FIXED_TIME : 0);
		frame.worldBounds.set(level.getMinY(), level.getHeight(), level.getSeaLevel(), 0);
		// as the game's lightmap has it (LightmapRenderStateExtractor)
		frame.ambientLight.set(mc.gameRenderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.AMBIENT_LIGHT_COLOR, partial), 1.0F);

		// a dimension without a clock of its own shows the Overworld's time
		Optional<? extends Holder<WorldClock>> holder = type.defaultClock();
		if (holder.isEmpty()) {
			holder = level.registryAccess().get(WorldClocks.OVERWORLD);
		}
		frame.worldDay = 0;
		frame.worldTime = 0.0F;
		if (holder.isPresent()) {
			ClientClockManager.ClientClockInstance clock = level.clockManager().getInstance(holder.get());
			double ticks = (clock.totalTicks() % 24000L) + clock.partialTick() + partial * clock.rate();
			long day = clock.totalTicks() / 24000L;
			if (ticks >= 24000.0) {
				ticks -= 24000.0;
				day++;
			}
			frame.worldDay = (int) day;
			frame.worldTime = (float) ticks;
		}

		float block = level.getBrightness(LightLayer.BLOCK, pos) / 15.0F;
		float skyLight = level.getBrightness(LightLayer.SKY, pos) / 15.0F;
		frame.cameraLight.set(block, skyLight, smooth(frame.cameraLight.z, block, LIGHT_SECONDS, frame.deltaTime, snap),
			smooth(frame.cameraLight.w, skyLight, LIGHT_SECONDS, frame.deltaTime, snap));
		frame.lightningFlash = !mc.options.hideLightningFlash().get() && ((ClientLevelAccessor) level).lumaris$skyFlashTime() > 0 ? 1.0F : 0.0F;

		Holder<Biome> biome = level.getBiome(pos);
		Biome.Precipitation precipitation = biome.value().getPrecipitationAt(pos, level.getSeaLevel());
		Vector4f climate = frame.climate;
		climate.set(
			smooth(climate.x, biome.value().getBaseTemperature(), CLIMATE_SECONDS, frame.deltaTime, snap),
			smooth(climate.y, downfall(biome.value()), CLIMATE_SECONDS, frame.deltaTime, snap),
			smooth(climate.z, precipitation == Biome.Precipitation.RAIN ? 1.0F : 0.0F, CLIMATE_SECONDS, frame.deltaTime, snap),
			smooth(climate.w, precipitation == Biome.Precipitation.SNOW ? 1.0F : 0.0F, CLIMATE_SECONDS, frame.deltaTime, snap));
		for (int i = 0; i < biomeGroups.size(); i++) {
			BiomeMatcher group = biomeGroups.get(i);
			frame.biomeWeights[i] = smooth(frame.biomeWeights[i], group.matches(biome) ? 1.0F : 0.0F, group.seconds(), frame.deltaTime, snap);
		}
	}

	private static void updatePlayer(FrameData frame, Minecraft mc, CameraRenderState camera, float partial) {
		LocalPlayer player = mc.player;
		if (player == null) {
			return;
		}
		Vec3 eye = player.getEyePosition(camera.cameraEntityPartialTicks).subtract(camera.pos);
		frame.playerEye.set((float) eye.x, (float) eye.y, (float) eye.z, 0.0F);
		float nightVision = 0.0F;
		if (player.hasEffect(MobEffects.NIGHT_VISION)) {
			nightVision = GameRenderer.nightVisionScale(player, partial);
		} else if (player.hasEffect(MobEffects.CONDUIT_POWER)) {
			nightVision = player.getWaterVision();
		}
		// the pulse of the Darkness effect, as the game's lightmap has it (LightmapRenderStateExtractor)
		float setting = mc.options.darknessEffectScale().get().floatValue();
		float darkness = player.getEffectBlendFactor(MobEffects.DARKNESS, partial) * setting;
		float pulse = Math.max(0.0F, Mth.cos((player.tickCount - partial) * (float) Math.PI * 0.025F) * 0.45F * darkness) * setting;
		frame.effects.set(nightVision, player.getEffectBlendFactor(MobEffects.BLINDNESS, partial), darkness, pulse);
		BlockState main = heldBlock(player.getMainHandItem());
		BlockState off = heldBlock(player.getOffhandItem());
		frame.heldLight.set(heldLight(player.getMainHandItem()), heldLight(player.getOffhandItem()), main != null ? BlockIds.idOf(main) : 0,
			off != null ? BlockIds.idOf(off) : 0);
	}

	/** Light of the block that {@code stack} places, 0 for other items. */
	static int heldLight(ItemStack stack) {
		BlockState block = heldBlock(stack);
		return block != null ? block.getLightEmission() : 0;
	}

	private static BlockState heldBlock(ItemStack stack) {
		return stack.getItem() instanceof BlockItem item ? item.getBlock().defaultBlockState() : null;
	}

	private static float smooth(float from, float to, float seconds, float deltaTime, boolean snap) {
		return snap || seconds <= 0.0F ? to : to + (from - to) * (float) Math.exp(-deltaTime / seconds);
	}

	/** The game keeps a biome's downfall to itself and only writes it into its data format. */
	public static float downfall(Biome biome) {
		return DOWNFALL.computeIfAbsent(biome, b -> {
			try {
				Field settings = Biome.class.getDeclaredField("climateSettings");
				settings.setAccessible(true);
				Object value = settings.get(b);
				Method downfall = value.getClass().getDeclaredMethod("downfall");
				downfall.setAccessible(true);
				return (Float) downfall.invoke(value);
			} catch (ReflectiveOperationException | RuntimeException e) {
				LumarisClient.LOGGER.warn("[Lumaris] Cannot read the downfall of a biome: {}", e.toString());
				return 0.5F;
			}
		});
	}
}
