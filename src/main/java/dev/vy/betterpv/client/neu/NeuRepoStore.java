package dev.vy.betterpv.client.neu;

import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Disk publish/recovery for the NEU repo cache.
 *
 * <p>Windows cannot replace a non-empty directory with {@code Files.move(..., REPLACE_EXISTING)}
 * ({@code DirectoryNotEmptyException} / {@code FileAlreadyExistsException}). Publishing therefore
 * renames the live tree aside to a free name, then renames the staged tree into place. Readers
 * always see either the old or the new {@code repo/} directory, never a half-copied mix.
 *
 * <p>An exclusive file lock coordinates multiple Minecraft processes that share
 * {@code ~/.betterpv/neu-repo} (including Sandboxie boxes with {@code OpenFilePath} to that folder).
 * A per-path JVM mutex wraps the file lock so same-process threads do not hit
 * {@code OverlappingFileLockException}.
 */
final class NeuRepoStore {
	private static final String LOCK_NAME = "repo.lock";
	private static final String STAGING_NAME = "repo.next";
	private static final String BACKUP_NAME = "repo.prev";
	private static final String LIVE_NAME = "repo";
	private static final ConcurrentHashMap<String, Object> JVM_LOCKS = new ConcurrentHashMap<>();

	private NeuRepoStore() {
	}

	static Path liveRoot(Path base) {
		return base.resolve(LIVE_NAME);
	}

	static Path stagingRoot(Path base) {
		return base.resolve(STAGING_NAME);
	}

	static Path backupRoot(Path base) {
		return base.resolve(BACKUP_NAME);
	}

	static boolean isValidRepoContent(Path root) {
		if (root == null) return false;
		try {
			return RepositoryArchive.isPlainDirectory(root.resolve("items"))
				&& RepositoryArchive.isPlainDirectory(root.resolve("constants"));
		} catch (IOException invalid) {
			return false;
		}
	}

	static <T> T withExclusiveLock(Path base, Callable<T> action) throws Exception {
		Files.createDirectories(base);
		if (!RepositoryArchive.isPlainDirectory(base)) throw new IOException("Unsafe NEU cache directory");
		Path lockPath = base.resolve(LOCK_NAME).toAbsolutePath().normalize();
		Object jvmLock = JVM_LOCKS.computeIfAbsent(lockPath.toString(), ignored -> new Object());
		synchronized (jvmLock) {
			try (FileChannel channel = FileChannel.open(
				lockPath,
				StandardOpenOption.CREATE,
				StandardOpenOption.WRITE,
				LinkOption.NOFOLLOW_LINKS
			);
				FileLock lock = channel.lock()) {
				return action.call();
			}
		}
	}

	static void withExclusiveLock(Path base, LockAction action) throws Exception {
		withExclusiveLock(base, () -> {
			action.run();
			return null;
		});
	}

	@FunctionalInterface
	interface LockAction {
		void run() throws Exception;
	}

	/**
	 * Publish {@code source} as the live {@code repo/} tree. Stages under {@code repo.next} first,
	 * then renames live {@code repo} -> {@code repo.prev} and {@code repo.next} -> {@code repo}.
	 * Never copies into a live tree that readers may be using.
	 */
	static void promote(Path source, Path base) throws IOException {
		Path live = liveRoot(base);
		Path staging = stagingRoot(base);
		Path backup = backupRoot(base);
		Files.createDirectories(base);

		if (!source.equals(staging)) {
			deleteRecursive(staging);
			moveToAbsent(source, staging);
		}
		if (!isValidRepoContent(staging)) {
			deleteRecursive(staging);
			throw new IOException("Staged NEU-REPO missing items/constants");
		}

		if (isValidRepoContent(live)) {
			moveToAbsent(live, backup);
		} else {
			deleteRecursive(live);
		}

		try {
			moveToAbsent(staging, live);
		} catch (IOException publishFailed) {
			if (isValidRepoContent(backup) && !Files.exists(live)) {
				try {
					moveToAbsent(backup, live);
				} catch (IOException restoreFailed) {
					publishFailed.addSuppressed(restoreFailed);
				}
			}
			throw publishFailed;
		}
		deleteRecursive(backup);
		deleteRecursive(staging);
	}

	/**
	 * Recover from an interrupted publish. Prefer {@code repo.prev} (last known good) over
	 * {@code repo.next} (may be newer but unfinished from a reader's perspective after a crash
	 * mid-rename; both trees are complete directories when present).
	 */
	static boolean recover(Path base) {
		Path live = liveRoot(base);
		Path staging = stagingRoot(base);
		Path backup = backupRoot(base);
		try {
			if (isValidRepoContent(live)) {
				return true;
			}
			if (isValidRepoContent(backup)) {
				if (Files.exists(live)) {
					deleteRecursive(live);
				}
				moveToAbsent(backup, live);
				deleteRecursive(staging);
				return isValidRepoContent(live);
			}
			if (isValidRepoContent(staging)) {
				if (Files.exists(live)) {
					deleteRecursive(live);
				}
				moveToAbsent(staging, live);
				return isValidRepoContent(live);
			}
		} catch (IOException exception) {
			BetterPV.LOGGER.warn("Failed recovering interrupted NEU-REPO swap", exception);
		}
		return false;
	}

	/** Rename within the same cache filesystem. A failed rename leaves the source in place. */
	static void moveToAbsent(Path source, Path target) throws IOException {
		if (source.equals(target)) return;
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) deleteRecursive(target);
		for (int attempt = 0; ; attempt++) {
			try {
				Files.move(source, target);
				return;
			} catch (AccessDeniedException locked) {
				// Windows can temporarily deny a rename while another process inspects the directory.
				if (attempt == 3) throw locked;
				try {
					Thread.sleep(25L << attempt);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw locked;
				}
			}
		}
	}

	static void deleteRecursive(Path root) throws IOException {
		if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				if (RepositoryArchive.isPlainDirectory(dir)) return FileVisitResult.CONTINUE;
				// Unlink directory redirects, including Windows junctions, without visiting their target.
				Files.deleteIfExists(dir);
				return FileVisitResult.SKIP_SUBTREE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
