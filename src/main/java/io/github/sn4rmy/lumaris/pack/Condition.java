package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.Upscaler;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A condition of pack.json (docs/FORMAT.md §4.11), read and checked by {@link Conditions}. Options are named by their ids. */
public sealed interface Condition {
	record Constant(boolean value) implements Condition {}

	/** A bool option that is on. */
	record On(String option) implements Condition {}

	/** An enum option with this value. */
	record Chosen(String option, int value) implements Condition {}

	/** An int or float option against a number. */
	record Compared(String option, String operator, double number) implements Condition {}

	/** The world the player is in belongs to this group. */
	record InDimension(String group) implements Condition {}

	/** A GPU feature that is on. */
	record HasFeature(String id) implements Condition {}

	/** The world is drawn smaller than the window; {@code temporal}: and by an upscaler that averages frames. */
	record Upscales(boolean temporal) implements Condition {}

	record Not(Condition part) implements Condition {}

	record All(List<Condition> parts) implements Condition {}

	record Any(List<Condition> parts) implements Condition {}

	/** What conditions ask about. */
	interface State {
		/** The value of an option, as in {@link PackDefinition.Option}. */
		Object value(String option);

		boolean feature(String id);

		String dimension();

		/** Null for a world drawn at the window's size. */
		@Nullable Upscaler upscaler();
	}

	default boolean test(State state) {
		return switch (this) {
			case Constant c -> c.value();
			case On on -> (Boolean) state.value(on.option());
			case Chosen chosen -> (Integer) state.value(chosen.option()) == chosen.value();
			case Compared c -> {
				// a float option against the literal as a float: 0.1 in pack.json is the float 0.1 in the config
				Object value = state.value(c.option());
				double own = ((Number) value).doubleValue();
				double other = value instanceof Float ? (float) c.number() : c.number();
				yield switch (c.operator()) {
					case "==" -> own == other;
					case "!=" -> own != other;
					case "<" -> own < other;
					case "<=" -> own <= other;
					case ">" -> own > other;
					default -> own >= other;
				};
			}
			case InDimension in -> in.group().equals(state.dimension());
			case HasFeature has -> state.feature(has.id());
			case Upscales upscales -> state.upscaler() != null && (!upscales.temporal() || state.upscaler().temporal);
			case Not not -> !not.part().test(state);
			case All all -> all.parts().stream().allMatch(part -> part.test(state));
			case Any any -> any.parts().stream().anyMatch(part -> part.test(state));
		};
	}
}
