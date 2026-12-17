package io.github.sn4rmy.refract.api;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import io.github.sn4rmy.refract.entity.EntityPipelines;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import net.minecraft.resources.Identifier;

/** Client registrations, made during mod initialisation. See docs/MOD_API.md. */
public final class RefractMaterials {
	public enum Group { DEFAULT, METAL, GLASS, WATER, FOLIAGE, STONE, WOOD }

	public record Material(Group group, float emission, float reflectivity) {
		public Material {
			Objects.requireNonNull(group);
			if (!(emission >= 0 && emission <= 1 && reflectivity >= 0 && reflectivity <= 1)) {
				throw new IllegalArgumentException("Emission and reflectivity must be finite values in [0,1]");
			}
		}
	}

	public enum Category { SOLID, CUTOUT, CUTOUT_CULL, TRANSLUCENT, TRANSLUCENT_CULL }

	private static final Map<String, Material> blocks = new TreeMap<>();
	private static final Map<String, Material> entities = new TreeMap<>();

	private RefractMaterials() {
	}

	public static void block(Identifier id, Material material) {
		register(blocks, id, material);
	}

	public static void entity(Identifier id, Material material) {
		register(entities, id, material);
	}

	private static synchronized void register(Map<String, Material> entries, Identifier id, Material material) {
		Material previous = entries.putIfAbsent(id.toString(), Objects.requireNonNull(material));
		if (previous != null && !previous.equals(material)) {
			throw new IllegalArgumentException("Conflicting material registrations for " + id);
		}
	}

	/** Snapshot in registry name order. */
	public static synchronized Map<String, Material> snapshot(boolean entity) {
		return new TreeMap<>(entity ? entities : blocks);
	}

	/** For model submissions using the game's standard entity textures and transforms. */
	public static void pipeline(RenderPipeline pipeline, Category category) {
		if (pipeline.getVertexFormatBinding(0) != DefaultVertexFormat.ENTITY || pipeline.getPrimitiveTopology() != PrimitiveTopology.QUADS) {
			throw new IllegalArgumentException("Expected ENTITY vertices and QUADS topology");
		}
		EntityPipelines.register(pipeline, EntityPipelines.Kind.valueOf(category.name()));
	}
}
