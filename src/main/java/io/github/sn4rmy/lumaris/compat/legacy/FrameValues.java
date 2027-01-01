package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.vk.FrameData;
import java.nio.ByteBuffer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** The uniforms of an old pack (shaders.txt, "Uniforms", and those Iris added), and the ones it makes from them with formulas. */
final class FrameValues implements FrameData.Extra {
	/** A float is exact to a few millimetres up to here: cameraPosition starts again after it. */
	private static final double WRAP = 30000.0;
	private static final double JUMP = 1000.0;
	private static final int FRAMES = 720720;
	private static final double SECONDS = 3600.0;
	/** How long the vectors to the sun, the moon and up are. */
	private static final float FAR_AWAY = 100.0F;
	private static final int GL_LINEAR = 9729;

	private final UniformLayout layout;
	private final Properties properties;
	private final GameState game;
	private final float tilt;
	private final double shadowDistance;
	private final double shadowNear;
	private final double shadowFar;
	private final double shadowFov;
	private final double shadowStep;
	private final double wetHalf;
	private final double dryHalf;
	private final double brightnessHalf;

	private final Map<String, Expression> known = new HashMap<>();
	private final Map<String, Formula> formulas = new HashMap<>();
	private final Set<String> missing = new TreeSet<>();
	private @Nullable List<Slot> slots;

	private FrameData frame = new FrameData();
	private boolean started;
	private long count;
	private double clock;
	private final Matrix4f view = new Matrix4f();
	private final Matrix4f viewInverse = new Matrix4f();
	private final Matrix4f projection = new Matrix4f();
	private final Matrix4f projectionInverse = new Matrix4f();
	private final Matrix4f previousView = new Matrix4f();
	private final Matrix4f previousProjection = new Matrix4f();
	private final Matrix4f shadowView = new Matrix4f();
	private final Matrix4f shadowViewInverse = new Matrix4f();
	private final Matrix4f shadowProjection = new Matrix4f();
	private final Matrix4f shadowProjectionInverse = new Matrix4f();
	private final Matrix4f handView = new Matrix4f();
	private final Matrix4f handViewInverse = new Matrix4f();
	private final Matrix4f handProjection = new Matrix4f();
	private final Matrix4f handProjectionInverse = new Matrix4f();
	/** Of the land of Distant Horizons: the same view with other planes. */
	private final Matrix4f farProjection = new Matrix4f();
	private final Matrix4f farProjectionInverse = new Matrix4f();
	private final Matrix4f previousFarProjection = new Matrix4f();
	private float farNearPlane;
	private float farFarPlane;
	private final Vector3d camera = new Vector3d();
	private final Vector3d previousCamera = new Vector3d();
	private final Vector3d shift = new Vector3d();
	private final Vector3f sun = new Vector3f();
	private final Vector3f moon = new Vector3f();
	private final Vector3f up = new Vector3f();
	private final Vector3f endFlash = new Vector3f();
	/** 0 at sunrise, a quarter at noon. */
	private double sunAngle;
	private double wetness;
	private final double[] brightness = new double[2];

	/** Where in the block a value goes. */
	private record Slot(UniformLayout.Entry entry, Expression value) {}

	/** A uniform or variable of {@code shaders.properties}, worked out at most once per frame. */
	private final class Formula implements Expression {
		private final String type;
		private final Properties.Entry entry;
		private @Nullable Expression parsed;
		private boolean parsing;
		private long at = -1;
		private final double[] values = new double[4];

		Formula(String type, Properties.Entry entry) {
			this.type = type;
			this.entry = entry;
		}

