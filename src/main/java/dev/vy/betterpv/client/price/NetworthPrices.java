package dev.vy.betterpv.client.price;

import com.google.gson.JsonObject;
import dev.vy.betterpv.client.neu.NeuRepoCache;
import dev.vy.pricing.MarketSnapshot;
import java.util.HashSet;
import java.util.Set;

/** Networth may use evidenced estimates that are unsuitable for trading recommendations. Null means unknown. */
public final class NetworthPrices {
    /** Explicit fixed policy, reused for all documented Bits purchases. */
    public static final double COINS_PER_BIT = 1_300D;
    public record Reference(double value, String basis, boolean estimated, boolean complete) {
        public Reference(double value, String basis, boolean estimated) { this(value, basis, estimated, true); }
    }
    private NetworthPrices() {}

    public static void catalogReady() { EconomicClassifier.load(); EnchantmentEconomics.refresh(); ItemPricer.pricesPublished(); }

    public static Double knownZeroBase(String id) {
        return id != null && EconomicClassifier.classify(id, null, java.util.List.of()).knownZero() ? 0D : null;
    }

    public static Reference attribute(String type, int level) {
        Reference exact = component("ATTRIBUTE_SHARD_" + type.toUpperCase(java.util.Locale.ROOT) + ";" + level);
        if (exact != null || level != 1) return exact;
        var definition = dev.vy.betterpv.client.data.AttributeShardsData.def(type);
        if (definition != null) {
            Reference market = component(definition.priceId());
            if (market != null) return market;
        }
        return component("ATTRIBUTE_SHARD_" + type.toUpperCase(java.util.Locale.ROOT));
    }

    public static Reference base(String id) { return base(id, new HashSet<>()); }

    private static Reference base(String id, Set<String> path) {
        if (id == null || id.isBlank() || path.size() >= 32 || !path.add(id)) return null;
        try {
            if (knownZeroBase(id) != null) return new Reference(0, "No tradeable base value", false);
            var enchantment = EconomicClassifier.enchantment(id);
            if (enchantment.has("knownZero") && enchantment.get("knownZero").getAsBoolean())
                return new Reference(0, enchantment.get("reason").getAsString(), true);
            if (enchantment.has("reference")) {
                Reference equivalent = base(enchantment.get("reference").getAsString(), path);
                if (equivalent != null) return new Reference(equivalent.value(), "Verified enchantment equivalent: " + enchantment.get("source").getAsString(), true, equivalent.complete());
            }
            var classification = EconomicClassifier.classify(id, null, java.util.List.of());
            if (classification.method() == EconomicClassifier.Method.CONVERSION && classification.tradeability() == EconomicClassifier.Tradeability.INHERENTLY_BOUND)
                return conversionValue(id, path);
            if (classification.method() == EconomicClassifier.Method.ACQUISITION && classification.tradeability() == EconomicClassifier.Tradeability.INHERENTLY_BOUND) {
                Reference acquisition = acquisition(id, path);
                if (acquisition != null) return acquisition;
            }
            Double price = ItemPricer.basePrice(id);
            if (valid(price)) return remember(id, price, "Current clean market", false);
            price = ItemPricer.externalPrice(id);
            if (valid(price)) return remember(id, price, "SkyHelper base reference", true);
            var market = VyrivPriceCache.market();
            var sale = market.cleanValuation(id);
            if (sale != null && sale.acceptedCount() > 0 && sale.lastSaleAt() > 0 && valid(sale.saleMedian()))
                return remember(id, sale.saleMedian(), "Observed clean sale estimate", true);
            var auction = market.cleanAuction(id);
            if (auction != null) {
                Double ask = auction.robustAsk() != null ? auction.robustAsk() : auction.lowestBin();
                // Preserve the shared client's protection against thin, inflated clean listings.
                var quote = market.baseQuote(id);
                if (valid(ask) && quote.value() != null) return remember(id, ask, "Last observed clean listing", true);
            }
            var external = SkyHelperPriceCache.snapshot().prices();
            price = external.get(id);
            if (!valid(price)) price = external.get(market.canonical(id));
            if (valid(price)) return remember(id, price, "Last SkyHelper reference", true);
            if (EnchantmentEconomics.tableAcquisition(id)) return new Reference(0, "Enchantment table; no coin ingredient", true);
            if (classification.method() == EconomicClassifier.Method.CONVERSION) {
                Reference salvage = conversionValue(id, path);
                if (salvage != null) return salvage;
            }
            Reference known = NetworthReferenceStore.get("base:" + id);
            if (known != null) return new Reference(known.value(), "Last known base reference", true);
            return acquisition(id, path);
        } finally { path.remove(id); }
    }

