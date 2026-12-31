package io.github.sn4rmy.lumaris.compat.distanthorizons;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiLodShading;
import com.seibel.distanthorizons.api.interfaces.config.client.IDhApiGraphicsConfig;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import io.github.sn4rmy.lumaris.terrain.FarTerrain;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.GpuRanges;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * The land of Distant Horizons, through its API: while a pack draws it, {@link DhRenderer} takes the place of the mod's own renderer, keeps
 * the quads in buffers of Lumaris and notes which of them the mod wants on the screen.
 */
final class DhTerrain implements FarTerrain {
	private static final String WHO = "Lumaris";
	/** Blocks along a side of the smallest piece of land, whose columns are one block wide. */
	private static final int SMALLEST = 64;

	private final DhRenderer renderer = new DhRenderer();
	private Use wanted = Use.LEAVES;
	private Use now = Use.LEAVES;
	private boolean blocksChanged;
	private boolean asking;
	/** The mod's object for the world the player is in. Only its events show it. */
	private WeakReference<IDhApiLevelWrapper> level = new WeakReference<>(null);
	private double cameraX;
	private double cameraY;
	private double cameraZ;

	DhTerrain() {
		if (DhApi.getApiMajorVersion() != 7) {
			throw new LinkageError("its API has version " + DhApi.getApiMajorVersion() + " instead of 7");
		}
		DhApi.events.bind(DhApiBeforeRenderEvent.class, new DhApiBeforeRenderEvent() {
			@Override
			public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
				DhTerrain.this.level = new WeakReference<>(event.value.clientLevelWrapper);
				// the mod starts its drawing at a time of its own as well
				if (DhTerrain.this.now == Use.DRAWS && !DhTerrain.this.asking) {
					event.cancelEvent();
				}
			}
		});
	}

	@Override
	public String name() {
		return "Distant Horizons";
	}

	private static @Nullable IDhApiGraphicsConfig graphics() {
		return DhApi.Delayed.configs != null ? DhApi.Delayed.configs.graphics() : null;
	}

	@Override
	public boolean enabled() {
		IDhApiGraphicsConfig graphics = graphics();
		// what the player has set, not what Lumaris has
		return graphics == null || graphics.renderingEnabled().getTrueValue();
	}

	@Override
	public float distance() {
		IDhApiGraphicsConfig graphics = graphics();
		return graphics == null ? 0.0F : graphics.chunkRenderDistance().getValue() * 16.0F;
	}

	@Override
	public void use(Use use, boolean blocksChanged) {
		this.wanted = use;
		this.blocksChanged |= blocksChanged;
		sync();
	}

	/** Tells the mod, once it is ready to listen. */
	private void sync() {
		IDhApiGraphicsConfig graphics = graphics();
		IDhApiRenderProxy proxy = DhApi.Delayed.renderProxy;
		if (graphics == null || proxy == null) {
			return;
		}
		if (this.wanted != this.now) {
			if (this.now == Use.DRAWS) {
				proxy.clearRenderDefinitionOverrideAsync();
				graphics.lodShading().clearValue();
				this.renderer.clear();
			} else if (this.now == Use.HIDES) {
				graphics.renderingEnabled().clearValue();
			}
			if (this.wanted == Use.DRAWS) {
				// the pack does the shading
				graphics.lodShading().setValue(EDhApiLodShading.DISABLED, WHO);
				proxy.setRenderDefinitionOverrideAsync(this.renderer, WHO);
			} else if (this.wanted == Use.HIDES) {
				graphics.renderingEnabled().setValue(false, WHO);
			}
			this.now = this.wanted;
		} else if (this.blocksChanged && this.now == Use.DRAWS) {
			proxy.clearRenderDataCache();
		}
		this.blocksChanged = false;
	}

	@Override
	public void prepare(FrameData frame) {
		sync();
		this.renderer.clear();
		IDhApiLevelWrapper level = this.level.get();
		if (this.now != Use.DRAWS || level == null || level.getWrappedMcObject() != Minecraft.getInstance().level) {
			return;
		}
		this.cameraX = frame.cameraX;
		this.cameraY = frame.cameraY;
		this.cameraZ = frame.cameraZ;
		this.asking = true;
		try {
			DhApi.Delayed.renderProxy.renderLodPass(matrix(frame.view), matrix(frame.projection), 0.0F, level, false);
		} finally {
			this.asking = false;
		}
	}

	private static DhApiMat4f matrix(Matrix4fc m) {
		return new DhApiMat4f(new float[] {
			m.m00(), m.m10(), m.m20(), m.m30(),
			m.m01(), m.m11(), m.m21(), m.m31(),
			m.m02(), m.m12(), m.m22(), m.m32(),
			m.m03(), m.m13(), m.m23(), m.m33()});
	}

	@Override
	public void collect(boolean translucent, Sink sink) {
		List<IDhApiTerrainBufferContainer> pieces = translucent ? this.renderer.translucent.reversed() : this.renderer.opaque;
		for (IDhApiTerrainBufferContainer piece : pieces) {
			DhApiVec3i corner = piece.getMinCornerBlockPos();
			int detail = piece.getDetailLevel();
			int width = SMALLEST << detail;
			if (translucent) {
				quads(piece.getVboTransparentWrappers(), corner, width, detail == 0, sink);
			} else {
				quads(piece.getVboOpaqueWrappers(), corner, width, detail == 0, sink);
				quads(piece.getVboWithoutSsaoWrappers(), corner, width, detail == 0, sink);
			}
		}
	}

	private void quads(IDhApiVertexBufferWrapper[] buffers, DhApiVec3i corner, int width, boolean models, Sink sink) {
		for (IDhApiVertexBufferWrapper buffer : buffers) {
			if (!(buffer instanceof DhRenderer.Quads quads) || quads.range() == null) {
				continue;
			}
			GpuRanges.Range range = quads.range();
			// sides that follow each other are drawn as one
			int first = 0;
			int end = 0;
			for (int side = 0; side <= DhRenderer.Quads.SIDES; side++) {
				if (side == DhRenderer.Quads.SIDES || !quads.faces(side, this.cameraX - corner.x, this.cameraY - corner.y, this.cameraZ - corner.z)) {
					if (end > first) {
						sink.piece(range.buffer(), range.first() + first, end - first, corner.x, corner.y, corner.z, width, models);
					}
					first = side < DhRenderer.Quads.SIDES ? quads.end(side) : 0;
				} else {
					end = quads.end(side);
				}
			}
		}
	}

	@Override
	public @Nullable GpuBuffer models() {
		return this.renderer.models.buffer();
	}

	@Override
	public @Nullable GpuTextureView texture() {
		return this.renderer.tiles.view();
	}

	/** Of the quads on the GPU, for the log. */
	String memory() {
		return this.renderer.quads.usedBytes() / (1 << 20) + " of " + this.renderer.quads.bytes() / (1 << 20) + " MB";
	}
}