		/** Zero if there is something wrong with it, and the log says so: packs carry formulas around that only some other mod understands. */
		Expression parse() {
			if (this.parsed == null) {
				if (this.parsing) {
					this.parsed = new Constant(0.0);
					LumarisClient.LOGGER.warn("[Lumaris] {}:{}: {} depends on itself", FrameValues.this.properties.file(), this.entry.line(), this.entry.key());
					return this;
				}
				this.parsing = true;
				Expression out;
				try {
					out = Expression.parse(this.entry.value(), FrameValues.this::find, () -> FrameValues.this.clock);
				} catch (Wrong e) {
					LumarisClient.LOGGER.info("[Lumaris] {}:{}: {}: {}", FrameValues.this.properties.file(), this.entry.line(), this.entry.key(), e.getMessage());
					out = new Constant(0.0);
				}
				if (this.parsed == null) {
					this.parsed = out;
				}
			}
			return this;
		}

		@Override
		public double at(int component) {
			if (this.at != FrameValues.this.count) {
				this.at = FrameValues.this.count;
				int size = this.type.startsWith("vec") ? this.type.charAt(3) - '0' : 1;
				for (int i = 0; i < size; i++) {
					double value = this.parsed.at(i);
					this.values[i] = this.type.equals("int") ? (int) value : this.type.equals("bool") ? value != 0.0 ? 1.0 : 0.0 : Double.isFinite(value) ? value : 0.0;
				}
				for (int i = size; i < 4 && size == 1; i++) {
					this.values[i] = this.values[0];
				}
			}
			return this.values[component & 3];
		}
	}

	/** @param properties {@code shaders.properties} with its conditions applied */
	FrameValues(UniformLayout layout, Properties properties, Directives directives, double tilt, IdMap items) {
		this.layout = layout;
		this.properties = properties;
		this.game = new GameState(items);
		this.tilt = (float) Math.toRadians(tilt);
		this.shadowDistance = directives.number("shadowDistance", 160.0);
		this.shadowNear = directives.number("shadowNearPlane", 0.05);
		this.shadowFar = directives.number("shadowFarPlane", 256.0);
		this.shadowFov = directives.number("shadowMapFov", 0.0);
		this.shadowStep = directives.number("shadowIntervalSize", 2.0);
		this.wetHalf = directives.number("wetnessHalflife", 600.0) / 10.0;
		this.dryHalf = directives.number("drynessHalflife", 200.0) / 10.0;
		this.brightnessHalf = directives.number("eyeBrightnessHalflife", 10.0) / 10.0;
		for (Properties.Entry entry : properties.entries()) {
			String name = entry.after("uniform.") != null ? entry.after("uniform.") : entry.after("variable.");
			int dot = name == null ? -1 : name.indexOf('.');
			if (dot > 0) {
				this.formulas.put(name.substring(dot + 1), new Formula(name.substring(0, dot), entry));
			}
		}
		matrices();
		sky();
		view();
		player();
		world();
	}

	// ---------------------------------------------------------------- names

	private void number(String name, DoubleSupplier value) {
		this.known.put(name, component -> value.getAsDouble());
	}

	private void truth(String name, BooleanSupplier value) {
		number(name, () -> value.getAsBoolean() ? 1.0 : 0.0);
	}

	private void vector(String name, Supplier<Vector3fc> value) {
		this.known.put(name, component -> component < 3 ? value.get().get(component) : 1.0);
	}

	private void color(String name, Supplier<Vector4f> value) {
		this.known.put(name, component -> value.get().get(component & 3));
	}

	private void matrix(String name, Matrix4f value) {
		this.known.put(name, component -> value.get(component >> 2, component & 3));
	}

