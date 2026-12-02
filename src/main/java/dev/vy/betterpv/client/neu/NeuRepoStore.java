package dev.vy.betterpv.client.neu;

import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
		return root != null
			&& Files.isDirectory(root.resolve("items"))
			&& Files.isDirectory(root.resolve("constants"));
	}

	static <T> T withExclusiveLock(Path base, Callable<T> action) throws Exception {
		Files.createDirectories(base);
		Path lockPath = base.resolve(LOCK_NAME).toAbsolutePath().normalize();
		Object jvmLock = JVM_LOCKS.computeIfAbsent(lockPath.toString(), ignored -> new Object());
		synchronized (jvmLock) {
			try (FileChannel channel = FileChannel.open(
				lockPath,
				StandardOpenOption.CREATE,
				StandardOpenOption.WRITE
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

		deleteRecursive(backup);
		boolean hadLive = Files.exists(live);
		if (hadLive) {
			if (!isValidRepoContent(live)) {
				deleteRecursive(live);
				hadLive = false;
			} else {
				moveToAbsent(live, backup);
			}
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

	/**
	 * Move {@code source} to {@code target} where {@code target} must not already exist as a
	 * non-empty directory. On Windows this is the reliable rename path; copy+delete is only a
	 * fallback when the rename itself fails (cross-volume, locks).
	 */
	static void moveToAbsent(Path source, Path target) throws IOException {
		if (source.equals(target)) {
			return;
		}
		if (Files.exists(target)) {
			deleteRecursive(target);
		}
		try {
			Files.move(source, target);
			return;
		} catch (IOException moveFailed) {
			BetterPV.LOGGER.debug("Directory move failed, copying instead: {} -> {}", source, target, moveFailed);
		}
		copyDirectory(source, target);
		deleteRecursive(source);
		if (!Files.exists(target)) {
			throw new IOException("Failed to publish directory to " + target);
		}
	}

	static void copyDirectory(Path source, Path target) throws IOException {
		Files.createDirectories(target);
		Files.walkFileTree(source, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				Path dest = target.resolve(source.relativize(dir).toString());
				Files.createDirectories(dest);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Path dest = target.resolve(source.relativize(file).toString());
				Files.createDirectories(dest.getParent());
				Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	static void deleteRecursive(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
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
