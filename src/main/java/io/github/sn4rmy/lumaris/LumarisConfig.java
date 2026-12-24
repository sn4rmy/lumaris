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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/** config/lumaris.json: the selected pack, per-pack option overrides and the upscaling. Render thread only. */
public final class LumarisConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

	private @Nullable String pack;
	private final JsonObject options;
	private Upscaling upscaling = Upscaling.OFF;
	private Upscaler upscaler = Upscaler.FSR;
	/** The file on disk could not be read, and this config is empty because of it: {@link #save} puts the file aside first. */
	private boolean unreadable;

	private LumarisConfig(@Nullable String pack, JsonObject options) {
		this.pack = pack;
		this.options = options;
	}

	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("lumaris.json");
	}

	/**
	 * Loads the config, writing a default one (no pack) if there is none. Invalid files fall back to "no pack" and stay as they are until
	 * the next {@link #save}.
	 */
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
			LumarisConfig config = new LumarisConfig(pack == null || pack.isBlank() ? null : pack, options);
			if (obj.has("upscaling")) {
				Upscaling mode = obj.get("upscaling").isJsonPrimitive() ? Upscaling.byId(obj.get("upscaling").getAsString()) : null;
				if (mode == null) {
					LumarisClient.LOGGER.warn("[Lumaris] Ignoring invalid value {} for 'upscaling' in {}", obj.get("upscaling"), path);
				} else {
					config.upscaling = mode;
				}
			}
			if (obj.has("upscaler")) {
				Upscaler upscaler = obj.get("upscaler").isJsonPrimitive() ? Upscaler.byId(obj.get("upscaler").getAsString()) : null;
				if (upscaler == null) {
					LumarisClient.LOGGER.warn("[Lumaris] Ignoring invalid value {} for 'upscaler' in {}", obj.get("upscaler"), path);
				} else {
					config.upscaler = upscaler;
				}
			}
			return config;
		} catch (Exception e) {
			LumarisClient.LOGGER.error("[Lumaris] Cannot read {}: {}. Using no pack.", path, e.getMessage());
			LumarisConfig config = new LumarisConfig(null, new JsonObject());
			config.unreadable = true;
			return config;
		}
	}

	/** What the running-pack marker says. {@code again}: the session before that one ended the same way, with the same pack. */
	public record Running(String pack, boolean again) {}

	private static final String AGAIN = "again";

	/**
	 * config/lumaris.running: the pack that is loading or drawing a world, so a crash in that time can be traced to it. The first line is
	 * its id, the second {@link #AGAIN} or missing.
	 */
	private static Path runningPath() {
		return FabricLoader.getInstance().getConfigDir().resolve("lumaris.running");
	}

	/** The pack that was loading or drawing a world when the game last stopped without cleaning up, or null. */
	public static @Nullable Running readRunning() {
		try {
			Path path = runningPath();
			List<String> lines = Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8).strip().lines().toList() : List.of();
			return lines.isEmpty() ? null : new Running(lines.getFirst().strip(), lines.size() > 1 && lines.get(1).strip().equals(AGAIN));
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot read {}: {}", runningPath(), e.getMessage());
			return null;
		}
	}

	/** Writes (or with null removes) the running-pack marker. */
	public static void writeRunning(@Nullable Running running) {
		try {
			if (running == null) {
				Files.deleteIfExists(runningPath());
			} else {
				Files.createDirectories(runningPath().getParent());
				Files.writeString(runningPath(), running.pack() + (running.again() ? "\n" + AGAIN : ""), StandardCharsets.UTF_8);
			}
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot write {}: {}", runningPath(), e.getMessage());
		}
	}

	/** A file that could not be read is kept as {@code lumaris.json.bad}: it may hold the settings of every pack behind one typo. */
	public void save() {
		JsonObject root = new JsonObject();
		if (this.pack == null) {
			root.add("pack", null);
		} else {
			root.addProperty("pack", this.pack);
		}
		root.addProperty("upscaling", this.upscaling.id);
		root.addProperty("upscaler", this.upscaler.id);
		root.add("options", this.options);
		try {
			Path path = path();
			Files.createDirectories(path.getParent());
			if (this.unreadable) {
				Path bad = path.resolveSibling(path.getFileName() + ".bad");
				Files.move(path, bad, StandardCopyOption.REPLACE_EXISTING);
				this.unreadable = false;
				LumarisClient.LOGGER.warn("[Lumaris] Kept the config that could not be read as {}", bad);
			}
			// written next to it and renamed, so a crash in between cannot leave half a file
			Path written = path.resolveSibling(path.getFileName() + ".tmp");
			Files.writeString(written, GSON.toJson(root), StandardCharsets.UTF_8);
			try {
				Files.move(written, path, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException e) {
				// Windows does not rename over a file another program has open, but may still let us write to it
				Files.writeString(path, GSON.toJson(root), StandardCharsets.UTF_8);
				Files.deleteIfExists(written);
			}
		} catch (IOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot write {}: {}", path(), e.getMessage());
		}
	}

	public @Nullable String pack() {
		return this.pack;
	}

	public void setPack(@Nullable String pack) {
		this.pack = pack;
	}

	public Upscaling upscaling() {
		return this.upscaling;
	}

	public void setUpscaling(Upscaling upscaling) {
		this.upscaling = upscaling;
	}

	public Upscaler upscaler() {
		return this.upscaler;
	}

	public void setUpscaler(Upscaler upscaler) {
		this.upscaler = upscaler;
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
					LumarisClient.LOGGER.warn("[Lumaris] Ignoring invalid value {} for option '{}' of pack '{}'", override, option.id(), packId);
				}
			}
			values.add(value);
		}
		return values;
	}

	private static @Nullable Object parse(Option option, JsonPrimitive p) {
		return switch (option.type()) {
			case BOOL -> p.isBoolean() ? p.getAsBoolean() : null;
			case INT -> p.isNumber() ? (int) Math.round(option.fit(p.getAsDouble())) : null;
			case FLOAT -> p.isNumber() ? (float) option.fit(p.getAsDouble()) : null;
			case ENUM -> {
				if (!p.isString()) {
					yield null;
				}
				int index = option.values().indexOf(p.getAsString());
				yield index < 0 ? null : index;
			}
		};
	}
}