	private void matrices() {
		matrix("gbufferModelView", this.view);
		matrix("gbufferModelViewInverse", this.viewInverse);
		matrix("gbufferPreviousModelView", this.previousView);
		matrix("gbufferProjection", this.projection);
		matrix("gbufferProjectionInverse", this.projectionInverse);
		matrix("gbufferPreviousProjection", this.previousProjection);
		matrix("dhProjection", this.farProjection);
		matrix("dhProjectionInverse", this.farProjectionInverse);
		matrix("dhPreviousProjection", this.previousFarProjection);
		matrix("shadowModelView", this.shadowView);
		matrix("shadowModelViewInverse", this.shadowViewInverse);
		matrix("shadowProjection", this.shadowProjection);
		matrix("shadowProjectionInverse", this.shadowProjectionInverse);
		matrix(ShaderText.PREFIX + "handModelView", this.handView);
		matrix(ShaderText.PREFIX + "handModelViewInverse", this.handViewInverse);
		matrix(ShaderText.PREFIX + "handProjection", this.handProjection);
		matrix(ShaderText.PREFIX + "handProjectionInverse", this.handProjectionInverse);
	}

	private void sky() {
		number("sunAngle", () -> this.sunAngle);
		number("shadowAngle", this::shadowAngle);
		vector("sunPosition", () -> this.sun);
		vector("moonPosition", () -> this.moon);
		vector("shadowLightPosition", () -> this.sunAngle < 0.5 ? this.sun : this.moon);
		vector("upPosition", () -> this.up);
		color("skyColor", () -> this.frame.skyColor);
		color("fogColor", () -> this.frame.fogColor);
		// packs know one fog, the game has two: this is the one of the place, the edge of the world they hide by "far"
		number("fogStart", () -> this.frame.fogRange.z);
		number("fogEnd", () -> this.frame.fogRange.w);
		number("fogMode", () -> GL_LINEAR);
		number("fogShape", () -> 1.0);
		number("fogDensity", () -> 0.0);
		number("rainStrength", () -> this.frame.rain);
		number("wetness", () -> this.wetness);
		number("thunderStrength", () -> this.frame.thunder);
		number("moonPhase", () -> this.frame.moonPhase);
		number("cloudHeight", () -> this.frame.cloudHeight);
		number("endFlashIntensity", () -> this.frame.endFlash.w);
		vector("endFlashPosition", () -> this.endFlash);
		this.known.put("lightningBoltPosition", component -> this.game.lightning(this.frame, component));
	}

	private void view() {
		number("viewWidth", () -> this.frame.width);
		number("viewHeight", () -> this.frame.height);
		number("aspectRatio", () -> (double) this.frame.width / Math.max(1, this.frame.height));
		number("near", () -> this.frame.nearPlane);
		number("far", GameState::renderDistance);
		// without the mods they belong to, their distance is that of the game
		number("dhRenderDistance", () -> this.frame.farDistance > 0.0F ? this.frame.farDistance : GameState.renderDistance());
		number("dhNearPlane", () -> this.farNearPlane);
		number("dhFarPlane", () -> this.farFarPlane);
		number("vxRenderDistance", GameState::renderDistance);
		number("frameCounter", () -> this.count % FRAMES);
		number("frameTime", () -> this.frame.deltaTime);
		number("frameTimeCounter", () -> this.clock % SECONDS);
		this.known.put("cameraPosition", component -> this.camera.get(component % 3) - this.shift.get(component % 3));
		this.known.put("previousCameraPosition", component -> this.previousCamera.get(component % 3) - this.shift.get(component % 3));
		this.known.put("cameraPositionInt", component -> Math.floor(this.camera.get(component % 3)));
		this.known.put("previousCameraPositionInt", component -> Math.floor(this.previousCamera.get(component % 3)));
		this.known.put("cameraPositionFract", component -> fraction(this.camera.get(component % 3)));
		this.known.put("previousCameraPositionFract", component -> fraction(this.previousCamera.get(component % 3)));
		number("eyeAltitude", () -> this.camera.y);
		this.known.put("eyePosition", component -> this.camera.get(component % 3) + this.frame.playerEye.get(component % 3));
		this.known.put("relativeEyePosition", component -> -this.frame.playerEye.get(component % 3));
		this.known.put("eyeBrightness", component -> this.frame.cameraLight.get(component & 1) * 240.0);
		this.known.put("eyeBrightnessSmooth", component -> this.brightness[component & 1]);
		number("isEyeInWater", () -> this.frame.cameraFluid);
		number("nightVision", () -> this.frame.effects.x);
		number("blindness", () -> this.frame.effects.y);
		number("darknessFactor", () -> this.frame.effects.z);
		number("darknessLightFactor", () -> this.frame.effects.w);
		number("screenBrightness", () -> this.frame.gamma);
		number("currentColorSpace", () -> 0.0);
		truth("firstPersonCamera", () -> this.frame.cameraView == 0);
	}

