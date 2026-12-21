package dev.vy.betterpv.client.price;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/**
 * SkyHelper {@code pricesV2.json} - needed for leveled pet keys and IDs missing from Vyriv prices.
 */
public final class SkyHelperPriceCache {
	private static final URI PRICES_URI = URI.create(
		"https://raw.githubusercontent.com/SkyHelperBot/Prices/main/pricesV2.json"
	);
	private static final Duration TIMEOUT = Duration.ofSeconds(20);
	private static final long REFRESH_MINUTES = 30L;
	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "BetterPV-SkyHelperPrices");
		t.setDaemon(true);
		return t;
	});

	public record Snapshot(Map<String, Double> prices, long refreshedAt, long revision) {
		public Snapshot { prices = Map.copyOf(prices); }
	}
	private static volatile Snapshot snapshot = new Snapshot(Map.of(), 0L, 0L);
	private static final AtomicBoolean STARTED = new AtomicBoolean();
	private static final AtomicBoolean REFRESHING = new AtomicBoolean();
	private static volatile long nextAllowed;
	private static String etag;

	public static Snapshot snapshot() { return snapshot; }

	private SkyHelperPriceCache() {
	}

	public static void start() {
		STARTED.set(true);
	}

	public static void request() {
		if (!STARTED.get() || System.currentTimeMillis() < nextAllowed || !REFRESHING.compareAndSet(false, true)) return;
		EXECUTOR.execute(() -> {
			try { refresh(); nextAllowed = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(REFRESH_MINUTES); }
			catch (Exception exception) {
				nextAllowed = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(2);
				BetterPV.LOGGER.warn("Failed to refresh SkyHelper prices", exception);
			} finally { REFRESHING.set(false); }
		});
	}

	public static boolean isReady() {
		return !snapshot.prices().isEmpty();
	}

	private static void refresh() throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder(PRICES_URI).timeout(TIMEOUT).header("Accept-Encoding", "gzip").GET();
		if (etag != null) request.header("If-None-Match", etag);
		HttpResponse<byte[]> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
		if (response.statusCode() == 304 && !snapshot.prices().isEmpty()) {
			snapshot = new Snapshot(snapshot.prices(), System.currentTimeMillis(), snapshot.revision());
			return;
		}
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("SkyHelper prices HTTP " + response.statusCode());
		}
		byte[] bytes = response.body();
		if (response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip")) {
			try (var stream = new GZIPInputStream(new ByteArrayInputStream(bytes))) { bytes = stream.readNBytes(8 * 1024 * 1024 + 1); }
		}
		if (bytes.length > 8 * 1024 * 1024) throw new IOException("SkyHelper pricing payload exceeds limit");
		JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
		if (!root.isJsonObject()) {
			throw new IOException("SkyHelper prices not an object");
		}
		Map<String, Double> next = new HashMap<>();
		for (var entry : root.getAsJsonObject().entrySet()) {
			JsonElement value = entry.getValue();
			if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
				double price = value.getAsDouble();
				if (price > 0) {
					next.put(entry.getKey().toUpperCase(java.util.Locale.ROOT), price);
				}
			}
		}
		if (!next.isEmpty()) {
			etag = response.headers().firstValue("ETag").orElse(null);
			snapshot = new Snapshot(next, System.currentTimeMillis(), snapshot.revision() + 1L);
			ItemPricer.pricesPublished();
			BetterPV.LOGGER.info("Loaded {} SkyHelper price entries", next.size());
		}
	}
}
