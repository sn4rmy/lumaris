package io.github.sn4rmy.refract.pack;

import org.jspecify.annotations.Nullable;

import static org.lwjgl.vulkan.VK10.*;

/** Resource formats of the pack format (see docs/FORMAT.md §3). */
public enum TextureFormat {
	RGBA8("rgba8", VK_FORMAT_R8G8B8A8_UNORM, true),
	RGBA16F("rgba16f", VK_FORMAT_R16G16B16A16_SFLOAT, true),
	RGBA32F("rgba32f", VK_FORMAT_R32G32B32A32_SFLOAT, true),
	R32F("r32f", VK_FORMAT_R32_SFLOAT, true),
	RG32F("rg32f", VK_FORMAT_R32G32_SFLOAT, true),
	R16F("r16f", VK_FORMAT_R16_SFLOAT, false),
	RG16F("rg16f", VK_FORMAT_R16G16_SFLOAT, false),
	R11G11B10F("r11g11b10f", VK_FORMAT_B10G11R11_UFLOAT_PACK32, false);

	private final String id;
	private final int vkFormat;
	private final boolean storage;

	TextureFormat(String id, int vkFormat, boolean storage) {
		this.id = id;
		this.vkFormat = vkFormat;
		this.storage = storage;
	}

	public String id() {
		return this.id;
	}

	public int vkFormat() {
		return this.vkFormat;
	}

	/** The SPIR-V image format a shader gets from {@code layout(<id>)}. */
	public int spirvFormat() {
		return switch (this) {
			case RGBA32F -> 1;
			case RGBA16F -> 2;
			case R32F -> 3;
			case RGBA8 -> 4;
			case RG32F -> 6;
			case RG16F -> 7;
			case R11G11B10F -> 8;
			case R16F -> 9;
		};
	}

	/** Whether compute passes may write it (no shaderStorageImageExtendedFormats on the game's device). */
	public boolean storage() {
		return this.storage;
	}

	public static @Nullable TextureFormat byId(String id) {
		for (TextureFormat format : values()) {
			if (format.id.equals(id)) {
				return format;
			}
		}
		return null;
	}

	public static String allIds() {
		StringBuilder sb = new StringBuilder();
		for (TextureFormat format : values()) {
			if (!sb.isEmpty()) {
				sb.append(", ");
			}
			sb.append(format.id);
		}
		return sb.toString();
	}
}
