package io.github.sn4rmy.lumaris.vk;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.pack.PackError;
import java.io.IOException;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.data.AtlasIds;
import net.minecraft.util.PngInfo;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Static material layers share Minecraft's block atlas layout, including the padding around each sprite. */
final class MaterialAtlas {
	private static final int MAX_BYTES = 256 << 20;
	private static final int MAX_SPRITE_BYTES = 16 << 20;

	private MaterialAtlas() {}

	static @Nullable TextureAtlasSprite marker() {
		TextureAtlas atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
		try {
			atlas.getTexture();
			return atlas.missingSprite();
		} catch (IllegalStateException e) {
			// On startup CLIENT_STARTED can precede the first atlas upload.
			return null;
		}
	}

	static TextureFiles.Texels read(String layer) throws PackError {
		boolean normals = layer.equals("normal");
		if (marker() == null) {
			return new TextureFiles.Texels(neutral(1, normals), 1, 1, 1);
		}
		TextureAtlas atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
		var texture = atlas.getTexture().texture();
		int width = texture.getWidth(0);
		int height = texture.getHeight(0);
		String suffix = normals ? "_n.png" : "_s.png";
		var files = Minecraft.getInstance().getResourceManager().listResources("textures/block", id -> id.getPath().endsWith(suffix));
		ByteBuffer pixels = null;
		try {
			for (var entry : files.entrySet()) {
				var id = entry.getKey();
				String path = id.getPath();
				var base = id.withPath(path.substring("textures/".length(), path.length() - suffix.length()));
				TextureAtlasSprite sprite = atlas.getSprite(base);
				if (!sprite.contents().name().equals(base)) {
					continue;
				}
				try (var input = entry.getValue().open()) {
					byte[] bytes = input.readNBytes(MAX_SPRITE_BYTES + 1);
					PngInfo info = PngInfo.fromBytes(bytes);
					int w = sprite.contents().width();
					int h = sprite.contents().height();
					if (bytes.length > MAX_SPRITE_BYTES || info.width() != w || info.height() < h || info.height() % h != 0
						|| (long) w * info.height() > MAX_SPRITE_BYTES / 4) {
						LumarisClient.LOGGER.warn("[Lumaris] Skipping oversized or mismatched material map {}", id);
						continue;
					}
					if ((long) width * height > MAX_BYTES / 4) {
						throw new PackError("pack.json", "the " + layer + " block atlas exceeds 256 MiB");
					}
					try (NativeImage image = NativeImage.read(bytes)) {
						if (image.getWidth() != w || image.getHeight() < h) {
							continue;
						}
						if (pixels == null) {
							pixels = neutral(width * height, normals);
						}
						copy(pixels, width, height, sprite, image.getPixelBytes());
					}
				} catch (IOException | IllegalArgumentException e) {
					LumarisClient.LOGGER.warn("[Lumaris] Cannot read material map {}: {}", id, e.getMessage());
				}
			}
			if (pixels == null) {
				return new TextureFiles.Texels(neutral(1, normals), 1, 1, 1);
			}
			var result = new TextureFiles.Texels(pixels, width, height, 1);
			pixels = null;
			return result;
		} finally {
			MemoryUtil.memFree(pixels);
		}
	}

	private static ByteBuffer neutral(int count, boolean normals) {
		ByteBuffer buffer = MemoryUtil.memCalloc(count * 4);
		if (normals) {
			for (int i = 0; i < count; i++) {
				buffer.putInt(i * 4, 0xffff8080);
			}
		}
		return buffer;
	}

	private static void copy(ByteBuffer dest, int width, int height, TextureAtlasSprite sprite, ByteBuffer src) {
		int x = Math.round(sprite.getU0() * width);
		int y = Math.round(sprite.getV0() * height);
		int pad = x - sprite.getX();
		int w = sprite.contents().width();
		int h = sprite.contents().height();
		// Only the first frame of a vertical strip. Extrude edge texels for linear filtering.
		for (int row = -pad; row < h + pad; row++) {
			int start = Math.clamp(row, 0, h - 1) * w;
			for (int col = -pad; col < w + pad; col++) {
				int source = start + Math.clamp(col, 0, w - 1);
				dest.putInt(((y + row) * width + x + col) * 4, src.getInt(source * 4));
			}
		}
	}
}
