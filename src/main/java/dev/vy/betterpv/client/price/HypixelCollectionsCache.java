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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;

public final class HypixelCollectionsCache {
	private static final URI COLLECTIONS_URI = BetterPvApiEndpoint.base().resolve("/hypixel/resources/skyblock/collections");
	private static final Duration TIMEOUT = Duration.ofSeconds(20);
	private static final CatalogRefresh<Snapshot, BetterPvSessionAuth.RequestScope> CATALOG =
		CatalogRefresh.create("Collections", 60_000L, HypixelCollectionsCache::load);

	public record Tier(int tier, long amountRequired, List<String> unlocks) {
		public Tier {
			unlocks = unlocks == null ? List.of() : List.copyOf(unlocks);
		}
	}

	public record Item(String id, String name, int maxTiers, List<Tier> tiers) {
		public Item {
			id = id == null ? "" : id;
			name = name == null || name.isBlank() ? id : name;
			tiers = tiers == null ? List.of() : List.copyOf(tiers);
		}

		public int tierFor(long amount) {
			int reached = 0;
			for (Tier tier : tiers) {
				if (amount >= tier.amountRequired()) {
					reached = Math.max(reached, tier.tier());
				}
			}
			return reached;
		}

		public float progressToNext(long amount) {
			if (tiers.isEmpty()) {
				return amount > 0 ? 1f : 0f;
			}
			Tier next = null;
			Tier prev = null;
			for (Tier tier : tiers) {
				if (amount < tier.amountRequired()) {
					next = tier;
					break;
				}
				prev = tier;
			}
			if (next == null) {
				return 1f;
			}
			long from = prev == null ? 0L : prev.amountRequired();
			long span = Math.max(1L, next.amountRequired() - from);
			return Math.max(0f, Math.min(1f, (amount - from) / (float) span));
		}

		public Tier nextTier(long amount) {
			for (Tier tier : tiers) {
				if (amount < tier.amountRequired()) {
					return tier;
				}
			}
			return tiers.isEmpty() ? null : tiers.get(tiers.size() - 1);
		}

		public Tier currentTier(long amount) {
			Tier best = null;
			for (Tier tier : tiers) {
				if (amount >= tier.amountRequired()) {
					best = tier;
				}
			}
			return best;
		}
	}

	public record Category(String id, String name, List<Item> items) {
		public Category {
			id = id == null ? "" : id;
			name = name == null || name.isBlank() ? id : name;
			items = items == null ? List.of() : List.copyOf(items);
		}
	}

	private record Snapshot(List<Category> categories, Map<String, Item> itemsById) {}

	private HypixelCollectionsCache() {}

	static void prefetch(BetterPvSessionAuth.RequestScope scope) {
		CATALOG.prefetch(scope);
	}

	public static boolean isReady() {
		return CATALOG.snapshot() != null;
	}

	public static java.util.concurrent.CompletableFuture<Void> whenReady(long timeoutMillis) {
		return CATALOG.whenReady(timeoutMillis);
	}

	public static List<Category> categories() {
		Snapshot snapshot = CATALOG.snapshot();
		return snapshot == null ? List.of() : snapshot.categories();
	}

	public static Item item(String id) {
		if (id == null || id.isBlank()) {
			return null;
		}
		Snapshot snapshot = CATALOG.snapshot();
		if (snapshot == null) return null;
		Map<String, Item> itemsById = snapshot.itemsById();
		Item direct = itemsById.get(id);
		if (direct != null) {
			return direct;
		}
		String upper = id.toUpperCase(Locale.ROOT);
		Item byUpper = itemsById.get(upper);
		if (byUpper != null) {
			return byUpper;
		}
		return itemsById.get(upper.replace('-', ':'));
	}

	/** Wait briefly so profile parse can attach tier tables. */
	public static void awaitReady(long timeoutMs) {
		Minecraft client = Minecraft.getInstance();
		if (client != null && client.isSameThread()) {
			CATALOG.request();
		} else {
			CATALOG.awaitReady(timeoutMs);
		}
	}

