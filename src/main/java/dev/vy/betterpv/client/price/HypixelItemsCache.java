package dev.vy.betterpv.client.price;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.BetterPvApiEndpoint;
import dev.vy.betterpv.client.api.BetterPvSessionAuth;
import dev.vy.betterpv.client.api.ProtectedGet;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public final class HypixelItemsCache {
	private static final URI ITEMS_URI = BetterPvApiEndpoint.base().resolve("/hypixel/resources/skyblock/items");
	private static final Duration TIMEOUT = Duration.ofSeconds(20);
	private static final CatalogRefresh<Map<String, JsonObject>, BetterPvSessionAuth.RequestScope> CATALOG =
		CatalogRefresh.create("Items", 30_000L, HypixelItemsCache::load);

	private HypixelItemsCache() {}

	static void prefetch(BetterPvSessionAuth.RequestScope scope) {
		CATALOG.prefetch(scope);
	}

	public static void requestIfEmpty() {
		CATALOG.request();
	}

	public static boolean isReady() {
		return CATALOG.snapshot() != null;
	}

	public static CompletableFuture<Void> whenReady(long timeoutMillis) {
		return CATALOG.whenReady(timeoutMillis);
	}

	public static JsonObject get(String itemId) {
		if (itemId == null || itemId.isBlank()) {
			return null;
		}
		Map<String, JsonObject> items = CATALOG.snapshot();
		if (items == null) return null;
		JsonObject direct = items.get(itemId);
		if (direct != null) {
			return direct;
		}
		return items.get(itemId.toUpperCase(java.util.Locale.ROOT));
	}

	public static java.util.Collection<JsonObject> allItems() {
		Map<String, JsonObject> items = CATALOG.snapshot();
		return items == null ? java.util.List.of() : items.values();
	}

	private static Map<String, JsonObject> load(BetterPvSessionAuth.RequestScope scope) throws IOException, InterruptedException {
		JsonObject root = JsonParser.parseString(ProtectedGet.loadCatalog(ITEMS_URI, TIMEOUT, scope)).getAsJsonObject();
		JsonArray list = root.has("items") && root.get("items").isJsonArray() ? root.getAsJsonArray("items") : null;
		if (list == null) {
			throw new ProtectedGet.Failure("Hypixel items missing array", ProtectedGet.Failure.Kind.PERSISTENT, 0L);
		}
		Map<String, JsonObject> next = new HashMap<>();
		for (JsonElement element : list) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject item = element.getAsJsonObject();
			if (item.has("id") && item.get("id").isJsonPrimitive()) {
				next.put(item.get("id").getAsString(), item);
			}
		}
		if (next.isEmpty()) throw new ProtectedGet.Failure("Hypixel items array is empty", ProtectedGet.Failure.Kind.PERSISTENT, 0L);
		BetterPV.LOGGER.info("Loaded {} Hypixel item definitions", next.size());
		return Map.copyOf(next);
	}
}