	private static double fraction(double value) {
		return Math.min(value - Math.floor(value), Math.nextDown(1.0F));
	}

	private void player() {
		number("heldItemId", () -> this.game.heldItem(false));
		number("heldItemId2", () -> this.game.heldItem(true));
		number("heldBlockLightValue", () -> this.frame.heldLight.x);
		number("heldBlockLightValue2", () -> this.frame.heldLight.y);
		this.game.player(this::number, this::vector);
	}

	private void world() {
		number("worldTime", () -> (int) this.frame.worldTime);
		number("worldDay", () -> this.frame.worldDay);
		number("bedrockLevel", () -> this.frame.worldBounds.x);
		number("heightLimit", () -> this.frame.worldBounds.y);
		number("seaLevel", () -> this.frame.worldBounds.z);
		truth("hasSkylight", () -> (this.frame.dimensionFlags & FrameData.DIMENSION_SKY_LIGHT) != 0);
		truth("hasCeiling", () -> (this.frame.dimensionFlags & FrameData.DIMENSION_CEILING) != 0);
		this.known.put("currentDate", component -> switch (component) {
			case 0 -> LocalDateTime.now().getYear();
			case 1 -> LocalDateTime.now().getMonthValue();
			default -> LocalDateTime.now().getDayOfMonth();
		});
		this.known.put("currentTime", component -> switch (component) {
			case 0 -> LocalDateTime.now().getHour();
			case 1 -> LocalDateTime.now().getMinute();
			default -> LocalDateTime.now().getSecond();
		});
		this.game.world(this::number);
	}

	/** A name in a formula: a uniform, a part of one, or a constant. */
	private @Nullable Expression find(String name) {
		Expression whole = whole(name);
		if (whole != null) {
			return whole;
		}
		int dot = name.indexOf('.');
		if (dot > 0) {
			Expression of = whole(name.substring(0, dot));
			int part = part(name.substring(dot + 1));
			return of == null || part < 0 ? null : component -> of.at(part);
		}
		return GameState.constant(name);
	}

	private @Nullable Expression whole(String name) {
		Formula formula = this.formulas.get(name);
		return formula != null ? formula.parse() : this.known.get(name);
	}

	/** {@code x}, {@code r} or {@code 0}, or an element of a matrix, {@code 2.0} or {@code 2.x}: the column comes first, whatever OptiFine's documentation says. */
	private static int part(String text) {
		if (text.length() == 3 && text.charAt(1) == '.') {
			int column = "0123".indexOf(text.charAt(0));
			int row = part(text.substring(2));
			return column < 0 || row < 0 ? -1 : column * 4 + row;
		}
		int at = text.length() == 1 ? "xyzwrgba0123".indexOf(text.charAt(0)) : -1;
		return at < 0 ? -1 : at % 4;
	}

	// ---------------------------------------------------------------- every frame

	private double shadowAngle() {
		return this.sunAngle < 0.5 ? this.sunAngle : this.sunAngle - 0.5;
	}

	/** The game's reversed depth, 1 at the near plane and 0 far away, as OpenGL had it: -1 and 1. */
	private static void openGl(Matrix4f from, Matrix4f to) {
		to.set(from);
		to.m02(from.m03() - 2.0F * from.m02()).m12(from.m13() - 2.0F * from.m12()).m22(from.m23() - 2.0F * from.m22()).m32(from.m33() - 2.0F * from.m32()).determineProperties();
	}

