package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.shadow.ShadowCascades;
import io.github.sn4rmy.lumaris.shadow.ShadowFrustum;
import io.github.sn4rmy.lumaris.shadow.ShadowVolume;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToDoubleFunction;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/** The shadow map of a pack: what its shadow pass and the options ask for, and the recording of that pass (docs/FORMAT.md §4). */
final class ShadowMap {
	private final PackDefinition pack;
	/** Size of the map in texels and its reach in blocks; 0 for a pack without a shadow pass. */
	final int resolution;
	private final float distance;
	/** How far from the camera entities outside its view are added. */
	final float entityDistance;
	/** Step of the light's angle in radians, 0 for continuous. */
	final float lightStep;
	/** shadow_depth is a 2D array (the pass has {@code cascades}). */
	final boolean layered;
	/** Null without a shadow pass. */
	private final ShadowFrustum.@Nullable Settings settings;
	/** The same for a world that is seen {@link #visible} blocks far, see {@link #updateFrustum}. */
	private ShadowFrustum.@Nullable Layout layout;
	private float visible;
	/** shadow_depth_translucent is the whole map with the translucent layer in it. */
	private final boolean together;
	private final boolean onlySeen;
	/** Null when every cascade is drawn in every frame. */
	private final @Nullable ShadowCascades kept;

	/** The pass's programs; no terrain when the shadow pass does not run, no entities when it does not draw them. */
	@Nullable TerrainDraw terrain;
	@Nullable EntityDraw entities;
	/** The pass's attachments loaded, for a translucent layer that tints: tested against shadow_depth, which is not written. */
	private long loadRenderPass;
	/** Loads the colour targets and clears the depth, for the translucent layer's own depth map. */
	private long translucentRenderPass;
	/** One framebuffer per cascade (layer of shadow_depth), per parity. */
	private final long[][] framebuffers = new long[2][];
	/** The same with the translucent layer's depth map; null without one. */
	private final long[][] translucentFramebuffers = new long[2][];

	/** {@code values}: what a setting comes to with {@code optionValues}. */
	ShadowMap(PackDefinition pack, int maxImageSize, List<Object> optionValues, ToDoubleFunction<Setting> values) {
		this.pack = pack;
		Pass scheduled = pack.scheduled(PassType.SHADOW);
		Pass pass = scheduled != null ? scheduled : pack.disabledShadow();
		if (pass == null) {
			this.resolution = 0;
			this.distance = 0.0F;
			this.entityDistance = 0.0F;
			this.lightStep = 0.0F;
			this.layered = false;
			this.settings = null;
			this.kept = null;
			this.together = false;
			this.onlySeen = false;
			return;
		}
		PackDefinition.ShadowSettings asked = pass.shadow();
		this.together = asked.together();
		this.onlySeen = asked.onlySeen();
		int resolution = (int) Math.clamp(Math.round(values.applyAsDouble(asked.resolution())), PackParser.MIN_SHADOW_RESOLUTION,
			Math.min(PackParser.MAX_SHADOW_RESOLUTION, maxImageSize));
		// what reads the map of a pass that is turned off gets a texel per cascade that shadows nothing
		this.resolution = scheduled != null ? resolution : 1;
		this.distance = (float) Math.clamp(values.applyAsDouble(asked.distance()), PackParser.MIN_SHADOW_DISTANCE, PackParser.MAX_SHADOW_DISTANCE);
		this.entityDistance = asked.entityDistance() == null ? this.distance
			: (float) Math.clamp(values.applyAsDouble(asked.entityDistance()), 0.0, this.distance);
		this.lightStep = (float) Math.toRadians(Math.clamp(values.applyAsDouble(asked.lightStep()), 0.0, PackParser.MAX_SHADOW_LIGHT_STEP));
		this.layered = asked.layered();
		if (asked.cascades() == null) {
			// without cascades: one map, a square of 2 x distance around the camera
			this.settings = new ShadowFrustum.Settings(resolution, this.distance, false, 1, 0.0, new double[0]);
			this.kept = null;
			return;
		}
		int count = (int) Math.clamp(Math.round(values.applyAsDouble(asked.cascades())), 1, PackParser.MAX_SHADOW_CASCADES);
		String fit = asked.cascadeFit().value();
		if (asked.cascadeFit().option() != null) {
			// enum options hold the index of their value
			PackDefinition.Option option = pack.option(asked.cascadeFit().option());
			fit = option.values().get(((Number) optionValues.get(pack.options().indexOf(option))).intValue());
		}
		double[] given = asked.cascadeDistances().stream().mapToDouble(values).toArray();
		double split = Math.clamp(values.applyAsDouble(asked.cascadeSplit()), 0.0, 1.0);
		this.settings = new ShadowFrustum.Settings(resolution, this.distance, !fit.equals(PackDefinition.CASCADE_FIT_CAMERA), count, split, given);
		int[] intervals = new int[count];
		Arrays.fill(intervals, 1);
		for (int i = 0; i < Math.min(count, asked.cascadeIntervals().size()); i++) {
			intervals[i] = (int) Math.clamp(Math.round(values.applyAsDouble(asked.cascadeIntervals().get(i))), 1, PackParser.MAX_CASCADE_INTERVAL);
		}
		boolean skips = Arrays.stream(intervals).anyMatch(n -> n > 1);
		String needed = skips ? needsEveryCascade(pass) : null;
		if (needed != null) {
			LumarisClient.LOGGER.info("[Lumaris] Pack '{}': every cascade is drawn in every frame, cascade_intervals has no effect: {}", pack.id(), needed);
		}
		this.kept = skips && needed == null ? new ShadowCascades(intervals) : null;
	}

