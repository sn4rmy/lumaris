package io.github.sn4rmy.lumaris;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Profile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/** config/lumaris.json: the selected pack, the profile and the option overrides of every pack, and the upscaling. Render thread only. */
public final class LumarisConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

	private final Path file;
	private @Nullable String pack;
	/** By pack id: the profile the player chose, or null for none. Options it sets and {@link #options} leaves out come from it. */
	private final JsonObject profiles;
	private final JsonObject options;
	private Upscaling upscaling = Upscaling.OFF;
	private Upscaler upscaler = Upscaler.FSR;
	/** The file on disk could not be read, and this config is empty because of it: {@link #save} puts the file aside first. */
	private boolean unreadable;

	private LumarisConfig(Path file, @Nullable String pack, JsonObject profiles, JsonObject options) {
		this.file = file;
		this.pack = pack;
		this.profiles = profiles;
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
		return load(path());
	}

	static LumarisConfig load(Path path) {
		if (!Files.exists(path)) {
			LumarisConfig config = new LumarisConfig(path, null, new JsonObject(), new JsonObject());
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
			LumarisConfig config = new LumarisConfig(path, pack == null || pack.isBlank() ? null : pack, object(obj, "profiles"), object(obj, "options"));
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
			LumarisConfig config = new LumarisConfig(path, null, new JsonObject(), new JsonObject());
			config.unreadable = true;
			return config;
		}
	}

	/** The object {@code key} of {@code parent}, a new one if there is none. */
	private static JsonObject object(JsonObject parent, String key) {
		return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : new JsonObject();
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
		root.add("profiles", this.profiles);
		root.add("options", this.options);
		Path path = this.file;
		try {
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
			LumarisClient.LOGGER.warn("[Lumaris] Cannot write {}: {}", path, e.getMessage());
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
	 * Stores the option values of a pack (Boolean, Integer, Float, or the value index for enums) and the profile they start from. The file
	 * only lists what differs from the profile, or from the defaults without one: the rest follows the pack when an update changes it.
	 */
	public void setOptions(PackDefinition pack, @Nullable Profile profile, List<Object> values) {
		setOptions(pack.id(), pack.options(), !pack.profiles().isEmpty(), profile, values);
	}

	private void setOptions(String packId, List<Option> options, boolean profiles, @Nullable Profile profile, List<Object> values) {
		JsonObject overrides = object(this.options, packId);
		for (int i = 0; i < options.size(); i++) {
			Option option = options.get(i);
			Object value = values.get(i);
			if (value.equals(base(option, profile))) {
				overrides.remove(option.id());
				continue;
			}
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
		if (profile != null) {
			this.profiles.addProperty(packId, profile.id());
		} else if (profiles && !overrides.isEmpty()) {
			this.profiles.add(packId, JsonNull.INSTANCE);
		} else {
			this.profiles.remove(packId);
		}
	}

	/** The profile the player chose for the pack, also if they have changed some of its values since. */
	public @Nullable Profile profile(PackDefinition pack) {
		return profile(pack.id(), pack.options(), pack.profiles());
	}

	private @Nullable Profile profile(String packId, List<Option> options, List<Profile> profiles) {
		JsonElement chosen = this.profiles.get(packId);
		if (chosen == null) {
			return recognise(packId, options, profiles);
		}
		if (chosen.isJsonNull()) {
			return null;
		}
		for (Profile profile : profiles) {
			if (chosen.isJsonPrimitive() && profile.id().equals(chosen.getAsString())) {
				return profile;
			}
		}
		LumarisClient.LOGGER.warn("[Lumaris] Ignoring unknown profile {} of pack '{}'", chosen, packId);
		return null;
	}

	private static final String ALPHA_PACK = "amber-hour";
	/** What 0.1.0-alpha.1 wrote for the profiles of {@link #ALPHA_PACK}. It is released, so this stays as it is, whatever the profiles become. */
	private static final JsonObject ALPHA_PROFILES = JsonParser.parseString("""
		{
			"low": { "shafts": false, "local_light": false, "cloud_quality": "low", "cloud_cycle": 4, "water_reflections": "sky", "water_caustics": false,
				"shadow_resolution": 1024, "shadow_distance": 96, "shadow_cascades": 1, "bloom": false },
			"medium": { "lamp_shadows": false, "cloud_quality": "low", "water_reflections": "screen", "shadow_resolution": 1024, "shadow_distance": 160, "shadow_cascades": 3 },
			"ultra": { "lamp_shadow_step": 1, "cloud_quality": "high", "shadow_resolution": 4096, "shadow_distance": 384 }
		}
		""").getAsJsonObject();

	/**
	 * 0.1.0-alpha.1 did not write down the profile, only its values that are not the defaults. Without the profile everything an update adds
	 * would start as in the default one, also for a player who chose "Low". So the profile is the one most of whose values are in the file. It
	 * is written down in their place, and what the player changed stays.
	 */
	private @Nullable Profile recognise(String packId, List<Option> options, List<Profile> profiles) {
		if (!packId.equals(ALPHA_PACK)) {
			return null;
		}
		JsonObject overrides = object(this.options, packId);
		Profile best = null;
		double bestShare = 0.5;
		for (Profile profile : profiles) {
			JsonObject values = object(ALPHA_PROFILES, profile.id());
			long found = values.entrySet().stream().filter(value -> value.getValue().equals(overrides.get(value.getKey()))).count();
			if (found > values.size() * bestShare) {
				best = profile;
				bestShare = (double) found / values.size();
			}
		}
		if (best == null) {
			return null;
		}
		object(ALPHA_PROFILES, best.id()).entrySet().stream().filter(value -> value.getValue().equals(overrides.get(value.getKey()))).map(Map.Entry::getKey).toList()
			.forEach(overrides::remove);
		setOptions(packId, options, true, best, optionValues(packId, options, best));
		save();
		return best;
	}

	/** Option values for a pack: config overrides (clamped, type-checked), else those of the profile, else defaults. Same order as the pack's options. */
	public List<Object> optionValues(PackDefinition pack) {
		return optionValues(pack.id(), pack.options(), pack.profiles());
	}

	public List<Object> optionValues(String packId, List<Option> options, List<Profile> profiles) {
		return optionValues(packId, options, profile(packId, options, profiles));
	}

	private List<Object> optionValues(String packId, List<Option> options, @Nullable Profile profile) {
		JsonObject overrides = object(this.options, packId);
		List<Object> values = new ArrayList<>();
		for (Option option : options) {
			Object value = override(option, overrides);
			if (value == null && overrides.has(option.id())) {
				LumarisClient.LOGGER.warn("[Lumaris] Ignoring invalid value {} for option '{}' of pack '{}'", overrides.get(option.id()), option.id(), packId);
			}
			values.add(value != null ? value : base(option, profile));
		}
		return values;
	}

	private static Object base(Option option, @Nullable Profile profile) {
		return profile != null ? profile.values().getOrDefault(option.id(), option.defaultValue()) : option.defaultValue();
	}

	private static @Nullable Object override(Option option, JsonObject overrides) {
		return overrides.get(option.id()) instanceof JsonPrimitive value ? parse(option, value) : null;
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
