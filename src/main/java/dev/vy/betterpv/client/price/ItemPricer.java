package dev.vy.betterpv.client.price;

import dev.vy.betterpv.client.api.BetterPvSessionAuth;
import java.util.Locale;
import dev.vy.pricing.MarketSnapshot;
import dev.vy.pricing.PricingClient;
import com.google.gson.JsonObject;

public final class ItemPricer {
	private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> PRICE_LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();
	private static final long VYRIV_MAX_AGE_MILLIS = 30L * 60L * 1000L;
	private static final long SKYHELPER_MAX_AGE_MILLIS = 90L * 60L * 1000L;

	public enum PriceSource {
		VYRIV, SKYHELPER, NONE
	}

	public enum PriceAvailability {
		AVAILABLE, MISSING, STALE
	}

	public record PriceQuote(double price, PriceSource source, PriceAvailability availability) {
		public boolean available() {
			return availability == PriceAvailability.AVAILABLE && Double.isFinite(price) && price >= 0D;
		}
	}

	private ItemPricer() {
	}

	public static void start() {
		NetworthReferenceStore.start();
		java.util.concurrent.CompletableFuture.runAsync(EconomicClassifier::load).thenRun(ItemPricer::pricesPublished);
		VyrivPriceCache.start();
		SkyHelperPriceCache.start();
	}

	public static void prefetchCatalogs(BetterPvSessionAuth.RequestScope scope) {
		HypixelItemsCache.prefetch(scope);
		HypixelCollectionsCache.prefetch(scope);
	}

	public static boolean isReady() {
		boolean ready = VyrivPriceCache.isReady();
		if (!ready) SkyHelperPriceCache.request();
		return ready || SkyHelperPriceCache.isReady();
	}

	public static Runnable watchPrices(Runnable task) {
		PRICE_LISTENERS.add(task);
		return () -> PRICE_LISTENERS.remove(task);
	}

	static void pricesPublished() {
		for (Runnable task : PRICE_LISTENERS) task.run();
	}

