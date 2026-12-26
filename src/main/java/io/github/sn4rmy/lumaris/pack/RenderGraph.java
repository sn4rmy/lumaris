package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Orders passes by their inputs and outputs (docs/FORMAT.md §4.1).
 *
 * <p>A pass that reads a resource (inputs and storage it only reads) runs after its writer. Several passes may write one resource (outputs
 * and storage they may write): they run in the order they are listed in pack.json. A reader listed between two of them reads what the
 * earlier one left and runs before the later one; any other reader reads the finished resource. {@code scene_color} has one writer, which
 * runs after every pass that reads it. {@code prev:} inputs read last frame's image and add no ordering.
 * Passes that contribute nothing to {@code scene_color} or {@code final} are dropped. Among passes that are ready at the same
 * time the one listed first in pack.json runs first, so a pack listed in a valid order keeps that order.
 */
public final class RenderGraph {
	public record Result(List<Pass> schedule, List<Pass> unused, Set<String> worldSlot) {}

	private RenderGraph() {
	}

	/**
	 * {@code finalValue}: {@code final} as the pack has it, which may name another resource than {@code finalResource} while a pass is off, or
	 * the passes if it has none. {@code fileResources}: resources no pass has to write: loaded from files, or left at their clear value by
	 * disabled passes.
	 */
	static Result build(List<Pass> passes, @Nullable String finalResource, Json.Value finalValue, Set<String> fileResources) throws PackError {
		// by resource, in the order listed in pack.json
		Map<String, List<Integer>> writers = new HashMap<>();
		for (int i = 0; i < passes.size(); i++) {
			for (String out : passes.get(i).writes()) {
				writers.computeIfAbsent(out, k -> new ArrayList<>()).add(i);
			}
		}
		List<Integer> sceneWriters = writers.getOrDefault(PackDefinition.SCENE_COLOR, List.of());
		if (sceneWriters.size() > 1) {
			throw new PackError(PackParser.PACK_JSON, passes.get(sceneWriters.get(1)).line(), "scene_color is written by passes '"
				+ passes.get(sceneWriters.get(0)).name() + "' and '" + passes.get(sceneWriters.get(1)).name()
				+ "'; only one pass writes it (let several passes write a resource of the pack and name that in 'final')");
		}

		Integer sceneWriter = sceneWriters.isEmpty() ? null : sceneWriters.getFirst();
		if (sceneWriter != null && finalResource != null) {
			throw new PackError(PackParser.PACK_JSON, passes.get(sceneWriter).line(), "pass '" + passes.get(sceneWriter).name()
				+ "' writes scene_color, but 'final' would overwrite it; use one or the other");
		}
		if (sceneWriter == null && finalResource == null) {
			throw new PackError(PackParser.PACK_JSON, finalValue.line(), "nothing reaches the screen: no pass writes scene_color and 'final' is not set");
		}

		for (Pass pass : passes) {
			for (Input input : pass.reads()) {
				String base = input.baseName();
				if ((base.equals(PackDefinition.SHADOW_DEPTH) || base.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT)) && !writers.containsKey(base)
					&& !fileResources.contains(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "' reads " + base + ", but no shadow pass lists it in its outputs");
				}
				if (base.equals(PackDefinition.TRANSLUCENT_DEPTH) && !writers.containsKey(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name()
						+ "' reads translucent_depth, but no translucent pass that runs lists it in its outputs");
				}
				if (!isBuiltIn(base) && !writers.containsKey(base) && !fileResources.contains(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "' reads '" + input.resource() + "', but no pass writes '" + base + "'");
				}
			}
		}
		if (finalResource != null && !writers.containsKey(finalResource)) {
			throw new PackError(PackParser.PACK_JSON, finalValue.line(), "'final' names " + (finalValue instanceof Json.Str s && !s.value().equals(finalResource)
				? "'" + s.value() + "', for which '" + finalResource + "' stands in now" : "'" + finalResource + "'") + ", but no pass writes it");
		}

