package io.github.sn4rmy.lumaris;

import org.jspecify.annotations.Nullable;

/** What the upscale pass enlarges the picture with, the player's choice (docs/FORMAT.md §4.18). */
public enum Upscaler {
	/** A plain stretch: hardly costs anything and runs on every GPU, the pack keeps its own anti-aliasing. */
	SIMPLE("simple", false),
	FSR("fsr", true);

	/** The name in config/lumaris.json and in the translation keys. */
	public final String id;
	/** It averages frames itself, in place of the pack's anti-aliasing. */
	public final boolean temporal;

	Upscaler(String id, boolean temporal) {
		this.id = id;
		this.temporal = temporal;
	}

	public static @Nullable Upscaler byId(String id) {
		for (Upscaler upscaler : values()) {
			if (upscaler.id.equals(id)) {
				return upscaler;
			}
		}
		return null;
	}
}
