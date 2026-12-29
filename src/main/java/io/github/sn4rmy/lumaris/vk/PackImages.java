package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.TextureFormat;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;

/** The images of a pack, its own and the runtime's: their formats and sizes on this GPU, files, clearing and mipmaps (docs/FORMAT.md §3). */
final class PackImages {
	private final VulkanDevice device;
	private final VkDevice vk;
	private final PackDefinition pack;
	private final GpuLimits limits;
	/** Resources some scheduled pass or 'final' uses; unused ones are not allocated. */
	private final Set<String> used = new HashSet<>();
	/** Resources compute passes write or passes bind as storage. */
	private final Set<String> storage = new HashSet<>();
	/** Resources a graphics pass writes (colour attachments) and those of them that are blended into. */
	private final Set<String> attachments = new HashSet<>();
	private final Set<String> blended = new HashSet<>();
	/** Resources whose size matters to a shader, because it reads them by texel or asks for it. */
	private final Set<String> texels = new HashSet<>();
	/** The format of each used resource on this GPU: the declared one or its substitute (VK-14). */
	private final Map<String, TextureFormat> formats = new HashMap<>();
	/** Resources this GPU cannot filter linearly: their inputs use nearest filtering. */
	private final Set<String> nearestOnly = new HashSet<>();
	/** Width, height and, for 3D resources, depth of resources with a fixed size, with the pack's options applied. */
	private final Map<String, int[]> fixedSizes = new HashMap<>();
	private final Map<String, Float> scales = new HashMap<>();
	private final Map<String, Integer> highestMip = new HashMap<>();
	/** Size-dependent. A resource with history has two images that swap roles every frame (ping-pong). */
	private final Map<String, GpuImage[]> images = new LinkedHashMap<>();
	private boolean hasHistory;
	/** Resources loaded from the pack's files, uploaded once when the pack loads. */
	private final Map<String, GpuImage> fileImages = new HashMap<>();
	private @Nullable TextureAtlasSprite atlasMarker;
	private boolean usesAtlas;

	/** Chooses formats and sizes. {@code values}: what a setting comes to with the pack's options. */
	PackImages(VulkanDevice device, PackDefinition pack, GpuLimits limits, ToDoubleFunction<Setting> values, int screenWidth, int screenHeight)
		throws PackError {
		this.device = device;
		this.vk = device.vkDevice();
		this.pack = pack;
		this.limits = limits;
		for (Pass pass : pack.schedule()) {
			if (pass.type() == PassType.COMPUTE || pass.type() == PassType.UPSCALE) {
				this.storage.addAll(pass.outputs());
			} else {
				for (String out : pass.colorOutputs()) {
					this.attachments.add(base(out));
					if (Blending.blendsInto(pass, out)) {
						this.blended.add(base(out));
					}
				}
			}
			for (Input input : pass.inputs()) {
				this.used.add(input.baseName());
				requireLevel(pass, input.baseName(), input.mip());
			}
			pass.outputMips().forEach((name, mip) -> requireLevel(pass, name, mip));
			pass.outputs().forEach(out -> this.used.add(base(out)));
			for (PackDefinition.Storage storage : pass.storage()) {
				requireLevel(pass, storage.resource(), storage.mip());
				this.used.add(base(storage.resource()));
				if (pack.resource(storage.resource()) != null) {
					this.storage.add(base(storage.resource()));
				}
			}
		}
		if (pack.finalResource() != null) {
			this.used.add(pack.finalResource());
		}
		for (Resource r : pack.resources()) {
			this.scales.put(r.name(), (float) Math.clamp(values.applyAsDouble(r.scale()), PackParser.MIN_SCALE, PackParser.MAX_SCALE));
			if (r.size() != null) {
				this.fixedSizes.put(r.name(), r.size().stream()
					.mapToInt(size -> (int) Math.clamp(Math.round(values.applyAsDouble(size)), 1, PackParser.MAX_FIXED_SIZE)).toArray());
			}
		}
		checkSizes(screenWidth, screenHeight);
		chooseFormats();
	}

