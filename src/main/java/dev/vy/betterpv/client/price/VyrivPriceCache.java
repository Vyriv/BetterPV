package dev.vy.betterpv.client.price;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.http.VyrivHttp;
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

public final class VyrivPriceCache {
	private static final URI PRICES_URI = URI.create("https://api.vyriv.dev/v1/prices");
	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final long REFRESH_MINUTES = 10L;
	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "BetterPV-VyrivPrices");
		t.setDaemon(true);
		return t;
	});

	public record Snapshot(Map<String, Double> prices, Map<String, Double> bazaar, long refreshedAt, long revision) {
		public Snapshot { prices = Map.copyOf(prices); bazaar = Map.copyOf(bazaar); }
	}
	private static volatile Snapshot snapshot = new Snapshot(Map.of(), Map.of(), 0L, 0L);

	public static Snapshot snapshot() { return snapshot; }

	private VyrivPriceCache() {
	}

	public static void start() {
		EXECUTOR.execute(VyrivPriceCache::refreshSafely);
		EXECUTOR.scheduleAtFixedRate(VyrivPriceCache::refreshSafely, REFRESH_MINUTES, REFRESH_MINUTES, TimeUnit.MINUTES);
	}

	public static boolean isReady() {
		return !snapshot.prices().isEmpty();
	}

	private static void refreshSafely() {
		try {
			refresh(PRICES_URI);
		} catch (Exception exception) {
			BetterPV.LOGGER.warn("Failed to refresh Vyriv prices", exception);
		}
	}

	static void refresh(URI uri) throws IOException, InterruptedException {
		HttpRequest request = VyrivHttp.request(uri).timeout(TIMEOUT).GET().build();
		HttpResponse<String> response = HTTP.send(request, VyrivHttp.textBody());
		if (VyrivHttp.restrictionMessage(response.statusCode(), response.body()) != null) return;
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IOException("Vyriv prices HTTP " + response.statusCode());
		}
		JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
		Map<String, Double> next = new HashMap<>();
		Map<String, Double> nextBazaar = new HashMap<>();
		// Bazaar first so materials use IB/sell. AH LBIN must not stomp sack prices.
		loadBazaar(root.getAsJsonObject("bazaar"), next, nextBazaar);
		loadAuctionHouse(root.getAsJsonObject("auction_house"), next);
		if (!next.isEmpty()) {
			snapshot = new Snapshot(next, nextBazaar, System.currentTimeMillis(), snapshot.revision() + 1L);
			ItemPricer.pricesPublished();
			BetterPV.LOGGER.info("Loaded {} Vyriv price entries ({} bazaar)", next.size(), nextBazaar.size());
		}
	}

	private static void loadAuctionHouse(JsonObject section, Map<String, Double> out) {
		if (section == null) {
			return;
		}
		for (var entry : section.entrySet()) {
			if (!entry.getValue().isJsonObject()) {
				continue;
			}
			String key = entry.getKey().toUpperCase(java.util.Locale.ROOT);
			if (out.containsKey(key)) {
				continue;
			}
			JsonObject obj = entry.getValue().getAsJsonObject();
			Double price = firstPositive(num(obj, "p3d"), num(obj, "lbin"), num(obj, "p7d"));
			if (price != null) {
				out.put(key, price);
			}
		}
	}

	private static void loadBazaar(JsonObject section, Map<String, Double> out, Map<String, Double> bazaarOut) {
		if (section == null) {
			return;
		}
		for (var entry : section.entrySet()) {
			if (!entry.getValue().isJsonObject()) {
				continue;
			}
			JsonObject obj = entry.getValue().getAsJsonObject();
			String key = entry.getKey().toUpperCase(java.util.Locale.ROOT);
			Double price = firstPositive(num(obj, "ib"), num(obj, "tb"), num(obj, "is"), num(obj, "ts"));
			if (price != null) {
				out.put(key, price);
				bazaarOut.put(key, price);
			}
		}
	}

	private static Double num(JsonObject object, String key) {
		JsonElement element = object.get(key);
		if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
			double value = element.getAsDouble();
			return value > 0 ? value : null;
		}
		return null;
	}

	private static Double firstPositive(Double... values) {
		for (Double value : values) {
			if (value != null && value > 0) {
				return value;
			}
		}
		return null;
	}
}
