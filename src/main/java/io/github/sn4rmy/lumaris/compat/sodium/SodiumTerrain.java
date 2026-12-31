package io.github.sn4rmy.lumaris.compat.sodium;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.compat.sodium.mixin.SodiumWorldRendererAccessor;
import io.github.sn4rmy.lumaris.shader.OwnShaders;
import io.github.sn4rmy.lumaris.shadow.ShadowVolume;
import io.github.sn4rmy.lumaris.terrain.DrawnSections;
import io.github.sn4rmy.lumaris.terrain.ExternalTerrain;
import io.github.sn4rmy.lumaris.terrain.SectionMeshes;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionFlags;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Terrain drawn by Sodium: Lumaris reads the sections Sodium drew this frame from its render lists and draws them again from
 * Sodium's region buffers. Needs the meshes in {@link ExtendedChunkVertex}, which Sodium builds while a pack asks for them.
 */
public final class SodiumTerrain implements ExternalTerrain {
	static final TerrainRenderPass[] LAYERS = {DefaultTerrainRenderPasses.SOLID, DefaultTerrainRenderPasses.CUTOUT, DefaultTerrainRenderPasses.TRANSLUCENT};

	private static volatile boolean requested;
	/** What the current RenderSectionManager was built with: set when Sodium (re)creates it, which is when the format may change. */
	private static volatile boolean latched;

	/**
	 * The sections of this frame that have geometry: their numbers within a region, region after region ({@link #regionEnds}: where each
	 * one's end). Going through all that Sodium keeps of every loaded section, for every cascade and layer, took up to a millisecond.
	 */
	private final List<RenderRegion> regions = new ArrayList<>();
	private final IntArrayList regionEnds = new IntArrayList();
	private final IntArrayList sections = new IntArrayList();
	/** The sections of the cascade being collected: number of the region in {@link #regions} times the region's size, plus the section. */
	private final IntArrayList selected = new IntArrayList();

	private SodiumTerrain() {
	}

	public static void init() {
		ExternalTerrain.install(new SodiumTerrain());
		DrawnSections.source(SodiumSectionMeshes.DRAWN);
		LumarisClient.LOGGER.info("[Lumaris] Sodium {} found: terrain and shadow passes draw from Sodium's chunk meshes",
			SodiumSupport.installedVersion().orElse("?"));
	}

	/** Called when Sodium creates its renderer state (world load, reload): from here on chunks are built in the requested format. */
	public static void onRendererInit() {
		latched = requested;
		SodiumSectionMeshes.restart();
	}

	/** Whether {@code ChunkMeshFormats.getCurrent()} should be the extended format. */
	public static boolean extendedLatched() {
		return latched;
	}

	@Override
	public SectionMeshes sectionMeshes() {
		return SodiumSectionMeshes.INSTANCE;
	}

	static @Nullable RenderSectionManager manager() {
		SodiumWorldRenderer renderer = SodiumWorldRenderer.instanceNullable();
		return renderer != null ? ((SodiumWorldRendererAccessor) renderer).lumaris$renderSectionManager() : null;
	}

	@Override
	public String name() {
		return "Sodium";
	}

	@Override
	public boolean requestExtendedMeshes(boolean extended) {
		if (requested == extended) {
			return false;
		}
		requested = extended;
		return true;
	}

	@Override
	public boolean extendedMeshesReady() {
		return latched && SodiumWorldRenderer.instanceNullable() != null;
	}

	@Override
	public void collect(int layer, int cameraBlockX, int cameraBlockY, int cameraBlockZ, SectionSink sink) {
		RenderSectionManager manager = manager();
		if (manager == null) {
			return;
		}
		TerrainRenderPass pass = LAYERS[layer];
		// translucent sections back to front, as Sodium draws them
		boolean reverse = pass.isTranslucent();
		boolean cull = !reverse && cullsFaces();
		Iterator<ChunkRenderList> lists = manager.getRenderLists().iterator(reverse);
		while (lists.hasNext()) {
			ChunkRenderList list = lists.next();
			RenderRegion region = list.getRegion();
			SectionRenderDataStorage storage = region.getStorage(pass);
			RenderRegion.DeviceResources resources = region.getResources();
			ByteIterator sections = list.sectionsWithGeometryIterator(reverse);
			if (storage == null || resources == null || sections == null || resources.getGeometryBuffer() == null) {
				continue;
			}
			long buffer = VkBridge.vkBuffer(resources.getGeometryBuffer());
			long indexBuffer = resources.getIndexBuffer() != null ? VkBridge.vkBuffer(resources.getIndexBuffer()) : 0L;
			while (sections.hasNext()) {
				int index = sections.nextByteAsInt();
				int facings = cull ? DefaultChunkRenderer.getVisibleFaces(cameraBlockX, cameraBlockY, cameraBlockZ,
					region.getChunkX() + LocalSectionIndex.unpackX(index), region.getChunkY() + LocalSectionIndex.unpackY(index),
					region.getChunkZ() + LocalSectionIndex.unpackZ(index)) : ModelQuadFacing.ALL;
				emit(region, storage, buffer, indexBuffer, index, facings, cameraBlockX, cameraBlockY, cameraBlockZ, sink);
			}
		}
	}

