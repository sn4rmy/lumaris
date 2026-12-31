package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.mixin.AnimationStateAccessor;
import io.github.sn4rmy.lumaris.mixin.SpriteContentsAccessor;
import io.github.sn4rmy.lumaris.vk.SpriteMaps.Pixels;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The normal and specular maps in the player's resource packs, the files {@code name_n.png} and {@code name_s.png} next to a texture
 * (docs/FORMAT.md §3.3, §6.3). An atlas of the game has an atlas of maps with the same layout; the texture of a model has its map as it is.
 * Files are read in the background, until then a texture has flat, dull maps. Shared by all packs and kept from one to the next. Render thread only.
 */
public final class MaterialMaps {
	public enum Layer {
		NORMAL("normal", "_n.png", 0xFFFF8080), SPECULAR("specular", "_s.png", 0);

		public final String id;
		private final String suffix;
		/** What a texture without a map has everywhere. */
		private final int neutral;

		Layer(String id, String suffix, int neutral) {
			this.id = id;
			this.suffix = suffix;
			this.neutral = neutral;
		}

		/** On while a resource pack has such maps, in conditions and macros. */
		public String feature() {
			return this.id + "_maps";
		}

		public static @Nullable Layer byFeature(String feature) {
			for (Layer layer : values()) {
				if (layer.feature().equals(feature)) {
					return layer;
				}
			}
			return null;
		}
	}

	/** The files of the resource packs, by the texture they belong to; {@code format}: what their makers say it is, or null. */
	private record Files(@Nullable Object atlas, Map<Layer, Map<Identifier, Resource>> maps, @Nullable String format) {}

	/** Part of an image: {@code levels} from its largest level on. */
	private record Tile(int x, int y, List<Pixels> levels) {}

	/** A tile that changes with the texture: {@code order} is the frame of the map for each step of the texture's animation. */
	private record Moving(SpriteContents texture, int[] order, List<Tile> frames) {}

	private record Texels(int width, int height, int levels, List<Tile> still, List<Moving> moving) {}

	/** The maps of one texture or atlas. */
	private static final class Sheet {
		final Layer layer;
		@Nullable CompletableFuture<Texels> reading;
		@Nullable GpuImage image;
		/** All frames of the moving tiles. */
		@Nullable PackBuffer frames;
		final List<Player> players = new ArrayList<>();

		Sheet(Layer layer) {
			this.layer = layer;
		}
	}

	/** {@code offsets}: where each frame starts in {@link Sheet#frames}. */
	private static final class Player {
		final Moving tile;
		final long[] offsets;
		int shown = -1;

		Player(Moving tile, long[] offsets) {
			this.tile = tile;
			this.offsets = offsets;
		}
	}

	private record Key(Identifier texture, Layer layer) {}

	/** An atlas of maps does not get larger than this; in a larger one the maps have half the size of the textures. */
	private static final long MAX_BYTES = 256L << 20;

	private static @Nullable Files files;
	private static final Map<Key, Sheet> MAPS = new HashMap<>();
	private static final Map<Layer, Sheet> NEUTRAL = new EnumMap<>(Layer.class);
	/** The textures that the game's models have been drawn with. The game itself forgets their names. */
	private static final Map<GpuTextureView, Identifier> NAMES = new WeakHashMap<>();
	private static boolean models;

	private MaterialMaps() {
	}