    public static Reference component(String id) {
        if (!EconomicClassifier.enchantment(id).isEmpty()) return base(id);
        double price = ItemPricer.price(id);
        if (price > 0 && Double.isFinite(price)) {
            Reference ref = new Reference(price, "Current component market", false);
            NetworthReferenceStore.put("component:" + id, ref);
            return ref;
        }
        Reference base = base(id);
        if (base != null) return base;
        Reference last = NetworthReferenceStore.get("component:" + id);
        return last == null ? whole(id) : new Reference(last.value(), "Last known component reference", true);
    }

    /** Sack contents must not acquire an inflated auction listing as their material value. */
    public static Reference material(String id) {
        if (knownZeroBase(id) != null) return new Reference(0, "Known zero base", false);
        if (EconomicClassifier.classify(id, null, java.util.List.of()).method() == EconomicClassifier.Method.CONVERSION)
            return conversionValue(id, new HashSet<>(Set.of(id)));
        double current = ItemPricer.materialPrice(id);
        if (current > 0) return new Reference(current, "Material market", false);
        var market = VyrivPriceCache.market();
        var bazaar = market.bazaar(id);
        if (bazaar != null && valid(bazaar.ask())) return new Reference(bazaar.ask(), "Last Bazaar reference", true);
        Double external = SkyHelperPriceCache.snapshot().prices().get(id);
        if (valid(external)) return new Reference(external, "Last SkyHelper reference", true);
        return acquisition(id, new HashSet<>(Set.of(id)));
    }

    public static Reference whole(String id) {
        JsonObject acquisition = EconomicClassifier.rule(id);
        if (acquisition.has("includesModifiers") && acquisition.get("includesModifiers").getAsBoolean() && acquisition.has("coins"))
            return new Reference(acquisition.get("coins").getAsDouble(), "Documented replacement includes modifiers", true);
        var market = VyrivPriceCache.market();
        Double listing = ItemPricer.currentListing(id);
        if (valid(listing)) return wholeReference(id, listing, "Current whole-item listing");
        var sale = market.marketValuation(id);
        if (sale != null && sale.acceptedCount() > 0 && sale.lastSaleAt() > 0 && valid(sale.saleMedian()))
            return wholeReference(id, sale.saleMedian(), "Observed whole-item sales");
        var auction = market.marketAuction(id);
        if (auction != null) {
            Double ask = auction.robustAsk() != null ? auction.robustAsk() : auction.lowestBin();
            if (valid(ask)) return wholeReference(id, ask, "Last observed whole-item listing");
        }
        Reference last = NetworthReferenceStore.get("whole:" + id);
        return last == null ? null : new Reference(last.value(), "Last known whole-item reference", true);
    }

    private static Reference wholeReference(String id, double value, String basis) {
        Reference ref = new Reference(value, basis, true);
        NetworthReferenceStore.put("whole:" + id, ref);
        return ref;
    }

    private static Reference remember(String id, double value, String basis, boolean estimated) {
        Reference ref = new Reference(value, basis, estimated);
        NetworthReferenceStore.put("base:" + id, ref);
        return ref;
    }