	/** Why a cascade cannot keep what was drawn into it in an earlier frame, or null if it can. */
	private @Nullable String needsEveryCascade(Pass shadowPass) {
		if (shadowPass.storage().stream().anyMatch(PackDefinition.Storage::write)) {
			return "the shadow pass writes storage";
		}
		for (String out : shadowPass.outputs()) {
			Resource r = this.pack.resource(out);
			if (r != null && (r.history() || r.clear() != null)) {
				return "'" + out + "' has " + (r.history() ? "history" : "a clear value");
			}
			for (Pass other : this.pack.schedule()) {
				if (other != shadowPass && other.writes().contains(out)) {
					return "pass '" + other.name() + "' writes '" + out + "' too";
				}
			}
		}
		return null;
	}

	/** 1 without cascades, 0 without a shadow pass. */
	private int cascades() {
		return this.settings != null ? this.settings.cascades() : 0;
	}

	/** Layers of the map and of all images with its size, 0 for plain 2D images. */
	int layers() {
		return this.layered ? cascades() : 0;
	}

	/** How far from the camera chunk sections cast shadows, 0 if none do. */
	float reach() {
		return this.terrain != null ? this.distance + ShadowFrustum.TOWARDS_LIGHT : 0.0F;
	}

	/** The render passes of the translucent layer; {@code colorFormats} as in the pass's own. */
	void createRenderPasses(VkDevice vk, List<Runnable> destroyers, List<Integer> colorFormats) {
		boolean[] loaded = new boolean[colorFormats.size()];
		this.loadRenderPass = RenderPasses.create(vk, destroyers, colorFormats, loaded, VK_FORMAT_D32_SFLOAT, false);
		this.translucentRenderPass = RenderPasses.create(vk, destroyers, colorFormats, loaded, VK_FORMAT_D32_SFLOAT, true);
	}

	/** One framebuffer per cascade, each on its own layer of the images. {@code translucent}: shadow_depth_translucent, if there is one. */
	void createFramebuffers(VkDevice vk, List<Runnable> destroyers, long renderPass, int parity, GpuImage[] colors, GpuImage depth,
		@Nullable GpuImage translucent) {
		this.framebuffers[parity] = framebuffers(vk, destroyers, renderPass, colors, depth);
		this.translucentFramebuffers[parity] = translucent != null ? framebuffers(vk, destroyers, renderPass, colors, translucent) : null;
	}