	/** The game makes a new one whenever resource packs change; null before the first atlas is there. */
	private static @Nullable Object atlas() {
		try {
			return Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).missingSprite();
		} catch (NullPointerException e) {
			return null;
		}
	}

	/** What the resource packs have now. If they are others than before, all images go: only between frames, before a pack is loaded for them. */
	private static Files files() {
		Object now = atlas();
		if (files == null || files.atlas != now) {
			free();
			files = list(now);
		}
		return files;
	}

	private static Files list(@Nullable Object atlas) {
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		Map<Layer, Map<Identifier, Resource>> maps = new EnumMap<>(Layer.class);
		for (Layer layer : Layer.values()) {
			Map<Identifier, Resource> found = new HashMap<>();
			resources.listResources("textures", id -> id.getPath().endsWith(layer.suffix)).forEach((id, file) -> {
				String path = id.getPath();
				Identifier texture = id.withPath(path.substring(0, path.length() - layer.suffix.length()) + ".png");
				// a texture of its own may end like that too
				if (resources.getResource(texture).isPresent()) {
					found.put(texture, file);
				}
			});
			maps.put(layer, found);
		}
		String format = null;
		Optional<Resource> says = resources.getResource(Identifier.withDefaultNamespace("optifine/texture.properties"));
		if (says.isPresent()) {
			try (InputStream in = says.get().open()) {
				Properties properties = new Properties();
				properties.load(in);
				format = properties.getProperty("format");
			} catch (IOException | IllegalArgumentException e) {
				LumarisClient.LOGGER.warn("[Lumaris] Cannot read texture.properties of the resource packs: {}", e.getMessage());
			}
		}
		return new Files(atlas, maps, format);
	}

	/** {@link Layer#feature} of the layers that the resource packs have now. */
	public static List<String> features() {
		List<String> out = new ArrayList<>();
		files().maps.forEach((layer, found) -> {
			if (!found.isEmpty()) {
				out.add(layer.feature());
			}
		});
		return out;
	}

	/** Such as "lab-pbr/1.3", or null if no resource pack says. */
	public static @Nullable String format() {
		return files().format;
	}

	/** Changes when the maps do. */
	static @Nullable Object version() {
		Files now = files();
		return features().isEmpty() ? null : now.atlas;
	}

	/** Whether a pack reads the maps of models. Then the names of textures are kept, and the atlases of models are read ahead. */
	static void readModels(boolean on) {
		models = on;
		if (on) {
			for (Layer layer : Layer.values()) {
				neutral(layer);
			}
		}
		if (on && atlas() != null) {
			Minecraft.getInstance().getAtlasManager().forEach((id, atlas) -> {
				if (!id.equals(AtlasIds.GUI) && !id.equals(AtlasIds.PARTICLES) && !id.equals(AtlasIds.CELESTIALS) && !id.equals(AtlasIds.MAP_DECORATIONS)) {
					for (Layer layer : Layer.values()) {
						find(atlas.location(), layer);
					}
				}
			});
		}
	}

	/** The game is about to draw a model with this texture. */
	public static void name(GpuTextureView view, Identifier texture) {
		if (models) {
			NAMES.put(view, texture);
		}
	}

	public static @Nullable Identifier nameOf(GpuTextureView view) {
		return models ? NAMES.get(view) : null;
	}

	/** The map of a texture or an atlas for a draw, to be sampled with the coordinates of the texture. */
	static long view(@Nullable Identifier texture, Layer layer) {
		Sheet map = texture == null ? null : find(texture, layer);
		return map != null && map.image != null ? map.image.view : neutral(layer).view;
	}

	/** The maps of the block atlas, in an image that stays the same until {@link #version} changes. */
	static GpuImage blocks(Layer layer) {
		Sheet map = atlas() == null ? null : find(TextureAtlas.LOCATION_BLOCKS, layer);
		if (map == null) {
			return neutral(layer);
		}
		if (map.image == null) {
			TextureAtlas atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
			var texture = atlas.getTexture().texture();
			int drop = dropped(atlas);
			map.image = image(layer, texture.getWidth(drop), texture.getHeight(drop), texture.getMipLevels() - drop);
		}
		return map.image;
	}

	private static GpuImage neutral(Layer layer) {
		return Objects.requireNonNull(NEUTRAL.computeIfAbsent(layer, key -> {
			Sheet map = new Sheet(key);
			map.image = image(key, 1, 1, 1);
			return map;
		}).image);
	}

	/** Images that the next frame clears. */
	private static final List<Sheet> FRESH = new ArrayList<>();

	private static GpuImage image(Layer layer, int width, int height, int levels) {
		GpuImage image = GpuImage.create(Objects.requireNonNull(VkBridge.device()), width, height, 1, false, VK_FORMAT_R8G8B8A8_UNORM,
			VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, 0, levels);
		Sheet fresh = new Sheet(layer);
		fresh.image = image;
		FRESH.add(fresh);
		return image;
	}

	/** The map, being read if this is the first time anybody asks for it, or null if the texture has none. */
	private static @Nullable Sheet find(Identifier texture, Layer layer) {
		Key key = new Key(texture, layer);
		Files now = files;
		if (now == null || MAPS.containsKey(key)) {
			return MAPS.get(key);
		}
		Sheet map = null;
		TextureAtlas[] atlas = new TextureAtlas[1];
		Minecraft.getInstance().getAtlasManager().forEach((id, one) -> atlas[0] = one.location().equals(texture) ? one : atlas[0]);
		Resource file = now.maps.get(layer).get(texture);
		if (atlas[0] != null) {
			map = atlas(atlas[0], layer, now);
		} else if (file != null) {
			map = new Sheet(layer);
			map.reading = CompletableFuture.supplyAsync(() -> single(file, texture), Util.backgroundExecutor());
		}
		MAPS.put(key, map);
		return map;
	}

	private static Texels single(Resource file, Identifier texture) {
		try {
			Pixels pixels = SpriteMaps.read(file);
			return new Texels(pixels.width(), pixels.height(), 1, List.of(new Tile(0, 0, List.of(pixels))), List.of());
		} catch (IOException | RuntimeException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot read the material map of {}: {}", texture, e.getMessage());
			return new Texels(1, 1, 1, List.of(), List.of());
		}
	}

	/** Levels of the atlas that its maps leave out, the largest ones, to stay below {@link #MAX_BYTES}. */
	private static int dropped(TextureAtlas atlas) {
		var texture = atlas.getTexture().texture();
		int drop = 0;
		while (4L * texture.getWidth(drop) * texture.getHeight(drop) > MAX_BYTES && drop < texture.getMipLevels() - 1) {
			drop++;
		}
		return drop;
	}

	/** One sprite and the files that its tile is made of. {@code bumps}: its normals, which the smaller copies of the specular map look at. */
	private record Work(TextureAtlasSprite sprite, Resource file, @Nullable Resource bumps, @Nullable Resource texture) {}

	private static @Nullable Sheet atlas(TextureAtlas atlas, Layer layer, Files now) {
		List<Work> work = new ArrayList<>();
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		now.maps.get(layer).forEach((texture, file) -> {
			String path = texture.getPath();
			Identifier name = texture.withPath(path.substring("textures/".length(), path.length() - ".png".length()));
			TextureAtlasSprite sprite = atlas.getSprite(name);
			if (sprite.contents().name().equals(name)) {
				work.add(new Work(sprite, file, layer == Layer.SPECULAR ? now.maps.get(Layer.NORMAL).get(texture) : null, resources.getResource(texture).orElse(null)));
			}
		});
		if (work.isEmpty()) {
			return null;
		}
		var texture = atlas.getTexture().texture();
		int width = texture.getWidth(0);
		int height = texture.getHeight(0);
		int levels = texture.getMipLevels();
		int drop = dropped(atlas);
		Sheet map = new Sheet(layer);
		map.reading = CompletableFuture.supplyAsync(() -> {
			long start = System.nanoTime();
			List<Tile> still = new ArrayList<>();
			List<Moving> moving = new ArrayList<>();
			for (Moving tile : work.parallelStream().map(one -> tile(one, layer, width, height, drop, levels)).filter(Objects::nonNull).toList()) {
				if (tile.frames.size() == 1) {
					still.add(tile.frames.getFirst());
				} else {
					moving.add(tile);
				}
			}
			LumarisClient.LOGGER.info("[Lumaris] Read {} {} maps for {} in {} ms, {} of them animated", work.size(), layer.id, atlas.location(),
				(System.nanoTime() - start) / 1_000_000, moving.size());
			return new Texels(width >> drop, height >> drop, levels - drop, still, moving);
		}, Util.backgroundExecutor());
		return map;
	}

	private static @Nullable Moving tile(Work work, Layer layer, int atlasWidth, int atlasHeight, int drop, int levels) {
		SpriteContents contents = work.sprite.contents();
		boolean normals = layer == Layer.NORMAL;
		try {
			List<Pixels> frames = frames(SpriteMaps.read(work.file), contents, normals);
			List<Pixels> bumps = work.bumps == null ? List.of() : frames(SpriteMaps.read(work.bumps), contents, true);
			int[] order = contents.isAnimated() && frames.size() > 1 ? order(work.texture, frames.size()) : new int[1];
			int x = Math.round(work.sprite.getU0() * atlasWidth);
			int y = Math.round(work.sprite.getV0() * atlasHeight);
			int pad = x - work.sprite.getX();
			List<Tile> tiles = new ArrayList<>();
			for (int i = 0; i < (order.length > 1 ? frames.size() : 1); i++) {
				List<Pixels> chain = new ArrayList<>();
				Pixels level = frames.get(i);
				Pixels bump = bumps.isEmpty() ? null : bumps.get(i % bumps.size());
				for (int l = 0; l < levels; l++) {
					if (l > 0) {
						level = SpriteMaps.halve(level, normals, bump);
						bump = bump == null ? null : SpriteMaps.halve(bump, true, null);
					}
					if (l >= drop) {
						chain.add(level.padded(pad >> l));
					}
				}
				tiles.add(new Tile(x - pad >> drop, y - pad >> drop, chain));
			}
			return new Moving(contents, order, tiles);
		} catch (IOException | RuntimeException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Skipping the {} map of {}: {}", layer.id, contents.name(), e.getMessage());
			return null;
		}
	}

	/** The frames of a map in the size of its sprite. It has as many as the texture, laid out the same way, or one, or a strip of them. */
	private static List<Pixels> frames(Pixels map, SpriteContents contents, boolean normals) {
		int w = contents.width();
		int h = contents.height();
		var sheet = ((SpriteContentsAccessor) contents).lumaris$originalImage();
		int columns = 1;
		int rows = 1;
		if ((long) map.width() * h != (long) map.height() * w) {
			boolean same = (long) map.width() * sheet.getHeight() == (long) map.height() * sheet.getWidth();
			columns = same ? sheet.getWidth() / w : 1;
			rows = same ? sheet.getHeight() / h : Math.round((float) map.height() * w / ((float) map.width() * h));
			if (rows < 1 || map.width() % columns != 0 || map.height() % rows != 0) {
				throw new IllegalArgumentException(map.width() + "x" + map.height() + " does not go with a texture of " + w + "x" + h);
			}
		}
		int frameWidth = map.width() / columns;
		int frameHeight = map.height() / rows;
		int across = columns;
		return IntStream.range(0, columns * rows)
			.mapToObj(i -> SpriteMaps.fit(map.cut(i % across * frameWidth, i / across * frameHeight, frameWidth, frameHeight), w, h, normals)).toList();
	}

	/** Which frame of a map goes with each step of the texture's animation, as the game makes its list of them. */
	private static int[] order(@Nullable Resource texture, int count) throws IOException {
		Optional<AnimationMetadataSection> animation = texture == null ? Optional.empty() : texture.metadata().getSection(AnimationMetadataSection.TYPE);
		Optional<List<AnimationFrame>> listed = animation.flatMap(AnimationMetadataSection::frames);
		return listed.map(frames -> frames.stream().mapToInt(frame -> Math.floorMod(frame.index(), count)).toArray()).orElseGet(() -> IntStream.range(0, count).toArray());
	}

	/**
	 * At the start of a frame, when the GPU is done with the images: fills those whose files have been read, and shows the frame of the
	 * animated ones that the texture is at.
	 */
	static void update(VulkanDevice device, VkCommandBuffer cmd) {
		boolean wrote = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (Sheet map : MAPS.values()) {
				if (map != null && map.reading != null && map.reading.isDone()) {
					Texels texels = map.reading.join();
					map.reading = null;
					if (map.image == null) {
						map.image = image(map.layer, texels.width, texels.height, texels.levels);
					}
					clearFresh(cmd, stack);
					fill(device, cmd, map, texels);
					wrote = true;
				}
			}
			wrote |= clearFresh(cmd, stack);
			for (Sheet map : MAPS.values()) {
				if (map != null) {
					for (Player player : map.players) {
						int step = ((AnimationStateAccessor) ((Animated) player.tile.texture).lumaris$animation()).lumaris$step();
						int frame = player.tile.order[step % player.tile.order.length];
						if (frame != player.shown) {
							player.shown = frame;
							copy(cmd, map.image, map.frames.handle(), List.of(player.tile.frames.get(frame)), new long[] {player.offsets[frame]});
							wrote = true;
						}
					}
				}
			}
			if (wrote) {
				vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT), null, null);
			}
		}
	}

	/** Implemented by the sprites of the game. */
	public interface Animated {
		/** How far the animation is, null for a sprite that stands still. */
		SpriteContents.@Nullable AnimationState lumaris$animation();
	}

	private static boolean clearFresh(VkCommandBuffer cmd, MemoryStack outer) {
		if (FRESH.isEmpty()) {
			return false;
		}
		for (Sheet map : FRESH) {
			try (MemoryStack stack = outer.push()) {
				VkImageMemoryBarrier.Buffer toGeneral = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
					.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(map.image.image);
				VkImageSubresourceRange range = toGeneral.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(1);
				vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toGeneral);
				VkClearColorValue color = VkClearColorValue.calloc(stack);
				for (int i = 0; i < 4; i++) {
					color.float32(i, (map.layer.neutral >>> 8 * i & 255) / 255.0F);
				}
				vkCmdClearColorImage(cmd, map.image.image, VK_IMAGE_LAYOUT_GENERAL, color, range);
			}
		}
		FRESH.clear();
		try (MemoryStack stack = outer.push()) {
			vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
				.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT), null, null);
		}
		return true;
	}

	private static void fill(VulkanDevice device, VkCommandBuffer cmd, Sheet map, Texels texels) {
		if (!texels.still.isEmpty()) {
			long[] offsets = new long[texels.still.size()];
			PackBuffer staging = buffer(device, texels.still, offsets);
			copy(cmd, map.image, staging.handle(), texels.still, offsets);
			staging.destroyLater();
		}
		if (!texels.moving.isEmpty()) {
			List<Tile> all = texels.moving.stream().flatMap(tile -> tile.frames.stream()).toList();
			long[] offsets = new long[all.size()];
			map.frames = buffer(device, all, offsets);
			int first = 0;
			for (Moving tile : texels.moving) {
				map.players.add(new Player(new Moving(tile.texture, tile.order, tile.frames.stream().map(MaterialMaps::outline).toList()),
					Arrays.copyOfRange(offsets, first, first + tile.frames.size())));
				first += tile.frames.size();
			}
		}
	}

	/** Without the texels: they are in the buffer. */
	private static Tile outline(Tile tile) {
		return new Tile(tile.x, tile.y, tile.levels.stream().map(level -> new Pixels(new int[0], level.width(), level.height())).toList());
	}

	/** A buffer with the tiles one after the other, each with its levels one after the other. */
	private static PackBuffer buffer(VulkanDevice device, List<Tile> tiles, long[] offsets) {
		long size = 0;
		for (int i = 0; i < offsets.length; i++) {
			offsets[i] = size;
			for (Pixels level : tiles.get(i).levels) {
				size += 4L * level.data().length;
			}
		}
		PackBuffer out = PackBuffer.host(device, size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
		long at = out.mapped();
		for (Tile tile : tiles) {
			for (Pixels level : tile.levels) {
				MemoryUtil.memIntBuffer(at, level.data().length).put(level.data());
				at += 4L * level.data().length;
			}
		}
		out.flush(0, size);
		return out;
	}

	private static void copy(VkCommandBuffer cmd, GpuImage image, long buffer, List<Tile> tiles, long[] offsets) {
		int count = tiles.stream().mapToInt(tile -> tile.levels.size()).sum();
		VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(count);
		try {
			int i = 0;
			for (int t = 0; t < offsets.length; t++) {
				Tile tile = tiles.get(t);
				long at = offsets[t];
				for (int l = 0; l < tile.levels.size(); l++) {
					Pixels level = tile.levels.get(l);
					VkBufferImageCopy region = regions.get(i++).bufferOffset(at);
					region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(l).layerCount(1);
					region.imageOffset().set(tile.x >> l, tile.y >> l, 0);
					region.imageExtent().set(level.width(), level.height(), 1);
					at += 4L * level.width() * level.height();
				}
			}
			vkCmdCopyBufferToImage(cmd, buffer, image.image, VK_IMAGE_LAYOUT_GENERAL, regions);
		} finally {
			regions.free();
		}
	}

	/** No pack reads maps any more, or the resource packs are others. */
	public static void free() {
		VulkanDevice device = VkBridge.device();
		if (device != null) {
			free(destroy -> VkBridge.encoder(device).queueForDestroy(destroy::run));
		}
	}

	/** The game ends, and the GPU is done with everything. */
	public static void close() {
		free(Runnable::run);
	}

	private static void free(Consumer<Runnable> when) {
		VulkanDevice device = VkBridge.device();
		List<Sheet> all = new ArrayList<>(MAPS.values());
		all.addAll(NEUTRAL.values());
		for (Sheet map : all) {
			if (map == null || device == null) {
				continue;
			}
			if (map.image != null) {
				GpuImage image = map.image;
				when.accept(() -> image.destroy(device));
			}
			if (map.frames != null) {
				when.accept(map.frames::destroy);
			}
		}
		MAPS.clear();
		NEUTRAL.clear();
		FRESH.clear();
		NAMES.clear();
	}
}
