package io.github.sn4rmy.lumaris.entity;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.ItemRenderPipelineVariant;
import org.jspecify.annotations.Nullable;

/**
 * Which of the game's pipelines draw models a pack can replace: entity, item and block models without glint, emissive parts, texture
 * animation or dissolve, either opaque (the terrain pass's entity program) or blended the usual way (the translucent pass's), and those
 * with a program of their own ({@link Kind#part}). Everything else stays with the game. The game caches its pipelines per variant, so the pipelines are recognised by identity.
 */
public final class EntityPipelines {
	/** How Lumaris draws a taken pipeline: vertex layout, alpha cutout and culling. */
	public enum Kind {
		SOLID(false, 0.0F, true, false),
		CUTOUT_CULL(false, 0.1F, true, false),
		CUTOUT(false, 0.1F, false, false),
		BLOCK_SOLID(true, 0.0F, true, false),
		BLOCK_CUTOUT(true, 0.5F, true, false),
		TRANSLUCENT(false, 0.1F, false, true),
		TRANSLUCENT_CULL(false, 0.1F, true, true),
		BLOCK_TRANSLUCENT(true, 0.1F, true, true),
		/** The dye and patterns of banners and shields, right on the cloth: blended, but drawn by the game among the opaque models. */
		PATTERN(false, 0.004F, true, true),
		/** Enchanted compasses and clocks: only rays see them. */
		GLINT_SPECIAL(false, 0.1F, true, false),
		GLINT_SPECIAL_TRANSLUCENT(false, 0.1F, true, true),
		/** The starry surfaces, bare positions. */
		END_PORTAL(false, 0.0F, true, false, ModelPart.END_PORTALS),
		END_GATEWAY(false, 0.0F, true, false, ModelPart.END_PORTALS),
		/** The glowing eyes of spiders and others, right on the model. */
		EYES(false, 0.1F, true, true, ModelPart.EYES),
		/** The same of wardens, creakings, copper golems and breezes, which the game fades in and out. */
		EMISSIVE(false, 0.1F, false, true, ModelPart.EYES),
		BEAM(true, 0.0F, true, false, ModelPart.BEAMS),
		BEAM_GLOW(true, 0.0F, true, true, ModelPart.BEAMS),
		/** On blocks being broken. The game draws those on translucent blocks with the same pipeline, in its translucent phase. */
		CRACKS(true, 0.1F, true, false, ModelPart.CRACKS),
		CRACKS_TRANSLUCENT(true, 0.1F, true, true, ModelPart.CRACKS);

		/** The game's BLOCK vertex layout (no overlay, no normal) instead of ENTITY. */
		public final boolean blockFormat;
		public final float alphaCutout;
		public final boolean cull;
		/** Blended by the game: drawn by the translucent pass, from the game's translucent phase. */
		public final boolean translucent;
		/** Only the program for this part of the models draws it. */
		public final @Nullable ModelPart part;

		Kind(boolean blockFormat, float alphaCutout, boolean cull, boolean translucent) {
			this(blockFormat, alphaCutout, cull, translucent, null);
		}

		Kind(boolean blockFormat, float alphaCutout, boolean cull, boolean translucent, @Nullable ModelPart part) {
			this.blockFormat = blockFormat;
			this.alphaCutout = alphaCutout;
			this.cull = cull;
			this.translucent = translucent;
			this.part = part;
		}

		/** The game's ENTITY_GLINT_SPECIAL vertex layout, which no program of a pack draws. */
		public boolean onlyForRays() {
			return this == GLINT_SPECIAL || this == GLINT_SPECIAL_TRANSLUCENT;
		}

		public boolean endPortal() {
			return this.part == ModelPart.END_PORTALS;
		}

		public boolean cracks() {
			return this.part == ModelPart.CRACKS;
		}

		/** Laid over what is there, without a depth of its own. */
		public boolean overlay() {
			return this == PATTERN || this == CRACKS || this.translucent && this.part != null;
		}
	}

