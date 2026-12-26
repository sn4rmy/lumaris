package io.github.sn4rmy.lumaris.pack;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The names things of pack.json have in shaders, so that a clash is an error in pack.json and not a puzzling one in a shader. */
public final class PackNames {
	private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
	/** Lowercase words an option cannot be called in a shader: GLSL 4.60 keywords, words it reserves, and names Lumaris's own shader code uses. */
	private static final Set<String> RESERVED = Set.of((
		"const uniform buffer shared attribute varying coherent volatile restrict readonly writeonly atomic_uint layout centroid flat smooth "
		+ "noperspective patch sample invariant precise break continue do for while switch case default if else subroutine in out inout int void bool "
		+ "true false float double discard return struct uint lowp mediump highp precision sampler "
		+ "vec2 vec3 vec4 ivec2 ivec3 ivec4 bvec2 bvec3 bvec4 uvec2 uvec3 uvec4 dvec2 dvec3 dvec4 mat2 mat3 mat4 dmat2 dmat3 dmat4 "
		+ "mat2x2 mat2x3 mat2x4 mat3x2 mat3x3 mat3x4 mat4x2 mat4x3 mat4x4 dmat2x2 dmat2x3 dmat2x4 dmat3x2 dmat3x3 dmat3x4 dmat4x2 dmat4x3 dmat4x4 "
		+ "common partition active asm class union enum typedef template this resource goto inline noinline public static extern external interface "
		+ "long short half fixed unsigned superp input output hvec2 hvec3 hvec4 fvec2 fvec3 fvec4 filter sizeof cast namespace using "
		+ "main frame terrain uv feature texture abs all any ceil clamp cross dot equal floor fwidth inversesqrt isinf isnan length max min mix normalize "
		+ "round sign sqrt transpose"
	).split(" "));

	/** Constants of the pack's shaders, and what each belongs to. */
	private final Map<String, String> constants = new HashMap<>();

	/** Registers a constant of the shaders. */
	void declare(Json.Value at, String constant, String what) throws PackError {
		if (isReserved(constant)) {
			throw Fields.err(at, what + " cannot have this name: '" + constant + "' is reserved by GLSL or used by Lumaris's shader code");
		}
		String other = this.constants.putIfAbsent(constant, what);
		if (other != null) {
			throw Fields.err(at, what + " clashes with " + other + ": both would be '" + constant + "' in shaders");
		}
	}

	static boolean isReserved(String name) {
		return RESERVED.contains(name) || name.startsWith("gl_") || reservedForLumaris(name);
	}

	/** Whether a variable of a shader can be called like this; keywords are left to the compiler. */
	static boolean isVariable(String name) {
		return VARIABLE.matcher(name).matches() && !name.startsWith("gl_") && !reservedForLumaris(name);
	}

	/** What Lumaris adds to shaders after version 1 of the format is named like this, so packs keep off it (FORMAT.md §2.2). */
	public static boolean reservedForLumaris(String name) {
		return name.regionMatches(true, 0, "lumaris", 0, "lumaris".length());
	}
}
