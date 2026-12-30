package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/** What old packs want to know about the player and the place, besides what the runtime knows anyway. */
final class GameState {
	/** The kinds of biomes of old versions, in the order of their numbers. */
	private static final List<String> CATEGORIES = List.of("NONE", "TAIGA", "EXTREME_HILLS", "JUNGLE", "MESA", "PLAINS", "SAVANNA", "ICY", "THE_END", "BEACH", "FOREST", "OCEAN",
		"DESERT", "RIVER", "SWAMP", "MUSHROOM", "NETHER");
	private static final List<String> PRECIPITATION = List.of("NONE", "RAIN", "SNOW");
	/** Biomes of mods can have several of these tags. The first one counts: dimensions and water, then climates, then what only says how the land looks. */
	private static final List<Map.Entry<TagKey<Biome>, String>> BY_TAG = List.of(Map.entry(BiomeTags.IS_NETHER, "NETHER"), Map.entry(BiomeTags.IS_END, "THE_END"),
		Map.entry(BiomeTags.IS_OCEAN, "OCEAN"), Map.entry(BiomeTags.IS_RIVER, "RIVER"), Map.entry(BiomeTags.IS_BEACH, "BEACH"), Map.entry(BiomeTags.IS_BADLANDS, "MESA"),
		Map.entry(BiomeTags.IS_SAVANNA, "SAVANNA"), Map.entry(BiomeTags.IS_JUNGLE, "JUNGLE"), Map.entry(BiomeTags.IS_TAIGA, "TAIGA"), Map.entry(BiomeTags.IS_FOREST, "FOREST"),
		Map.entry(BiomeTags.IS_MOUNTAIN, "EXTREME_HILLS"));
	/** Numbers of biomes, given out as names come up: only that they differ counts. */
	private static final Map<String, Integer> BIOMES = new HashMap<>();

	/** In ticks: when the clouds, as wide as their texture, are where they were. */
	private static final long CLOUD_ROUND = 256 * 400;

	private final Map<Item, Integer> items = new IdentityHashMap<>();

	GameState(IdMap items) {
		items.ids().forEach((number, names) -> {
			for (String name : names) {
				Identifier id = Identifier.tryParse(name);
				if (id != null) {
					BuiltInRegistries.ITEM.getOptional(id).ifPresent(item -> this.items.putIfAbsent(item, number));
				}
			}
		});
	}

	private static synchronized int number(String biome) {
		return BIOMES.computeIfAbsent(biome, name -> BIOMES.size() + 1);
	}

	/** {@code BIOME_PLAINS}, {@code CAT_OCEAN}, {@code PPT_RAIN}. */
	static @Nullable Expression constant(String name) {
		if (name.startsWith("BIOME_")) {
			return new Expression.Constant(number(name.substring("BIOME_".length())));
		}
		int at = name.startsWith("CAT_") ? CATEGORIES.indexOf(name.substring("CAT_".length())) : name.startsWith("PPT_") ? PRECIPITATION.indexOf(name.substring("PPT_".length())) : -1;
		return at < 0 ? null : new Expression.Constant(at);
	}

	static double renderDistance() {
		return Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
	}

