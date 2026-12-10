package dev.vy.betterpv.client.gui.bestiary;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.mojang.blaze3d.platform.NativeImage;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.texture.ClientTextureCache;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.PngInfo;

/** Loads Wiki mob portraits using the pinned source and attribution manifest. */
final class WikiPortraits {
	private static final String HOST = "hypixelskyblock.minecraft.wiki";
	private static final String MANIFEST = "/assets/betterpv/data/bestiary-wiki-portraits.json";
	private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{40}");
	private static final int MAX_BYTES = 4 * 1024 * 1024;
	private static final int MAX_DIMENSION = 1024;
	private static final int CHECKSUM_BYTES = 32;
	private static final long TIMEOUT_SECONDS = 12;
	private static final long REQUEST_INTERVAL_MILLIS = 1_000L;
	private static final long DEFAULT_COOLDOWN_MILLIS = 30_000L;
	private final Map<String, String> families;
	private final Map<String, Asset> assets;
	private final Supplier<Path> cache;
	private final Download download;
	private volatile long cooldownUntil;
	private long nextRequestAt = System.nanoTime();

	record Asset(String url, String mediaType, int bytes, int width, int height, String title, String filePage,
		String uploader, String uploaded, String creator) {}

	record Manifest(Map<String, String> families, Map<String, Asset> assets) {}

	@FunctionalInterface
	interface Download {
		byte[] fetch(Asset asset, BooleanSupplier selected) throws IOException, InterruptedException;
	}

	static WikiPortraits open() {
		try (var input = WikiPortraits.class.getResourceAsStream(MANIFEST)) {
			if (input == null) return null;
			var manifest = parse(new InputStreamReader(input, StandardCharsets.UTF_8));
			// Retain the existing directory so installed portrait files can be reused.
			return new WikiPortraits(manifest, () -> FabricLoader.getInstance().getGameDir()
				.resolve("betterpv/cache/bestiary-wiki-preview"), null);
		} catch (IOException | JsonParseException exception) {
			BetterPV.LOGGER.warn("Could not load the Bestiary Wiki portrait manifest", exception);
			return null;
		}
	}

	static Manifest parse(Reader input) {
		return new Gson().fromJson(input, Manifest.class);
	}

	WikiPortraits(Manifest manifest, Path cache, Download download) {
		this(manifest, () -> cache, download);
	}

	private WikiPortraits(Manifest manifest, Supplier<Path> cache, Download download) {
		Map<String, Asset> valid = new HashMap<>();
		manifest.assets().forEach((key, asset) -> {
			if (DIGEST.matcher(key).matches() && asset != null && permittedUri(asset.url())
				&& asset.bytes() > 0 && asset.bytes() <= MAX_BYTES
				&& validDimensions(asset.width(), asset.height())
				&& ("image/png".equals(asset.mediaType()) || "image/gif".equals(asset.mediaType()))) {
				valid.put(key, asset);
			}
		});
		Map<String, String> mapped = new HashMap<>();
		manifest.families().forEach((key, digest) -> {
			if (valid.containsKey(digest)) mapped.put(key, digest);
		});
		this.families = Map.copyOf(mapped);
		this.assets = Map.copyOf(valid);
		this.cache = cache;
		this.download = download == null ? this::fetch : download;
	}

	String key(String family) { return families.get(family); }

	boolean isCoolingDown() {
		return System.currentTimeMillis() < cooldownUntil;
	}

	NativeImage load(String digest, BooleanSupplier selected) throws IOException {
		Asset asset = assets.get(digest);
		if (asset == null) return null;
		Path file = cache.get().resolve(digest + ".image");
		byte[] bytes;
		try {
			bytes = readCached(file, asset, digest);
		} catch (IOException | SecurityException exception) {
			bytes = null;
		}
		if (bytes != null) return decode(bytes, asset);
		if (!selected.getAsBoolean()) throw new ClientTextureCache.RetryLater();
		try {
			bytes = download.fetch(asset, selected);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IOException("Wiki portrait download interrupted", interrupted);
		}
		if (bytes == null) return null;
		if (bytes.length == 0 || bytes.length > asset.bytes()) {
			throw new IOException("Wiki portrait exceeds its download limit or is empty");
		}
		NativeImage image = decode(bytes, asset);
		try {
			save(file, bytes, digest);
		} catch (IOException | SecurityException exception) {
			BetterPV.LOGGER.debug("Could not persist a Bestiary Wiki portrait", exception);
		}
		return image;
	}

