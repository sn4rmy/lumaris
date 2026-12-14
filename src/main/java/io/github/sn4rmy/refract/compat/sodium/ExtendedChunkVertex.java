package io.github.sn4rmy.refract.compat.sodium;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import io.github.sn4rmy.refract.terrain.BlockIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import org.lwjgl.system.MemoryUtil;

/**
 * Sodium's compact chunk vertex (20 bytes, written by Sodium's own encoder, so its shaders keep working) followed by 12 bytes for
 * Refract:
 * <pre>
 * 20: normal xyz (snorm8 each), shade (unorm8: Sodium's per-corner brightness, i.e. directional shade times AO)
 * 24: tint rgba (unorm8 each, the colour before the brightness is multiplied in)
 * 28: block id (uint16), 2 bytes unused
 * </pre>
 */
public final class ExtendedChunkVertex implements ChunkVertexType {
	public static final ExtendedChunkVertex INSTANCE = new ExtendedChunkVertex();
	public static final int COMPACT_STRIDE = 20;
	public static final int STRIDE = 32;

	private static final ThreadLocal<ByteBuffer> SCRATCH =
		ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(4 * COMPACT_STRIDE).order(ByteOrder.nativeOrder()));

	private final VertexFormat format;

	private ExtendedChunkVertex() {
		VertexFormat compact = ChunkMeshFormats.COMPACT.getVertexFormat();
		if (compact.getVertexSize() != COMPACT_STRIDE) {
			throw new IllegalStateException("Sodium's compact chunk vertex is " + compact.getVertexSize() + " bytes, expected " + COMPACT_STRIDE);
		}
		VertexFormat.Builder builder = VertexFormat.builder(0);
		for (VertexFormatElement element : compact.getElements()) {
			builder.addAttribute(element.name(), element.offset(), element.format().blockSize(), element.format(), 1);
		}
		// Sodium's shaders do not read it; the name only keeps the format's size right
		builder.addAttribute("refract_Extra", GpuFormat.RGB32_UINT);
		this.format = builder.build();
	}

	@Override
	public VertexFormat getVertexFormat() {
		return this.format;
	}

	@Override
	public ChunkVertexEncoder getEncoder() {
		ChunkVertexEncoder compact = ChunkMeshFormats.COMPACT.getEncoder();
		return (ptr, materialBits, vertices, sectionIndex) -> {
			long scratch = MemoryUtil.memAddress(SCRATCH.get());
			compact.write(scratch, materialBits, vertices, sectionIndex);
			int normal = packNormal(vertices);
			int blockId = BlockIds.current() & 0xFFFF;
			for (int i = 0; i < 4; i++) {
				ChunkVertexEncoder.Vertex vertex = vertices[i];
				long dst = ptr + (long) i * STRIDE;
				MemoryUtil.memCopy(scratch + (long) i * COMPACT_STRIDE, dst, COMPACT_STRIDE);
				int shade = Math.round(Math.clamp(vertex.ao, 0.0F, 1.0F) * 255.0F);
				MemoryUtil.memPutInt(dst + 20, normal | shade << 24);
				MemoryUtil.memPutInt(dst + 24, vertex.color);
				MemoryUtil.memPutInt(dst + 28, blockId);
			}
			return ptr + 4L * STRIDE;
		};
	}

	/** The quad's normal from its diagonals (works for quads with two equal corners too), as three snorm8 in the low bytes. */
	private static int packNormal(ChunkVertexEncoder.Vertex[] v) {
		float ax = v[2].x - v[0].x;
		float ay = v[2].y - v[0].y;
		float az = v[2].z - v[0].z;
		float bx = v[3].x - v[1].x;
		float by = v[3].y - v[1].y;
		float bz = v[3].z - v[1].z;
		float nx = ay * bz - az * by;
		float ny = az * bx - ax * bz;
		float nz = ax * by - ay * bx;
		float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (length < 1.0E-12F) {
			return 127 << 8;
		}
		return snorm8(nx / length) | snorm8(ny / length) << 8 | snorm8(nz / length) << 16;
	}

	private static int snorm8(float value) {
		return Math.round(value * 127.0F) & 0xFF;
	}
}
