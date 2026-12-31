package io.github.sn4rmy.lumaris.compat.distanthorizons;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiModelTable;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.IDebugBox;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import io.github.sn4rmy.lumaris.vk.GpuRanges;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * What Distant Horizons takes for its renderer while a pack draws its land: keeps the data in buffers a pack's programs can read, and only notes
 * what it is asked to draw. The mod's own fog, ambient occlusion, clouds and beacons have no place in a pack's picture. One for the whole
 * session: the mod never lets go of a renderer it has seen.
 */
final class DhRenderer extends AbstractDhApiRenderDefinition {
	/** A megabyte holds 32768 quads, and the mod's buffers are not larger. */
	private static final int BLOCK_BYTES = 32 << 20;
	/** Of the byte with a quad's side: it is a quad of a block's model. */
	private static final int MODEL_FLAG = 8;

	final GpuRanges quads = new GpuRanges("Lumaris far terrain", FarTerrain.QUAD_BYTES, BLOCK_BYTES, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER);
	final Models models = new Models();
	final Tiles tiles = new Tiles();
	/** What the camera sees in this frame, the nearest first. */
	final List<IDhApiTerrainBufferContainer> opaque = new ArrayList<>();
	final List<IDhApiTerrainBufferContainer> translucent = new ArrayList<>();

	void clear() {
		this.opaque.clear();
		this.translucent.clear();
	}

	@Override
	public String getName() {
		return "Lumaris";
	}

	@Override
	public EDhApiDepthDirection getDepthDirection() {
		return EDhApiDepthDirection.REVERSE_Z;
	}

	@Override
	public EDhApiDepthRange getDepthRange() {
		return EDhApiDepthRange.ZERO_TO_POS_ONE;
	}

	@Override
	public EDhApiRenderingApi getRenderApi() {
		return EDhApiRenderingApi.VULKAN;
	}

	@Override
	public boolean isNativeRenderer() {
		return true;
	}