	private static @Nullable Map<RenderPipeline, Kind> taken;
	/** The same models with the shimmer of an enchantment, which the game draws in one go with them. */
	private static final Map<RenderPipeline, Kind> ENCHANTED = new IdentityHashMap<>();
	/** Those of them whose shader in the game does not read the overlay: armour. */
	private static final Set<RenderPipeline> ENCHANTED_WITHOUT_OVERLAY = Collections.newSetFromMap(new IdentityHashMap<>());
	private static @Nullable RenderPipeline skin;
	/** The kinds with a {@link Kind#part}. */
	private static final Map<RenderPipeline, Kind> PARTS = new IdentityHashMap<>();

	private EntityPipelines() {
	}

	/**
	 * What a pack takes from a feature frame (docs/FORMAT.md §4.5–4.8). {@code enchanted}: models with a glint too, without the glint.
	 * {@code parts}: the kinds with a {@link Kind#part} that it has programs for.
	 */
	public record Takes(boolean opaque, boolean skins, boolean translucent, boolean enchanted, Set<Kind> parts) {
		public static final Takes NONE = new Takes(false, false, false);

		public Takes(boolean opaque, boolean skins, boolean translucent) {
			this(opaque, skins, translucent, false, Set.of());
		}

		public boolean any() {
			return this.opaque || this.skins || this.translucent || !this.parts.isEmpty();
		}

		/** Something from the game's solid phase. */
		public boolean fromSolidPhase() {
			return this.opaque || this.parts.stream().anyMatch(kind -> !kind.translucent);
		}

		/** Something from the game's translucent phase. */
		public boolean fromTranslucentPhase() {
			return this.skins || this.translucent || this.parts.stream().anyMatch(kind -> kind.translucent);
		}
	}

	public static void register(RenderPipeline pipeline, Kind kind) {
		if (kindOf(pipeline) != null) {
			throw new IllegalArgumentException("Pipeline already belongs to a draw category");
		}
		taken.put(pipeline, kind);
	}

	/**
	 * How the pack draws {@code pipeline} when the game uses it in its solid ({@code translucentPhase} false) or translucent phase, or
	 * null if the game keeps it. Opaque kinds come only from the solid phase, translucent kinds and skins only from the translucent one.
	 * Patterns come from the solid one, and only together with the cloth under them.
	 */
	public static @Nullable Kind kindOf(RenderPipeline pipeline, Takes takes, boolean translucentPhase) {
		Kind part = takes.parts.isEmpty() ? null : parts().get(pipeline);
		if (part != null) {
			part = part == Kind.CRACKS && translucentPhase ? Kind.CRACKS_TRANSLUCENT : part;
			return takes.parts.contains(part) && part.translucent == translucentPhase ? part : null;
		}
		if (!translucentPhase) {
			Kind kind = takes.opaque ? kindOf(pipeline, takes) : null;
			return kind != null && (!kind.translucent || kind == Kind.PATTERN && takes.translucent) ? kind : null;
		}
		if (takes.skins && pipeline == skin()) {
			return Kind.CUTOUT;
		}
		Kind kind = takes.translucent ? kindOf(pipeline, takes) : null;
		return kind != null && kind.translucent ? kind : null;
	}

	private static @Nullable Kind kindOf(RenderPipeline pipeline, Takes takes) {
		Kind kind = kindOf(pipeline);
		return kind == null && takes.enchanted ? ENCHANTED.get(pipeline) : kind;
	}

	/**
	 * Whether the vertices drawn with {@code pipeline} may carry an entity id instead of the overlay: the pack draws them in some phase, or the
	 * game's shader does not read the overlay. Other enchanted models have no id for rays, wherever the camera looks.
	 */
	public static boolean carriesId(RenderPipeline pipeline, Takes takes) {
		if (takes.skins && pipeline == skin()) {
			return true;
		}
		Kind part = takes.parts.isEmpty() ? null : parts().get(pipeline);
		if (part != null) {
			return takes.parts.contains(part);
		}
		Kind kind = kindOf(pipeline);
		return kind != null ? (kind.translucent ? takes.translucent : takes.opaque) : ENCHANTED_WITHOUT_OVERLAY.contains(pipeline);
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
	 * The game's plain translucent entity pipeline. The game draws player skins (the first-person arm, player heads) with it, since a
	 * skin may have transparent pixels; the hand program takes those as cutout (docs/FORMAT.md §4.7). Elsewhere the same pipeline draws
	 * really translucent things (the slime's outer layer).
	 */
	private static RenderPipeline skin() {
		if (skin == null) {
			skin = RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.TRANSLUCENT, null));
		}
		return skin;
	}

