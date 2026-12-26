package io.github.sn4rmy.lumaris.ui;

import io.github.sn4rmy.lumaris.LumarisClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** Notices changes in a folder and in the folders directly inside. */
final class FolderWatcher implements AutoCloseable {
	private final Path folder;
	private final WatchService service;

	private FolderWatcher(Path folder) throws IOException {
		this.folder = folder;
		this.service = folder.getFileSystem().newWatchService();
		try {
			watchAll();
		} catch (IOException | UncheckedIOException e) {
			this.service.close();
			throw e;
		}
	}

	/** Null if the folder cannot be watched. */
	static @Nullable FolderWatcher open(Path folder) {
		try {
			return new FolderWatcher(folder);
		} catch (IOException | UncheckedIOException e) {
			LumarisClient.LOGGER.warn("[Lumaris] Cannot watch {}: {}", folder, e.getMessage());
			return null;
		}
	}

	private void watchAll() throws IOException {
		watch(this.folder);
		try (Stream<Path> children = Files.list(this.folder)) {
			for (Path child : (Iterable<Path>) children::iterator) {
				if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
					watch(child);
				}
			}
		}
	}

	/** Harmless for a folder that is watched already. */
	private void watch(Path path) throws IOException {
		path.register(this.service, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE, StandardWatchEventKinds.ENTRY_MODIFY);
	}

	/** Whether anything changed since the last call. */
	boolean poll() {
		boolean changed = false;
		try {
			for (WatchKey key = this.service.poll(); key != null; key = this.service.poll()) {
				changed |= !key.pollEvents().isEmpty();
				key.reset();
			}
			if (changed) {
				watchAll();
			}
		} catch (ClosedWatchServiceException | IOException | UncheckedIOException e) {
			// a folder that went away meanwhile; the next change tries again
			LumarisClient.LOGGER.debug("[Lumaris] Watching {}: {}", this.folder, e.getMessage());
		}
		return changed;
	}

	@Override
	public void close() {
		try {
			this.service.close();
		} catch (IOException e) {
			LumarisClient.LOGGER.debug("[Lumaris] Closing the watcher of {}: {}", this.folder, e.getMessage());
		}
	}
}