	/** Sodium's setting "Use Block Face Culling", for Sodium's own draws and for these. */
	private static boolean cullsFaces() {
		return SodiumClientMod.options().performance.useBlockFaceCulling;
	}

	/** The sides of blocks that face the light, and the faces that belong to no side. */
	private static int facingsTowards(Vector3f light) {
		return ModelQuadFacing.UNASSIGNED_MASK
			| 1 << (light.x >= 0.0F ? ModelQuadFacing.POS_X : ModelQuadFacing.NEG_X).ordinal()
			| 1 << (light.y >= 0.0F ? ModelQuadFacing.POS_Y : ModelQuadFacing.NEG_Y).ordinal()
			| 1 << (light.z >= 0.0F ? ModelQuadFacing.POS_Z : ModelQuadFacing.NEG_Z).ordinal();
	}

	@Override
	public void beginShadowFrame() {
		this.regions.clear();
		this.regionEnds.clear();
		this.sections.clear();
		RenderSectionManager manager = manager();
		if (manager == null) {
			return;
		}
		for (RenderRegion region : manager.regions.getLoadedRegions()) {
			RenderRegion.DeviceResources resources = region.getResources();
			if (resources == null || resources.getGeometryBuffer() == null) {
				continue;
			}
			int first = this.sections.size();
			for (int index = 0; index < RenderRegion.REGION_SIZE; index++) {
				if ((region.getSectionFlags(index) & RenderSectionFlags.MASK_HAS_BLOCK_GEOMETRY) != 0) {
					this.sections.add(index);
				}
			}
			if (this.sections.size() > first) {
				this.regions.add(region);
				this.regionEnds.add(this.sections.size());
			}
		}
	}

	@Override
	public void selectShadow(ShadowVolume volume, double cameraX, double cameraY, double cameraZ) {
		this.selected.clear();
		int[] sections = this.sections.elements();
		int at = 0;
		for (int r = 0; r < this.regions.size(); r++) {
			RenderRegion region = this.regions.get(r);
			int end = this.regionEnds.getInt(r);
			float x = (float) (region.getOriginX() - cameraX);
			float y = (float) (region.getOriginY() - cameraY);
			float z = (float) (region.getOriginZ() - cameraZ);
			if (volume.intersects(x, y, z, 16 * RenderRegion.REGION_WIDTH, 16 * RenderRegion.REGION_HEIGHT, 16 * RenderRegion.REGION_LENGTH)) {
				for (int i = at; i < end; i++) {
					int index = sections[i];
					if (volume.intersects(x + 16 * LocalSectionIndex.unpackX(index), y + 16 * LocalSectionIndex.unpackY(index),
						z + 16 * LocalSectionIndex.unpackZ(index), 16.0F, 16.0F, 16.0F)) {
						this.selected.add(r * RenderRegion.REGION_SIZE + index);
					}
				}
			}
			at = end;
		}
	}