	@Override
	public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
		return EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META;
	}

	/** On the mod's threads, as chunks are built on the game's. */
	@Override
	public int getBlockId(IDhApiBlockStateWrapper block) {
		return block.getWrappedMcObject() instanceof BlockState state ? BlockIds.idOf(state) : 0;
	}

	@Override
	public IDhApiTerrainRenderer getTerrainRenderer() {
		return this::note;
	}

	private void note(DhApiRenderParam param, EDhApiTerrainRenderPass pass, IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> pieces) {
		if (pass == EDhApiTerrainRenderPass.OPAQUE_WITHOUT_SSAO) {
			// the same pieces once more, for quads that are drawn together with the others here
			return;
		}
		List<IDhApiTerrainBufferContainer> to = pass == EDhApiTerrainRenderPass.OPAQUE ? this.opaque : this.translucent;
		for (int i = 0; i < pieces.size(); i++) {
			to.add(pieces.get(i));
		}
	}

	@Override
	public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
		return this.tiles;
	}

	@Override
	public IDhApiModelTable getModelTableWrapper() {
		return this.models;
	}

	@Override
	public IDhApiVertexBufferWrapper createVboWrapper(String name) {
		return new Quads();
	}

	/** Quads of one piece of land, or of a part of it. */
	final class Quads implements IDhApiVertexBufferWrapper {
		/** Down, up, north, south, west, east, and quads of models, which face anywhere: the mod sorts them like this. */
		static final int SIDES = 7;
		private static final int MODELS = SIDES - 1;
		private GpuRanges.@Nullable Range range;
		/** Where the quads of each side end. */
		private final int[] ends = new int[SIDES];
		/** In blocks from the corner of the piece: whoever is not beyond this sees none of the side. */
		private final int[] limits = new int[MODELS];

		GpuRanges.@Nullable Range range() {
			return this.range;
		}

		@Override
		public void uploadVertexBuffer(ByteBuffer data, int vertices) {
			close();
			if (data.remaining() >= FarTerrain.QUAD_BYTES) {
				sort(data);
				this.range = DhRenderer.this.quads.upload(data);
			}
		}

		/** Finds where the sides are. A buffer that is not sorted as expected counts as models: all of it is drawn then. */
		private void sort(ByteBuffer data) {
			for (int side = 0; side < MODELS; side++) {
				this.limits[side] = (side & 1) == 0 ? Integer.MIN_VALUE : Integer.MAX_VALUE;
			}
			Arrays.fill(this.ends, 0);
			int count = data.remaining() / FarTerrain.QUAD_BYTES;
			int last = 0;
			for (int quad = 0; quad < count; quad++) {
				int at = data.position() + quad * FarTerrain.QUAD_BYTES;
				int look = data.getInt(at + 28);
				int side = (look >> 8 & MODEL_FLAG) != 0 ? MODELS : look >> 8 & 7;
				if (side < last || side > MODELS) {
					Arrays.fill(this.ends, 0);
					last = MODELS;
					break;
				}
				last = side;
				this.ends[side] = quad + 1;
				if (side < MODELS) {
					int xy = data.getInt(at);
					int column = 1 << (look >> 16 & 255);
					int plane = side < 2 ? xy >>> 16 : side < 4 ? (data.getInt(at + 4) & 0xFFFF) * column : (xy & 0xFFFF) * column;
					this.limits[side] = (side & 1) == 0 ? Math.max(this.limits[side], plane) : Math.min(this.limits[side], plane);
				}
			}
			this.ends[MODELS] = count;
			for (int side = 1; side < SIDES; side++) {
				this.ends[side] = Math.max(this.ends[side], this.ends[side - 1]);
			}
		}

		int end(int side) {
			return this.ends[side];
		}

		/** Whether a camera there, from the corner of the piece, can see quads of this side. */
		boolean faces(int side, double x, double y, double z) {
			if (side == MODELS) {
				return true;
			}
			double at = side < 2 ? y : side < 4 ? z : x;
			// one block to spare, for water that is lower than its block
			return (side & 1) == 0 ? at < this.limits[side] + 1.0 : at > this.limits[side] - 1.0;
		}

		/** The game has indices for quads. */
		@Override
		public void uploadIndexBuffer(ByteBuffer data, int vertices) {
		}

		@Override
		public int getVertexCount() {
			return this.range != null ? this.range.count() * 4 : 0;
		}

		@Override
		public void close() {
			if (this.range != null) {
				DhRenderer.this.quads.free(this.range);
				this.range = null;
			}
		}
	}

	static final class Models implements IDhApiModelTable {
		private static final int ENTRY_BYTES = 64;
		private @Nullable GpuBuffer buffer;

		@Nullable GpuBuffer buffer() {
			return this.buffer;
		}

		/** Everything is written again afterwards. */
		@Override
		public void tryCreateOrResize(int entries) {
			if (this.buffer != null) {
				this.buffer.close();
			}
			this.buffer = RenderSystem.getDevice().createBuffer(() -> "Lumaris far models", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
				(long) entries * ENTRY_BYTES);
		}

		@Override
		public void writeEntries(ByteBuffer data, int first, int count) {
			RenderSystem.getDevice().createCommandEncoder()
				.writeToBuffer(new GpuBufferSlice(this.buffer, (long) first * ENTRY_BYTES, (long) count * ENTRY_BYTES), data);
		}
	}

	/** The tiles of the blocks' textures, with smaller copies of each for the distance. */
	static final class Tiles implements IDhApiBlockTextureAtlas {
		private static final int LEVELS = 5;
		private @Nullable GpuTexture texture;
		private @Nullable GpuTextureView view;

		@Nullable GpuTextureView view() {
			return this.view;
		}

		/** Everything is written again afterwards. */
		@Override
		public void tryCreateOrResize(int width, int height) {
			if (this.texture != null) {
				this.view.close();
				this.texture.close();
			}
			this.texture = RenderSystem.getDevice().createTexture("Lumaris far tiles", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				GpuFormat.RGBA8_UNORM, width, height, 1, LEVELS);
			this.view = RenderSystem.getDevice().createTextureView(this.texture);
		}

		@Override
		public void beforeWriteToTexture() {
		}

		@Override
		public void writeToTexture(ByteBuffer pixels, int x, int y, int width, int height) {
			ByteBuffer level = pixels;
			ByteBuffer owned = null;
			for (int i = 0; i < LEVELS && width >> i > 0; i++) {
				if (i > 0) {
					ByteBuffer smaller = half(level, width >> i - 1, height >> i - 1);
					MemoryUtil.memFree(owned);
					level = owned = smaller;
				}
				RenderSystem.getDevice().createCommandEncoder().writeToTexture(this.texture, level, i, 0, x >> i, y >> i, width >> i, height >> i);
			}
			MemoryUtil.memFree(owned);
		}

		private static ByteBuffer half(ByteBuffer from, int width, int height) {
			ByteBuffer to = MemoryUtil.memAlloc(width / 2 * (height / 2) * 4);
			int start = from.position();
			for (int y = 0; y < height / 2; y++) {
				for (int x = 0; x < width / 2; x++) {
					int at = start + (2 * y * width + 2 * x) * 4;
					for (int c = 0; c < 4; c++) {
						int sum = (from.get(at + c) & 255) + (from.get(at + 4 + c) & 255) + (from.get(at + width * 4 + c) & 255) + (from.get(at + width * 4 + 4 + c) & 255);
						to.put((byte) (sum + 2 >> 2));
					}
				}
			}
			return to.flip();
		}

		@Override
		public void afterWriteToTexture() {
		}
	}

	// what follows has nothing to do here

	@Override
	public IDhApiMetaRenderer getMetaRenderer() {
		return new IDhApiMetaRenderer() {
			@Override
			public void runRenderPassSetup(DhApiRenderParam param) {
			}

			@Override
			public void runRenderPassCleanup(DhApiRenderParam param) {
			}

			@Override
			public void copyToMcTexture(DhApiRenderParam param) {
			}

			@Override
			public void clearDhDepthAndColorTextures(DhApiRenderParam param) {
			}
		};
	}

	@Override
	public IDhApiSsaoRenderer getSsaoRenderer() {
		return param -> {
		};
	}

	@Override
	public IDhApiFogRenderer getFogRenderer() {
		return (param, fog) -> {
		};
	}

	@Override
	public IDhApiFarFadeRenderer getFarFadeRenderer() {
		return param -> {
		};
	}

	@Override
	public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
		return param -> {
		};
	}

	@Override
	public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
		return param -> {
		};
	}

	@Override
	public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
		return param -> {
		};
	}

	@Override
	public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
		return new IDhApiDebugWireframeRenderer() {
			@Override
			public void beginRenderBatch(DhApiRenderParam param) {
			}

			@Override
			public void renderBox(IDebugBox box) {
			}

			@Override
			public void endRenderBatch(DhApiRenderParam param) {
			}
		};
	}

	@Override
	public IDhApiGenericRenderer getGenericRenderer() {
		return new IDhApiGenericRenderer() {
			@Override
			public void preRender(DhApiRenderParam param) {
			}

			@Override
			public void render(DhApiRenderParam param, IDhApiRenderableBoxGroup boxes) {
			}

			@Override
			public void postRender(DhApiRenderParam param) {
			}

			@Override
			public void close() {
			}
		};
	}

	@Override
	public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
		return new IDhApiTerrainContainerUniformBufferWrapper() {
			@Override
			public void tryUpload(IDhApiTerrainBufferContainer piece) {
			}

			@Override
			public void close() {
			}
		};
	}

	@Override
	public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
		return new IDhApiGenericObjectVertexBufferContainer() {
			private EState state = EState.NEW;

			@Override
			public void uploadDataToGpu() {
			}

			@Override
			public void updateCpuSideVertexData(List<DhApiRenderableBox> boxes) {
			}

			@Override
			public EState getState() {
				return this.state;
			}

			@Override
			public void setState(EState state) {
				this.state = state;
			}

			@Override
			public void close() {
			}
		};
	}
}
