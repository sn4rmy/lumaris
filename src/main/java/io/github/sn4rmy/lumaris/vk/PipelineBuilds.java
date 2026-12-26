package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.ShaderInterface;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongConsumer;
import org.lwjgl.vulkan.VkDevice;

import static org.lwjgl.vulkan.VK10.vkDestroyPipeline;

/**
 * The slow part of loading a pack, on a few threads at once: GLSL to SPIR-V ({@link ShaderCompiler#compileAhead}) and pipelines. All the rest
 * stays on the game's thread. It takes the pipelines in the order it asked for them, so a broken pack names the same problem every time.
 */
final class PipelineBuilds implements AutoCloseable {
	interface Build {
		/** On another thread: only reads what the game's thread has set up. */
		long create() throws PackError;
	}

	private record Pending(Future<Long> pipeline, LongConsumer taker) {}

	/** More hardly help: everything then waits for the longest shader. */
	private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 4);

	final ExecutorService threads = Executors.newFixedThreadPool(THREADS, Thread.ofPlatform().daemon().name("Lumaris pack loading ", 1).factory());
	private final VkDevice vk;
	private final List<Runnable> destroyers;
	private final Deque<Pending> pending = new ArrayDeque<>();
	private final List<Runnable> afterwards = new ArrayList<>();

	/** {@code destroyers}: get the pipelines that are done. */
	PipelineBuilds(VkDevice vk, List<Runnable> destroyers) {
		this.vk = vk;
		this.destroyers = destroyers;
	}

	/** The compiled and checked program, there for as long as pipelines are being made of it. */
	ProgramStages stages(Program program, ShaderCompiler compiler, ShaderInterface shaders) throws PackError {
		ProgramStages stages = ProgramStages.compile(this.vk, program, compiler, shaders);
		afterwards(stages::close);
		return stages;
	}

	/** Runs when no pipeline is being made any more. */
	void afterwards(Runnable cleanup) {
		this.afterwards.add(cleanup);
	}

	/** {@code taker} gets the pipeline in {@link #finish}, on the game's thread. */
	void add(Build build, LongConsumer taker) {
		this.pending.add(new Pending(this.threads.submit(build::create), taker));
	}

	/** Waits for the pipelines and hands them over. */
	void finish() throws PackError {
		while (!this.pending.isEmpty()) {
			long pipeline = ShaderCompiler.await(this.pending.getFirst().pipeline);
			this.destroyers.add(() -> vkDestroyPipeline(this.vk, pipeline, null));
			this.pending.removeFirst().taker.accept(pipeline);
		}
	}

	/**
	 * After an error there is still work: what has not begun is dropped, what runs is waited for, because the layouts, render passes and
	 * modules it uses are freed next.
	 */
	@Override
	public void close() {
		this.threads.shutdownNow();
		this.threads.close();
		for (Pending left : this.pending) {
			if (left.pipeline.state() == Future.State.SUCCESS) {
				vkDestroyPipeline(this.vk, left.pipeline.resultNow(), null);
			}
		}
		this.pending.clear();
		this.afterwards.forEach(Runnable::run);
	}
}
