package dev.vy.betterpv.client.price;

import dev.vy.betterpv.http.VyrivHttp;
import dev.vy.pricing.MarketSnapshot;
import dev.vy.pricing.PricingClient;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VyrivPriceCache {
	private static final String AGENT = VyrivHttp.request(URI.create("https://api.vyriv.dev/"))
		.build().headers().firstValue("User-Agent").orElse("BetterPV/unknown");
	private static final PricingClient CLIENT = PricingClient.shared();
	private static final AtomicBoolean STARTED = new AtomicBoolean();

	public record Snapshot(Map<String, Double> prices, Map<String, Double> bazaar, long refreshedAt, long revision) {
		public Snapshot { prices = Map.copyOf(prices); bazaar = Map.copyOf(bazaar); }
	}
	private static volatile Snapshot snapshot = new Snapshot(Map.of(), Map.of(), 0L, 0L);
	private static volatile MarketSnapshot market = MarketSnapshot.empty();

	private VyrivPriceCache() {}

	public static Snapshot snapshot() {
		if (STARTED.get()) CLIENT.touch(AGENT);
		return snapshot;
	}

	public static void start() {
		if (STARTED.compareAndSet(false, true)) {
			CLIENT.watchSpecialized(ItemPricer::pricesPublished);
			CLIENT.watch(AGENT, VyrivPriceCache::install, body -> VyrivHttp.reportRestriction(403, body));
		}
	}

	public static boolean isReady() {
		snapshot();
		return market.state("bazaar") == MarketSnapshot.State.AVAILABLE
			|| market.state("auction") == MarketSnapshot.State.AVAILABLE
			|| market.state("valuation") == MarketSnapshot.State.AVAILABLE
			|| (market.revision() == 0 && !snapshot.prices().isEmpty());
	}

	static MarketSnapshot market() {
		snapshot();
		return market;
	}

	static void install(MarketSnapshot next) {
		Map<String, Double> prices = new HashMap<>();
		Map<String, Double> bazaar = new HashMap<>();
		for (var entry : next.bazaar().entrySet()) {
			Double price = entry.getValue().ask();
			if (price != null) {
				prices.put(entry.getKey(), price);
				bazaar.put(entry.getKey(), price);
			}
		}
		var keys = new HashSet<>(next.auction().keySet());
		keys.addAll(next.valuations().keySet());
		for (String key : keys) {
			String id = key.endsWith("~ANY") ? key.substring(0, key.length() - 4) : key;
			if (next.bazaar().containsKey(id)) continue;
			MarketSnapshot.Quote base = next.baseQuote(id);
			MarketSnapshot.Quote quote = base.value() != null ? base : next.saleQuote(id);
			if (quote.value() != null) prices.put(id, quote.value());
		}
		// The original snapshot shape remains available to bulk consumers; individual quotes use upstream timestamps.
		long observed = Math.max(next.observedAt("bazaar"), next.observedAt("auction"));
		market = next;
		snapshot = new Snapshot(prices, bazaar, observed, next.revision());
		ItemPricer.pricesPublished();
	}

	static MarketSnapshot.Quote quote(String id) {
		MarketSnapshot view = market();
		MarketSnapshot.Quote clean = view.baseQuote(id);
		return clean.value() != null ? clean : view.saleQuote(id);
	}

	static PricingClient.Specialized specialized(String id) {
		return STARTED.get() ? CLIENT.specialized(id, AGENT) : null;
	}
}
