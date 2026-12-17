package dev.vy.betterpv.client.gui.cats;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CatInvasionTest {
	private static final int RED = 0xff0000ff;
	private static final int GREEN = 0xff00ff00;
	private static final int BLUE = 0xffff0000;

	@Rule public TemporaryFolder temporary = new TemporaryFolder();

	@Test
	public void gifCompositesOffsetFramesAndBothRestoreMethods() throws Exception {
		var clip = decode(1,
			new Frame(0, 10, 1, 1, 0, 0),
			new Frame(1, 20, 3, 2),
			new Frame(2, 10, 2, 3),
			new Frame(2, 10, 1, 0));

		assertEquals(500, clip.durationMs());
		assertEquals(2, clip.plays());
		assertArrayEquals(new int[] {RED, 0, 0}, clip.frameAt(99));
		assertArrayEquals(new int[] {RED, GREEN, 0}, clip.frameAt(100));
		assertSame(clip.frameAt(100), clip.frameAt(299));
		assertArrayEquals(new int[] {RED, 0, BLUE}, clip.frameAt(300));
		assertArrayEquals(new int[] {RED, 0, 0}, clip.frameAt(400));
		assertSame(clip.frameAt(100), clip.frameAt(600));
		assertSame(clip.frameAt(400), clip.frameAt(1100));
	}

	@Test
	public void gifCapsPlaybackWhileApplyingSkippedFrames() throws Exception {
		var clip = decode(0,
			new Frame(0, 3, 1, 1),
			new Frame(1, 3, 1, 2),
			new Frame(0, 3, 1, 0),
			new Frame(2, 3, 1, 3),
			new Frame(2, 3, 1, 3),
			new Frame(2, 3, 1, 3));

		assertEquals(0, clip.plays());
		assertEquals(180, clip.durationMs());
		assertArrayEquals(new int[] {0, 90}, clip.startsMs());
		assertArrayEquals(new int[] {RED, GREEN, BLUE}, clip.frameAt(90));
		assertSame(clip.frameAt(90), clip.frameAt(450));
		assertSame(clip.frameAt(0), clip.frameAt(180));
	}

	@Test
	public void gifWithoutLoopHoldsItsFinalFrame() throws Exception {
		var clip = decode(-1, new Frame(0, 10, 1, 1), new Frame(0, 3, 1, 3));
		assertEquals(1, clip.plays());
		assertArrayEquals(new int[] {RED, 0, 0}, clip.frameAt(129));
		assertArrayEquals(new int[] {BLUE, 0, 0}, clip.frameAt(130));
		assertSame(clip.frameAt(130), clip.frameAt(10_000));
	}

	@Test
	public void movementDependsOnElapsedTimeAcrossGuiSizes() {
		for (double aspect : new double[] {0.7, 1.0, 16.0 / 9, 3.6}) {
			for (int seed = 0; seed < 20; seed++) {
				var fine = new CatMotion(new SplittableRandom(seed), 1.1, aspect);
				var coarse = new CatMotion(new SplittableRandom(seed), 1.1, aspect);
				assertTrue(isOffscreen(fine));
				for (int i = 0; i < 720; i++) {
					if (i == 600) fine.resize(aspect + 0.3);
					fine.advance(1.0 / 120);
				}
				coarse.advance(5);
				coarse.resize(aspect + 0.3);
				coarse.advance(1);
				assertEquals(fine.x, coarse.x, 1e-9);
				assertEquals(fine.y, coarse.y, 1e-9);
				assertEquals(fine.opacity(), coarse.opacity(), 1e-9);
				coarse.advance(300);
				assertEquals(0, coarse.opacity(), 0);
				assertTrue(isOffscreen(coarse));
			}
		}
	}

	@Test
	public void optionallyDecodeTheLocalCommunityArchive() throws Exception {
		String directory = System.getenv("BETTERPV_TEST_CAT_ASSETS");
		Assume.assumeTrue(directory != null && !directory.isBlank());
		long start = System.nanoTime();
		Path cache = temporary.newFolder().toPath();
		var store = new CatAssets(cache);
		store.update((url, limit) -> Files.readAllBytes(Path.of(directory).resolve(url.substring(CatAssets.PREFIX.length()))));
		var collection = store.read();
		assertEquals(422, collection.finale().width());
		assertEquals(358, collection.finale().height());
		var assets = collection.regular();
		assertEquals(17, assets.size());
		assertTrue(assets.stream().noneMatch(clip -> clip == collection.finale()));
		assertEquals(422L * 358 * 4, collection.finale().bytes());
		assertEquals(10, assets.stream().filter(clip -> clip.frames().length > 1).count());
		long bytes = 0;
		long textureBytes = 0;
		for (var clip : assets) {
			assertTrue(Math.max(clip.width(), clip.height()) <= CatInvasionSettings.MAX_DIMENSION);
			assertSame(clip.frameAt(0), clip.frameAt(clip.durationMs()));
			bytes += clip.bytes();
			textureBytes += (long) clip.width() * clip.height() * Integer.BYTES;
		}
		assertTrue(bytes <= CatInvasionSettings.FRAME_BUDGET_BYTES);
		System.out.printf("Cat originals: 17 decoded in %d ms, %d retained frame bytes, %d texture bytes%n",
			(System.nanoTime() - start) / 1_000_000, bytes, textureBytes);
		start = System.nanoTime();
		var warm = store.read();
		System.out.printf("Cat warm cache: %d ms%n", (System.nanoTime() - start) / 1_000_000);
		for (int i = 0; i < assets.size(); i++) {
			var clip = assets.get(i);
			var replay = warm.regular().get(i);
			assertArrayEquals(clip.startsMs(), replay.startsMs());
			assertEquals(clip.durationMs(), replay.durationMs());
			assertEquals(clip.plays(), replay.plays());
			assertTrue(java.util.Arrays.deepEquals(clip.frames(), replay.frames()));
		}
	}

	@Test
	public void oneRollPerScreenPersistsOnlyMissesAndSuccessfulAutomaticStarts() throws Exception {
		Path file = temporary.newFile().toPath();
		Files.writeString(file, "invalid");
		var history = new CatTrigger.History(file);
		history.pending().join();
		var calls = new AtomicInteger();
		for (int i = 0; i < 55; i++) {
			assertEquals(Math.min(10, 1 + i / 5), CatTrigger.chances(i));
			var screen = new CatTrigger(false);
			for (int frame = 0; frame < 30; frame++) {
				assertFalse(screen.firstDisplay(history, () -> {
					calls.incrementAndGet();
					return 199;
				}));
			}
		}
		assertEquals(55, calls.get());
		history.pending().join();
		assertEquals("55", Files.readString(file));
		var restart = new CatTrigger.History(file);
		restart.pending().join();
		var failed = new CatTrigger(false);
		assertTrue(failed.firstDisplay(restart, () -> 9));
		failed.cancel();
		assertFalse(failed.firstDisplay(restart, () -> 0));
		var debug = new CatTrigger(true);
		assertTrue(debug.firstDisplay(restart, () -> { throw new AssertionError(); }));
		debug.started(restart);
		restart.pending().join();
		assertEquals("55", Files.readString(file));
		var success = new CatTrigger(false);
		assertTrue(success.firstDisplay(restart, () -> 9));
		success.started(restart);
		restart.pending().join();
		assertEquals("0", Files.readString(file));
		assertFalse(new CatTrigger(false).firstDisplay(restart, () -> 1));
		restart.pending().join();
	}

	@Test
	public void lifetimeBoundsAndRetreatSurviveResizeAndLongFrames() {
		for (int seed = 0; seed < 100; seed++) {
			var cat = new CatMotion(new SplittableRandom(seed), 0.8, 1.9);
			cat.advance(5);
			assertEquals(1, cat.opacity(), 0);
			cat.resize(0.5);
			cat.advance(2);
			assertTrue(cat.opacity() > 0 && cat.opacity() < 1);
			cat.resize(3.0);
			cat.advance(2);
			assertEquals(0, cat.opacity(), 0);
			assertTrue(isOffscreen(cat));
		}
	}

	@Test
	public void finaleWaitsForLastCatAndRunsOnceAcrossResizes() {
		var finale = new CatFinale();
		long now = 10_000_000_000L;
		assertFalse(finale.advance(1, false, 0));
		assertFalse(finale.advance(2, true, 1));
		assertTrue(finale.advance(now, true, 0));
		assertEquals(0, finale.opacity(now), 0);
		assertEquals(0.5, finale.opacity(now + 750_000_000L), 1e-8);
		assertTrue(finale.advance(now + 1_500_000_000L, true, 0));
		assertEquals(1, finale.opacity(now + 1_500_000_000L), 0);
		assertEquals(1, finale.opacity(now + 2_500_000_000L), 0);
		assertEquals(0.5, finale.opacity(now + 3_250_000_000L), 1e-8);
		assertFalse(finale.advance(now + 4_000_000_000L, true, 0));
		assertFalse(finale.advance(now + 5_000_000_000L, true, 0));
		assertEquals(1920.0 / 422, CatFinale.scale(1920, 1080, 422, 358), 1e-8);
		assertEquals(900.0 / 358, CatFinale.scale(380, 900, 422, 358), 1e-8);
	}

	@Test
	public void closedScreenCannotScheduleLoadingOrRestart() {
		var trigger = new CatTrigger(true);
		trigger.cancel();
		assertFalse(trigger.firstDisplay());
		var invasion = new CatInvasion(null, trigger);
		invasion.cancel();
		invasion.cancel();
		assertFalse(invasion.render(null, 1, 1920, 1080, 0, 0, 1920, 1080));
	}

	@Test
	public void cancellationPreventsLateFinalesAndRestarts() {
		for (int ms : new int[] {-2, -1, 0, 500, 2000, 3500}) {
			var finale = new CatFinale();
			long now = 10_000_000_000L;
			finale.advance(now, ms >= -1, ms == -1 ? 1 : 0);
			if (ms > 0) finale.advance(now + ms * 1_000_000L, true, 0);
			finale.cancel();
			assertFalse(finale.advance(now + 3_900_000_000L, true, 0));
			assertEquals(0, finale.opacity(now + 3_900_000_000L), 0);
		}
	}

	private static byte[] manifest(byte[] image) {
		String hash = CatAssets.digest(image);
		return ("""
			{"version":1,"assets":[{"id":"demo","role":"regular","sha256":"%s",
			"size":%d,"url":"/v1/betterpv/cats/%s.gif"}]}
			""").formatted(hash, image.length, hash).getBytes(StandardCharsets.UTF_8);
	}

	@Test
	public void cacheVerifiesHashesRecoversOfflineAndInvalidatesFrames() throws Exception {
		decode(0, new Frame(0, 10, 1, 1), new Frame(0, 10, 1, 2));
		byte[] image = Files.readAllBytes(temporary.getRoot().toPath().resolve("fixture.gif"));
		byte[] manifest = manifest(image);
		var entry = CatAssets.parse(manifest).getFirst();
		Path root = temporary.newFolder().toPath();
		var cache = new CatAssets(root);
		assertTrue(cache.read().regular().isEmpty());
		cache.update((url, limit) -> url.endsWith(".json") ? manifest : new byte[image.length]);
		assertTrue(cache.read().regular().isEmpty());
		var downloads = new AtomicInteger();
		CatAssets.Fetch online = (url, limit) -> {
			if (url.endsWith(".json")) return manifest;
			downloads.incrementAndGet();
			return image;
		};
		cache.update(online);
		cache.update(online);
		assertEquals(1, downloads.get());
		assertEquals(RED, cache.read().regular().getFirst().frameAt(0)[0]);
		Path processed = new CatFrames(root, CatAssets.parse(manifest)).entry(entry);
		assertTrue(Files.exists(processed));
		Files.write(processed, new byte[5]);
		assertThrows(IOException.class, () -> cache.update((url, limit) -> { throw new IOException(); }));
		assertEquals(GREEN, new CatAssets(root).read().regular().getFirst().frameAt(100)[0]);
		assertTrue(Files.size(processed) > 5);
		assertNull(cache.read().finale());
		Files.write(root.resolve(entry.file()), new byte[image.length]);
		assertTrue(cache.read().regular().isEmpty());
		cache.update(online);
		assertEquals(2, downloads.get());
		byte[] changed = image.clone();
		changed[16] = 90;
		cache.update((url, limit) -> url.endsWith(".json") ? manifest(changed) : changed);
		assertFalse(Files.exists(processed));
		assertFalse(Files.exists(root.resolve(entry.file())));
		assertEquals(1, cache.read().regular().size());
	}

	@Test
	public void rejectsUnsafeManifestAndOversizedMedia() throws Exception {
		String json = new String(manifest(new byte[10]), StandardCharsets.UTF_8);
		for (String bad : new String[] {json.replace("/v1/", "https://example.org/v1/"),
			json.replace("/v1/", "/../v1/"), json.replace("regular", "finale"), json.replace("10,", "999999999,"),
			json.replace("demo", "../escape"), "{"}) {
			assertThrows(IOException.class, () -> CatAssets.parse(bad.getBytes(StandardCharsets.UTF_8)));
		}
		assertThrows(IOException.class, () -> CatAssets.parse(new byte[CatInvasionSettings.MAX_MANIFEST_BYTES + 1]));
		decode(0, new Frame(0, 10, 1, 1));
		Path path = temporary.getRoot().toPath().resolve("fixture.gif");
		byte[] bytes = Files.readAllBytes(path);
		bytes[7] = 0x7f;
		Files.write(path, bytes);
		assertThrows(IOException.class, () -> CatImages.decode(path, 1024));
		assertThrows(IOException.class, () -> CatImages.validateHeader(bytes, false));
		assertThrows(IOException.class, () -> CatAssets.parse(json.replace("10,", "16777217,").getBytes(StandardCharsets.UTF_8)));
	}

	private static boolean isOffscreen(CatMotion motion) {
		double epsilon = 1e-9;
		return motion.x + motion.width <= epsilon || motion.y + motion.height <= epsilon
			|| motion.x >= 1 - epsilon || motion.y >= 1 - epsilon;
	}

	private CatImages.Clip decode(int repeats, Frame... frames) throws Exception {
		// Three-pixel logical screen with a four-color global palette.
		var gif = new ByteArrayOutputStream();
		gif.write("GIF89a".getBytes(StandardCharsets.US_ASCII));
		write(gif, 3, 0, 1, 0, 0xf1, 0, 0, 0, 0, 0, 255, 0, 0, 0, 255, 0, 0, 0, 255);
		if (repeats >= 0) {
			write(gif, 0x21, 0xff, 11);
			gif.write("NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII));
			write(gif, 3, 1, repeats, 0, 0);
		}
		for (Frame frame : frames) {
			write(gif, 0x21, 0xf9, 4, (frame.disposal << 2) | 1, frame.centiseconds, 0, 0, 0);
			write(gif, 0x2c, frame.x, 0, 0, 0, frame.colors.length, 0, 1, 0, 0, 2);
			// Clear the LZW table before each literal so all codes stay three bits wide.
			int codes = 0;
			int offset = 0;
			for (int color : frame.colors) {
				codes |= (4 | (color << 3)) << offset;
				offset += 6;
			}
			codes |= 5 << offset;
			int length = (offset + 3 + 7) / 8;
			write(gif, length);
			for (int i = 0; i < length; i++) write(gif, codes >>> (i * 8));
			write(gif, 0);
		}
		write(gif, 0x3b);
		Path file = this.temporary.newFile("fixture.gif").toPath();
		Files.write(file, gif.toByteArray());
		return CatImages.decode(file, 1024);
	}

	private static void write(ByteArrayOutputStream out, int... bytes) {
		for (int value : bytes) out.write(value);
	}

	private record Frame(int x, int centiseconds, int disposal, int... colors) {}
}