	@Override
	public void collectShadow(int layer, @Nullable Vector3f light, int cameraBlockX, int cameraBlockY, int cameraBlockZ, SectionSink sink) {
		TerrainRenderPass pass = LAYERS[layer];
		// solid blocks are closed, so what faces away from the light is behind what faces it; leaves and plants are not
		int facings = pass == DefaultTerrainRenderPasses.SOLID && light != null && cullsFaces() ? facingsTowards(light) : ModelQuadFacing.ALL;
		int current = -1;
		RenderRegion region = null;
		SectionRenderDataStorage storage = null;
		long buffer = 0L;
		long indexBuffer = 0L;
		for (int i = 0; i < this.selected.size(); i++) {
			int section = this.selected.getInt(i);
			if (section / RenderRegion.REGION_SIZE != current) {
				current = section / RenderRegion.REGION_SIZE;
				region = this.regions.get(current);
				storage = region.getStorage(pass);
				RenderRegion.DeviceResources resources = region.getResources();
				buffer = VkBridge.vkBuffer(resources.getGeometryBuffer());
				// sorted translucent sections index through the region's index buffer, in the order sorted for the camera (fine for shadows)
				indexBuffer = resources.getIndexBuffer() != null ? VkBridge.vkBuffer(resources.getIndexBuffer()) : 0L;
			}
			if (storage != null) {
				emit(region, storage, buffer, indexBuffer, section % RenderRegion.REGION_SIZE, facings, cameraBlockX, cameraBlockY, cameraBlockZ, sink);
			}
		}
	}

	/**
	 * One section. Opaque sections index through the shared quad buffer; sorted translucent ones have their own indices in the region's
	 * index buffer ({@code indexBuffer}, 0 when the caller has none), one run per facing, as Sodium draws them.
	 *
	 * @param facings the facings to draw of an opaque section, a bit for each {@link ModelQuadFacing}
	 */
	private static void emit(RenderRegion region, SectionRenderDataStorage storage, long buffer, long indexBuffer, int index, int facings,
		int cameraBlockX, int cameraBlockY, int cameraBlockZ, SectionSink sink) {
		long data = storage.getDataPointer(index);
		if (SectionRenderDataUnsafe.getSliceMask(data) == 0) {
			return;
		}
		int x = ((region.getChunkX() + LocalSectionIndex.unpackX(index)) << 4) - cameraBlockX;
		int y = ((region.getChunkY() + LocalSectionIndex.unpackY(index)) << 4) - cameraBlockY;
		int z = ((region.getChunkZ() + LocalSectionIndex.unpackZ(index)) << 4) - cameraBlockZ;
		long baseVertex = SectionRenderDataUnsafe.getBaseVertex(data);
		if (SectionRenderDataUnsafe.isLocalIndex(data)) {
			if (indexBuffer == 0L) {
				return;
			}
			long firstIndex = SectionRenderDataUnsafe.getBaseElement(data);
			for (int facing = 0; facing < ModelQuadFacing.COUNT; facing++) {
				long vertices = SectionRenderDataUnsafe.getVertexCount(data, facing);
				long indices = (vertices >> 2) * 6;
				if (vertices > 0) {
					sink.section(buffer, indexBuffer, (int) firstIndex, (int) indices, (int) baseVertex, x, y, z);
				}
				baseVertex += vertices;
				firstIndex += indices;
			}
			return;
		}
		// the facings lie in the buffer in the order of the section's facing list, not by their number; neighbours are one draw
		long order = SectionRenderDataUnsafe.getFacingList(data);
		long vertices = 0;
		for (int slice = 0; slice < ModelQuadFacing.COUNT; slice++) {
			long count = SectionRenderDataUnsafe.getVertexCount(data, slice);
			if (count == 0 || (facings >>> (int) (order >>> slice * 8 & 0xFF) & 1) != 0) {
				vertices += count;
				continue;
			}
			if (vertices > 0) {
				sink.section(buffer, 0L, 0, (int) ((vertices >> 2) * 6), (int) baseVertex, x, y, z);
			}
			baseVertex += vertices + count;
			vertices = 0;
		}
		if (vertices > 0) {
			sink.section(buffer, 0L, 0, (int) ((vertices >> 2) * 6), (int) baseVertex, x, y, z);
		}
	}

	@Override
	public VkPipelineVertexInputStateCreateInfo vertexInput(MemoryStack stack) {
		VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(2, stack);
		bindings.get(0).binding(0).stride(ExtendedChunkVertex.STRIDE).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
		bindings.get(1).binding(1).stride(INSTANCE_STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
		VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(5, stack);
		attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32_UINT).offset(0);
		attributes.get(1).location(1).binding(0).format(VK_FORMAT_R16G16_UINT).offset(12);
		attributes.get(2).location(2).binding(0).format(VK_FORMAT_R8G8B8A8_UINT).offset(16);
		attributes.get(3).location(3).binding(0).format(VK_FORMAT_R32G32B32_UINT).offset(20);
		attributes.get(4).location(4).binding(1).format(VK_FORMAT_R32G32B32A32_SINT).offset(0);
		return VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
			.pVertexBindingDescriptions(bindings)
			.pVertexAttributeDescriptions(attributes);
	}