		// liveness: start from what reaches the screen, follow inputs (prev: too: last frame's writers must still run) and earlier writers
		boolean[] live = new boolean[passes.size()];
		Deque<Integer> work = new ArrayDeque<>();
		work.add(sceneWriter != null ? sceneWriter : writers.get(finalResource).getLast());
		while (!work.isEmpty()) {
			int i = work.pop();
			if (live[i]) {
				continue;
			}
			live[i] = true;
			for (Input input : passes.get(i).reads()) {
				List<Integer> w = writers.get(input.baseName());
				if (w != null && !input.resource().equals(PackDefinition.SCENE_COLOR) && (input.isPrevious() || !w.contains(i))) {
					work.push(input.isPrevious() ? w.getLast() : w.get(version(w, i)));
				}
			}
			for (String out : passes.get(i).writes()) {
				for (int w : writers.get(out)) {
					if (w < i) {
						work.push(w);
					}
				}
			}
		}

		// edges between live passes
		int n = passes.size();
		List<List<Integer>> next = new ArrayList<>();
		// by pass, the passes that must run before it and the resource that makes them
		List<Map<Integer, String>> before = new ArrayList<>();
		int[] incoming = new int[n];
		for (int i = 0; i < n; i++) {
			next.add(new ArrayList<>());
			before.add(new LinkedHashMap<>());
		}
		for (int i = 0; i < n; i++) {
			if (!live[i]) {
				continue;
			}
			for (Input input : passes.get(i).reads()) {
				if (input.isPrevious()) {
					continue;
				}
				if (input.resource().equals(PackDefinition.SCENE_COLOR)) {
					// readers see the game's image: they run before the pass that overwrites it
					if (sceneWriter != null) {
						addEdge(next, incoming, i, sceneWriter);
					}
					continue;
				}
				List<Integer> w = writers.get(input.resource());
				// Reading one level while writing another sees the earlier writers. Their edges already order this pass.
				if (w == null || w.contains(i)) {
					continue;
				}
				int read = version(w, i);
				addEdge(next, incoming, w.get(read), i);
				before.get(i).putIfAbsent(w.get(read), input.resource());
				if (w.getFirst() < i && read + 1 < w.size() && live[w.get(read + 1)]) {
					addEdge(next, incoming, i, w.get(read + 1));
					before.get(w.get(read + 1)).putIfAbsent(i, input.resource());
				}
			}
		}
		for (Map.Entry<String, List<Integer>> entry : writers.entrySet()) {
			List<Integer> w = entry.getValue();
			for (int k = 1; k < w.size() && live[w.get(k)]; k++) {
				addEdge(next, incoming, w.get(k - 1), w.get(k));
				before.get(w.get(k)).putIfAbsent(w.get(k - 1), entry.getKey());
			}
		}

		// the world slot, inside the game's frame before its main pass: terrain, shadow and sky passes, and every pass that must run before
		// one of them (a compute pass over the shadow targets, for example)
		Set<Integer> world = new HashSet<>();
		Deque<Integer> pending = new ArrayDeque<>();
		for (int i = 0; i < n; i++) {
			if (live[i] && passes.get(i).type().world()) {
				world.add(i);
				pending.add(i);
			}
		}
		while (!pending.isEmpty()) {
			int at = pending.pop();
			Pass later = passes.get(at);
			for (Map.Entry<Integer, String> entry : before.get(at).entrySet()) {
				int w = entry.getKey();
				if (world.contains(w)) {
					continue;
				}
				Pass early = passes.get(w);
				String resource = entry.getValue();
				boolean reads = later.reads().stream().anyMatch(input -> input.resource().equals(resource));
				for (Input own : early.inputs()) {
					if (!own.isPrevious() && PackDefinition.isFrameResource(own.baseName())) {
						throw new PackError(PackParser.PACK_JSON, early.line(), "pass '" + early.name() + "' reads " + own.baseName() + ", but pass '"
							+ later.name() + "' " + (reads ? "reads its result" : "writes '" + resource + "' after it,") + " before the game draws the frame"
							+ (reads ? " (read 'prev:" + resource + "' there for last frame's result)" : ""));
					}
				}
				if (early.type() == PackDefinition.PassType.TRANSLUCENT || early.type() == PackDefinition.PassType.UPSCALE || early.outputs().contains(PackDefinition.SCENE_COLOR)) {
					throw new PackError(PackParser.PACK_JSON, later.line(), "pass '" + later.name() + "' runs before the game draws the frame, but it "
						+ (reads ? "reads" : "writes") + " '" + resource + "' after pass '" + early.name() + "', which runs after the frame");
				}
				world.add(w);
				pending.add(w);
			}
		}

