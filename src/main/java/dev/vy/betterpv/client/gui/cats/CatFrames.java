package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.CRC32;

/** Lossless local snapshot of the composited GIF timeline. The source remains authoritative. */
final class CatFrames {
	private static final int FORMAT = 1;
	private static final int HEADER = 6 * Integer.BYTES;
	private final Path directory;
	private final long budget;

	CatFrames(Path directory, List<CatAssets.Asset> assets) {
		this.directory = directory;
		int gifs = 0;
		int stills = 0;
		for (var asset : assets) {
			if (asset.finale()) continue;
			if (asset.url().endsWith(".gif")) gifs++;
			else stills++;
		}
		long reserved = stills * 4L * MAX_DIMENSION * MAX_DIMENSION;
		this.budget = Math.min(MAX_CLIP_BYTES, (FRAME_BUDGET_BYTES - reserved) / Math.max(1, gifs));
	}

	Path entry(CatAssets.Asset asset) {
		String key = FORMAT + ":" + asset.hash() + ":" + MAX_DIMENSION + ":" + MAX_FPS + ":" + DEFAULT_DELAY_MS
			+ ":" + budget + ":" + MAX_SOURCE_FRAMES + ":" + MAX_GIF_WORK + ":" + MAX_SOURCE_GIF_PIXELS + ":" + MAX_SOURCE_DIMENSION;
		return directory.resolve(CatAssets.digest(key.getBytes(StandardCharsets.US_ASCII)) + ".frames");
	}

	CatImages.Clip load(CatAssets.Asset asset) throws IOException, InterruptedException {
		Path original = directory.resolve(asset.file());
		if (!asset.url().endsWith(".gif")) return CatImages.decode(original, budget);
		Path file = entry(asset);
		try {
			if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= budget + HEADER + 4L * (MAX_SOURCE_FRAMES + 1)) {
				return unpack(Files.readAllBytes(file));
			}
		} catch (IOException | RuntimeException corrupt) {
			// Rebuild from the verified original below.
		}
		var clip = CatImages.decode(original, budget);
		if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
		try {
			CatAssets.write(file, pack(clip));
		} catch (IOException ignored) {
			// The decoded clip can still play on a read-only filesystem.
		}
		return clip;
	}

	private static byte[] pack(CatImages.Clip clip) {
		ByteBuffer data = ByteBuffer.allocate(HEADER + (int) clip.bytes() + 4 * (clip.frames().length + 1));
		data.putInt(clip.width()).putInt(clip.height()).putInt(clip.durationMs()).putInt(clip.plays())
			.putInt(clip.frames().length).putInt(clip.terminal() == null ? 0 : 1);
		var words = data.asIntBuffer();
		words.put(clip.startsMs());
		for (int[] frame : clip.frames()) words.put(frame);
		if (clip.terminal() != null) words.put(clip.terminal());
		words.put(checksum(data.array()));
		return data.array();
	}

	private CatImages.Clip unpack(byte[] bytes) throws IOException {
		var data = ByteBuffer.wrap(bytes);
		if (bytes.length < HEADER + 4 || data.getInt(bytes.length - 4) != checksum(bytes)) throw new IOException("Corrupt frames");
		int width = data.getInt();
		int height = data.getInt();
		int duration = data.getInt();
		int plays = data.getInt();
		int count = data.getInt();
		int terminal = data.getInt();
		if (width < 1 || height < 1 || width > MAX_DIMENSION || height > MAX_DIMENSION
			|| count < 1 || count > MAX_SOURCE_FRAMES || duration < 1 || plays < 0 || terminal < 0 || terminal > 1) {
			throw new IOException("Invalid clip");
		}
		long pixels = 4L * width * height * (count + terminal);
		if (pixels > budget || bytes.length != HEADER + pixels + 4 * (count + 1)) throw new IOException("Invalid frame sizes");
		var words = data.asIntBuffer();
		int[] starts = new int[count];
		words.get(starts);
		if (starts[0] != 0 || starts[count - 1] >= duration) throw new IOException("Invalid timeline");
		for (int i = 1; i < count; i++) {
			if (starts[i] - starts[i - 1] < MIN_FRAME_INTERVAL_MS) throw new IOException("Invalid delay");
		}
		int[][] frames = new int[count][width * height];
		for (int[] frame : frames) words.get(frame);
		int[] last = terminal == 0 ? null : new int[width * height];
		if (last != null) words.get(last);
		return new CatImages.Clip(width, height, frames, starts, duration, plays, last);
	}

	private static int checksum(byte[] data) {
		var crc = new CRC32();
		crc.update(data, 0, data.length - Integer.BYTES);
		return (int) crc.getValue();
	}
}
