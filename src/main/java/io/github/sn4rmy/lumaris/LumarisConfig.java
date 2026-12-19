package io.github.sn4rmy.lumaris;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/** config/lumaris.json: the selected pack and per-pack option overrides. Render thread only. */
public final class LumarisConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

	private @Nullable String pack;
	private final JsonObject options;

	private LumarisConfig(@Nullable String pack, JsonObject options) {
		this.pack = pack;
		this.options = options;
	}

	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("lumaris.json");
	}

	/** Loads the config, writing a default one (no pack) if there is none. Invalid files fall back to "no pack". */
	public static LumarisConfig load() {
		Path path = path();
		if (!Files.exists(path)) {
			LumarisConfig config = new LumarisConfig(null, new JsonObject());
			config.save();
			return config;
		}
		try {
			JsonElement root = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
			if (!root.isJsonObject()) {
				throw new IllegalStateException("root must be an object");
			}
			JsonObject obj = root.getAsJsonObject();
			String pack = obj.has("pack") && obj.get("pack").isJsonPrimitive() ? obj.get("pack").getAsString() : null;
			JsonObject options = obj.has("options") && obj.get("options").isJsonObject() ? obj.getAsJsonObject("options") : new JsonObject();
			return new LumarisConfig(pack == null || pack.isBlank() ? null : pack, options);
		} catch (Exception e) {
			LumarisClient.LOGGER.error("Cannot read {}: {}. Using no pack.", path, e.getMessage());
			return new LumarisConfig(null, new JsonObject());
		}
	}

	/** config/lumaris.running: the id of the pack that is loading or drawing a world, so a crash in that time can be traced to it. */
	private static Path runningPath() {
		return FabricLoader.getInstance().getConfigDir().resolve("lumaris.running");
	}

	/** The pack that was loading or drawing a world when the game last stopped without cleaning up, or null. */
	public static @Nullable String readRunning() {
		try {
			Path path = runningPath();
			String id = Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8).strip() : "";
			return id.isEmpty() ? null : id;
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("Cannot read {}: {}", runningPath(), e.getMessage());
			return null;
		}
	}

	/** Writes (or with null removes) the running-pack marker. */
	public static void writeRunning(@Nullable String id) {
		try {
			if (id == null) {
				Files.deleteIfExists(runningPath());
			} else {
				Files.createDirectories(runningPath().getParent());
				Files.writeString(runningPath(), id, StandardCharsets.UTF_8);
			}
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("Cannot write {}: {}", runningPath(), e.getMessage());
		}
	}

	public void save() {
		JsonObject root = new JsonObject();
		if (this.pack == null) {
			root.add("pack", null);
		} else {
			root.addProperty("pack", this.pack);
		}
		root.add("options", this.options);
		try {
			Files.createDirectories(path().getParent());
			Files.writeString(path(), GSON.toJson(root), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("Cannot write {}: {}", path(), e.getMessage());
		}
	}

	public @Nullable String pack() {
		return this.pack;
	}

	public void setPack(@Nullable String pack) {
		this.pack = pack;
	}

	/**
	 * Stores an option value (Boolean, Integer, Float, or the value index for enums). A value equal to the default is removed, so the
	 * file only lists what the player changed.
	 */
	public void setOption(String packId, Option option, Object value) {
		JsonObject overrides = this.options.has(packId) && this.options.get(packId).isJsonObject() ? this.options.getAsJsonObject(packId) : new JsonObject();
		if (value.equals(option.defaultValue())) {
			overrides.remove(option.id());
		} else {
			switch (option.type()) {
				case BOOL -> overrides.addProperty(option.id(), (Boolean) value);
				case INT, FLOAT -> overrides.addProperty(option.id(), (Number) value);
				case ENUM -> overrides.addProperty(option.id(), option.values().get((Integer) value));
			}
		}
		if (overrides.isEmpty()) {
			this.options.remove(packId);
		} else {
			this.options.add(packId, overrides);
		}
	}

	public void resetOptions(String packId) {
		this.options.remove(packId);
	}

	/** Option values for a pack: config overrides (clamped, type-checked) or defaults. Same order as the pack's options. */
	public List<Object> optionValues(PackDefinition pack) {
		return optionValues(pack.id(), pack.options());
	}

	public List<Object> optionValues(String packId, List<Option> options) {
		JsonObject overrides = this.options.has(packId) && this.options.get(packId).isJsonObject()
			? this.options.getAsJsonObject(packId)
			: new JsonObject();
		List<Object> values = new ArrayList<>();
		for (Option option : options) {
			Object value = option.defaultValue();
			JsonElement override = overrides.get(option.id());
			if (override != null && override.isJsonPrimitive()) {
				Object parsed = parse(option, override.getAsJsonPrimitive());
				if (parsed != null) {
					value = parsed;
				} else {
					LumarisClient.LOGGER.warn("Ignoring invalid value {} for option '{}' of pack '{}'", override, option.id(), packId);
				}
			}
			values.add(value);
		}
		return values;
	}

	private static @Nullable Object parse(Option option, JsonPrimitive p) {
		return switch (option.type()) {
			case BOOL -> p.isBoolean() ? p.getAsBoolean() : null;
			case INT -> p.isNumber() ? (int) clamp(option, Math.round(p.getAsDouble())) : null;
			case FLOAT -> p.isNumber() ? (float) clamp(option, p.getAsDouble()) : null;
			case ENUM -> {
				if (!p.isString()) {
					yield null;
				}
				int index = option.values().indexOf(p.getAsString());
				yield index < 0 ? null : index;
			}
		};
	}

	private static double clamp(Option option, double v) {
		if (option.min() != null) {
			v = Math.max(option.min(), v);
		}
		if (option.max() != null) {
			v = Math.min(option.max(), v);
		}
		return v;
	}
}
