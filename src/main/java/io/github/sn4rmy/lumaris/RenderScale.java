package io.github.sn4rmy.lumaris;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import io.github.sn4rmy.lumaris.mixin.GameRendererAccessor;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import net.minecraft.client.renderer.GameRenderer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;

/**
 * Has the game draw the level smaller than the window: from just before {@code renderLevel} until the pack runs, the game's main target and
 * the hand's depth target are small ones of ours. Everything the game puts on top afterwards has the window's size. Render thread only.
 */
public final class RenderScale {
	private static @Nullable RenderTarget scene;
	private static @Nullable RenderTarget hand;
	/** The game's own targets while ours are in their place. */
	private static @Nullable RenderTarget display;
	private static @Nullable RenderTarget displayHand;

	private RenderScale() {
	}

	/** The game is about to draw the level into the window's image. */
	public static void begin(GameRenderer renderer, Upscaling mode) {
		RenderTarget main = renderer.mainRenderTarget();
		if (mode == Upscaling.OFF || display != null || main.getColorTexture() == null || main.getDepthTexture() == null) {
			free();
			return;
		}
		int width = mode.renderSize(main.width);
		int height = mode.renderSize(main.height);
		GameRendererAccessor game = (GameRendererAccessor) renderer;
		RenderTarget mainHand = game.lumaris$hud3DTarget();
		if (scene == null || hand == null || scene.width != width || scene.height != height) {
			free();
			scene = new TextureTarget("Lumaris scene", width, height, main.getColorTexture().getFormat(), main.getDepthTexture().getFormat());
			hand = new TextureTarget("Lumaris hand depth", width, height, null, mainHand.getDepthTexture().getFormat());
		}
		display = main;
		displayHand = mainHand;
		game.lumaris$setMainRenderTarget(scene);
		game.lumaris$setHud3DTarget(hand);
	}

	/** Gives the game its own targets back. */
	public static void end(GameRenderer renderer) {
		if (display != null && displayHand != null) {
			GameRendererAccessor game = (GameRendererAccessor) renderer;
			game.lumaris$setMainRenderTarget(display);
			game.lumaris$setHud3DTarget(displayHand);
			display = null;
			displayHand = null;
		}
	}

	/** The game's image of the window's size, whatever the level is being drawn into. */
	public static RenderTarget display(GameRenderer renderer) {
		return display != null ? display : renderer.mainRenderTarget();
	}

	/** For a frame whose pack did not finish it: shows what there is. */
	static void stretch(VulkanDevice device, RenderTarget from, RenderTarget to) {
		VulkanCommandEncoder encoder = VkBridge.encoder(device);
		VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBridge.fullBarrier(cmd);
			VkBridge.blit(cmd, stack, ((VulkanGpuTexture) from.getColorTexture()).vkImage(), from.width, from.height,
				((VulkanGpuTexture) to.getColorTexture()).vkImage(), to.width, to.height, false);
			VkBridge.fullBarrier(cmd);
		}
		VkBridge.check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		encoder.execute(cmd);
	}

	/** Frees the small targets unless the game is drawing into them. */
	static void free() {
		if (display != null) {
			return;
		}
		if (scene != null) {
			scene.destroyBuffers();
			scene = null;
		}
		if (hand != null) {
			hand.destroyBuffers();
			hand = null;
		}
	}
}
