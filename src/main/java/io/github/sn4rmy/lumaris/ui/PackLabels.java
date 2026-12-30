package io.github.sn4rmy.lumaris.ui;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.compat.legacy.OldPacks;
import io.github.sn4rmy.lumaris.pack.Json;
import io.github.sn4rmy.lumaris.pack.LoadedPack;
import io.github.sn4rmy.lumaris.pack.PackCatalog;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;

/** The texts of a pack in the language of the game, by the keys of docs/FORMAT.md §5.2. */
public final class PackLabels {
	private PackLabels() {
	}

	/** English first, so that it stands in for what the player's language lacks. */
	static Map<String, String> read(String packId) {
		Map<String, String> labels = new HashMap<>();
		try {
			PackSource source = PackSource.open(PackCatalog.find(packId));
			String language = Minecraft.getInstance().getLanguageManager().getSelected();
			if (LoadedPack.isOld(source)) {
				return OldPacks.labels(source, List.of(language, "en_us"));
			}
			read(source, "en_us", labels);
			if (!language.equals("en_us")) {
				read(source, language, labels);
			}
		} catch (PackError e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot read translations for {}: {}", packId, e.getMessage());
		}
		return labels;
	}

	private static void read(PackSource source, String language, Map<String, String> labels) {
		String file = "lang/" + language + ".json";
		if (!source.exists(file)) {
			return;
		}
		try {
			if (Json.parse(file, source.read(file)) instanceof Json.Obj obj) {
				obj.fields().forEach((key, value) -> {
					if (value instanceof Json.Str text && !text.value().isBlank()) {
						labels.put(key, text.value());
					}
				});
			}
		} catch (PackError e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot read {} in {}: {}", file, source.id(), e.getMessage());
		}
	}

	public static String name(PackDefinition pack) {
		// an old pack has no other name, and reading its texts takes a while
		return pack.foreign() != null ? pack.name() : name(pack, read(pack.id()));
	}

	static String name(PackDefinition pack, Map<String, String> labels) {
		return labels.getOrDefault("pack.name", pack.name());
	}
}
