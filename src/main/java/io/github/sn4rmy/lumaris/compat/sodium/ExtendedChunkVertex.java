package io.github.sn4rmy.lumaris.compat.sodium;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import org.lwjgl.system.MemoryUtil;

/**
 * Sodium's compact chunk vertex (20 bytes, written by Sodium's own encoder, so its shaders keep working) followed by 12 bytes for
 * Lumaris:
 * <pre>
 * 20: normal, octahedral (snorm8 x 2), low byte of the quad's middle u, shade (unorm8: Sodium's per-corner brightness, i.e.
 *     directional shade times AO)
 * 24: tint rgb (unorm8 each, the colour before the brightness is multiplied in), high byte of the middle u
 * 28: block id (uint16), middle v (unorm16)
 * </pre>
 * Bits that Sodium leaves empty in its own part hold what few packs ask for: the top two of both position words the {@link #tangent}, the
 * upper half of the material byte the light of the block.
 */
public final class ExtendedChunkVertex implements ChunkVertexType {
	public static final ExtendedChunkVertex INSTANCE = new ExtendedChunkVertex();
	public static final int COMPACT_STRIDE = 20;
	public static final int STRIDE = 32;
	private static final int MATERIAL = 18;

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
		builder.addAttribute("lumaris_Extra", GpuFormat.RGB32_UINT);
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
			int middleU = unorm16((vertices[0].u + vertices[1].u + vertices[2].u + vertices[3].u) * 0.25F);
			int middleV = unorm16((vertices[0].v + vertices[1].v + vertices[2].v + vertices[3].v) * 0.25F);
			int block = BlockIds.current();
			int blockAndV = block & 0xFFFF | middleV << 16;
			int tangent = tangent(vertices);
			for (int i = 0; i < 4; i++) {
				ChunkVertexEncoder.Vertex vertex = vertices[i];
				long dst = ptr + (long) i * STRIDE;
				MemoryUtil.memCopy(scratch + (long) i * COMPACT_STRIDE, dst, COMPACT_STRIDE);
				MemoryUtil.memPutInt(dst, MemoryUtil.memGetInt(dst) & 0x3FFFFFFF | tangent << 30);
				MemoryUtil.memPutInt(dst + 4, MemoryUtil.memGetInt(dst + 4) & 0x3FFFFFFF | tangent >> 2 << 30);
				MemoryUtil.memPutByte(dst + MATERIAL, (byte) (MemoryUtil.memGetByte(dst + MATERIAL) & 0xF | block >> 16 << 4));
				int shade = Math.round(Math.clamp(vertex.ao, 0.0F, 1.0F) * 255.0F);
				MemoryUtil.memPutInt(dst + 20, normal | (middleU & 0xFF) << 16 | shade << 24);
				MemoryUtil.memPutInt(dst + 24, vertex.color & 0xFFFFFF | middleU >> 8 << 24);
				MemoryUtil.memPutInt(dst + 28, blockAndV);
			}
			return ptr + 4L * STRIDE;
		};
	}

	/** The quad's normal from its diagonals (works for quads with two equal corners too), octahedral, as two snorm8 in the low bytes. */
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
		float sum = Math.abs(nx) + Math.abs(ny) + Math.abs(nz);
		if (sum < 1.0E-12F) {
			return 127 << 8;
		}
		float x = nx / sum;
		float y = ny / sum;
		if (nz < 0.0F) {
			float folded = (1.0F - Math.abs(y)) * (x < 0.0F ? -1.0F : 1.0F);
			y = (1.0F - Math.abs(x)) * (y < 0.0F ? -1.0F : 1.0F);
			x = folded;
		}
		return snorm8(x) | snorm8(y) << 8;
	}

	/**
	 * Where the texture's u grows on the quad: 0..7, in steps of 45 degrees from {@code lumaris_across(normal)} in the shader, plus 8 if the
	 * texture is mirrored. The sides of blocks and crossed plants hit a step, flowing water is up to half a step off.
	 */
	private static int tangent(ChunkVertexEncoder.Vertex[] q) {
		float ax = q[1].x - q[0].x, ay = q[1].y - q[0].y, az = q[1].z - q[0].z, au = q[1].u - q[0].u, av = q[1].v - q[0].v;
		float bx = q[2].x - q[0].x, by = q[2].y - q[0].y, bz = q[2].z - q[0].z, bu = q[2].u - q[0].u, bv = q[2].v - q[0].v;
		float turn = au * bv - bu * av < 0.0F ? -1.0F : 1.0F;
		float ux = (ax * bv - bx * av) * turn, uy = (ay * bv - by * av) * turn, uz = (az * bv - bz * av) * turn;
		float vx = (bx * au - ax * bu) * turn, vy = (by * au - ay * bu) * turn, vz = (bz * au - az * bu) * turn;
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (length < 1.0E-12F) {
			return 0;
		}
		nx /= length;
		ny /= length;
		nz /= length;
		boolean flat = Math.abs(ny) > 0.5F;
		float tx = flat ? ny : nz, ty = flat ? -nx : 0.0F, tz = flat ? 0.0F : -nx;
		float sx = ny * tz - nz * ty, sy = nz * tx - nx * tz, sz = nx * ty - ny * tx;
		int step = (int) Math.round(Math.atan2(ux * sx + uy * sy + uz * sz, ux * tx + uy * ty + uz * tz) / (Math.PI / 4.0)) & 7;
		// the same side as in terrainTangent() of the game's own meshes: v against u x normal
		float side = (uy * nz - uz * ny) * vx + (uz * nx - ux * nz) * vy + (ux * ny - uy * nx) * vz;
		return side < 0.0F ? step | 8 : step;
	}

	private static int unorm16(float value) {
		return Math.round(Math.clamp(value, 0.0F, 1.0F) * 65535.0F);
	}

	private static int snorm8(float value) {
		return Math.round(value * 127.0F) & 0xFF;
	}
}