	public static void awaitReady(long timeoutMillis) {
		long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
		while (!isReady() && System.currentTimeMillis() < deadline) {
			try {
				Thread.sleep(100L);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	public static double price(String itemId) {
		PriceQuote quote = quote(itemId);
		return quote.available() ? quote.price() : 0D;
	}

	public static double price(String itemId, VyrivPriceCache.Snapshot primary, SkyHelperPriceCache.Snapshot fallback) {
		if (itemId == null || itemId.isBlank()) return 0;
		String id = itemId.toUpperCase(Locale.ROOT);
		long now = System.currentTimeMillis();
		Double value = primary.prices().get(id);
		if (positive(value) && fresh(now, primary.refreshedAt(), VYRIV_MAX_AGE_MILLIS)) return value;
		SkyHelperPriceCache.request();
		Double external = fallback.prices().get(id);
		return positive(external) && fresh(now, fallback.refreshedAt(), SKYHELPER_MAX_AGE_MILLIS) ? external : 0;
	}

	/** A recommendation-safe quote using the market observation timestamp. */
	public static PriceQuote quote(String itemId) {
		if (itemId == null || itemId.isBlank()) return new PriceQuote(0D, PriceSource.NONE, PriceAvailability.MISSING);
		String id = itemId.toUpperCase(Locale.ROOT);
		long now = System.currentTimeMillis();
		MarketSnapshot view = VyrivPriceCache.market();
		MarketSnapshot.Quote primary = VyrivPriceCache.quote(id);
		Double value = primary.value();
		boolean available = primary.available() != null;
		if (view.revision() == 0) {
			var cached = VyrivPriceCache.snapshot();
			value = cached.prices().get(id);
			available = positive(value) && fresh(now, cached.refreshedAt(), VYRIV_MAX_AGE_MILLIS);
		}
		if (available) return new PriceQuote(value, PriceSource.VYRIV, PriceAvailability.AVAILABLE);
		SkyHelperPriceCache.request();
		var fallback = SkyHelperPriceCache.snapshot();
		Double external = fallback.prices().get(id);
		if (!positive(external)) external = fallback.prices().get(view.canonical(id));
		if (positive(external) && fresh(now, fallback.refreshedAt(), SKYHELPER_MAX_AGE_MILLIS)) {
			return new PriceQuote(external, PriceSource.SKYHELPER, PriceAvailability.AVAILABLE);
		}
		if (positive(value)) return new PriceQuote(value, PriceSource.VYRIV, PriceAvailability.STALE);
		if (positive(external)) return new PriceQuote(external, PriceSource.SKYHELPER, PriceAvailability.STALE);
		return new PriceQuote(0D, PriceSource.NONE, PriceAvailability.MISSING);
	}

	/** Clean item price, suitable for adding independently priced upgrades. */
	public static Double basePrice(String itemId) {
		MarketSnapshot view = VyrivPriceCache.market();
		Double value;
		if (view.revision() == 0) {
			var cached = VyrivPriceCache.snapshot();
			value = fresh(System.currentTimeMillis(), cached.refreshedAt(), VYRIV_MAX_AGE_MILLIS) ? cached.prices().get(itemId) : null;
		} else value = view.baseQuote(itemId).available();
		if (value != null && Double.isFinite(value) && value >= 0)
			NetworthReferenceStore.put("base:" + itemId, new NetworthPrices.Reference(value, "Current clean market", false));
		return value;
	}

	/** Component base for networth. SkyHelper's item keys exclude separately valued upgrades. */
	public static Double networthBasePrice(String itemId) {
		var reference = NetworthPrices.base(itemId);
		return reference == null ? null : reference.value();
	}

	/** A whole-item comparable. Its value must never be combined with independently priced upgrades. */
	public static Double comparableVariant(String itemId, JsonObject attributes) {
		MarketSnapshot market = VyrivPriceCache.market();
		String canonical = market.canonical(itemId);
		String variant = PricingClient.equipmentVariant(canonical, attributes, market.defaultColors().get(canonical));
		return variant.equals(canonical) ? null : specializedPrice(variant);
	}

	public static Double specializedPrice(String variant) {
		var comparable = VyrivPriceCache.specialized(variant);
		if (comparable == null) return null;
		long now = System.currentTimeMillis();
		if (comparable.valuation() != null && fresh(now, comparable.valuationObservedAt(), 1_800_000L)) {
			Double sale = comparable.valuation().reliableMedian();
			if (sale != null) return sale;
			if (comparable.valuation().acceptedCount() > 0 && positive(comparable.valuation().saleMedian()))
				return comparable.valuation().saleMedian();
		}
		if (comparable.auction() == null || !fresh(now, comparable.auctionObservedAt(), 420_000L)) return null;
		return comparable.auction().robustAsk() != null ? comparable.auction().robustAsk() : comparable.auction().lowestBin();
	}

	public static Double currentListing(String id) {
		MarketSnapshot view = VyrivPriceCache.market();
		var listing = view.marketAuction(id);
		return listing == null || view.state("auction") != MarketSnapshot.State.AVAILABLE ? null : listing.lowestBin();
	}

	public static Double externalPrice(String id) {
		SkyHelperPriceCache.request();
		var fallback = SkyHelperPriceCache.snapshot();
		if (!fresh(System.currentTimeMillis(), fallback.refreshedAt(), SKYHELPER_MAX_AGE_MILLIS)) return null;
		Double value = fallback.prices().get(id);
		if (!positive(value)) value = fallback.prices().get(VyrivPriceCache.market().canonical(id));
		return positive(value) ? value : null;
	}

	public static boolean isBazaarProduct(String id) {
		return VyrivPriceCache.market().bazaar(id) != null;
	}

	private static boolean fresh(long now, long refreshedAt, long maxAge) {
		return refreshedAt > 0L && now - refreshedAt <= maxAge;
	}

	private static boolean positive(Double value) {
		return value != null && value > 0D && Double.isFinite(value);
	}

	/**
	 * Sack / material valuation: bazaar only (never AH LBIN), then SkyHelper.
	 * Prevents inflated sack totals when the Vyriv feed has a rare AH listing for a material id.
	 */
	public static double materialPrice(String itemId) {
		if (itemId == null || itemId.isBlank()) return 0;
		String id = itemId.toUpperCase(Locale.ROOT);
		MarketSnapshot view = VyrivPriceCache.market();
		MarketSnapshot.Bazaar product = view.bazaar(id);
		if (product != null && view.state("bazaar") == MarketSnapshot.State.AVAILABLE && positive(product.ask())) return product.ask();
		if (view.revision() == 0) {
			var cached = VyrivPriceCache.snapshot();
			Double value = cached.bazaar().get(id);
			if (positive(value) && fresh(System.currentTimeMillis(), cached.refreshedAt(), VYRIV_MAX_AGE_MILLIS)) return value;
		}
		SkyHelperPriceCache.request();
		var fallback = SkyHelperPriceCache.snapshot();
		Double price = fallback.prices().get(id);
		return positive(price) && fresh(System.currentTimeMillis(), fallback.refreshedAt(), SKYHELPER_MAX_AGE_MILLIS) ? price : 0;
	}

	/** Bazaar first, then any market price; null when no source prices the item (unlike the 0 above). */
	public static Double knownPrice(String itemId) {
		double bazaar = materialPrice(itemId);
		if (bazaar > 0) {
			return bazaar;
		}
		double any = price(itemId);
		return any > 0 ? any : null;
	}
}
