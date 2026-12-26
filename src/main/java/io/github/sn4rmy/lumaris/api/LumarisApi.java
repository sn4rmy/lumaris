package io.github.sn4rmy.lumaris.api;

import io.github.sn4rmy.lumaris.LumarisRenderer;

/** What other client mods can ask Lumaris. See docs/MOD_API.md. */
public final class LumarisApi {
	private LumarisApi() {
	}

	/** Whether a shader pack is on: chosen, loaded without an error and drawing. The player can change it at any time, so ask whenever it matters. */
	public static boolean packActive() {
		return LumarisRenderer.activePack() != null;
	}
}
