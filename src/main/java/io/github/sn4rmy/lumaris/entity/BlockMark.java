package io.github.sn4rmy.lumaris.entity;

import io.github.sn4rmy.lumaris.terrain.BlockIds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a pack is told about the block that cracks or the outline are drawn on: in the low 16 bits its id ({@link BlockIds}), above them the
 * light there, 4 bits block and 4 bits sky, and the highest bit. For cracks it takes the place of the light in their vertices, which the
 * game's shader for them does not look at. Render thread only.
 */
public final class BlockMark {
	/** What the camera poses of cracks carry, and what makes vertices with them, see PoseMixin. */
	public interface Holder {
		int lumaris$mark();

		void lumaris$mark(int mark);
	}

	private static final int PRESENT = 1 << 31;
	private static boolean cracks;
	private static int current;

	private BlockMark() {
	}

	/** Whether the pack draws cracks itself: only then they get a mark. */
	public static void install(boolean drawsCracks) {
		cracks = drawsCracks;
		current = 0;
	}

	public static int of(BlockState state, BlockPos pos) {
		ClientLevel level = Minecraft.getInstance().level;
		int light = 0;
		if (level != null) {
			light = LightCoordsUtil.getLightCoords(LightCoordsUtil.BrightnessGetter.DEFAULT, level, state, pos);
			if (state.isSolidRender()) {
				// inside it is dark
				for (Direction side : Direction.values()) {
					light = LightCoordsUtil.max(light, LightCoordsUtil.getLightCoords(level, pos.relative(side)));
				}
			}
		}
		return PRESENT | LightCoordsUtil.sky(light) << 20 | LightCoordsUtil.block(light) << 16 | BlockIds.idOf(state) & 0xFFFF;
	}

	/** The game submits the cracks of this block. {@link #end} follows. */
	public static void begin(BlockState state, BlockPos pos) {
		current = cracks ? of(state, pos) : 0;
	}

	public static void end() {
		current = 0;
	}

	/** Of the block whose cracks are being submitted, 0 at any other time. */
	public static int current() {
		return current;
	}

	/** For the cracks of a block entity, which the game submits with this pose. */
	public static void mark(Object pose, BlockState state, BlockPos pos) {
		((Holder) pose).lumaris$mark(cracks ? of(state, pos) : 0);
	}
}
