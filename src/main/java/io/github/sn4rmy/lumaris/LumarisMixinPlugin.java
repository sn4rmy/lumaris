package io.github.sn4rmy.lumaris;

import io.github.sn4rmy.lumaris.terrain.TerrainSupport;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies the Indigo block id hook only when Indigo meshes the blocks, and checks afterwards that it found its place
 * ({@code mixin.IndigoSectionBufferBuilderMixin}).
 */
public final class LumarisMixinPlugin implements IMixinConfigPlugin {
	private static final String INDIGO_MIXIN = "IndigoSectionBufferBuilderMixin";
	private static final String INDIGO_QUAD = "addQuad";
	private static final String INDIGO_QUAD_VIEW = "Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView;";
	private static final String HOOK = "lumaris$writeBlockIdIndigo";

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return !mixinClassName.endsWith("." + INDIGO_MIXIN) || indigoActive();
	}

	/** Indigo's own rule: it applies its mixins unless another mod says it brings a renderer (Sodium does). */
	private static boolean indigoActive() {
		FabricLoader loader = FabricLoader.getInstance();
		return loader.isModLoaded("fabric-renderer-indigo")
			&& loader.getAllMods().stream().noneMatch(mod -> mod.getMetadata().containsCustomValue("fabric-renderer-api-v1:contains_renderer"));
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
		if (mixinClassName.endsWith("." + INDIGO_MIXIN) && !hooked(targetClass)) {
			TerrainSupport.unavailable("Fabric API's block renderer (Indigo) changed in a way this Lumaris does not know, so blocks have no ids");
		}
	}

	/** Whether Indigo's quad method calls the hook, under whatever name Mixin gave the merged handler (a redirect is in place by now). */
	private static boolean hooked(ClassNode target) {
		for (MethodNode method : target.methods) {
			if (!method.name.equals(INDIGO_QUAD) || !method.desc.startsWith("(" + INDIGO_QUAD_VIEW)) {
				continue;
			}
			for (AbstractInsnNode insn : method.instructions) {
				if (insn instanceof MethodInsnNode call && call.name.contains(HOOK)) {
					return true;
				}
			}
		}
		return false;
	}
}