	private static Snapshot load(BetterPvSessionAuth.RequestScope scope) throws IOException, InterruptedException {
		JsonObject root = JsonParser.parseString(ProtectedGet.loadCatalog(COLLECTIONS_URI, TIMEOUT, scope)).getAsJsonObject();
		JsonObject collections = root.has("collections") && root.get("collections").isJsonObject()
			? root.getAsJsonObject("collections")
			: null;
		if (collections == null) {
			throw new ProtectedGet.Failure("Hypixel collections missing object", ProtectedGet.Failure.Kind.PERSISTENT, 0L);
		}

		List<Category> nextCategories = new ArrayList<>();
		Map<String, Item> nextItems = new LinkedHashMap<>();
		for (var catEntry : collections.entrySet()) {
			if (!catEntry.getValue().isJsonObject()) {
				continue;
			}
			JsonObject catObj = catEntry.getValue().getAsJsonObject();
			String catId = catEntry.getKey().toUpperCase(Locale.ROOT);
			String catName = catObj.has("name") ? catObj.get("name").getAsString() : title(catId);
			JsonObject itemsObj = catObj.has("items") && catObj.get("items").isJsonObject()
				? catObj.getAsJsonObject("items")
				: null;
			List<Item> items = new ArrayList<>();
			if (itemsObj != null) {
				for (var itemEntry : itemsObj.entrySet()) {
					if (!itemEntry.getValue().isJsonObject()) {
						continue;
					}
					Item item = parseItem(itemEntry.getKey(), itemEntry.getValue().getAsJsonObject());
					items.add(item);
					nextItems.put(item.id(), item);
					String alt = item.id().replace(':', '-');
					if (!alt.equals(item.id())) {
						nextItems.putIfAbsent(alt, item);
					}
				}
			}
			nextCategories.add(new Category(catId, catName, items));
		}

		if (nextCategories.isEmpty()) throw new ProtectedGet.Failure("Hypixel collections object is empty", ProtectedGet.Failure.Kind.PERSISTENT, 0L);
		BetterPV.LOGGER.info("Loaded {} Hypixel collection categories ({} items)", nextCategories.size(), nextItems.size());
		return new Snapshot(List.copyOf(nextCategories), Map.copyOf(nextItems));
	}

	private static Item parseItem(String id, JsonObject obj) {
		String name = obj.has("name") ? obj.get("name").getAsString() : id;
		int maxTiers = obj.has("maxTiers") ? obj.get("maxTiers").getAsInt() : 0;
		List<Tier> tiers = new ArrayList<>();
		if (obj.has("tiers") && obj.get("tiers").isJsonArray()) {
			JsonArray arr = obj.getAsJsonArray("tiers");
			for (JsonElement el : arr) {
				if (!el.isJsonObject()) {
					continue;
				}
				JsonObject t = el.getAsJsonObject();
				int tier = t.has("tier") ? t.get("tier").getAsInt() : 0;
				long amount = t.has("amountRequired") ? Math.round(t.get("amountRequired").getAsDouble()) : 0L;
				List<String> unlocks = new ArrayList<>();
				if (t.has("unlocks") && t.get("unlocks").isJsonArray()) {
					for (JsonElement u : t.getAsJsonArray("unlocks")) {
						if (u.isJsonPrimitive()) {
							unlocks.add(u.getAsString());
						}
					}
				}
				tiers.add(new Tier(tier, amount, unlocks));
			}
		}
		if (maxTiers <= 0) {
			maxTiers = tiers.size();
		}
		return new Item(id, name, maxTiers, tiers);
	}

	private static String title(String id) {
		if (id == null || id.isBlank()) {
			return "";
		}
		String lower = id.toLowerCase(Locale.ROOT).replace('_', ' ');
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}
}