	private static byte[] readCached(Path file, Asset asset, String digest) throws IOException {
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > asset.bytes() + CHECKSUM_BYTES) return null;
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			byte[] checksum = input.readNBytes(CHECKSUM_BYTES);
			byte[] bytes = input.readNBytes(asset.bytes() + 1);
			return bytes.length > 0 && bytes.length <= asset.bytes() && Arrays.equals(checksum, checksum(bytes, digest))
				? bytes : null;
		}
	}

	private static byte[] checksum(byte[] bytes, String key) {
		MessageDigest sha256 = messageDigest("SHA-256");
		sha256.update(key.getBytes(StandardCharsets.US_ASCII));
		return sha256.digest(bytes);
	}

	private static MessageDigest messageDigest(String algorithm) {
		try {
			return MessageDigest.getInstance(algorithm);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(algorithm + " is unavailable", exception);
		}
	}

	private static void save(Path target, byte[] bytes, String digest) throws IOException {
		Path directory = Files.createDirectories(target.getParent());
		Path pending = Files.createTempFile(directory, "portrait-", ".tmp");
		try {
			try (var output = Files.newOutputStream(pending)) {
				output.write(checksum(bytes, digest));
				output.write(bytes);
			}
			try {
				Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException exception) {
				Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(pending);
		}
	}

	static boolean permittedUri(String value) {
		if (value == null) return false;
		try {
			URI uri = URI.create(value);
			String path = uri.getPath();
			return "https".equals(uri.getScheme()) && HOST.equals(uri.getHost()) && uri.getPort() == -1
				&& uri.getRawUserInfo() == null && uri.getRawFragment() == null && path.startsWith("/images/")
				&& !path.contains("/../") && !path.contains("/./") && !path.endsWith("/..") && !path.contains("\\");
		} catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private synchronized byte[] fetch(Asset asset, BooleanSupplier selected) throws IOException, InterruptedException {
		if (!selected.getAsBoolean() || isCoolingDown()) throw new ClientTextureCache.RetryLater();
		long pause = nextRequestAt - System.nanoTime();
		if (pause > 0L) TimeUnit.NANOSECONDS.sleep(pause);
		if (!selected.getAsBoolean()) throw new ClientTextureCache.RetryLater();
		nextRequestAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_INTERVAL_MILLIS);
		var request = HttpRequest.newBuilder(URI.create(asset.url()))
			.header("User-Agent", "BetterPV/1.3 (Bestiary mob portraits)")
			.header("Accept", asset.mediaType()).timeout(Duration.ofSeconds(TIMEOUT_SECONDS)).GET().build();
		var pending = Http.CLIENT.sendAsync(request, info -> {
			if (info.statusCode() == 200) {
				return HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), asset.bytes()).apply(info);
			}
			if (info.statusCode() == 429 || info.statusCode() == 503) {
				long now = System.currentTimeMillis();
				cooldownUntil = now + retryDelay(info.headers().firstValue("Retry-After").orElse(""), now);
			}
			return HttpResponse.BodySubscribers.limiting(HttpResponse.BodySubscribers.replacing((byte[]) null), 8192);
		});
		try {
			var response = pending.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			if (response.statusCode() == 429 || response.statusCode() == 503) {
				throw new ClientTextureCache.RetryLater();
			}
			if (response.statusCode() != 200 || !asset.mediaType().equals(response.headers().firstValue("Content-Type").orElse(""))) {
				return null;
			}
			// The manifest URL and HTTPS peer identify the source. CDN encoding metadata can change.
			return response.body();
		} catch (TimeoutException | ExecutionException exception) {
			if (isCoolingDown()) throw new ClientTextureCache.RetryLater();
			throw new IOException("Wiki portrait download failed", exception);
		} finally {
			if (!pending.isDone()) pending.cancel(true);
		}
	}

	static long retryDelay(String header, long now) {
		try {
			return Math.clamp(Long.parseLong(header.trim()), 1L, Long.MAX_VALUE / 2000L) * 1000L;
		} catch (NumberFormatException ignored) {
			try {
				return Math.max(1000L, ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
					.toInstant().toEpochMilli() - now);
			} catch (DateTimeParseException | ArithmeticException invalid) {
				return DEFAULT_COOLDOWN_MILLIS;
			}
		}
	}

	private static NativeImage decode(byte[] bytes, Asset asset) throws IOException {
		return decode(bytes, asset.mediaType(), asset);
	}

	static NativeImage decode(byte[] bytes, String format, Asset expected) throws IOException {
		if (bytes.length > MAX_BYTES) throw new IOException("Wiki portrait exceeds the byte limit");
		if ("image/png".equals(format)) {
			PngInfo info = PngInfo.fromBytes(bytes);
			checkDimensions(info.width(), info.height(), expected);
			return NativeImage.read(bytes);
		}
		if (!"image/gif".equals(format) || bytes.length < 13
			|| bytes[0] != 'G' || bytes[1] != 'I' || bytes[2] != 'F') {
			throw new IOException("Unsupported Wiki portrait format");
		}
		checkDimensions((bytes[6] & 255) | (bytes[7] & 255) << 8, (bytes[8] & 255) | (bytes[9] & 255) << 8, expected);
		var reader = ImageIO.getImageReadersByFormatName("gif").next();
		try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
			reader.setInput(input, true, true);
			checkDimensions(reader.getWidth(0), reader.getHeight(0), null);
			BufferedImage frame = reader.read(0);
			if (frame == null) throw new IOException("Wiki GIF has no first frame");
			NativeImage image = new NativeImage(frame.getWidth(), frame.getHeight(), false);
			for (int y = 0; y < frame.getHeight(); y++) {
				for (int x = 0; x < frame.getWidth(); x++) image.setPixel(x, y, frame.getRGB(x, y));
			}
			return image;
		} finally {
			reader.dispose();
		}
	}

	private static boolean validDimensions(int width, int height) {
		return width >= 1 && height >= 1 && width <= MAX_DIMENSION && height <= MAX_DIMENSION;
	}

	private static void checkDimensions(int width, int height, Asset expected) throws IOException {
		if (!validDimensions(width, height)) {
			throw new IOException("Wiki portrait exceeds the dimension limit");
		}
		if (expected != null && (expected.width() != width || expected.height() != height)) {
			throw new IOException("Wiki portrait dimensions do not match its pinned file");
		}
	}

	private static class Http {
		private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER).build();
	}
}
