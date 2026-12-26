package io.github.sn4rmy.lumaris.pack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Takes values out of pack.json, with an error that says what belongs there if it is something else. */
final class Fields {
	/** Far more than a pack needs; some checks compare every entry with every other. */
	private static final int MAX_ENTRIES = 1000;
	private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

	private Fields() {
	}

	static PackError err(Json.Value at, String message) {
		return new PackError(PackParser.PACK_JSON, at.line(), message);
	}

	static void allowFields(Json.Obj o, String... allowed) throws PackError {
		Set<String> set = Set.of(allowed);
		for (Map.Entry<String, Integer> key : o.keyLines().entrySet()) {
			if (!set.contains(key.getKey())) {
				String newer = PackParser.runtimeVersion != null ? "; if it is not a typo, the pack may need a newer Lumaris than " + PackParser.runtimeVersion : "";
				throw new PackError(PackParser.PACK_JSON, key.getValue(), "unknown field '" + key.getKey() + "' (allowed: " + String.join(", ", allowed) + ")" + newer);
			}
		}
	}

	static Json.Value required(Json.Obj o, String field) throws PackError {
		Json.Value v = o.get(field);
		if (v == null) {
			throw err(o, "missing required field '" + field + "'");
		}
		return v;
	}

	static Json.Obj object(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Obj o) {
			return o;
		}
		throw err(v, what + " must be an object");
	}

	static Json.Arr array(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Arr a) {
			return a;
		}
		throw err(v, "'" + what + "' must be an array");
	}

	static Json.Arr limitedArray(Json.Value v, String what) throws PackError {
		Json.Arr a = array(v, what);
		limit(v, what, a.items().size());
		return a;
	}

	static void limit(Json.Value at, String what, int entries) throws PackError {
		if (entries > MAX_ENTRIES) {
			throw err(at, "'" + what + "' has more than " + MAX_ENTRIES + " entries");
		}
	}

	static String string(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Str s) {
			return s.value();
		}
		throw err(v, "'" + what + "' must be a string");
	}

	/** A field that may be missing: null then. */
	static @Nullable String text(Json.Obj o, String field) throws PackError {
		return o.has(field) ? string(o.get(field), field) : null;
	}

	static double number(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Num n) {
			return n.value();
		}
		throw err(v, "'" + what + "' must be a number");
	}

	static int integer(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Num n && n.integral()) {
			return (int) n.value();
		}
		throw err(v, "'" + what + "' must be an integer");
	}

	static boolean bool(Json.Value v, String what) throws PackError {
		if (v instanceof Json.Bool b) {
			return b.value();
		}
		throw err(v, "'" + what + "' must be true or false");
	}

	/** A field that may be missing. */
	static boolean bool(Json.Obj o, String field, boolean missing) throws PackError {
		return o.has(field) ? bool(o.get(field), field) : missing;
	}

	static void checkName(Json.Value value, String name, String what) throws PackError {
		if (!NAME.matcher(name).matches()) {
			throw err(value, what + " '" + name + "' must match [a-z][a-z0-9_]*");
		}
	}

	/** Ids in one string with spaces between them, or in a list of such strings; without a namespace they are the game's. */
	static List<Json.Str> ids(Json.Value value, String what) throws PackError {
		List<Json.Str> out = new ArrayList<>();
		for (Json.Value item : value instanceof Json.Str ? List.of(value) : array(value, what).items()) {
			for (String id : string(item, what).strip().split("\\s+")) {
				int states = id.indexOf('[');
				boolean plain = !(states < 0 ? id : id.substring(0, states)).contains(":");
				String tag = id.startsWith("#") ? "#" : "";
				out.add(new Json.Str(plain ? tag + "minecraft:" + id.substring(tag.length()) : id, item.line()));
			}
		}
		return out;
	}

	/** For messages: whole numbers without a decimal point. */
	static String fmt(double v) {
		return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
	}
}
