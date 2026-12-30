package io.github.sn4rmy.lumaris;

import io.github.sn4rmy.lumaris.pack.PackDefinition.ItemGroup;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** The player as packs see them: the block of {@code <lumaris_player.glsl>} (docs/FORMAT.md §7.1), and what old packs ask for. Render thread only. */
public final class PlayerState {
	/** In descriptor set 0. */
	public static final int BINDING = 5;
	/** std140. */
	public static final int SIZE = 80;

	/** Bit by bit the PLAYER_ constants of the header, in their order. */
	public enum Flag {
		SURVIVAL(player -> Minecraft.getInstance().gameMode.getPlayerMode().isSurvival()),
		SPECTATOR(LocalPlayer::isSpectator),
		SNEAKING(LocalPlayer::isCrouching),
		SPRINTING(LocalPlayer::isSprinting),
		SWIMMING(LocalPlayer::isSwimming),
		GLIDING(LocalPlayer::isFallFlying),
		ON_GROUND(LocalPlayer::onGround),
		RIDING(LocalPlayer::isPassenger),
		SLEEPING(LocalPlayer::isSleeping),
		IN_WATER(LocalPlayer::isInWater),
		IN_LAVA(LocalPlayer::isInLava),
		BURNING(LocalPlayer::isOnFire),
		INVISIBLE(LocalPlayer::isInvisible),
		LEFT_HANDED(player -> player.getMainArm() == HumanoidArm.LEFT),
		HUD_HIDDEN(player -> Minecraft.getInstance().gui.hud.isHidden());

		private final Predicate<LocalPlayer> is;

		Flag(Predicate<LocalPlayer> is) {
			this.is = is;
		}

		public boolean of(LocalPlayer player) {
			return this.is.test(player);
		}
	}

	private record Group(Set<Item> items, List<TagKey<Item>> tags) {}

	private static List<Group> groups = List.of();
	private static final Map<Item, Integer> ITEM_IDS = new IdentityHashMap<>();

	private PlayerState() {
	}

	static void install(List<ItemGroup> definition) {
		List<Group> resolved = new ArrayList<>();
		for (ItemGroup group : definition) {
			Set<Item> items = new HashSet<>();
			List<TagKey<Item>> tags = new ArrayList<>();
			for (String entry : group.items()) {
				if (entry.startsWith("#")) {
					tags.add(TagKey.create(Registries.ITEM, Identifier.parse(entry.substring(1))));
				} else {
					BuiltInRegistries.ITEM.getOptional(Identifier.parse(entry)).ifPresentOrElse(items::add,
						() -> LumarisClient.LOGGER.warn("[Lumaris] Item group '{}': unknown item '{}' (ignored)", group.name(), entry));
				}
			}
			resolved.add(new Group(items, tags));
		}
		groups = resolved;
		tagsChanged();
	}

	/** Tags have changed: the ids found so far may be wrong. */
	static void tagsChanged() {
		ITEM_IDS.clear();
	}

	private static int groupId(Item item) {
		return groups.isEmpty() ? 0 : ITEM_IDS.computeIfAbsent(item, key -> {
			for (int i = 0; i < groups.size(); i++) {
				Group group = groups.get(i);
				if (group.items.contains(key) || group.tags.stream().anyMatch(key.builtInRegistryHolder()::is)) {
					return i + 1;
				}
			}
			return 0;
		});
	}

	private static LevelRenderState level() {
		return Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState;
	}

	/** The block the player aims at, also while the game draws no outline around it. */
	public static @Nullable BlockPos target() {
		return level().blockOutlineRenderState == null ? null : level().blockOutlineRenderState.pos();
	}

	/** The id of its block group, 0 for none. */
	public static int targetId() {
		Minecraft mc = Minecraft.getInstance();
		BlockPos at = target();
		return at == null || mc.level == null ? 0 : BlockIds.idOf(mc.level.getBlockState(at));
	}

	public static float health(LocalPlayer player) {
		return player.getHealth() / player.getMaxHealth();
	}

	public static float hunger(LocalPlayer player) {
		return player.getFoodData().getFoodLevel() / 20.0F;
	}

	public static float air(LocalPlayer player) {
		return (float) player.getAirSupply() / player.getMaxAirSupply();
	}

	/** Fills the block for this frame. */
	public static void write(ByteBuffer block) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		float partial = level().worldPartialTicks;
		Vec3 look = player.getViewVector(partial);
		block.putFloat(0, (float) look.x).putFloat(4, (float) look.y).putFloat(8, (float) look.z);
		BlockPos target = target();
		block.putInt(16, target != null ? target.getX() : 0).putInt(20, target != null ? target.getY() : 0).putInt(24, target != null ? target.getZ() : 0)
			.putInt(28, target != null ? 1 : 0);
		block.putInt(32, groupId(player.getMainHandItem().getItem())).putInt(36, groupId(player.getOffhandItem().getItem()));
		block.putInt(40, targetId());
		int flags = 0;
		for (Flag flag : Flag.values()) {
			flags |= flag.of(player) ? 1 << flag.ordinal() : 0;
		}
		block.putInt(44, flags);
		block.putFloat(48, Math.clamp(health(player), 0.0F, 1.0F)).putFloat(52, player.getMaxHealth());
		block.putFloat(56, Math.clamp(hunger(player), 0.0F, 1.0F)).putFloat(60, Math.clamp(air(player), 0.0F, 1.0F));
		block.putFloat(64, Math.clamp(player.getArmorValue() / 20.0F, 0.0F, 1.0F));
		block.putFloat(68, player.hurtDuration > 0 ? Math.clamp((player.hurtTime - partial) / player.hurtDuration, 0.0F, 1.0F) : 0.0F);
	}
}