	private long[] framebuffers(VkDevice vk, List<Runnable> destroyers, long renderPass, GpuImage[] colors, GpuImage depth) {
		long[] framebuffers = new long[cascades()];
		long[] views = new long[colors.length + 1];
		for (int c = 0; c < framebuffers.length; c++) {
			for (int i = 0; i < views.length; i++) {
				GpuImage image = i < colors.length ? colors[i] : depth;
				views[i] = image.layerViews.length > 0 ? image.layerViews[c] : image.view;
			}
			framebuffers[c] = RenderPasses.framebuffer(vk, destroyers, renderPass, this.resolution, this.resolution, views);
		}
		return framebuffers;
	}

	/** What was drawn into the map is gone. */
	void invalidate() {
		if (this.kept != null) {
			this.kept.invalidate();
		}
	}

	/** Fills the shadow matrices of {@code frame} from its camera and light. */
	void updateFrustum(FrameData frame) {
		Minecraft mc = Minecraft.getInstance();
		if (this.terrain == null || this.settings == null || mc.level == null) {
			ShadowFrustum.disable(frame);
			return;
		}
		PackDefinition.Foreign foreign = this.pack.foreign();
		if (foreign != null) {
			foreign.frame().shadow(frame, frame.shadowCascadeView[0], frame.shadowCascadeProjection[0]);
			ShadowFrustum.given(frame, this.resolution, this.distance, this.onlySeen);
			return;
		}
		float visible = ShadowFrustum.visibleDistance(mc.options.getEffectiveRenderDistance(), frame.cameraY - mc.level.getSeaLevel());
		// in steps, and down only by more than one: another scale of the maps moves the edges of all shadows a little
		if (this.layout == null || visible > this.visible || visible < this.visible - 32.0F) {
			this.visible = (float) Math.ceil(visible / 16.0F) * 16.0F;
			this.layout = this.settings.within(this.visible);
		}
		ShadowFrustum.update(frame, this.layout, this.kept);
	}

	void updateUniforms(VkCommandBuffer cmd, FrameData frame) {
		if (this.terrain != null) {
			for (int c = 0; c < cascades(); c++) {
				this.terrain.updateUniforms(cmd, frame.shadowCascadeProjection[c], frame.shadowCascadeView[c], frame, c);
			}
		}
	}

	/** What the draws of the shadow pass bind besides the pass's own objects. */
	record Shared(long frameSet, long samplerLinear, long samplerNearest, long indirectBuffer) {}

