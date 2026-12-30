package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.entity.EntityCapture.Draw;
import io.github.sn4rmy.lumaris.entity.EntityPipelines.Kind;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import io.github.sn4rmy.lumaris.shadow.ShadowEntities;
import java.util.ArrayList;
import java.util.List;

/**
 * The game's models of one frame, by what the pack does with them. Filled in the order of the methods while the game draws the frame,
 * emptied at its end: the game's buffers behind them are only good for this frame.
 */
public final class FrameModels {
	List<Draw> opaque = List.of();
	List<Draw> translucent = List.of();
	/** For the shadow map only: models the camera does not see, and the player skins it does. */
	private List<Draw> unseen = List.of();
	private List<Draw> skins = List.of();
	/** For rays: all models, seen or not, and the camera's own entity in first person. */
	List<Draw> rays = List.of();
	List<Draw> raySelf = List.of();
	List<Draw> hand = List.of();
	List<Draw> translucentHand = List.of();

	FrameModels() {
	}

	/** Models that the camera does not see. */
	public void unseen(ShadowEntities.Models models) {
		this.unseen = models.shadow();
		this.rays = models.rays();
		this.raySelf = models.self();
	}

	/** The level's models, recorded with {@link PackRuntime#worldTakes()}. */
	public void level(List<Draw> draws) {
		this.opaque = only(draws, false);
		this.translucent = only(draws, true);
	}

	/** Player skins among the level's models, which the game draws as translucent: opaque casters in the shadow map. */
	public void skins(List<Draw> draws) {
		this.skins = draws;
	}

	/** The level's models once more, for rays. */
	public void rays(List<Draw> draws) {
		this.rays = join(this.rays, draws);
	}

	/** The game draws the level's translucent models after all (the world slot did not take the frame): the pack must not. */
	public void dropTranslucent() {
		this.translucent = List.of();
	}

	/** The game draws the opaque models itself, and then what lies on them too: the patterns of banners and glowing eyes. */
	public void dropOverlays() {
		this.translucent = this.translucent.stream().filter(draw -> draw.kind() != Kind.PATTERN && draw.kind().part != ModelPart.EYES).toList();
	}

	/** The hand's models, recorded with {@link PackRuntime#handTakes()}. Returns true if there are opaque ones, for {@link PackRuntime#recordHand}. */
	public boolean hand(List<Draw> draws) {
		this.hand = only(draws, false);
		this.translucentHand = only(draws, true);
		return !this.hand.isEmpty();
	}

	public void clear() {
		this.opaque = this.translucent = this.unseen = this.skins = this.rays = this.raySelf = this.hand = this.translucentHand = List.of();
	}

	/** Everything the shadow map shows. */
	List<Draw> casters() {
		return join(join(this.opaque, this.skins), this.unseen);
	}

	private static List<Draw> only(List<Draw> draws, boolean translucent) {
		return draws.stream().filter(draw -> draw.kind().translucent == translucent).toList();
	}

	private static List<Draw> join(List<Draw> a, List<Draw> b) {
		List<Draw> all = new ArrayList<>(a);
		all.addAll(b);
		return all;
	}
}
