package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code block.properties}, {@code item.properties} or {@code entity.properties}: numbers a pack gives to things of the game. */
record IdMap(Map<Integer, List<String>> ids) {
	static final IdMap EMPTY = new IdMap(Map.of());

	/** {@code prefix}: "block.", "item." or "entity.". Names become {@code minecraft:stone[half=top]}, tags {@code #minecraft:leaves}. */
	static IdMap parse(Properties properties, String prefix) {
		Map<Integer, List<String>> out = new LinkedHashMap<>();
		for (Properties.Entry entry : properties.entries()) {
			String number = entry.after(prefix);
			if (number == null || !number.matches("-?\\d{1,9}")) {
				continue;
			}
			List<String> names = new ArrayList<>();
			for (String word : entry.words()) {
				names.addAll(names(word));
			}
			out.computeIfAbsent(Integer.parseInt(number), id -> new ArrayList<>()).addAll(names);
		}
		return new IdMap(out);
	}

	/** {@code red_flower:type=white_tulip}, {@code minecraft:oak_log:axis=x,y}, {@code %leaves}: what stands after the name are properties. */
	private static List<String> names(String word) {
		boolean tag = word.startsWith("%");
		String[] parts = (tag ? word.substring(1) : word).split(":");
		int state = 0;
		while (state < parts.length && !parts[state].contains("=")) {
			state++;
		}
		if (state == 0 || state > 2) {
			return List.of();
		}
		String id = state == 2 ? parts[0] + ":" + parts[1] : "minecraft:" + parts[0];
		if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
			return List.of();
		}
		List<String> states = List.of("");
		for (String property : List.of(parts).subList(state, parts.length)) {
			int equals = property.indexOf('=');
			List<String> more = new ArrayList<>();
			for (String before : states) {
				for (String value : property.substring(equals + 1).split(",")) {
					more.add(before + (before.isEmpty() ? "" : ",") + property.substring(0, equals + 1) + value);
				}
			}
			states = more;
		}
		String name = (tag ? "#" : "") + id;
		return states.stream().map(s -> s.isEmpty() ? name : name + "[" + s + "]").toList();
	}
}