	/**
	 * The shadow pass: per cascade, the sections inside its box are collected first (outside any render pass), then each cascade is
	 * drawn into its own layer of shadow_depth (cleared to 1) with its own matrices. Cascades that keep their map are left out.
	 */
	void record(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, int parity, FrameData frame, FrameModels models, Shared shared, GpuImage depth,
		@Nullable GpuImage translucentImage) {
		int cascades = cascades();
		if (this.terrain == null || cascades == 0) {
			return;
		}
		TerrainDraw.PreparedShadow[] prepared = new TerrainDraw.PreparedShadow[cascades];
		TerrainDraw.PreparedExternal[] external = new TerrainDraw.PreparedExternal[cascades];
		this.terrain.beginShadowFrame();
		for (int c = 0; c < cascades; c++) {
			if (frame.shadowCascadeKept[c]) {
				continue;
			}
			ShadowVolume volume = frame.shadowVolumes[c];
			if (this.terrain.usesExternal()) {
				external[c] = this.terrain.prepareExternal(frame, volume);
			} else {
				prepared[c] = this.terrain.prepareShadow(volume, frame);
			}
		}
		int colorCount = p.def.colorOutputs().size();
		// colour targets start white ("no tint"), depth at the far plane
		VkClearValue.Buffer clear = VkClearValue.calloc(colorCount + 1, stack);
		for (int i = 0; i < colorCount; i++) {
			clear.get(i).color().float32(0, 1.0F).float32(1, 1.0F).float32(2, 1.0F).float32(3, 1.0F);
		}
		clear.get(colorCount).depthStencil().depth(1.0F);
		boolean translucent = this.terrain.hasTranslucentLayer();
		boolean tints = this.terrain.translucentTints();
		boolean translucentDepth = this.pack.reads(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
		List<EntityCapture.Draw> casters = models.casters();
		long inputSet = p.bindings[0].inputSet[parity];
		for (int c = 0; c < cascades; c++) {
			if (frame.shadowCascadeKept[c]) {
				continue;
			}
			begin(cmd, stack, p, p.renderPass, this.framebuffers[parity][c], clear, shared.frameSet, inputSet);
			drawTerrain(cmd, stack, p, prepared[c], external[c], c, translucent ? TerrainDraw.Phase.OPAQUE : TerrainDraw.Phase.ALL, shared);
			if (this.entities != null) {
				this.entities.draw(cmd, stack, casters, shared.frameSet, inputSet, this.terrain.uniformBuffer, TerrainDraw.uniformOffset(c),
					shared.samplerLinear, shared.samplerNearest);
			}
			this.terrain.drawGenerated(cmd, stack, p, shared.frameSet, inputSet, shared.samplerLinear, c, shared.indirectBuffer);
			vkCmdEndRenderPass(cmd);
			if (translucent && this.together) {
				copyDepth(cmd, stack, depth, translucentImage);
				begin(cmd, stack, p, this.loadRenderPass, this.translucentFramebuffers[parity][c], null, shared.frameSet, inputSet);
				drawTerrain(cmd, stack, p, prepared[c], external[c], c, TerrainDraw.Phase.TRANSLUCENT, shared);
				vkCmdEndRenderPass(cmd);
				continue;
			}
			if (translucent && tints) {
				// colours behind something opaque stay out: tested against shadow_depth, which is not written
				afterDraws(cmd, stack);
				begin(cmd, stack, p, this.loadRenderPass, this.framebuffers[parity][c], null, shared.frameSet, inputSet);
				drawTerrain(cmd, stack, p, prepared[c], external[c], c, TerrainDraw.Phase.TRANSLUCENT, shared);
				vkCmdEndRenderPass(cmd);
			}
			if (translucent && (!tints || translucentDepth)) {
				afterDraws(cmd, stack);
				begin(cmd, stack, p, this.translucentRenderPass, this.translucentFramebuffers[parity][c], clear, shared.frameSet, inputSet);
				drawTerrain(cmd, stack, p, prepared[c], external[c], c, tints ? TerrainDraw.Phase.TRANSLUCENT_DEPTH : TerrainDraw.Phase.TRANSLUCENT, shared);
				vkCmdEndRenderPass(cmd);
			}
		}
		if (this.kept != null) {
			this.kept.recorded(frame);
		}
	}

	private void begin(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, long renderPass, long framebuffer, VkClearValue.@Nullable Buffer clear,
		long frameSet, long inputSet) {
		RenderPasses.begin(cmd, renderPass, framebuffer, this.resolution, this.resolution, clear);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipelineLayout, 0, stack.longs(frameSet, inputSet), null);
	}

	private void drawTerrain(VkCommandBuffer cmd, MemoryStack stack, PassObjects p, TerrainDraw.@Nullable PreparedShadow prepared,
		TerrainDraw.@Nullable PreparedExternal external, int cascade, TerrainDraw.Phase phase, Shared shared) {
		if (external != null) {
			this.terrain.drawExternal(cmd, stack, p.pipelineLayout, shared.samplerLinear, external, cascade, phase);
		} else if (prepared != null) {
			this.terrain.drawShadow(cmd, stack, p.pipelineLayout, shared.samplerLinear, prepared, cascade, phase);
		}
	}

	/** The opaque world as the start of the map with the translucent layer. */
	private void copyDepth(VkCommandBuffer cmd, MemoryStack stack, GpuImage from, GpuImage to) {
		VkMemoryBarrier.Buffer before = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT, 0, before, null, null);
		VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
		region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
		region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
		region.extent().set(this.resolution, this.resolution, 1);
		vkCmdCopyImage(cmd, from.image, VK_IMAGE_LAYOUT_GENERAL, to.image, VK_IMAGE_LAYOUT_GENERAL, region);
		VkMemoryBarrier.Buffer after = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			0, after, null, null);
	}

	/** Between two render passes of a cascade: the next one loads what the last one wrote into the same layers. */
	private static void afterDraws(VkCommandBuffer cmd, MemoryStack stack) {
		VkMemoryBarrier.Buffer between = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
				| VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
			0, between, null, null);
	}
}
