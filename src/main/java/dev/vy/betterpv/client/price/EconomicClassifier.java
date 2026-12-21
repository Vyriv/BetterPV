package dev.vy.betterpv.client.price;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import dev.vy.betterpv.client.networth.NbtAttrs;

/** Economic identity is independent of whether the current pricing snapshot has a quote. */
public final class EconomicClassifier {
    public enum Tradeability { TRADEABLE, AUCTIONABLE, INHERENTLY_BOUND, RESTRICTED, UNKNOWN }
    public enum Method { KNOWN_ZERO, CONVERSION, ACQUISITION, MARKET, UNKNOWN_NONMARKET, UNKNOWN }
    public record Classification(Tradeability tradeability, boolean instanceBound, Method method, String evidence) {
        public boolean knownZero() { return method == Method.KNOWN_ZERO; }
    }
    private static volatile JsonObject data = new JsonObject();
    private static boolean loaded;
    private EconomicClassifier() {}

    /** Called on the pricing/catalogue worker, never from a render callback. */
    public static synchronized void load() {
        if (loaded) return;
        try (var stream = EconomicClassifier.class.getResourceAsStream("/assets/betterpv/data/networth/economic_evidence.json")) {
            if (stream != null) data = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            loaded = true;
        } catch (Exception error) { BetterPV.LOGGER.warn("Could not load economic classification evidence", error); }
    }

    public static JsonObject rule(String id) {
        if (id == null) return new JsonObject();
        JsonObject direct = object(object(data.get("rules")).get(id));
        if (data.get("families") instanceof com.google.gson.JsonArray families) for (var element : families) {
            JsonObject family = element.getAsJsonObject();
            if (!id.startsWith(family.get("prefix").getAsString())) continue;
            JsonObject merged = family.deepCopy();
            for (var entry : direct.entrySet()) merged.add(entry.getKey(), entry.getValue());
            return merged;
        }
        return direct;
    }
    public static JsonObject conversion(String id) { return id == null ? new JsonObject() : object(object(data.get("conversions")).get(id)); }
    public static JsonObject enchantment(String key) { return key == null ? new JsonObject() : object(object(data.get("enchantments")).get(key)); }
    public static boolean zeroBasePet(String type) {
        var pets = data.getAsJsonArray("zeroBasePets");
        if (pets != null) for (var pet : pets) if (type.equals(pet.getAsString())) return true;
        return false;
    }

    public static Classification classify(String id, CompoundTag nbt, List<String> lore) {
        JsonObject item = HypixelItemsCache.get(id);
        JsonObject rule = rule(id);
        Boolean trade = flag(item, "can_trade");
        Boolean auction = flag(item, "can_auction");
        if (trade == null) trade = flag(rule, "tradeable");
        if (auction == null) auction = flag(rule, "auctionable");
        String soulbound = item != null && item.has("soulbound") ? item.get("soulbound").getAsString() : "";
        boolean nativeBound = "SOLO".equalsIgnoreCase(soulbound) || "COOP".equalsIgnoreCase(soulbound)
            || Boolean.TRUE.equals(flag(rule, "nativeBound")) || Boolean.TRUE.equals(flag(conversion(id), "nativeBound"))
            || Boolean.FALSE.equals(trade) && Boolean.FALSE.equals(auction);
        Tradeability state = nativeBound ? Tradeability.INHERENTLY_BOUND : Boolean.TRUE.equals(trade) ? Tradeability.TRADEABLE
            : Boolean.TRUE.equals(auction) ? Tradeability.AUCTIONABLE : trade != null || auction != null ? Tradeability.RESTRICTED : Tradeability.UNKNOWN;
        boolean instanceBound = NbtAttrs.has(nbt, "donated_museum") || instanceFlag(nbt, "soulbound") || instanceFlag(nbt, "coop_soulbound")
            || lore != null && lore.stream().anyMatch(line -> line.toLowerCase(java.util.Locale.ROOT).contains("soulbound"));
        String evidence = string(rule, "source");
        if (evidence.isBlank()) evidence = "Hypixel catalogue, NEU recipes and instance NBT; absent flags remain unknown";
        boolean policyHead = nativeBound && id != null && id.matches("(?:GOLD|DIAMOND)_.+_HEAD");
        if ("SKYBLOCK_MENU".equals(id) || policyHead) return new Classification(state, instanceBound, Method.KNOWN_ZERO, policyHead ? "Vyriv policy: bound dungeon head base only" : "Navigation item");
        boolean conversion = !conversion(id).isEmpty() || item != null && (item.has("salvages") || item.has("salvage"));
        if (conversion) return new Classification(state, instanceBound, Method.CONVERSION, evidence);
        var neu = dev.vy.betterpv.client.neu.NeuRepoCache.get(id);
        boolean recipe = neu != null && (neu.has("recipe") || neu.has("recipes"));
        boolean acquisition = rule.has("coins") || rule.has("ingredients") || rule.has("currency") || recipe || item != null && (item.has("generator") || positive(item, "npc_sell_price"));
        if (acquisition) return new Classification(state, instanceBound, Method.ACQUISITION, evidence);
        boolean documentedFree = Boolean.TRUE.equals(flag(rule, "freeReward")) && Boolean.TRUE.equals(flag(rule, "noEconomicConversion"));
        if (documentedFree && rule.has("zeroNbtKey"))
            documentedFree = rule.get("zeroNbtValue").getAsString().equals(NbtAttrs.string(nbt, rule.get("zeroNbtKey").getAsString()));
        boolean expired = nativeBound && lore != null && lore.stream().anyMatch(line -> line.contains("We should have celebrated earlier"));
        boolean unknownSalvage = Boolean.TRUE.equals(flag(item, "salvageable_from_recipe")) || Boolean.TRUE.equals(flag(item, "rarity_salvageable"));
        if (nativeBound && !unknownSalvage && (documentedFree || expired)) return new Classification(state, instanceBound, Method.KNOWN_ZERO, evidence);
        Method method = state == Tradeability.INHERENTLY_BOUND ? Method.UNKNOWN_NONMARKET
            : state == Tradeability.TRADEABLE || state == Tradeability.AUCTIONABLE ? Method.MARKET : Method.UNKNOWN;
        return new Classification(state, instanceBound, method, evidence);
    }

    private static boolean positive(JsonObject item, String key) { return item.has(key) && item.get(key).isJsonPrimitive() && item.get(key).getAsDouble() > 0; }
    private static boolean instanceFlag(CompoundTag nbt, String key) { String text = NbtAttrs.string(nbt, key); return NbtAttrs.intValue(nbt, key, 0) > 0 || "true".equalsIgnoreCase(text) || "SOLO".equalsIgnoreCase(text) || "COOP".equalsIgnoreCase(text); }
    private static Boolean flag(JsonObject item, String key) { return item != null && item.get(key) instanceof com.google.gson.JsonPrimitive p && p.isBoolean() ? p.getAsBoolean() : null; }
    private static String string(JsonObject item, String key) { return item.has(key) && item.get(key).isJsonPrimitive() ? item.get(key).getAsString() : ""; }
    private static JsonObject object(com.google.gson.JsonElement element) { return element instanceof JsonObject object ? object : new JsonObject(); }
}