		// Kahn's algorithm, always taking the ready pass that comes first in pack.json
		List<Pass> schedule = new ArrayList<>();
		boolean[] done = new boolean[n];
		while (true) {
			int pick = -1;
			for (int i = 0; i < n; i++) {
				if (live[i] && !done[i] && incoming[i] == 0) {
					pick = i;
					break;
				}
			}
			if (pick < 0) {
				break;
			}
			done[pick] = true;
			schedule.add(passes.get(pick));
			for (int to : next.get(pick)) {
				incoming[to]--;
			}
		}

		for (int i = 0; i < n; i++) {
			if (live[i] && !done[i]) {
				List<Integer> cycle = findCycle(next, live, done, i);
				StringBuilder names = new StringBuilder();
				for (int c : cycle) {
					names.append(passes.get(c).name()).append(" -> ");
				}
				names.append(passes.get(cycle.getFirst()).name());
				throw new PackError(PackParser.PACK_JSON, passes.get(cycle.getFirst()).line(), "passes depend on each other in a cycle: " + names
					+ " (use a history resource and 'prev:' to read last frame's result)");
			}
		}

		List<Pass> unused = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			if (!live[i]) {
				unused.add(passes.get(i));
			}
		}
		Set<String> worldSlot = new HashSet<>();
		for (int i : world) {
			worldSlot.add(passes.get(i).name());
		}
		return new Result(List.copyOf(schedule), List.copyOf(unused), Set.copyOf(worldSlot));
	}

	/**
	 * Which of a resource's writers (listed order) a reader listed at {@code reader} reads from: the last one listed before it, or the last
	 * of all if it is listed before the first.
	 */
	private static int version(List<Integer> writers, int reader) {
		int earlier = 0;
		for (int w : writers) {
			if (w < reader) {
				earlier++;
			}
		}
		return earlier == 0 ? writers.size() - 1 : earlier - 1;
	}

	private static boolean isBuiltIn(String name) {
		return PackDefinition.isGameResource(name);
	}

	private static void addEdge(List<List<Integer>> next, int[] incoming, int from, int to) {
		if (from != to && !next.get(from).contains(to)) {
			next.get(from).add(to);
			incoming[to]++;
		}
	}

	/**
	 * Every unscheduled pass still waits for an unscheduled predecessor, so walking backwards from one must revisit a pass.
	 * Returns that cycle in execution direction.
	 */
	private static List<Integer> findCycle(List<List<Integer>> next, boolean[] live, boolean[] done, int start) {
		List<Integer> path = new ArrayList<>();
		int current = start;
		while (!path.contains(current)) {
			path.add(current);
			int previous = -1;
			for (int from = 0; from < next.size() && previous < 0; from++) {
				if (live[from] && !done[from] && next.get(from).contains(current)) {
					previous = from;
				}
			}
			current = previous;
		}
		List<Integer> cycle = new ArrayList<>(path.subList(path.indexOf(current), path.size()));
		Collections.reverse(cycle);
		return cycle;
	}
}