	private static Map<RenderPipeline, Kind> parts() {
		if (PARTS.isEmpty()) {
			PARTS.put(RenderPipelines.endPortal(new RenderPipelines.EndPortalParameters(false, false)), Kind.END_PORTAL);
			PARTS.put(RenderPipelines.endPortal(new RenderPipelines.EndPortalParameters(true, false)), Kind.END_GATEWAY);
			PARTS.put(RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.EYES, null)), Kind.EYES);
			PARTS.put(RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.TRANSLUCENT_EMISSIVE, null)), Kind.EMISSIVE);
			PARTS.put(RenderPipelines.beaconBeam(new RenderPipelines.BeaconBeamParameters(false, null)), Kind.BEAM);
			PARTS.put(RenderPipelines.beaconBeam(new RenderPipelines.BeaconBeamParameters(true, null)), Kind.BEAM_GLOW);
			PARTS.put(RenderPipelines.crumbling(null), Kind.CRACKS);
		}
		return PARTS;
	}

	private static Map<RenderPipeline, Kind> build() {
		Map<RenderPipeline, Kind> map = new IdentityHashMap<>();
		for (EntityRenderPipelineVariant v : EntityRenderPipelineVariant.values()) {
			if (!DepthStencilState.DEFAULT.equals(v.nonOitDepthStencilState()) || v.isEmissive() || v.applyTextureMatrix() || v.dissolve()
				|| v.additive()) {
				continue;
			}
			Kind kind = null;
			if (opaque(v.nonOitColorTargetState())) {
				kind = !v.hasAlphaCutout() ? (v.hasBackFaceCulling() ? Kind.SOLID : null) : v.hasBackFaceCulling() ? Kind.CUTOUT_CULL : Kind.CUTOUT;
			} else if (translucent(v.nonOitColorTargetState())) {
				kind = v.hasBackFaceCulling() ? Kind.TRANSLUCENT_CULL : Kind.TRANSLUCENT;
			}
			if (kind != null) {
				RenderPipeline pipeline = RenderPipelines.entity(new RenderPipelines.EntityParameters(v, null));
				(v.hasGlint() ? ENCHANTED : map).put(pipeline, kind);
				if (v.hasGlint() && !v.hasOverlay()) {
					ENCHANTED_WITHOUT_OVERLAY.add(pipeline);
				}
			}
		}
		map.put(RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.BANNER_PATTERN, null)), Kind.PATTERN);
		map.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.CUTOUT, null)), Kind.CUTOUT_CULL);
		map.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.TRANSLUCENT, null)), Kind.TRANSLUCENT_CULL);
		ENCHANTED.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.CUTOUT_GLINT, null)), Kind.CUTOUT_CULL);
		ENCHANTED.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.TRANSLUCENT_GLINT, null)), Kind.TRANSLUCENT_CULL);
		ENCHANTED.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.CUTOUT_GLINT_SPECIAL, null)), Kind.GLINT_SPECIAL);
		ENCHANTED.put(RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.TRANSLUCENT_GLINT_SPECIAL, null)),
			Kind.GLINT_SPECIAL_TRANSLUCENT);
		map.put(RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.SOLID, null)), Kind.BLOCK_SOLID);
		map.put(RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.CUTOUT, null)), Kind.BLOCK_CUTOUT);
		map.put(RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.TRANSLUCENT, null)), Kind.BLOCK_TRANSLUCENT);
		return map;
	}

	private static boolean opaque(ColorTargetState state) {
		return state.blendFunction().isEmpty();
	}

	private static boolean translucent(ColorTargetState state) {
		return state.blendFunction().filter(BlendFunction.TRANSLUCENT::equals).isPresent();
	}
}
