package io.github.sn4rmy.lumaris;

import org.jspecify.annotations.Nullable;

/** The player's choice of how much smaller than the window the world is drawn, for packs with an upscale pass (docs/FORMAT.md §4.18). */
public enum Upscaling {
	OFF("off", 1.0F),
	QUALITY("quality", 1.5F),
	BALANCED("balanced", 1.7F),
	PERFORMANCE("performance", 2.0F),
	ULTRA_PERFORMANCE("ultra_performance", 3.0F);

	/** The name in config/lumaris.json and in the translation keys. */
	public final String id;
	private final float ratio;

	Upscaling(String id, float ratio) {
		this.id = id;
		this.ratio = ratio;
	}

	/** Width or height of the world's image for a window side of {@code size} pixels. */
	public int renderSize(int size) {
		return Math.max(1, (int) (size / this.ratio));
	}

	public static @Nullable Upscaling byId(String id) {
		for (Upscaling mode : values()) {
			if (mode.id.equals(id)) {
				return mode;
			}
		}
		return null;
	}
}
