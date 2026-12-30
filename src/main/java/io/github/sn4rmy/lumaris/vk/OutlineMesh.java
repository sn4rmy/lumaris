package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.game.BlockOutlines.Outline;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ARGB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import static org.lwjgl.vulkan.VK10.*;

/** Makes draws for {@link GameDraw} out of block outlines: two triangles per edge without a width, which the vertex shader gives them. */
final class OutlineMesh {
	private static final VertexFormat FORMAT = DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH;
	private static final int POSITION = FORMAT.getElement("Position").offset();
	private static final int COLOR = FORMAT.getElement("Color").offset();
	private static final int NORMAL = FORMAT.getElement("Normal").offset();
	/** Holds how far along the edge the vertex is, in blocks; the width is one for all. */
	private static final int ALONG = FORMAT.getElement("LineWidth").offset();
	/** Which end of the edge each vertex is at. Every other one is on the other side of the line. */
	private static final int[] ENDS = {0, 0, 1, 1, 1, 0};
	/** The std140 block of the game's draws, {@code LumarisGameDraw}. */
	private static final int TRANSFORM_BYTES = 160;

	private final HostRing ring;

	OutlineMesh(VulkanDevice device, List<Runnable> destroyers) {
		this.ring = new HostRing(device, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
		destroyers.add(this.ring::destroy);
	}

	/** {@code windowHeight}: in the pixels that the widths of the outlines count. */
	List<GameCapture.Draw> draws(List<Outline> outlines, boolean afterTerrain, Matrix4f viewRotation, int windowHeight, long frame) {
		List<GameCapture.Draw> out = new ArrayList<>();
		for (Outline outline : outlines) {
			if (outline.afterTerrain() != afterTerrain) {
				continue;
			}
			List<double[]> edges = new ArrayList<>();
			outline.shape().forAllEdges((x1, y1, z1, x2, y2, z2) -> edges.add(new double[] {x1, y1, z1, x2, y2, z2}));
			if (edges.isEmpty()) {
				continue;
			}
			int stride = FORMAT.getVertexSize();
			HostRing.Slot vertices = this.ring.acquire((long) edges.size() * ENDS.length * stride, frame);
			ByteBuffer data = vertices.data();
			int at = 0;
			for (double[] edge : edges) {
				Vector3f[] ends = {outline.pose().transformPosition((float) edge[0], (float) edge[1], (float) edge[2], new Vector3f()),
					outline.pose().transformPosition((float) edge[3], (float) edge[4], (float) edge[5], new Vector3f())};
				Vector3f way = new Vector3f(ends[1]).sub(ends[0]);
				float length = way.length();
				way.div(Math.max(length, 1.0e-6F));
				for (int end : ENDS) {
					ends[end].get(at + POSITION, data);
					data.putInt(at + COLOR, ARGB.toABGR(outline.color()));
					data.put(at + NORMAL, snorm(way.x)).put(at + NORMAL + 1, snorm(way.y)).put(at + NORMAL + 2, snorm(way.z)).put(at + NORMAL + 3, (byte) 0);
					data.putFloat(at + ALONG, end * length);
					at += stride;
				}
			}
			vertices.flush();
			HostRing.Slot transform = this.ring.acquire(TRANSFORM_BYTES, frame);
			viewRotation.get(0, transform.data());
			new Matrix4f().get(64, transform.data());
			for (int i = 0; i < 4; i++) {
				transform.data().putFloat(128 + 4 * i, 1.0F);
			}
			outline.pose().transformPosition(0.5F, 0.5F, 0.5F, new Vector3f()).get(144, transform.data());
			transform.flush();
			out.add(new GameCapture.Draw(GameCategory.OUTLINE, GameCapture.outline(), vertices.buffer(), vertices.offset(), 0L, 0, edges.size() * ENDS.length, 0, 0,
				transform.buffer(), transform.offset(), TRANSFORM_BYTES, VkBridge.vkView(GameCapture.white()), 0L,
				VkBridge.vkView(Minecraft.getInstance().gameRenderer.lightmap()), 0L, 0L, 0L, 0L, 0L, 0L, 0L, outline.mark(), outline.width() / windowHeight));
		}
		return out;
	}

	private static byte snorm(float value) {
		return (byte) Math.round(Math.clamp(value, -1.0F, 1.0F) * 127.0F);
	}
}