    private static Reference acquisition(String id, Set<String> path) {
        JsonObject facts = EconomicClassifier.rule(id);
        boolean wholeReplacement = facts.has("includesModifiers") && facts.get("includesModifiers").getAsBoolean();
        if (!wholeReplacement && (facts.has("coins") || facts.has("ingredients") || facts.has("currency"))) {
            double total = facts.has("coins") ? facts.get("coins").getAsDouble() : 0;
            boolean complete = true;
            if (facts.has("currency")) {
                if ("BITS".equals(facts.get("currency").getAsString()) && facts.has("currencyAmount"))
                    total += facts.get("currencyAmount").getAsDouble() * COINS_PER_BIT;
                else complete = false;
            }
            if (facts.get("ingredients") instanceof JsonObject ingredients) for (var entry : ingredients.entrySet()) {
                Reference ingredient = base(entry.getKey(), path);
                if (ingredient == null) { complete = false; continue; }
                total += ingredient.value() * entry.getValue().getAsDouble();
                complete &= ingredient.complete();
            }
            if (total > 0 || complete) return new Reference(total, "Documented acquisition: " + facts.get("source").getAsString(), true, complete);
        }
        JsonObject item = HypixelItemsCache.get(id);
        if (item != null && item.has("npc_sell_price") && item.get("npc_sell_price").isJsonPrimitive()) {
            double sell = item.get("npc_sell_price").getAsDouble();
            if (Double.isFinite(sell) && sell > 0) return new Reference(sell, "NPC sell value", true);
        }
        JsonObject neu = NeuRepoCache.get(id);
        if (neu == null) return null;
        Reference best = null;
        if (neu.get("recipe") instanceof JsonObject recipe) best = recipeCost(recipe, path);
        if (neu.get("recipes") instanceof com.google.gson.JsonArray recipes) {
            for (var element : recipes) {
                if (!(element instanceof JsonObject recipe) || !recipe.has("type")) continue;
                String type = recipe.get("type").getAsString();
                Reference cost = "crafting".equals(type) ? recipeCost(recipe, path) : "trade".equals(type) ? tradeCost(recipe, path) : null;
                if (cost != null && (best == null || cost.value() < best.value())) best = cost;
            }
        }
        return best;
    }

    private static Reference tradeCost(JsonObject recipe, Set<String> path) {
        if (!recipe.has("cost") || !recipe.get("cost").isJsonPrimitive()) return null;
        String cost = recipe.get("cost").getAsString();
        int split = cost.lastIndexOf(':');
        if (split <= 0) return null;
        try {
            double amount = Double.parseDouble(cost.substring(split + 1));
            Reference ingredient = base(cost.substring(0, split), path);
            return ingredient == null || amount <= 0 ? null : new Reference(ingredient.value() * amount, "NEU NPC trade", true, ingredient.complete());
        } catch (NumberFormatException error) { return null; }
    }

    private static Reference conversionValue(String id, Set<String> path) {
        JsonObject conversion = EconomicClassifier.conversion(id);
        if (!conversion.isEmpty()) {
            Reference output = base(conversion.get("output").getAsString(), path);
            return output == null ? null : new Reference(output.value() * conversion.get("amount").getAsDouble(),
                "Documented conversion: " + conversion.get("source").getAsString(), true, output.complete());
        }
        JsonObject item = HypixelItemsCache.get(id);
        if (item == null) return null;
        double total = 0;
        boolean found = false, complete = true;
        var conversions = new com.google.gson.JsonArray();
        if (item.get("salvages") instanceof com.google.gson.JsonArray rows) conversions.addAll(rows);
        if (item.get("salvage") instanceof JsonObject row) conversions.add(row);
        for (var element : conversions) {
            if (!(element instanceof JsonObject row) || !row.has("amount")) { complete = false; continue; }
            String output = row.has("item_id") ? row.get("item_id").getAsString()
                : row.has("essence_type") ? "ESSENCE_" + row.get("essence_type").getAsString() : null;
            Reference price = output == null ? null : base(output, path);
            if (price == null) { complete = false; continue; }
            double amount = row.get("amount").getAsDouble();
            if (!Double.isFinite(amount) || amount < 0) { complete = false; continue; }
            found = true; total += amount * price.value(); complete &= price.complete();
        }
        return found ? new Reference(total, "Hypixel catalogue salvage", true, complete) : null;
    }

    private static Reference recipeCost(JsonObject recipe, Set<String> path) {
        double total = 0;
        int ingredients = 0;
        for (String slot : new String[]{"A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3"}) {
            if (!recipe.has(slot) || !recipe.get(slot).isJsonPrimitive()) continue;
            String ingredient = recipe.get(slot).getAsString();
            if (ingredient.isBlank()) continue;
            int split = ingredient.lastIndexOf(':');
            if (split <= 0) return null;
            int count;
            try { count = Integer.parseInt(ingredient.substring(split + 1)); } catch (NumberFormatException e) { return null; }
            Reference cost = base(ingredient.substring(0, split), path);
            if (cost == null || count <= 0) return null;
            total += cost.value() * count;
            ingredients++;
        }
        int output = recipe.has("count") ? recipe.get("count").getAsInt() : 1;
        return ingredients == 0 || output <= 0 || !Double.isFinite(total) ? null
            : new Reference(total / output, "Crafting components", true);
    }

    private static boolean valid(Double price) { return price != null && Double.isFinite(price) && price >= 0; }
}
