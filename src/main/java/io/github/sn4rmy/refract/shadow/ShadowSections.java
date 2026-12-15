package io.github.sn4rmy.refract.shadow;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.IndexType;
import io.github.sn4rmy.refract.mixin.LevelRendererAccessor;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * The opaque terrain sections inside the shadow frustum, as draw commands for the game's own chunk buffers. Same data the game
 * builds for its camera view (LevelRenderer.extractSectionDrawGroups), but for another set of sections: everything loaded that
 * the shadow box touches, including sections behind the camera that cast shadows into view.
 */
public final class ShadowSections {
	/** Per section instance: ivec3 render origin, float visibility, ivec2 texel offsets (the game's ChunkSectionInfo). */
	public static final int INFO_INTS = 6;
	/** VkDrawIndexedIndirectCommand. */
	public static final int COMMAND_INTS = 5;
	public static final ChunkSectionLayer[] LAYERS = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT};
	/** With the translucent layer: for a shadow pass with a translucent program. Group.layer indexes the array that was collected. */
	public static final ChunkSectionLayer[] LAYERS_TRANSLUCENT = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT, ChunkSectionLayer.TRANSLUCENT};

	/** Draws that share buffers; their commands are {@code commands[firstCommand .. firstCommand + count)}. */
	public record Group(int layer, GpuBuffer vertexBuffer, @Nullable GpuBuffer indexBuffer, @Nullable IndexType indexType, int firstCommand, int count) {}

	private record Key(int layer, GpuBuffer vertexBuffer, @Nullable GpuBuffer indexBuffer, @Nullable IndexType indexType) {}

	public final IntArrayList infos = new IntArrayList();
	public final IntArrayList commands = new IntArrayList();
	public final List<Group> groups = new ArrayList<>();
	public int sections;
	/** Largest index count of a section drawn with the game's shared quad index buffer. */
	public int largestSequentialIndexCount;

	private final Map<Key, IntArrayList> byKey = new LinkedHashMap<>();

	/**
	 * Collects the sections whose bounds intersect {@code shadowViewProjection} (camera-relative positions to clip space).
	 * Returns false when the game has no terrain to draw from (no world, or another renderer such as Sodium owns the chunks).
	 */
	public boolean collect(Matrix4f shadowViewProjection, double cameraX, double cameraY, double cameraZ, ChunkSectionLayer[] layers) {
		this.infos.clear();
		this.commands.clear();
		this.groups.clear();
		this.byKey.clear();
		this.sections = 0;
		this.largestSequentialIndexCount = 0;

		LevelRendererAccessor level = (LevelRendererAccessor) Minecraft.getInstance().levelRenderer;
		ViewArea viewArea = level.refract$viewArea();
		SectionRenderDispatcher dispatcher = level.refract$sectionRenderDispatcher();
		if (viewArea == null || dispatcher == null) {
			return false;
		}

		// the box's corners give the range of sections to look at
		Matrix4f inverse = new Matrix4f(shadowViewProjection).invert();
		Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
		Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
		Vector3f corner = new Vector3f();
		for (int i = 0; i < 8; i++) {
			inverse.transformProject((i & 1) == 0 ? -1.0F : 1.0F, (i & 2) == 0 ? -1.0F : 1.0F, (i & 4) == 0 ? 0.0F : 1.0F, corner);
			min.min(corner);
			max.max(corner);
		}
		SectionPos center = viewArea.getCameraSectionPos();
		int radius = viewArea.getViewDistance();
		int minX = Math.max(SectionPos.blockToSectionCoord(cameraX + min.x), center.x() - radius);
		int maxX = Math.min(SectionPos.blockToSectionCoord(cameraX + max.x), center.x() + radius);
		int minY = Math.max(SectionPos.blockToSectionCoord(cameraY + min.y), viewArea.minSectionY());
		int maxY = Math.min(SectionPos.blockToSectionCoord(cameraY + max.y), viewArea.maxSectionY());
		int minZ = Math.max(SectionPos.blockToSectionCoord(cameraZ + min.z), center.z() - radius);
		int maxZ = Math.min(SectionPos.blockToSectionCoord(cameraZ + max.z), center.z() + radius);

		int texelSize = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
		dispatcher.lock();
		try {
			for (int sx = minX; sx <= maxX; sx++) {
				for (int sz = minZ; sz <= maxZ; sz++) {
					for (int sy = minY; sy <= maxY; sy++) {
						SectionRenderDispatcher.RenderSection section = viewArea.getSections().getValue(sx, sy, sz);
						if (section == null) {
							continue;
						}
						SectionMesh mesh = section.getSectionMesh();
						if (!mesh.hasRenderableLayers()) {
							continue;
						}
						BlockPos origin = section.getRenderOrigin();
						if (!intersects(shadowViewProjection, (float) (origin.getX() - cameraX), (float) (origin.getY() - cameraY),
							(float) (origin.getZ() - cameraZ))) {
							continue;
						}
						addSection(dispatcher, mesh, origin, texelSize, layers);
					}
				}
			}
		} finally {
			dispatcher.unlock();
		}

		for (Map.Entry<Key, IntArrayList> entry : this.byKey.entrySet()) {
			Key key = entry.getKey();
			IntArrayList draws = entry.getValue();
			this.groups.add(new Group(key.layer, key.vertexBuffer, key.indexBuffer, key.indexType, this.commands.size() / COMMAND_INTS,
				draws.size() / COMMAND_INTS));
			this.commands.addAll(draws);
		}
		return true;
	}

	private void addSection(SectionRenderDispatcher dispatcher, SectionMesh mesh, BlockPos origin, int texelSize, ChunkSectionLayer[] layers) {
		boolean counted = false;
		for (int l = 0; l < layers.length; l++) {
			ChunkSectionLayer layer = layers[l];
			SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
			if (draw == null) {
				continue;
			}
			SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
			if (slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) {
				continue;
			}
			GpuBuffer indexBuffer = null;
			IndexType indexType = null;
			int firstIndex = 0;
			if (draw.hasCustomIndexBuffer()) {
				indexBuffer = slice.indexBuffer();
				indexType = draw.indexType();
				firstIndex = (int) (slice.indexBufferOffset() / indexType.bytes);
			} else {
				this.largestSequentialIndexCount = Math.max(this.largestSequentialIndexCount, draw.indexCount());
			}
			// same offsets as LevelRenderer.extractSectionDrawGroups: faces first, then the baked quads they point to
			long faceCount = Long.divideUnsigned(draw.indexCount(), 6L);
			long bakedStart = slice.vertexBufferOffset() + faceCount * layer.vertexBufferFaceSize();
			int instance = this.infos.size() / INFO_INTS;
			this.infos.add(origin.getX());
			this.infos.add(origin.getY());
			this.infos.add(origin.getZ());
			this.infos.add(Float.floatToRawIntBits(1.0F));
			this.infos.add((int) Long.divideUnsigned(slice.vertexBufferOffset(), texelSize));
			this.infos.add((int) Long.divideUnsigned(bakedStart, texelSize));

			IntArrayList draws = this.byKey.computeIfAbsent(new Key(l, slice.vertexBuffer(), indexBuffer, indexType), k -> new IntArrayList());
			draws.add(draw.indexCount());
			draws.add(1);
			draws.add(firstIndex);
			draws.add(0);
			draws.add(instance);
			counted = true;
		}
		if (counted) {
			this.sections++;
		}
	}

	/** Whether a 16³ section at a camera-relative position touches the clip box (x, y in [-1, 1], z in [0, 1]) of an affine transform. */
	public static boolean intersects(Matrix4f m, float x, float y, float z) {
		return intersects(m, x, y, z, 16.0F, 16.0F, 16.0F);
	}

	/** Same for an axis-aligned box of the given size whose minimum corner is at the camera-relative position. */
	public static boolean intersects(Matrix4f m, float x, float y, float z, float sizeX, float sizeY, float sizeZ) {
		float hx = sizeX * 0.5F;
		float hy = sizeY * 0.5F;
		float hz = sizeZ * 0.5F;
		float cx = x + hx;
		float cy = y + hy;
		float cz = z + hz;
		float px = m.m00() * cx + m.m10() * cy + m.m20() * cz + m.m30();
		float py = m.m01() * cx + m.m11() * cy + m.m21() * cz + m.m31();
		float pz = m.m02() * cx + m.m12() * cy + m.m22() * cz + m.m32();
		float ex = hx * Math.abs(m.m00()) + hy * Math.abs(m.m10()) + hz * Math.abs(m.m20());
		float ey = hx * Math.abs(m.m01()) + hy * Math.abs(m.m11()) + hz * Math.abs(m.m21());
		float ez = hx * Math.abs(m.m02()) + hy * Math.abs(m.m12()) + hz * Math.abs(m.m22());
		return px + ex >= -1.0F && px - ex <= 1.0F && py + ey >= -1.0F && py - ey <= 1.0F && pz + ez >= 0.0F && pz - ez <= 1.0F;
	}
}