	@Override
	public String terrainHeader() {
		return OwnShaders.terrainHeader("#define LUMARIS_SODIUM\n", """
			layout(location = 0) in uvec2 lumaris_position;
			layout(location = 1) in uvec2 lumaris_texCoord;
			layout(location = 2) in uvec4 lumaris_lightAndData;
			layout(location = 3) in uvec3 lumaris_extra;
			layout(location = 4) in ivec4 lumaris_sectionOrigin;

			TerrainVertex terrainVertex() {
			    // Sodium's compact vertex: 3 x 20-bit position in a 32-block range around the section, origin at -8
			    uvec3 hi = (uvec3(lumaris_position.x) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
			    uvec3 lo = (uvec3(lumaris_position.y) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
			    vec3 local = vec3((hi << 10u) | lo) * (32.0 / 1048576.0) - 8.0;

			    TerrainVertex vertex;
			    vertex.position = local + vec3(lumaris_sectionOrigin.xyz) + terrain.cameraOffset.xyz;
			    vec2 octahedral = vec2(ivec2(lumaris_extra.xx << uvec2(24u, 16u)) >> 24) / 127.0;
			    vec3 n = vec3(octahedral, 1.0 - abs(octahedral.x) - abs(octahedral.y));
			    float fold = max(-n.z, 0.0);
			    n.xy -= vec2(n.x < 0.0 ? -fold : fold, n.y < 0.0 ? -fold : fold);
			    vertex.normal = normalize(n);
			    vertex.tint = unpackUnorm4x8(lumaris_extra.y).rgb;
			    vertex.shade = float(lumaris_extra.x >> 24) / 255.0;
			    // Sodium moves each uv one step of its 15-bit grid towards the sprite centre and stores the direction: undo all but a
			    // fraction of a texel, as its own shader does
			    vec2 shrink = 1.0 / 32768.0 - 1.0 / (vec2(textureSize(terrainAtlas, 0)) * 256.0);
			    vec2 bias = mix(vec2(-1.0), vec2(1.0), bvec2(lumaris_texCoord >> 15u));
			    vertex.uv = vec2(lumaris_texCoord & 0x7FFFu) / 32768.0 + bias * shrink;
			    uint middleU = (lumaris_extra.x >> 16 & 0xFFu) | (lumaris_extra.y >> 24) << 8;
			    vertex.midUv = vec2(middleU, lumaris_extra.z >> 16) / 65535.0;
			    vertex.light = clamp((vec2(lumaris_lightAndData.xy) - 8.0) / 240.0, 0.0, 1.0);
			    vertex.blockId = int(lumaris_extra.z & 0xFFFFu);
			    vertex.visibility = 1.0;
			    return vertex;
			}

			int terrainBlockLight() {
			    return int(lumaris_lightAndData.z >> 4u);
			}

			vec3 lumaris_across(vec3 n) {
			    return normalize(abs(n.y) > 0.5 ? vec3(n.y, -n.x, 0.0) : vec3(n.z, 0.0, -n.x));
			}

			vec4 terrainTangent() {
			    uint tangent = lumaris_position.x >> 30u | (lumaris_position.y >> 30u) << 2u;
			    vec3 n = terrainVertex().normal;
			    vec3 across = lumaris_across(n);
			    float angle = float(tangent & 7u) * 0.78539816;
			    return vec4(across * cos(angle) + cross(n, across) * sin(angle), (tangent & 8u) != 0u ? -1.0 : 1.0);
			}

			vec3 terrainBlockCenter() {
			    TerrainVertex v = terrainVertex();
			    vec4 tangent = terrainTangent();
			    // plants may stand off the middle of their block, so go to the middle of their quad; elsewhere a small step is enough
			    bool crossed = abs(v.normal.y) < 0.1 && abs(abs(v.normal.x) - abs(v.normal.z)) < 0.1;
			    vec2 inward = sign(v.midUv - v.uv) * (crossed ? 0.6 : 0.02);
			    vec3 inside = v.position + tangent.xyz * inward.x + cross(tangent.xyz, v.normal) * tangent.w * inward.y - v.normal * 0.01;
			    vec3 section = vec3(lumaris_sectionOrigin.xyz) + terrain.cameraOffset.xyz;
			    return floor(inside - section) + 0.5 + section;
			}
			""");
	}
}
