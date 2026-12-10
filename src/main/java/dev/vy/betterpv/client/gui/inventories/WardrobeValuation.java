package dev.vy.betterpv.client.gui.inventories;

import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.networth.ItemWorth;
import dev.vy.betterpv.client.networth.NbtAttrs;
import dev.vy.betterpv.client.price.SkyHelperPriceCache;
import dev.vy.betterpv.client.price.VyrivPriceCache;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

final class WardrobeValuation {
	record Summary(double coins, int items, int priced) {}

	record Result(Map<InventorySnapshot.Slot, ItemWorth.Breakdown> items,
		List<List<Summary>> pages, Summary total) {}

	record Cached(long vyrivRevision, long skyHelperRevision, CompletableFuture<Result> result) {
		boolean matches(long vyriv, long skyHelper) {
			return vyrivRevision == vyriv && skyHelperRevision == skyHelper;
		}
	}

	static Cached calculateAsync(List<InventorySnapshot.Page> pages, long vyriv, long skyHelper) {
		var future = CompletableFuture.supplyAsync(() -> calculate(pages, ItemTooltipEnricher::itemBreakdown))
			.exceptionally(error -> {
				BetterPV.LOGGER.warn("Wardrobe valuation failed", error);
				return null;
			});
		return new Cached(vyriv, skyHelper, future);
	}

	static boolean pricesMatch(Cached cached) {
		return cached.matches(VyrivPriceCache.snapshot().revision(), SkyHelperPriceCache.snapshot().revision());
	}

	static boolean hasBasePrice(ItemWorth.Breakdown item) {
		return item.parts().stream().anyMatch(part -> part.section() == ItemWorth.Section.BASE && part.amount() > 0);
	}

	static Result calculate(List<InventorySnapshot.Page> pages,
		Function<InventorySnapshot.Slot, ItemWorth.Breakdown> price) {
		var items = new IdentityHashMap<InventorySnapshot.Slot, ItemWorth.Breakdown>();
		var summaries = new ArrayList<List<Summary>>();
		var total = new Counter();
		for (InventorySnapshot.Page page : pages) {
			var columns = new ArrayList<Summary>();
			for (int column = 0; column < page.columns(); column++) {
				var set = new Counter();
				for (int index = column; index < page.slots().size(); index += page.columns()) {
					var slot = page.slots().get(index);
					if (slot == null || slot.isEmpty()) continue;
					var item = items.computeIfAbsent(slot, price);
					String uuid = NbtAttrs.string(slot.extraAttributes(), "uuid");
					set.add(uuid, item);
					total.add(uuid, item);
				}
				columns.add(set.summary());
			}
			summaries.add(List.copyOf(columns));
		}
		return new Result(java.util.Collections.unmodifiableMap(items), List.copyOf(summaries), total.summary());
	}

	private static final class Counter {
		private final Set<String> seen = new HashSet<>();
		private double coins;
		private int items;
		private int priced;

		void add(String uuid, ItemWorth.Breakdown item) {
			if (uuid != null && !uuid.isBlank() && !seen.add(uuid.trim().toLowerCase(Locale.ROOT))) return;
			coins += item.total();
			items++;
			if (hasBasePrice(item)) priced++;
		}

		Summary summary() {
			return new Summary(coins, items, priced);
		}
	}
}