	@Override
	public void begin(FrameData frame) {
		this.frame = frame;
		this.count++;
		this.clock += frame.deltaTime;
		boolean jumped = !this.started || frame.historyReset;
		this.previousView.set(this.view);
		this.previousProjection.set(this.projection);
		this.previousFarProjection.set(this.farProjection);
		this.previousCamera.set(this.camera);

		CameraRenderState state = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
		// what the game has on top of its projection is the bobbing of a walking player: it moves the camera
		Matrix4f clean = new Matrix4f(state.projectionMatrix);
		Matrix4f bobbing = clean.invert(new Matrix4f()).mul(frame.projection);
		openGl(clean, this.projection);
		this.projection.invert(this.projectionInverse);
		farLand();
		bobbing.mul(frame.view, this.view);
		this.view.invert(this.viewInverse);
		this.handView.set(frame.view);
		this.handView.invert(this.handViewInverse);
		openGl(frame.handProjection, this.handProjection);
		this.handProjection.scaleLocal(1.0F, 1.0F, (float) FramePlan.HAND_DEPTH);
		this.handProjection.invert(this.handProjectionInverse);
		this.camera.set(frame.cameraX, frame.cameraY, frame.cameraZ);
		if (jumped) {
			this.previousView.set(this.view);
			this.previousProjection.set(this.projection);
			this.previousFarProjection.set(this.farProjection);
			this.previousCamera.set(this.camera);
		}
		if (jumped || this.camera.distance(this.previousCamera) > JUMP || Math.abs(this.camera.x - this.shift.x) > WRAP || Math.abs(this.camera.z - this.shift.z) > WRAP) {
			this.shift.set(Math.rint(this.camera.x / WRAP) * WRAP, 0.0, Math.rint(this.camera.z / WRAP) * WRAP);
		}

		double angle = this.game.sunAngle();
		this.sunAngle = angle + 0.25 - Math.floor(angle + 0.25);
		Matrix4f turned = new Matrix4f(this.view).rotateY((float) Math.toRadians(-90.0)).rotateZ(this.tilt).rotateX((float) (angle * 2.0 * Math.PI));
		turned.transformDirection(0.0F, FAR_AWAY, 0.0F, this.sun);
		this.sun.negate(this.moon);
		this.view.transformDirection(0.0F, FAR_AWAY, 0.0F, this.up);
		this.view.transformDirection(frame.endFlash.x * FAR_AWAY, frame.endFlash.y * FAR_AWAY, frame.endFlash.z * FAR_AWAY, this.endFlash);

		this.wetness = towards(this.wetness, frame.rain, frame.rain > this.wetness ? this.wetHalf : this.dryHalf, jumped);
		for (int i = 0; i < 2; i++) {
			this.brightness[i] = towards(this.brightness[i], frame.cameraLight.get(i) * 240.0, this.brightnessHalf, jumped);
		}
		light();
		this.started = true;
	}

	/** The planes as Iris has them: packs put the two depths together with them, and some measure fog in them. */
	private void farLand() {
		double side = Math.tan(Math.toRadians(35.0));
		double aspect = (double) this.frame.width / Math.max(1, this.frame.height);
		this.farNearPlane = (float) Math.max(0.5, GameState.renderDistance() * 0.2 / Math.sqrt(1.0 + side * side * (aspect * aspect + 1.0)));
		this.farFarPlane = (float) ((this.frame.farDistance + 512.0) * Math.sqrt(2.0));
		float depth = this.farFarPlane - this.farNearPlane;
		this.farProjection.set(this.projection).m22(-(this.farFarPlane + this.farNearPlane) / depth).m32(-2.0F * this.farFarPlane * this.farNearPlane / depth);
		this.farProjection.invert(this.farProjectionInverse);
	}

