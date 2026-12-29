package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.TextureFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Texels of a file without a header. OpenGL turns what is in the file ({@code RGB HALF_FLOAT}) into what the texture holds
 * ({@code RGB16F}); here that happens once, when the pack loads.
 *
 * @param format what the runtime gets
 * @param channels in the file
 * @param type of one channel in the file
 */
record RawTexture(TextureFormat format, int channels, String type) {
	static RawTexture of(String internal, String layout, String type) {
		int channels = switch (layout.toUpperCase(Locale.ROOT)) {
			case "RED", "RED_INTEGER", "R" -> 1;
			case "RG", "RG_INTEGER" -> 2;
			case "RGB", "RGB_INTEGER", "BGR" -> 3;
			case "RGBA", "RGBA_INTEGER", "BGRA" -> 4;
			default -> throw new IllegalArgumentException("there is no pixel format '" + layout + "'");
		};
		return new RawTexture(Directives.texture(internal), channels, type.toUpperCase(Locale.ROOT));
	}

	private int bytes() {
		return switch (this.type) {
			case "UNSIGNED_BYTE", "BYTE" -> 1;
			case "UNSIGNED_SHORT", "SHORT", "HALF_FLOAT" -> 2;
			case "UNSIGNED_INT", "INT", "FLOAT" -> 4;
			default -> throw new IllegalArgumentException("there is no pixel type '" + this.type + "'");
		};
	}

	byte[] convert(byte[] file) {
		int from = bytes();
		int texels = file.length / (from * this.channels);
		int components = this.format.components();
		int to = this.format.texelBytes() / components;
		boolean packed = this.format == TextureFormat.R11G11B10F || this.format == TextureFormat.RGB10A2;
		if (packed) {
			throw new IllegalArgumentException("a texture from a file cannot be " + this.format.id());
		}
		ByteBuffer in = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
		ByteBuffer out = ByteBuffer.allocate(texels * this.format.texelBytes()).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < texels; i++) {
			for (int c = 0; c < components; c++) {
				double value = c < this.channels ? read(in, (i * this.channels + c) * from) : c == 3 ? 1.0 : 0.0;
				write(out, value, to);
			}
		}
		return out.array();
	}

	/** Whole numbers come as shares of the largest one, unless the texture holds whole numbers. */
	private double read(ByteBuffer in, int at) {
		boolean whole = this.format.integer();
		return switch (this.type) {
			case "UNSIGNED_BYTE" -> (in.get(at) & 0xFF) / (whole ? 1.0 : 255.0);
			case "BYTE" -> in.get(at) / (whole ? 1.0 : 127.0);
			case "UNSIGNED_SHORT" -> (in.getShort(at) & 0xFFFF) / (whole ? 1.0 : 65535.0);
			case "SHORT" -> in.getShort(at) / (whole ? 1.0 : 32767.0);
			case "HALF_FLOAT" -> Float.float16ToFloat(in.getShort(at));
			case "FLOAT" -> in.getFloat(at);
			case "UNSIGNED_INT" -> Integer.toUnsignedLong(in.getInt(at)) / (whole ? 1.0 : 4294967295.0);
			default -> in.getInt(at) / (whole ? 1.0 : 2147483647.0);
		};
	}

	private void write(ByteBuffer out, double value, int bytes) {
		boolean normalized = switch (this.format) {
			case RGBA8, RG8, R8, RGBA16, RG16, R16 -> true;
			default -> false;
		};
		if (this.format.integer() || normalized) {
			long number = normalized ? Math.round(Math.clamp(value, 0.0, 1.0) * (bytes == 1 ? 255.0 : 65535.0)) : (long) value;
			switch (bytes) {
				case 1 -> out.put((byte) number);
				case 2 -> out.putShort((short) number);
				default -> out.putInt((int) number);
			}
		} else if (bytes == 2) {
			out.putShort(Float.floatToFloat16((float) value));
		} else {
			out.putFloat((float) value);
		}
	}
}
