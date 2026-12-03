package dev.vy.betterpv.client.neu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class NeuRepoStoreTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	@Test
	public void promoteReplacesExistingLiveTreeWithoutCopyingIntoIt() throws Exception {
		Path base = temp.newFolder("neu-repo").toPath();
		Path live = NeuRepoStore.liveRoot(base);
		writeRepo(live, "old");
		Path incoming = base.resolve("incoming");
		writeRepo(incoming, "new");

		NeuRepoStore.promote(incoming, base);

		assertEquals("new", readMarker(live));
		assertFalse(Files.exists(NeuRepoStore.stagingRoot(base)));
		assertFalse(Files.exists(NeuRepoStore.backupRoot(base)));
		assertFalse(Files.exists(incoming));
	}

	@Test
	public void recoverPrefersBackupOverStaging() throws Exception {
		Path base = temp.newFolder("neu-repo").toPath();
		writeRepo(NeuRepoStore.backupRoot(base), "backup");
		writeRepo(NeuRepoStore.stagingRoot(base), "staging");

		assertTrue(NeuRepoStore.recover(base));
		assertEquals("backup", readMarker(NeuRepoStore.liveRoot(base)));
		assertFalse(Files.exists(NeuRepoStore.stagingRoot(base)));
	}

	@Test
	public void recoverUsesStagingWhenBackupMissing() throws Exception {
		Path base = temp.newFolder("neu-repo").toPath();
		writeRepo(NeuRepoStore.stagingRoot(base), "staging");

		assertTrue(NeuRepoStore.recover(base));
		assertEquals("staging", readMarker(NeuRepoStore.liveRoot(base)));
	}

	@Test
	public void moveToAbsentSucceedsWhenDestinationAlreadyExistsAsDirectory() throws Exception {
		Path base = temp.newFolder("move").toPath();
		Path src = base.resolve("src");
		Path dst = base.resolve("dst");
		writeRepo(src, "src");
		Files.createDirectories(dst.resolve("constants"));
		Files.writeString(dst.resolve("constants").resolve("stale.json"), "{}", StandardCharsets.UTF_8);

		NeuRepoStore.moveToAbsent(src, dst);

		assertEquals("src", readMarker(dst));
		assertFalse(Files.exists(src));
	}

	@Test
	public void exclusiveLockSerializesConcurrentPublishers() throws Exception {
		Path base = temp.newFolder("lock").toPath();
		CountDownLatch firstInside = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		AtomicInteger overlapping = new AtomicInteger();
		AtomicInteger inside = new AtomicInteger();
		AtomicReference<Exception> failure = new AtomicReference<>();

		Thread first = new Thread(() -> {
			try {
				NeuRepoStore.withExclusiveLock(base, () -> {
					inside.incrementAndGet();
					firstInside.countDown();
					if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
						throw new IllegalStateException("release timeout");
					}
					inside.decrementAndGet();
				});
			} catch (Exception exception) {
				failure.set(exception);
			}
		}, "neu-lock-first");

		Thread second = new Thread(() -> {
			try {
				if (!firstInside.await(5, TimeUnit.SECONDS)) {
					throw new IllegalStateException("first timeout");
				}
				NeuRepoStore.withExclusiveLock(base, () -> {
					if (inside.get() != 0) {
						overlapping.incrementAndGet();
					}
				});
			} catch (Exception exception) {
				failure.set(exception);
			}
		}, "neu-lock-second");

		first.start();
		second.start();
		assertTrue(firstInside.await(5, TimeUnit.SECONDS));
		releaseFirst.countDown();
		first.join(5_000L);
		second.join(5_000L);
		if (failure.get() != null) {
			throw failure.get();
		}
		assertEquals(0, overlapping.get());
	}

	@Test
	public void lockedFileInLiveTreeDoesNotLeavePartialLiveCopy() throws Exception {
		Path base = temp.newFolder("locked").toPath();
		Path live = NeuRepoStore.liveRoot(base);
		writeRepo(live, "old");
		Path locked = live.resolve("constants").resolve("hotmlayout.json");
		Path incoming = base.resolve("incoming");
		writeRepo(incoming, "new");

		boolean promoted = false;
		try (RandomAccessFile raf = new RandomAccessFile(locked.toFile(), "rw")) {
			raf.getChannel().lock();
			try {
				NeuRepoStore.promote(incoming, base);
				promoted = true;
			} catch (IOException expected) {
				// Windows can reject a move or copy of a locked file; Linux can rename it.
			}
		}

		if (promoted) {
			assertCompleteRepo(live, "new");
			assertFalse(Files.exists(NeuRepoStore.stagingRoot(base)));
			assertFalse(Files.exists(NeuRepoStore.backupRoot(base)));
			assertFalse(Files.exists(incoming));
		} else {
			assertTrue("failed promotion must remain recoverable", NeuRepoStore.recover(base));
			String marker = readMarker(live);
			assertTrue("marker=" + marker, marker.equals("old") || marker.equals("new"));
			assertCompleteRepo(live, marker);
		}
	}

	@Test
	public void interruptedSwapLeavesRecoverableTrees() throws Exception {
		Path base = temp.newFolder("interrupt").toPath();
		writeRepo(NeuRepoStore.liveRoot(base), "live");
		writeRepo(NeuRepoStore.stagingRoot(base), "next");
		// Simulate crash after live was renamed aside.
		NeuRepoStore.moveToAbsent(NeuRepoStore.liveRoot(base), NeuRepoStore.backupRoot(base));
		assertFalse(Files.exists(NeuRepoStore.liveRoot(base)));
		assertTrue(NeuRepoStore.recover(base));
		assertEquals("live", readMarker(NeuRepoStore.liveRoot(base)));
	}

	private static void writeRepo(Path root, String marker) throws Exception {
		Files.createDirectories(root.resolve("items"));
		Files.createDirectories(root.resolve("constants"));
		Files.writeString(root.resolve("constants").resolve("hotmlayout.json"),
			"{\"marker\":\"" + marker + "\"}", StandardCharsets.UTF_8);
		Files.writeString(root.resolve("constants").resolve("marker.txt"), marker, StandardCharsets.UTF_8);
		Files.writeString(root.resolve("items").resolve("EXAMPLE.json"), "{}", StandardCharsets.UTF_8);
	}

	private static String readMarker(Path root) throws Exception {
		return Files.readString(root.resolve("constants").resolve("marker.txt"), StandardCharsets.UTF_8).trim();
	}

	private static void assertCompleteRepo(Path root, String marker) throws Exception {
		assertTrue(NeuRepoStore.isValidRepoContent(root));
		assertEquals(marker, readMarker(root));
		assertEquals("{\"marker\":\"" + marker + "\"}",
			Files.readString(root.resolve("constants").resolve("hotmlayout.json"), StandardCharsets.UTF_8));
		assertEquals("{}", Files.readString(root.resolve("items").resolve("EXAMPLE.json"), StandardCharsets.UTF_8));
	}
}