	/**
	 * Picks each used resource's format on this GPU: the declared one if it can do everything the pack does with it, otherwise the first
	 * substitute that can (logged). A resource this GPU cannot filter linearly is read with nearest filtering instead.
	 */
	private void chooseFormats() throws PackError {
		Pass stretch = this.pack.upscaler() == Upscaler.SIMPLE ? this.pack.scheduled(PassType.UPSCALE) : null;
		for (Resource r : this.pack.resources()) {
			if (!this.used.contains(r.name())) {
				continue;
			}
			int features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
			if (this.attachments.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT;
			}
			if (this.blended.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT;
			}
			if (this.storage.contains(r.name())) {
				features |= VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT;
			}
			if (r.name().equals(this.pack.finalResource()) || stretch != null && r.name().equals(stretch.inputs().getFirst().resource())) {
				features |= VK_FORMAT_FEATURE_BLIT_SRC_BIT;
			}
			if (stretch != null && stretch.outputs().contains(r.name())) {
				features |= VK_FORMAT_FEATURE_BLIT_DST_BIT;
			}
			if (r.mipmaps() == Mipmaps.AUTO) {
				features |= VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
			}
			TextureFormat chosen = null;
			List<TextureFormat> candidates = new ArrayList<>();
			candidates.add(r.format());
			if (r.file() == null) {
				// a file's texels are in the declared format
				candidates.addAll(r.format().substitutes());
			}
			for (TextureFormat candidate : candidates) {
				if (VkBridge.hasFormatFeatures(this.vk, candidate.vkFormat(), features)) {
					chosen = candidate;
					break;
				}
			}
			if (chosen == null) {
				throw new PackError(PackParser.PACK_JSON, "resource '" + r.name() + "': this GPU cannot use format " + r.format().id()
					+ " for what the pack does with it (" + formatUses(r.name()) + ")" + (candidates.size() > 1 ? ", nor its substitutes" : ""));
			}
			if (chosen != r.format()) {
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': resource '{}' is {} on this GPU, which cannot use {} for {}", this.pack.id(), r.name(), chosen.id(),
					r.format().id(), formatUses(r.name()));
			}
			this.formats.put(r.name(), chosen);
			if (!chosen.integer() && !VkBridge.hasFormatFeatures(this.vk, chosen.vkFormat(), VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)) {
				this.nearestOnly.add(r.name());
				LumarisClient.LOGGER.info("[Lumaris] Pack '{}': this GPU cannot filter {} linearly, resource '{}' is read with nearest filtering", this.pack.id(),
					chosen.id(), r.name());
			}
		}
	}

	/** The resource behind {@code prev:x}. */
	private static String base(String name) {
		return name.startsWith(PackDefinition.PREV_PREFIX) ? name.substring(PackDefinition.PREV_PREFIX.length()) : name;
	}

	private String formatUses(String name) {
		List<String> uses = new ArrayList<>(List.of("sampling"));
		if (this.attachments.contains(name)) {
			uses.add(this.blended.contains(name) ? "blended rendering" : "rendering");
		}
		if (this.storage.contains(name)) {
			uses.add("compute writes");
		}
		if (name.equals(this.pack.finalResource())) {
			uses.add("the copy to the screen");
		}
		if (this.pack.resource(name).mipmaps() != Mipmaps.NONE) {
			uses.add("mipmaps");
		}
		return String.join(", ", uses);
	}

	/** The format of a pack resource on this GPU. */
	TextureFormat format(String name) {
		TextureFormat format = this.formats.get(base(name));
		return format != null ? format : this.pack.resource(name).format();
	}

	/** This GPU cannot filter the resource linearly. */
	boolean nearestOnly(String name) {
		return this.nearestOnly.contains(base(name));
	}

	/** A shader reads the resource by texel or asks for its size. */
	void readsTexels(String name) {
		this.texels.add(name);
	}

	/** The game's block atlas is another one than the pack's files were loaded with. */
	boolean atlasChanged() {
		return this.usesAtlas && this.atlasMarker != MaterialAtlas.marker();
	}

	/** Loads the resources with a file; {@code destroyers} free them with the pack. */
	void loadFiles(ShaderCompiler compiler, List<Runnable> destroyers) throws PackError {
		for (Resource r : this.pack.resources()) {
			if (r.file() == null || !this.used.contains(r.name())) {
				continue;
			}
			if (compiler.source() == null) {
				throw new PackError(PackParser.PACK_JSON, r.line(), "resource '" + r.name() + "': no pack files to load it from");
			}
			TextureFiles.Texels texels;
			if (r.file().kind() == PackDefinition.FileKind.ATLAS) {
				this.usesAtlas = true;
				this.atlasMarker = MaterialAtlas.marker();
				texels = MaterialAtlas.read(r.file().path());
			} else {
				texels = TextureFiles.read(compiler.source(), r);
			}
			try {
				int w = texels.width();
				int h = texels.height();
				int d = texels.depth();
				this.limits.checkSize(r, r.volume() ? new int[] {w, h, d} : new int[] {w, h});
				checkLevels(r, w, h, d);
				int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
					| (this.storage.contains(r.name()) ? VK_IMAGE_USAGE_STORAGE_BIT : 0);
				GpuImage image = GpuImage.create(this.device, w, h, d, r.volume(), format(r.name()).vkFormat(), usage, 0,
					r.mipmaps() != Mipmaps.NONE ? GpuImage.fullMipChain(w, h, d) : 1);
				destroyers.add(() -> image.destroy(this.device));
				TextureFiles.upload(this.device, image, texels);
				this.fileImages.put(r.name(), image);
			} finally {
				MemoryUtil.memFree(texels.data());
			}
		}
	}

	private void requireLevel(Pass pass, String name, Mip mip) {
		int level = mip.highest(pass.iterations());
		if (level > 0) {
			this.highestMip.merge(name, level, Math::max);
		}
	}

	/** Only for sizes that do not follow the window: a small window has fewer levels, which is no fault of the pack ({@link #missesLevel}). */
	private void checkLevels(Resource r, int w, int h, int d) throws PackError {
		int level = this.highestMip.getOrDefault(r.name(), 0);
		int levels = GpuImage.fullMipChain(w, h, d);
		if (level >= levels) {
			throw new PackError(PackParser.PACK_JSON, r.line(), "resource '" + r.name() + "' needs mip " + level + " but its size "
				+ w + "x" + h + (r.volume() ? "x" + d : "") + " only allows levels 0 to " + (levels - 1));
		}
	}

	/** The sizes of all images against the GPU, for a window of this size. */
	void checkSizes(int screenWidth, int screenHeight) throws PackError {
		for (Resource r : this.pack.resources()) {
			if (!this.used.contains(r.name()) || r.shadowSize() || r.file() != null) {
				continue;
			}
			int[] fixed = this.fixedSizes.get(r.name());
			int[] size = fixed != null ? fixed : new int[] {scaled(screenWidth, scale(r)), scaled(screenHeight, scale(r))};
			this.limits.checkSize(r, size);
			if (fixed != null) {
				checkLevels(r, size[0], size[1], size.length > 2 ? size[2] : 1);
			}
		}
	}

	/** A resource's scale with the pack's option values. */
	private float scale(Resource r) {
		return this.scales.getOrDefault(r.name(), 1.0F);
	}

	/** Nothing writes it now, so it is all of one colour: a single texel does, unless a shader looks at texels or at the size. */
	private boolean oneTexel(String resource) {
		return this.pack.unwritten().contains(resource) && !this.texels.contains(resource) && !this.storage.contains(resource)
			&& !resource.equals(this.pack.finalResource());
	}

	private static int scaled(int size, float scale) {
		return Math.max(1, (int) Math.floor(size * scale));
	}

	/** Makes the images for a picture of this size. {@code translucentDepth}: the format of the depth of a translucent pass, VK_FORMAT_UNDEFINED without one. */
	void create(PackDefinition.Screen screen, ShadowMap shadow, int translucentDepth, List<Runnable> destroyers) {
		this.images.clear();
		this.hasHistory = false;
		for (Resource r : this.pack.resources()) {
			if (!this.used.contains(r.name()) || r.file() != null) {
				continue;
			}
			int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
			if (this.attachments.contains(r.name())) {
				usage |= VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
			}
			if (this.storage.contains(r.name())) {
				usage |= VK_IMAGE_USAGE_STORAGE_BIT;
			}
			int vkFormat = format(r.name()).vkFormat();
			int[] fixed = this.fixedSizes.get(r.name());
			boolean full = this.pack.displaySized().contains(r.name());
			int[] size = fixed != null ? fixed.clone() : new int[] {scaled(full ? screen.displayWidth() : screen.width(), scale(r)),
				scaled(full ? screen.displayHeight() : screen.height(), scale(r))};
			if (oneTexel(r.name())) {
				Arrays.fill(size, 1);
			}
			int depth = size.length > 2 ? size[2] : 1;
			int mips = r.mipmaps() != Mipmaps.NONE ? GpuImage.fullMipChain(size[0], size[1], depth) : 1;
			GpuImage[] pair = new GpuImage[r.history() ? 2 : 1];
			for (int i = 0; i < pair.length; i++) {
				GpuImage image = r.shadowSize()
					? GpuImage.create(this.device, shadow.resolution, shadow.resolution, vkFormat, usage, shadow.layers())
					: GpuImage.create(this.device, size[0], size[1], depth, r.volume(), vkFormat, usage, 0, mips);
				pair[i] = image;
				destroyers.add(() -> image.destroy(this.device));
				if (r.mipmaps() == Mipmaps.MANUAL) {
					image.trackLevels();
				}
			}
			this.images.put(r.name(), pair);
			this.hasHistory |= r.history();
		}
		boolean readsTranslucentShadow = this.used.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
		int depthUsage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
		if (shadow.terrain != null || this.used.contains(PackDefinition.SHADOW_DEPTH) || readsTranslucentShadow) {
			putDepth(PackDefinition.SHADOW_DEPTH, destroyers,
				GpuImage.create(this.device, shadow.resolution, shadow.resolution, VK_FORMAT_D32_SFLOAT, depthUsage, shadow.layers()));
			// a translucent layer that does not blend needs a depth map to sort itself out, whether or not the pack reads it
			if (readsTranslucentShadow || shadow.terrain != null && shadow.terrain.hasTranslucentLayer() && !shadow.terrain.translucentTints()) {
				putDepth(PackDefinition.SHADOW_DEPTH_TRANSLUCENT, destroyers,
					GpuImage.create(this.device, shadow.resolution, shadow.resolution, VK_FORMAT_D32_SFLOAT, depthUsage, shadow.layers()));
			}
		}
		if (translucentDepth != VK_FORMAT_UNDEFINED) {
			putDepth(PackDefinition.TRANSLUCENT_DEPTH, destroyers, GpuImage.create(this.device, screen.width(), screen.height(), translucentDepth, depthUsage));
		}
	}

	private void putDepth(String name, List<Runnable> destroyers, GpuImage image) {
		destroyers.add(() -> image.destroy(this.device));
		this.images.put(name, new GpuImage[] {image});
	}

	/** One of the images has history: the parity of frames matters. */
	boolean hasHistory() {
		return this.hasHistory;
	}

	/** There is an image of this name that depends on the size of the picture. */
	boolean has(String name) {
		return this.images.containsKey(name);
	}

	/**
	 * True if this repetition cannot run at the current window size: it writes a level that does not exist, or it reads one that does not
	 * exist and would get the level it writes instead (reads stop at the smallest level, see {@link GpuImage#view}).
	 */
	boolean missesLevel(Pass pass, int iteration) {
		Map<String, Integer> written = new HashMap<>();
		for (String out : pass.outputs()) {
			if (this.images.containsKey(out)) {
				written.put(out, pass.outputMip(out).at(iteration));
			}
		}
		for (PackDefinition.Storage storage : pass.storage()) {
			if (storage.write() && this.images.containsKey(storage.resource())) {
				written.put(storage.resource(), storage.mip().at(iteration));
			}
		}
		for (Map.Entry<String, Integer> write : written.entrySet()) {
			if (write.getValue() >= get(write.getKey(), 0).mipLevels) {
				return true;
			}
		}
		for (Input input : pass.inputs()) {
			Integer level = written.get(input.resource());
			if (level != null && input.mip().at(iteration) > level && level == get(input.resource(), 0).mipLevels - 1) {
				return true;
			}
		}
		return false;
	}

	/** The image a pass sees under {@code name} in a frame of the given parity ({@code prev:x} is the other image of x's pair). */
	GpuImage get(String name, int parity) {
		GpuImage file = this.fileImages.get(name);
		if (file != null) {
			return file;
		}
		boolean previous = name.startsWith(PackDefinition.PREV_PREFIX);
		GpuImage[] pair = this.images.get(previous ? name.substring(PackDefinition.PREV_PREFIX.length()) : name);
		return pair[(parity + (previous ? 1 : 0)) % pair.length];
	}

	void resetSyncs() {
		for (GpuImage[] pair : this.images.values()) {
			for (GpuImage image : pair) {
				image.resetSync();
			}
		}
	}

	/** What starts every frame with its clear value. */
	void clear(VkCommandBuffer cmd, MemoryStack stack, int parity) {
		for (Resource r : this.pack.resources()) {
			if (r.clear() != null && this.used.contains(r.name()) && !this.pack.unwritten().contains(r.name())) {
				clearImage(cmd, stack, get(r.name(), parity).image, r.clear(), format(r.name()).numbers());
			}
		}
	}

	/** Puts new images into their layout and fills all with zeros or, if nothing writes them, with their clear value. */
	void init(VkCommandBuffer cmd, MemoryStack stack) {
		List<GpuImage> all = new ArrayList<>();
		for (GpuImage[] pair : this.images.values()) {
			all.addAll(List.of(pair));
		}
		if (all.isEmpty()) {
			return;
		}
		VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(all.size(), stack);
		for (int i = 0; i < all.size(); i++) {
			barriers.get(i).sType$Default()
				.srcAccessMask(0)
				.dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
				.oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
				.newLayout(VK_IMAGE_LAYOUT_GENERAL)
				.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.image(all.get(i).image);
			int aspect = all.get(i).aspect;
			barriers.get(i).subresourceRange(r -> r.aspectMask(aspect).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS));
		}
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barriers);
		for (GpuImage image : all) {
			if (image.aspect == VK_IMAGE_ASPECT_DEPTH_BIT) {
				VkClearDepthStencilValue depth = VkClearDepthStencilValue.calloc(stack).depth(1.0F);
				VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).levelCount(1)
					.layerCount(VK_REMAINING_ARRAY_LAYERS);
				vkCmdClearDepthStencilImage(cmd, image.image, VK_IMAGE_LAYOUT_GENERAL, depth, range);
			} else {
				clearImage(cmd, stack, image.image, null, TextureFormat.Numbers.FLOAT);
			}
		}
		// nothing writes these: their clear value is what readers see (a shadow map's colours: white, nothing in the way)
		for (Resource r : this.pack.resources()) {
			List<Double> value = r.clear() != null ? r.clear() : r.shadowSize() ? List.of(1.0, 1.0, 1.0, 1.0) : null;
			if (value != null && this.pack.unwritten().contains(r.name()) && this.images.containsKey(r.name())) {
				VkBridge.fullBarrier(cmd);
				for (GpuImage image : this.images.get(r.name())) {
					clearImage(cmd, stack, image.image, value, format(r.name()).numbers());
				}
			}
		}
		VkBridge.fullBarrier(cmd);
	}

	/** Clears every level and layer to {@code value} (4 channels), or to zero if it is null. */
	private static void clearImage(VkCommandBuffer cmd, MemoryStack stack, long image, @Nullable List<Double> value, TextureFormat.Numbers numbers) {
		VkClearColorValue color = VkClearColorValue.calloc(stack);
		if (value != null) {
			for (int i = 0; i < 4; i++) {
				double v = value.get(i);
				switch (numbers) {
					case FLOAT -> color.float32(i, (float) v);
					case UINT -> color.uint32(i, (int) (long) v);
					case INT -> color.int32(i, (int) v);
				}
			}
		}
		VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS)
			.layerCount(VK_REMAINING_ARRAY_LAYERS);
		vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_GENERAL, color, range);
	}

	/**
	 * Rebuilds the mip chain of an image from level 0, each level a linear blit of the one before. Waits for the pass that wrote level 0;
	 * later readers wait for the blits.
	 */
	static void generateMipmaps(VkCommandBuffer cmd, MemoryStack stack, Barriers barriers, GpuImage image) {
		barriers.read(image.sync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
		barriers.write(image.sync, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
		barriers.flush(cmd, stack);
		VkMemoryBarrier.Buffer between = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
		VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
		int w = image.width;
		int h = image.height;
		int d = image.depth;
		for (int level = 1; level < image.mipLevels; level++) {
			if (level > 1) {
				vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, between, null, null);
			}
			int nw = Math.max(1, w / 2);
			int nh = Math.max(1, h / 2);
			int nd = Math.max(1, d / 2);
			region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1).layerCount(image.layers);
			region.srcOffsets(1).set(w, h, d);
			region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(image.layers);
			region.dstOffsets(1).set(nw, nh, nd);
			vkCmdBlitImage(cmd, image.image, VK_IMAGE_LAYOUT_GENERAL, image.image, VK_IMAGE_LAYOUT_GENERAL, region, VK_FILTER_LINEAR);
			w = nw;
			h = nh;
			d = nd;
		}
	}
}
