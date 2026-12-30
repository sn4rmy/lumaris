package io.github.sn4rmy.lumaris.terrain;

import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import io.github.sn4rmy.lumaris.mixin.LevelRendererAccessor;
import io.github.sn4rmy.lumaris.mixin.SectionRenderDispatcherAccessor;
import io.github.sn4rmy.lumaris.mixin.SectionUberBuffersAccessor;
import io.github.sn4rmy.lumaris.shadow.ShadowSections;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.util.function.LongConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.pipeline.variant.TerrainRenderPipelineVariant;

/** Meshes the game itself builds: 32 bytes for each face, which name one of the section's baked quads for the corners. */
final class GameSectionMeshes implements SectionMeshes {
	static final GameSectionMeshes INSTANCE = new GameSectionMeshes();
	private static final ChunkSectionLayer[] LAYER = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT, ChunkSectionLayer.TRANSLUCENT};

	/** The game moves its section objects to other places as the camera moves. */
	private final Long2ReferenceOpenHashMap<SectionRenderDispatcher.RenderSection> sections = new Long2ReferenceOpenHashMap<>();
	private final Reference2LongOpenHashMap<SectionRenderDispatcher.RenderSection> places = new Reference2LongOpenHashMap<>();
	private final LongArrayList changed = new LongArrayList();

	private GameSectionMeshes() {
	}

	@Override
	public void start() {
		stop();
		ShadowSections.listen(this::changed);
	}

	@Override
	public void stop() {
		ShadowSections.listen(null);
		this.sections.clear();
		this.places.clear();
		this.changed.clear();
	}

	private void changed(SectionRenderDispatcher.RenderSection section, boolean hasMesh) {
		if (this.places.containsKey(section)) {
			long old = this.places.removeLong(section);
			if (this.sections.get(old) == section) {
				this.sections.remove(old);
			}
			this.changed.add(old);
		}
		if (hasMesh) {
			long place = section.getSectionNode();
			this.places.put(section, place);
			this.sections.put(place, section);
			this.changed.add(place);
		}
	}

	@Override
	public void changes(LongConsumer sink) {
		ShadowSections.applyChanges();
		this.changed.forEach(sink);
		this.changed.clear();
	}

	@Override
	public boolean has(long section) {
		return this.sections.containsKey(section);
	}

	@Override
	public Result find(long place, Sink sink) {
		SectionRenderDispatcher.RenderSection section = this.sections.get(place);
		SectionRenderDispatcher dispatcher = ((LevelRendererAccessor) Minecraft.getInstance().levelRenderer).lumaris$sectionRenderDispatcher();
		if (section == null || dispatcher == null) {
			return Result.EMPTY;
		}
		SectionMesh mesh = section.getSectionMesh();
		Result result = Result.EMPTY;
		// the threads that build chunks free the ranges of old meshes; what a range held stays until the game's next upload, after our copy
		dispatcher.lock();
		try {
			TlsfAllocator.Allocation[] ranges = new TlsfAllocator.Allocation[LAYERS];
			for (int l = 0; l < LAYERS; l++) {
				if (mesh.getSectionDraw(LAYER[l]) != null) {
					ranges[l] = vertices(dispatcher, l).getAllocation(mesh);
					if (ranges[l] == null) {
						return Result.LATER;
					}
				}
			}
			for (int l = 0; l < LAYERS; l++) {
				if (ranges[l] != null) {
					int count = mesh.getSectionDraw(LAYER[l]).indexCount() / 6;
					long buffer = VkBridge.vkBuffer(vertices(dispatcher, l).getGpuBuffer(ranges[l]));
					sink.quads(l, buffer, ranges[l].getOffsetFromHeap(), ranges[l].getSize() & ~3L, count, (long) count * LAYER[l].vertexBufferFaceSize());
					result = Result.FOUND;
				}
			}
		} finally {
			dispatcher.unlock();
		}
		return result;
	}

	private static UberGpuBuffer<SectionMesh> vertices(SectionRenderDispatcher dispatcher, int layer) {
		return ((SectionUberBuffersAccessor) ((SectionRenderDispatcherAccessor) dispatcher).lumaris$chunkUberBuffers().get(LAYER[layer])).lumaris$vertexBuffer();
	}

	@Override
	public String reader() {
		TerrainRenderPipelineVariant v = TerrainRenderPipelineVariant.SOLID;
		return """
			const uint FACE_WORDS = %du, BAKED_WORDS = %du, CORNER_WORDS = %du;
			MeshQuad readQuad(uint quad) {
			    uint at = quad * FACE_WORDS;
			    uint cell = source.words[at], colour = source.words[at + 1u], shade = source.words[at + 2u];
			    uvec2 light = uvec2(source.words[at + 3u], source.words[at + 4u]);
			    uint baked = args.baked + source.words[at + 5u] * BAKED_WORDS;
			    vec3 offset = vec3(ivec3((uvec3(cell) >> uvec3(0u, 8u, 16u)) & 0xFFu) - 7) / 15.0;
			    MeshQuad q;
			    for (uint i = 0u; i < 4u; i++) {
			        uint c = baked + i * CORNER_WORDS;
			        q.position[i] = offset + uintBitsToFloat(uvec3(source.words[c], source.words[c + 1u], source.words[c + 2u]));
			        q.uv[i] = uintBitsToFloat(uvec2(source.words[c + 3u], source.words[c + 4u]));
			        q.shade[i] = float(shade >> (8u * i) & 0xFFu) / 255.0;
			        uint pair = light[i >> 1u] >> (16u * (i & 1u));
			        q.light[i] = clamp(vec2(pair & 0xFFu, pair >> 8u & 0xFFu) / 240.0, 0.0, 1.0);
			    }
			    q.tint = vec3((uvec3(colour) >> uvec3(8u, 16u, 24u)) & 0xFFu) / 255.0;
			    q.blockId = source.words[at + 6u];
			    q.glow = q.blockId >> 16u;
			    return q;
			}
			""".formatted(v.vertexFaceSize() / 4, v.vertexBakedFaceSize() / 4, v.vertexBakedFaceSize() / 16);
	}
}
