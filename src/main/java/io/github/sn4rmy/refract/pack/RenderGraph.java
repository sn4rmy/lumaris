package io.github.sn4rmy.refract.pack;

import io.github.sn4rmy.refract.pack.PackDefinition.Input;
import io.github.sn4rmy.refract.pack.PackDefinition.Pass;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Orders passes by their inputs and outputs (docs/FORMAT.md §4.1).
 *
 * <p>Every resource has at most one writer per frame (outputs and storage it may write). A pass that reads a resource (inputs and
 * storage it only reads) runs after its writer; the pass that writes
 * {@code scene_color} runs after every pass that reads it. {@code prev:} inputs read last frame's image and add no ordering.
 * Passes that contribute nothing to {@code scene_color} or {@code final} are dropped. Among passes that are ready at the same
 * time the one listed first in pack.json runs first, so a pack listed in a valid order keeps that order.
 */
public final class RenderGraph {
	public record Result(List<Pass> schedule, List<Pass> unused, Set<String> worldSlot) {}

	private RenderGraph() {
	}

	/** {@code fileResources}: resources loaded from files, which no pass writes. */
	public static Result build(List<Pass> passes, @Nullable String finalResource, Set<String> fileResources) throws PackError {
		Map<String, Integer> writer = new HashMap<>();
		for (int i = 0; i < passes.size(); i++) {
			Pass pass = passes.get(i);
			for (String out : pass.writes()) {
				Integer other = writer.putIfAbsent(out, i);
				if (other != null) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "'" + out + "' is written by passes '" + passes.get(other).name() + "' and '"
						+ pass.name() + "'; a resource can have only one writer per frame");
				}
			}
		}

		Integer sceneWriter = writer.get(PackDefinition.SCENE_COLOR);
		if (sceneWriter != null && finalResource != null) {
			throw new PackError(PackParser.PACK_JSON, passes.get(sceneWriter).line(), "pass '" + passes.get(sceneWriter).name()
				+ "' writes scene_color, but 'final' would overwrite it; use one or the other");
		}
		if (sceneWriter == null && finalResource == null) {
			throw new PackError(PackParser.PACK_JSON, passes.getFirst().line(), "nothing reaches the screen: no pass writes scene_color and 'final' is not set");
		}

		for (Pass pass : passes) {
			for (Input input : pass.reads()) {
				String base = input.baseName();
				if ((base.equals(PackDefinition.SHADOW_DEPTH) || base.equals(PackDefinition.SHADOW_DEPTH_OPAQUE)) && !writer.containsKey(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "' reads " + base + ", but no shadow pass lists it in its outputs");
				}
				if (base.equals(PackDefinition.TRANSLUCENT_DEPTH) && !writer.containsKey(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name()
						+ "' reads translucent_depth, but no translucent pass lists it in its outputs");
				}
				if (!isBuiltIn(base) && !writer.containsKey(base) && !fileResources.contains(base)) {
					throw new PackError(PackParser.PACK_JSON, pass.line(), "pass '" + pass.name() + "' reads '" + input.resource() + "', but no pass writes '" + base + "'");
				}
			}
		}
		// the world slot, inside the game's frame before its main pass: terrain, shadow and sky passes, and every pass whose results they
		// read this frame (a compute pass over the shadow targets, for example)
		Set<Integer> world = new HashSet<>();
		Deque<Integer> pending = new ArrayDeque<>();
		for (int i = 0; i < passes.size(); i++) {
			if (passes.get(i).type().world()) {
				world.add(i);
				pending.add(i);
			}
		}
		while (!pending.isEmpty()) {
			Pass reader = passes.get(pending.pop());
			for (Input input : reader.reads()) {
				Integer w = input.isPrevious() ? null : writer.get(input.baseName());
				if (w == null || world.contains(w)) {
					continue;
				}
				Pass early = passes.get(w);
				for (Input own : early.inputs()) {
					if (!own.isPrevious() && PackDefinition.isFrameResource(own.baseName())) {
						throw new PackError(PackParser.PACK_JSON, early.line(), "pass '" + early.name() + "' reads " + own.baseName() + ", but pass '"
							+ reader.name() + "' reads its result before the game draws the frame (read 'prev:" + input.baseName()
							+ "' there for last frame's result)");
					}
				}
				if (early.outputs().contains(PackDefinition.SCENE_COLOR)) {
					throw new PackError(PackParser.PACK_JSON, reader.line(), "pass '" + reader.name() + "' reads '" + input.resource()
						+ "', which pass '" + early.name() + "' writes together with scene_color after the game's frame");
				}
				world.add(w);
				pending.add(w);
			}
		}

		if (finalResource != null && !writer.containsKey(finalResource)) {
			throw new PackError(PackParser.PACK_JSON, passes.getFirst().line(), "'final' names '" + finalResource + "', but no pass writes it");
		}

		// liveness: start from what reaches the screen, follow inputs (prev: too: last frame's writer must still run)
		boolean[] live = new boolean[passes.size()];
		Deque<Integer> work = new ArrayDeque<>();
		work.add(sceneWriter != null ? sceneWriter : writer.get(finalResource));
		while (!work.isEmpty()) {
			int i = work.pop();
			if (live[i]) {
				continue;
			}
			live[i] = true;
			for (Input input : passes.get(i).reads()) {
				Integer w = writer.get(input.baseName());
				if (w != null && !live[w]) {
					work.push(w);
				}
			}
		}

		// edges between live passes
		int n = passes.size();
		List<List<Integer>> next = new ArrayList<>();
		int[] incoming = new int[n];
		for (int i = 0; i < n; i++) {
			next.add(new ArrayList<>());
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
				Integer w = writer.get(input.resource());
				if (w != null) {
					addEdge(next, incoming, w, i);
				}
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