	/** How far the sun has turned since noon, in whole turns. */
	double sunAngle() {
		Minecraft mc = Minecraft.getInstance();
		return mc.gameRenderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.SUN_ANGLE, mc.gameRenderer.gameRenderState().levelRenderState.worldPartialTicks) / 360.0;
	}

	/** Where lightning strikes, from the camera; the fourth number says whether it does. */
	double lightning(FrameData frame, int component) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null && frame.thunder > 0.0F) {
			for (Entity entity : mc.level.entitiesForRendering()) {
				if (entity instanceof LightningBolt) {
					return switch (component) {
						case 0 -> entity.getX() - frame.cameraX;
						case 1 -> entity.getY() - frame.cameraY;
						case 2 -> entity.getZ() - frame.cameraZ;
						default -> 1.0;
					};
				}
			}
		}
		return 0.0;
	}

	double heldItem(boolean other) {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? -1 : this.items.getOrDefault((other ? player.getOffhandItem() : player.getMainHandItem()).getItem(), -1);
	}

	private static DoubleSupplier of(ToDoubleFunction<LocalPlayer> value) {
		return () -> {
			LocalPlayer player = Minecraft.getInstance().player;
			return player == null ? 0.0 : value.applyAsDouble(player);
		};
	}

	/** What only a player in survival or adventure has: -1 for all others. */
	private static DoubleSupplier survival(ToDoubleFunction<LocalPlayer> value) {
		return of(player -> Minecraft.getInstance().gameMode.getPlayerMode().isSurvival() ? value.applyAsDouble(player) : -1.0);
	}

	private static DoubleSupplier vehicle(ToDoubleFunction<Entity> value) {
		return of(player -> player.getVehicle() == null ? 0.0 : value.applyAsDouble(player.getVehicle()));
	}

	private static LevelRenderState level() {
		return Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState;
	}

	private static Vec3 cameraPosition() {
		return level().cameraRenderState.pos;
	}

	/** The block the player looks at, as long as the game shows an outline around it. */
	private static @Nullable BlockPos selected() {
		return level().blockOutlineRenderState == null ? null : level().blockOutlineRenderState.pos();
	}

	private static double selectedId() {
		BlockPos at = selected();
		return at == null || Minecraft.getInstance().level == null ? 0.0 : Math.max(0, BlockIds.idOf(Minecraft.getInstance().level.getBlockState(at)) - 1);
	}

	/** Every number and vector about the player. */
	void player(BiConsumer<String, DoubleSupplier> number, BiConsumer<String, Supplier<Vector3fc>> vector) {
		Map<String, Predicate<LocalPlayer>> truths = Map.ofEntries(Map.entry("is_alive", LocalPlayer::isAlive), Map.entry("is_burning", LocalPlayer::isOnFire),
			Map.entry("is_child", LocalPlayer::isBaby), Map.entry("is_glowing", LocalPlayer::isCurrentlyGlowing), Map.entry("is_hurt", player -> player.hurtTime > 0),
			Map.entry("is_in_lava", LocalPlayer::isInLava), Map.entry("is_in_water", LocalPlayer::isInWater), Map.entry("is_invisible", LocalPlayer::isInvisible),
			Map.entry("is_on_ground", LocalPlayer::onGround), Map.entry("is_ridden", LocalPlayer::isVehicle), Map.entry("is_riding", LocalPlayer::isPassenger),
			Map.entry("is_sneaking", LocalPlayer::isCrouching), Map.entry("is_sprinting", LocalPlayer::isSprinting), Map.entry("is_wet", LocalPlayer::isInWaterOrRain),
			Map.entry("isRiding", LocalPlayer::isPassenger), Map.entry("feetInWater", LocalPlayer::isInShallowWater), Map.entry("inSwimmingAnimation", LocalPlayer::isSwimming),
			Map.entry("isElytraFlying", LocalPlayer::isFallFlying), Map.entry("isSpectator", LocalPlayer::isSpectator),
			Map.entry("isRightHanded", player -> player.getMainArm() == HumanoidArm.RIGHT));
		truths.forEach((name, value) -> number.accept(name, of(player -> value.test(player) ? 1.0 : 0.0)));
		number.accept("currentPlayerHealth", survival(player -> player.getHealth() / player.getMaxHealth()));
		number.accept("maxPlayerHealth", survival(LocalPlayer::getMaxHealth));
		number.accept("currentPlayerHunger", survival(player -> player.getFoodData().getFoodLevel() / 20.0));
		number.accept("maxPlayerHunger", () -> 20.0);
		number.accept("currentPlayerAir", survival(player -> (double) player.getAirSupply() / player.getMaxAirSupply()));
		number.accept("maxPlayerAir", survival(LocalPlayer::getMaxAirSupply));
		number.accept("currentPlayerArmor", survival(player -> player.getArmorValue() / 50.0));
		number.accept("maxPlayerArmor", () -> 50.0);
		number.accept("playerMood", of(player -> Math.clamp(player.getCurrentMood(), 0.0F, 1.0F)));
		number.accept("constantMood", of(player -> Math.clamp(player.getCurrentMood(), 0.0F, 1.0F)));
		number.accept("hideGUI", () -> Minecraft.getInstance().gui.hud.isHidden() ? 1.0 : 0.0);
		vector.accept("playerLookVector", look(player -> player.getViewVector(1.0F)));
		vector.accept("playerBodyVector", look(LocalPlayer::getForward));
		number.accept("vehicleInWater", vehicle(vehicle -> vehicle.isInShallowWater() ? 1.0 : 0.0));
		number.accept("vehicleId", vehicle(vehicle -> EntityTags.groupId(vehicle.getType()) - 1.0));
		vector.accept("vehicleLookVector", look(player -> player.getVehicle() == null ? Vec3.ZERO : player.getVehicle().getForward()));
		vector.accept("relativeVehiclePosition", look(player -> player.getVehicle() == null ? Vec3.ZERO
			: player.getVehicle().getPosition(level().worldPartialTicks).subtract(cameraPosition())));
		number.accept("currentSelectedBlockId", GameState::selectedId);
		vector.accept("currentSelectedBlockPos", look(player -> selected() == null ? new Vec3(-256.0, -256.0, -256.0) : Vec3.atCenterOf(selected()).subtract(cameraPosition())));
	}

	private static Supplier<Vector3fc> look(Function<LocalPlayer, Vec3> vector) {
		return () -> {
			LocalPlayer player = Minecraft.getInstance().player;
			return player == null ? new Vector3f() : vector.apply(player).toVector3f();
		};
	}

	private static DoubleSupplier biome(ToDoubleFunction<Holder<Biome>> value) {
		return () -> {
			Minecraft mc = Minecraft.getInstance();
			return mc.level == null ? 0.0 : value.applyAsDouble(mc.level.getBiome(position()));
		};
	}

	private static BlockPos position() {
		return BlockPos.containing(cameraPosition());
	}

	/** Every number about the place. */
	void world(BiConsumer<String, DoubleSupplier> number) {
		number.accept("biome", biome(biome -> biome.unwrapKey().map(key -> number(key.identifier().getPath().toUpperCase(Locale.ROOT))).orElse(0)));
		number.accept("biome_category", biome(GameState::category));
		number.accept("biome_precipitation", biome(biome -> precipitation(biome.value()).ordinal()));
		number.accept("temperature", biome(biome -> biome.value().getBaseTemperature()));
		number.accept("rainfall", biome(biome -> io.github.sn4rmy.lumaris.WorldFrame.downfall(biome.value())));
		BooleanSupplier level = () -> Minecraft.getInstance().level != null;
		number.accept("logicalHeightLimit", () -> level.getAsBoolean() ? Minecraft.getInstance().level.dimensionType().logicalHeight() : 0.0);
		number.accept("cloudTime", () -> (level().gameTime % CLOUD_ROUND + level().worldPartialTicks) * 0.03);
		number.accept("heavyFog", () -> Minecraft.getInstance().gui.hud.getBossOverlay().shouldCreateWorldFog() ? 1.0 : 0.0);
		number.accept("glintAlpha", () -> Minecraft.getInstance().options.glintStrength().get());
		number.accept("textureFilteringMode", () -> Minecraft.getInstance().options.textureFiltering().get().ordinal());
		number.accept("chunkFadeTimeInv", () -> 0.001 / Minecraft.getInstance().options.chunkSectionFadeInTime().get());
		number.accept("ambientLight", () -> level.getAsBoolean() ? Minecraft.getInstance().level.dimensionType().ambientLight() : 0.0);
	}

	private static Biome.Precipitation precipitation(Biome biome) {
		return biome.getPrecipitationAt(position(), Minecraft.getInstance().level.getSeaLevel());
	}

	private static double category(Holder<Biome> biome) {
		String name = biome.unwrapKey().map(key -> key.identifier().getPath()).orElse("");
		String category = name.contains("swamp") ? "SWAMP" : name.contains("mushroom") ? "MUSHROOM" : name.equals("desert") ? "DESERT"
			: name.equals("snowy_plains") || name.equals("ice_spikes") ? "ICY" : name.contains("plains") || name.equals("meadow") ? "PLAINS" : null;
		if (category == null) {
			category = BY_TAG.stream().filter(entry -> biome.is(entry.getKey())).map(Map.Entry::getValue).findFirst().orElse("NONE");
		}
		return CATEGORIES.indexOf(category);
	}
}
