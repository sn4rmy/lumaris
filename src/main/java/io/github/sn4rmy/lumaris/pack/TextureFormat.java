package io.github.sn4rmy.lumaris.pack;

import java.util.List;
import org.jspecify.annotations.Nullable;

import static org.lwjgl.vulkan.VK10.*;

/** Resource formats of the pack format (see docs/FORMAT.md §3). */
public enum TextureFormat {
	RGBA8("rgba8", "rgba8", VK_FORMAT_R8G8B8A8_UNORM, 4, Numbers.FLOAT, 4, 4),
	RGBA16F("rgba16f", "rgba16f", VK_FORMAT_R16G16B16A16_SFLOAT, 2, Numbers.FLOAT, 4, 8),
	RGBA32F("rgba32f", "rgba32f", VK_FORMAT_R32G32B32A32_SFLOAT, 1, Numbers.FLOAT, 4, 16),
	R32F("r32f", "r32f", VK_FORMAT_R32_SFLOAT, 3, Numbers.FLOAT, 1, 4),
	RG32F("rg32f", "rg32f", VK_FORMAT_R32G32_SFLOAT, 6, Numbers.FLOAT, 2, 8),
	R16F("r16f", "r16f", VK_FORMAT_R16_SFLOAT, 9, Numbers.FLOAT, 1, 2),
	RG16F("rg16f", "rg16f", VK_FORMAT_R16G16_SFLOAT, 7, Numbers.FLOAT, 2, 4),
	R11G11B10F("r11g11b10f", "r11f_g11f_b10f", VK_FORMAT_B10G11R11_UFLOAT_PACK32, 8, Numbers.FLOAT, 3, 4),
	R8("r8", "r8", VK_FORMAT_R8_UNORM, 15, Numbers.FLOAT, 1, 1),
	RG8("rg8", "rg8", VK_FORMAT_R8G8_UNORM, 13, Numbers.FLOAT, 2, 2),
	RGB10A2("rgb10a2", "rgb10_a2", VK_FORMAT_A2B10G10R10_UNORM_PACK32, 11, Numbers.FLOAT, 4, 4),
	R16("r16", "r16", VK_FORMAT_R16_UNORM, 14, Numbers.FLOAT, 1, 2),
	RG16("rg16", "rg16", VK_FORMAT_R16G16_UNORM, 12, Numbers.FLOAT, 2, 4),
	RGBA16("rgba16", "rgba16", VK_FORMAT_R16G16B16A16_UNORM, 10, Numbers.FLOAT, 4, 8),
	R8UI("r8ui", "r8ui", VK_FORMAT_R8_UINT, 39, Numbers.UINT, 1, 1),
	R16UI("r16ui", "r16ui", VK_FORMAT_R16_UINT, 38, Numbers.UINT, 1, 2),
	R32UI("r32ui", "r32ui", VK_FORMAT_R32_UINT, 33, Numbers.UINT, 1, 4),
	RG32UI("rg32ui", "rg32ui", VK_FORMAT_R32G32_UINT, 35, Numbers.UINT, 2, 8),
	RGBA8UI("rgba8ui", "rgba8ui", VK_FORMAT_R8G8B8A8_UINT, 32, Numbers.UINT, 4, 4),
	RGBA16UI("rgba16ui", "rgba16ui", VK_FORMAT_R16G16B16A16_UINT, 31, Numbers.UINT, 4, 8),
	RGBA32UI("rgba32ui", "rgba32ui", VK_FORMAT_R32G32B32A32_UINT, 30, Numbers.UINT, 4, 16),
	R32I("r32i", "r32i", VK_FORMAT_R32_SINT, 24, Numbers.INT, 1, 4),
	RGBA32I("rgba32i", "rgba32i", VK_FORMAT_R32G32B32A32_SINT, 21, Numbers.INT, 4, 16);

	/** What a shader reads from and writes to the format: floats (float and normalized formats), unsigned or signed integers. */
	public enum Numbers {
		FLOAT(""), UINT("u"), INT("i");

		/** The GLSL type prefix: {@code usampler2D}, {@code iimage3D}... */
		public final String prefix;

		Numbers(String prefix) {
			this.prefix = prefix;
		}
	}

	private final String id;
	private final String glsl;
	private final int vkFormat;
	private final int spirvFormat;
	private final Numbers numbers;
	private final int components;
	private final int texelBytes;

	TextureFormat(String id, String glsl, int vkFormat, int spirvFormat, Numbers numbers, int components, int texelBytes) {
		this.id = id;
		this.glsl = glsl;
		this.vkFormat = vkFormat;
		this.spirvFormat = spirvFormat;
		this.numbers = numbers;
		this.components = components;
		this.texelBytes = texelBytes;
	}

	public String id() {
		return this.id;
	}

	/** The GLSL format qualifier of storage images: {@code layout(<glsl>)}. */
	public String glsl() {
		return this.glsl;
	}

	public int vkFormat() {
		return this.vkFormat;
	}

	/** The SPIR-V image format a shader gets from {@code layout(<glsl>)}. */
	public int spirvFormat() {
		return this.spirvFormat;
	}

	public Numbers numbers() {
		return this.numbers;
	}

	public boolean integer() {
		return this.numbers != Numbers.FLOAT;
	}

	/** The smallest value a channel of an integer format holds. */
	public long minInteger() {
		return this.numbers == Numbers.INT ? -maxInteger() - 1 : 0;
	}

	/** The largest value a channel of an integer format holds. All channels have the same size. */
	public long maxInteger() {
		int bits = this.texelBytes * 8 / this.components;
		return (1L << (this.numbers == Numbers.INT ? bits - 1 : bits)) - 1;
	}

	public int components() {
		return this.components;
	}

	public int texelBytes() {
		return this.texelBytes;
	}

	/**
	 * Formats with the same numbers and at least the same channels and precision, tried in order when the GPU cannot use this one for what
	 * the pack does with it. The last ones of each chain are formats every Vulkan GPU supports for sampling, rendering and storage.
	 */
	public List<TextureFormat> substitutes() {
		return switch (this) {
			case R8, RG8 -> List.of(RGBA8);
			case R16, RG16 -> List.of(RGBA16, RGBA32F);
			case RGBA16 -> List.of(RGBA32F);
			case R16F -> List.of(R32F, RGBA16F);
			case RG16F, R11G11B10F, RGB10A2 -> List.of(RGBA16F);
			// 32-bit floats may lack blending; half floats always have it
			case R32F, RG32F -> List.of(RGBA32F, RGBA16F);
			case RGBA32F -> List.of(RGBA16F);
			case R8UI, R16UI -> List.of(R32UI);
			case RGBA8UI -> List.of(RGBA16UI, RGBA32UI);
			case RGBA16UI, RG32UI -> List.of(RGBA32UI);
			default -> List.of();
		};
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
