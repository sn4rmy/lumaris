package io.github.sn4rmy.lumaris.game;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;

/**
 * The outline of the block the player aims at, taken from the game for a pack that draws it itself (docs/FORMAT.md §4.9). It is taken where
 * the game submits it and not by its pipeline, which draws the lines of other things too. Render thread only.
 */
public final class BlockOutlines {
	/** {@code pose}: from the block to the camera's place; {@code afterTerrain}: the block is translucent; {@code mark}: a {@link BlockMark}. */
	public record Outline(Matrix4f pose, VoxelShape shape, int color, float width, boolean afterTerrain, int mark) {}

	private static final List<Outline> OUTLINES = new ArrayList<>();

	private BlockOutlines() {
	}

	/** With high contrast the game draws two, a wide black one first. */
	public static void take(PoseStack pose, BlockOutlineRenderState state, int color, float width, boolean afterTerrain) {
		var level = Minecraft.getInstance().level;
		int mark = level != null ? BlockMark.of(level.getBlockState(state.pos()), state.pos()) : 0;
		OUTLINES.add(new Outline(new Matrix4f(pose.last().pose()), state.shape(), color, width, afterTerrain, mark));
	}

	public static List<Outline> outlines() {
		return OUTLINES;
	}

	/** Before the game submits those of another frame. */
	public static void clear() {
		OUTLINES.clear();
	}
}
