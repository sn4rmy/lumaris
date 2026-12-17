package io.github.sn4rmy.refract.entity;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;

/** Preserve sub-tick positions by game id across rendered frames. The vertex tag addresses a vec4 of displacement and group id. */
public final class EntityMotion {
	private static final int LIMIT = 512;
	public static final int BYTES = LIMIT * 16;
	private static final Map<EntityRenderState, Integer> ids = new IdentityHashMap<>();
	private static Map<Integer, Position> previous = new HashMap<>();
	private static Map<Integer, Position> current = new HashMap<>();
	private static final float[] data = new float[LIMIT * 4];
	private static int count;
	private static boolean enabled;

	private record Position(double x, double y, double z) {}

	private EntityMotion() {
	}

	public static void install(boolean active) {
		enabled = active;
		ids.clear();
		current.clear();
		previous.clear();
		count = 0;
	}

	public static void extracted(EntityRenderState state, Entity entity) {
		if (enabled && state != null) {
			ids.put(state, entity.getId());
		}
	}

	static int track(EntityRenderState state, int group) {
		Integer id = enabled ? ids.get(state) : null;
		if (id == null) {
			return group;
		}
		current.put(id, new Position(state.x, state.y, state.z));
		Position last = previous.get(id);
		if (last == null || count == LIMIT) {
			return group;
		}
		float dx = (float) (state.x - last.x), dy = (float) (state.y - last.y), dz = (float) (state.z - last.z);
		float distance = dx * dx + dy * dy + dz * dz;
		if (!(distance > 0 && distance < 256)) {
			return group;
		}
		int i = count * 4;
		data[i] = dx;
		data[i + 1] = dy;
		data[i + 2] = dz;
		data[i + 3] = group;
		return 65536 | count++;
	}

	public static void write(ByteBuffer buffer, int offset) {
		for (int i = 0; i < count * 4; i++) {
			buffer.putFloat(offset + 4 * i, data[i]);
		}
	}

	public static void endFrame() {
		if (enabled) {
			Map<Integer, Position> old = previous;
			previous = current;
			current = old;
			current.clear();
			ids.clear();
			count = 0;
		}
	}
}
