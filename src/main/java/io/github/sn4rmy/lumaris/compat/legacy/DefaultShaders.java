package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler.Stage;
import java.util.Map;

/** Programs for what a pack leaves to the game: the look of the game, into the first buffer. */
final class DefaultShaders {
	private static final String VERTEX = """
		varying vec2 texcoord;
		varying vec2 lmcoord;
		varying vec4 tint;
		void main() {
		    gl_Position = ftransform();
		    texcoord = gl_MultiTexCoord0.xy;
		    lmcoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
		    tint = gl_Color;
		}
		""";
	private static final String TEXTURED = """
		uniform sampler2D gtexture;
		uniform sampler2D lightmap;
		varying vec2 texcoord;
		varying vec2 lmcoord;
		varying vec4 tint;
		void main() {
		    gl_FragData[0] = texture2D(gtexture, texcoord) * texture2D(lightmap, lmcoord) * tint;
		}
		""";
	private static final String PLAIN = """
		varying vec4 tint;
		void main() {
		    gl_FragData[0] = tint;
		}
		""";

	private DefaultShaders() {
	}

	static ShaderText vertex() throws PackError {
		return text(Stage.VERTEX, "<lumaris: default.vsh>", VERTEX);
	}

	static ShaderText fragment(boolean textured) throws PackError {
		return text(Stage.FRAGMENT, textured ? "<lumaris: textured.fsh>" : "<lumaris: plain.fsh>", textured ? TEXTURED : PLAIN);
	}

	private static ShaderText text(Stage stage, String path, String code) throws PackError {
		return new ShaderText(stage, path, new Preprocessor((name, from, line) -> {
			throw new PackError(from, line, "no includes here");
		}, Map.of()).run(SourceFile.parse(path, code), false));
	}
}
