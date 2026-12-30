package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.PlayerState;
import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/** Descriptor set 0: the frame uniforms and the state of the player, for a pack that traces rays also the scene, the block atlas and the textures of models. */
final class FrameSet {
	/** Uniform blocks in one set. */
	static final int UNIFORM_BLOCKS = 2;
	final long layout;
	private final VkDevice vk;
	private final List<Runnable> destroyers;
	private final int uniformBytes;
	/** Where the state of the player starts in the buffer. */
	private final int playerOffset;
	private final long uniformBuffer;
	private final @Nullable RayScene rays;
	/** The scene for rays has models. */
	private final boolean models;
	private final long sampler;
	/** Sets the GPU is done with: with models in the scene every frame has its own, for their textures. */
	private final ArrayDeque<Long> free = new ArrayDeque<>();
	/** The scene that the set names, 0 if the set has to be made anew. */
	private long scene;
	private long set;

	FrameSet(VulkanDevice device, List<Runnable> destroyers, int uniformBytes, @Nullable RayScene rays, boolean models) {
		this.vk = device.vkDevice();
		this.destroyers = destroyers;
		this.uniformBytes = uniformBytes;
		// no GPU asks for more than 256
		this.playerOffset = (uniformBytes + 255) / 256 * 256;
		this.uniformBuffer = PackBuffer.gpu(device, this.playerOffset + PlayerState.SIZE, PackBuffer.UNIFORMS).until(destroyers).handle();
		this.rays = rays;
		this.models = models;
		if (rays == null) {
			this.sampler = 0L;
		} else {
			long sampler = VkBridge.createSampler(this.vk, true, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, VK_LOD_CLAMP_NONE);
			destroyers.add(() -> vkDestroySampler(this.vk, sampler, null));
			this.sampler = sampler;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int[] types = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR,
				VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, VK_DESCRIPTOR_TYPE_SAMPLER};
			int count = models ? types.length : rays != null ? 3 : 1;
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(count + 1, stack);
			for (int i = 0; i < count; i++) {
				bindings.get(i).binding(i).descriptorType(types[i]).descriptorCount(types[i] == VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE ? RayVolume.TEXTURES : 1)
					.stageFlags(VK_SHADER_STAGE_ALL);
			}
			bindings.get(count).binding(PlayerState.BINDING).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_ALL);
			this.layout = Descriptors.setLayout(this.vk, destroyers, bindings);
		}
	}

	/** Of this frame, for binding. */
	long handle() {
		return this.set;
	}

	/** {@code pool} was reset, and the block atlas may be another one. */
	void recreate(long pool) {
		if (this.rays != null) {
			// beginFrame makes one, with the block atlas there is now
			this.scene = 0L;
			return;
		}
		this.set = Descriptors.allocate(this.vk, pool, this.layout);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			writeUniforms(stack);
		}
	}

	/** After the scene for rays was updated for this frame: another set if it is another scene or has models. */
	void beginFrame() {
		if (this.models || this.scene != this.rays.handle()) {
			next();
		}
	}

	void upload(VkCommandBuffer cmd, ByteBuffer frameBytes) {
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, 0, frameBytes);
	}

	void uploadPlayer(VkCommandBuffer cmd, ByteBuffer state) {
		vkCmdUpdateBuffer(cmd, this.uniformBuffer, this.playerOffset, state);
	}

	/** Unused places in the array of textures hold the block atlas: none may be empty. */
	private void next() {
		long old = this.set;
		if (old != 0L) {
			this.rays.later(() -> this.free.add(old));
		}
		this.scene = this.rays.handle();
		Long free = this.free.poll();
		if (free != null) {
			this.set = free;
		} else {
			long pool = Descriptors.pool(this.vk, this.destroyers, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, UNIFORM_BLOCKS,
				KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
				VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, RayVolume.TEXTURES, VK_DESCRIPTOR_TYPE_SAMPLER, 1);
			this.set = Descriptors.allocate(this.vk, pool, this.layout);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			writeUniforms(stack);
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(this.models ? 4 : 2, stack);
			writes.get(0).sType$Default().dstSet(this.set).dstBinding(1).descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
				.descriptorCount(1).pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default()
					.pAccelerationStructures(stack.longs(this.scene)));
			Descriptors.texture(stack, writes.get(1), this.set, 2, RayScene.atlasView(), this.sampler);
			if (this.models) {
				List<Long> textures = this.rays.modelTextures();
				VkDescriptorImageInfo.Buffer images = VkDescriptorImageInfo.calloc(RayVolume.TEXTURES, stack);
				for (int i = 0; i < RayVolume.TEXTURES; i++) {
					images.get(i).imageView(i < textures.size() ? textures.get(i) : RayScene.atlasView()).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
				}
				writes.get(2).sType$Default().dstSet(this.set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)
					.descriptorCount(RayVolume.TEXTURES).pImageInfo(images);
				Descriptors.sampler(stack, writes.get(3), this.set, 4, this.sampler);
			}
			vkUpdateDescriptorSets(this.vk, writes, null);
		}
	}

	private void writeUniforms(MemoryStack stack) {
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(UNIFORM_BLOCKS, stack);
		Descriptors.uniforms(stack, writes.get(0), this.set, 0, this.uniformBuffer, 0, this.uniformBytes);
		Descriptors.uniforms(stack, writes.get(1), this.set, PlayerState.BINDING, this.uniformBuffer, this.playerOffset, PlayerState.SIZE);
		vkUpdateDescriptorSets(this.vk, writes, null);
	}
}
