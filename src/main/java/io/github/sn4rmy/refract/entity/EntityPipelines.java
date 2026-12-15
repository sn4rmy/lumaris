package io.github.sn4rmy.refract.entity;

import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.ItemRenderPipelineVariant;
import org.jspecify.annotations.Nullable;

/**
 * Which of the game's pipelines draw opaque models a pack can replace: entity, item and block models without blending, glint,
 * emissive parts, texture animation or dissolve. Everything else stays with the game. The game caches its pipelines per variant, so
 * the pipelines are recognised by identity.
 */
public final class EntityPipelines {
	/** How Refract draws a taken pipeline: vertex layout, alpha cutout and culling. */
	public enum Kind {
		SOLID(false, 0.0F, true),
		CUTOUT_CULL(false, 0.1F, true),
		CUTOUT(false, 0.1F, false),
		BLOCK_SOLID(true, 0.0F, true),
		BLOCK_CUTOUT(true, 0.5F, true);

		/** The game's BLOCK vertex layout (no overlay, no normal) instead of ENTITY. */
		public final boolean blockFormat;
		public final float alphaCutout;
		public final boolean cull;

		Kind(boolean blockFormat, float alphaCutout, boolean cull) {
			this.blockFormat = blockFormat;
			this.alphaCutout = alphaCutout;
			this.cull = cull;
		}
	}

	private static @Nullable Map<RenderPipeline, Kind> taken;
	private static @Nullable RenderPipeline skin;

	private EntityPipelines() {
	}

	public static @Nullable Kind kindOf(RenderPipeline pipeline) {
		Map<RenderPipeline, Kind> map = taken;
		if (map == null) {
			map = build();
			taken = map;
		}
		return map.get(pipeline);
	}

	/**
	 * As {@link #kindOf(RenderPipeline)}, and with {@code skins} also the game's plain translucent entity pipeline, drawn as cutout. The
	 * game draws player skins (the first-person arm, player heads) with it, since a skin may have transparent pixels; the hand program
	 * takes those (docs/FORMAT.md §4.7). Elsewhere the same pipeline draws really translucent things (the slime's outer layer).
	 */
	public static @Nullable Kind kindOf(RenderPipeline pipeline, boolean skins) {
		Kind kind = kindOf(pipeline);
		if (kind != null || !skins) {
			return kind;
		}
		if (skin == null) {
			skin = RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.TRANSLUCENT, null));
		}
		return pipeline == skin ? Kind.CUTOUT : null;
	}

	private static Map<RenderPipeline, Kind> build() {
		Map<RenderPipeline, Kind> map = new IdentityHashMap<>();
		for (EntityRenderPipelineVariant v : EntityRenderPipelineVariant.values()) {
			if (opaque(v.nonOitColorTargetState()) && DepthStencilState.DEFAULT.equals(v.nonOitDepthStencilState()) && !v.hasGlint() && !v.isEmissive()
				&& !v.applyTextureMatrix() && !v.dissolve() && !v.additive()) {
				Kind kind = !v.hasAlphaCutout() ? (v.hasBackFaceCulling() ? Kind.SOLID : null) : v.hasBackFaceCulling() ? Kind.CUTOUT_CULL : Kind.CUTOUT;
				if (kind != null) {
					map.put(RenderPipelines.entity(new RenderPipelines.EntityParameters(v, null)), kind);
				}
			}
		}
		map.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.CUTOUT, null)), Kind.CUTOUT_CULL);
		map.put(RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.SOLID, null)), Kind.BLOCK_SOLID);
		map.put(RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.CUTOUT, null)), Kind.BLOCK_CUTOUT);
		return map;
	}

	private static boolean opaque(ColorTargetState state) {
		return state.blendFunction().isEmpty();
	}
}