	/** {@code half}: the seconds after which half of the way is done. */
	private double towards(double from, double to, double half, boolean jumped) {
		return jumped || half <= 0.0 ? to : to + (from - to) * Math.pow(2.0, -this.frame.deltaTime / half);
	}

	/** The view from the sun or the moon. Packs bend the map on their own, so it has to be exactly this. */
	private void light() {
		double angle = shadowAngle() - 0.25;
		this.shadowView.translation(0.0F, 0.0F, -FAR_AWAY).rotateX((float) Math.toRadians(90.0)).rotateZ((float) (-2.0 * Math.PI * angle)).rotateX(this.tilt);
		if (this.shadowStep > 0.0) {
			// moves with the world from step to step, not with the camera
			double half = this.shadowStep / 2.0;
			this.shadowView.translate((float) (this.camera.x % this.shadowStep - half), (float) (this.camera.y % this.shadowStep - half), (float) (this.camera.z % this.shadowStep - half));
		}
		this.shadowView.invert(this.shadowViewInverse);
		if (this.shadowFov > 0.0) {
			this.shadowProjection.setPerspective((float) Math.toRadians(this.shadowFov), 1.0F, (float) this.shadowNear, (float) this.shadowFar);
		} else {
			float side = (float) this.shadowDistance;
			this.shadowProjection.setOrtho(-side, side, -side, side, (float) this.shadowNear, (float) this.shadowFar);
		}
		this.shadowProjection.invert(this.shadowProjectionInverse);
	}

	@Override
	public void shadow(FrameData frame, Matrix4f view, Matrix4f projection) {
		view.set(this.shadowView);
		// depth from 0 to 1 instead of -1 to 1
		projection.set(this.shadowProjection);
		projection.m02((projection.m02() + projection.m03()) * 0.5F).m12((projection.m12() + projection.m13()) * 0.5F).m22((projection.m22() + projection.m23()) * 0.5F)
			.m32((projection.m32() + projection.m33()) * 0.5F).determineProperties();
	}

	@Override
	public void write(FrameData frame, ByteBuffer block, int offset) {
		if (this.slots == null) {
			this.slots = slots();
		}
		for (Slot slot : this.slots) {
			write(slot, block, offset - FrameData.SIZE);
		}
	}

	private List<Slot> slots() {
		List<Slot> out = new ArrayList<>();
		for (UniformLayout.Entry entry : this.layout.entries()) {
			Expression value = entry.count() == 0 ? whole(entry.name()) : null;
			if (value != null) {
				out.add(new Slot(entry, value));
			} else {
				this.missing.add(entry.name());
			}
		}
		if (!this.missing.isEmpty()) {
			LumarisClient.LOGGER.info("[Lumaris] Uniforms of this pack that stay 0, most are of other mods: {}", this.missing);
		}
		return out;
	}

	private static void write(Slot slot, ByteBuffer block, int shift) {
		String type = slot.entry.type();
		int at = slot.entry.offset() + shift;
		if (type.startsWith("mat")) {
			int size = type.charAt(3) - '0';
			for (int column = 0; column < size; column++) {
				for (int row = 0; row < size; row++) {
					block.putFloat(at + column * 16 + row * 4, (float) slot.value.at(column * 4 + row));
				}
			}
			return;
		}
		int size = Character.isDigit(type.charAt(type.length() - 1)) ? type.charAt(type.length() - 1) - '0' : 1;
		boolean whole = type.startsWith("i") || type.startsWith("u");
		boolean truth = type.startsWith("b");
		for (int i = 0; i < size; i++) {
			double value = slot.value.at(i);
			if (truth) {
				block.putInt(at + i * 4, value != 0.0 ? 1 : 0);
			} else if (whole) {
				block.putInt(at + i * 4, (int) value);
			} else {
				block.putFloat(at + i * 4, (float) value);
			}
		}
	}
}
