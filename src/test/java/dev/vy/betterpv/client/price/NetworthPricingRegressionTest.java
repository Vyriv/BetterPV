package dev.vy.betterpv.client.price;

import com.google.gson.JsonObject;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.networth.ItemWorth;
import dev.vy.betterpv.client.networth.PetWorth;
import dev.vy.pricing.MarketSnapshot;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import org.junit.Test;
import static org.junit.Assert.*;

public class NetworthPricingRegressionTest {
    @Test
    public void explicitZeroQuoteIsAvailableButMissingAndInvalidQuotesAreNot() {
        assertTrue(new ItemPricer.PriceQuote(0D, ItemPricer.PriceSource.VYRIV, ItemPricer.PriceAvailability.AVAILABLE).available());
        assertFalse(new ItemPricer.PriceQuote(0D, ItemPricer.PriceSource.NONE, ItemPricer.PriceAvailability.MISSING).available());
        assertFalse(new ItemPricer.PriceQuote(Double.NaN, ItemPricer.PriceSource.VYRIV, ItemPricer.PriceAvailability.AVAILABLE).available());
    }

    private static JsonObject tableBook(String name, int level) {
        var book = new JsonObject(); book.addProperty("displayname", "Enchanted Book"); book.addProperty("nbttag", "{enchantments:{" + name + ":" + level + "}}");
        var lore = new com.google.gson.JsonArray(); lore.add("Source:"); lore.add("- Enchantment Table (I-V)"); book.add("lore", lore); return book;
    }

    @Test
    public void finalPricingReferencesUseFixedBitsVerifiedRecipesAndCanonicalEnchantments() throws Exception {
        var previous = VyrivPriceCache.market();
        var field = dev.vy.betterpv.client.neu.NeuRepoCache.class.getDeclaredField("ITEMS"); field.setAccessible(true); var old = field.get(null);
        try {
            var iqRecipe = new JsonObject(); iqRecipe.addProperty("A1", "IQ_POINT:9");
            var twoIq = new JsonObject(); twoIq.addProperty("internalname", "TWO_IQ_POINT"); twoIq.add("recipe", iqRecipe);
            field.set(null, Map.of("LOOTING_NEW;3", tableBook("looting_new", 3), "LOOTING_NEW;4", tableBook("looting_new", 4), "HARVESTING;5", tableBook("harvesting", 5), "TWO_IQ_POINT", twoIq));
            EnchantmentEconomics.refresh();
            var products = new java.util.HashMap<String, MarketSnapshot.Bazaar>();
            for (var entry : Map.of("ENCHANTMENT_TELEKINESIS_1", 9_000_000D, "ENCHANTMENT_LOOTING_NEW_6", 100D, "ENCHANTMENT_HARVESTING_6", 200D,
                "DEAD_MANS_CHESTPLATE", 42_000D, "RECOMBOBULATOR_3000", 1_000D).entrySet())
                products.put(entry.getKey(), new MarketSnapshot.Bazaar(entry.getValue(), entry.getValue(), null, null, null, null, null, null));
            VyrivPriceCache.install(new MarketSnapshot(1, products, Map.of(), Map.of(), Map.of(), Map.of(), Map.of("bazaar", new MarketSnapshot.Freshness(System.currentTimeMillis(), 420_000L))));
            assertEquals(1_300D, NetworthPrices.COINS_PER_BIT, 0D);
            assertEquals(18_200_000D, NetworthPrices.base("LARGE_DUNGEON_SACK").value(), 0D);
            assertEquals(18_200_000D, NetworthPrices.base("RUNE_SACK").value(), 0D);
            for (String id : List.of("ENCHANTMENT_TELEKINESIS_1", "ENCHANTMENT_SMELTING_TOUCH_1", "ENCHANTMENT_LOOTING_3", "ENCHANTMENT_LOOTING_4", "ENCHANTMENT_SUNDER_5"))
                assertEquals(id, 0D, NetworthPrices.component(id).value(), 0D);
            assertEquals(100D, NetworthPrices.component("ENCHANTMENT_LUCK_6").value(), 0D);
            assertEquals(200D, NetworthPrices.component("ENCHANTMENT_SUNDER_6").value(), 0D);
            assertEquals(42_000D, NetworthPrices.base("DEAD_MANS_JOURNAL").value(), 0D);
            assertEquals(0D, NetworthPrices.base("TWO_IQ_POINT").value(), 0D);
            assertEquals(0D, NetworthPrices.base("WET_NAPKIN").value(), 0D);
            assertEquals(0D, NetworthPrices.base("CARNIVAL_TICKET").value(), 0D);
            var nbt = new CompoundTag(); nbt.putString("id", "KUUDRA_CAVITY"); nbt.putString("kuudraCavityRarity", "SPECIAL");
            var plaque = ItemWorth.breakdown(new InventoryDecoder.Stack("KUUDRA_CAVITY", 1, nbt, List.of(), true));
            assertEquals(ItemWorth.Coverage.KNOWN_ZERO, plaque.coverage());
            nbt = new CompoundTag(); nbt.putString("id", "TWO_IQ_POINT"); nbt.putInt("rarity_upgrades", 1);
            var accessory = ItemWorth.breakdown(new InventoryDecoder.Stack("TWO_IQ_POINT", 1, nbt, List.of("RARE ACCESSORY"), true));
            assertFalse(accessory.missingBase()); assertTrue(accessory.total() > 0);
        } finally { field.set(null, old); EnchantmentEconomics.refresh(); VyrivPriceCache.install(previous); }
    }

    private static dev.vy.betterpv.client.data.PetSnapshot.Entry collectionPet(String type) {
        return new dev.vy.betterpv.client.data.PetSnapshot.Entry(type, type, "LEGENDARY", 4, type + ";4", 100, 100, 0, 0, 0, 0, 0F, false, null, 0, null, type, 0);
    }

    @Test
    public void safariScopeFiltersEveryCollectionPathButPreservesUnsellablePermanentPets() throws Exception {
        var field = dev.vy.betterpv.client.neu.NeuRepoCache.class.getDeclaredField("petData"); field.setAccessible(true); var previous = field.get(null);
        try {
            var safari = new JsonObject(); safari.addProperty("displayname", "[Lvl {LVL}] Safari pet");
            var lore = new com.google.gson.JsonArray(); lore.add("Upgrade your pet in the Safari"); lore.add("Essence Shop!"); safari.add("lore", lore);
            var permanent = new JsonObject(); permanent.addProperty("displayname", "[Lvl {LVL}] Grandma Wolf");
            var permanentLore = new com.google.gson.JsonArray(); permanentLore.add("Soulbound"); permanent.add("lore", permanentLore);
            var data = new dev.vy.betterpv.client.neu.NeuRepoCache.PetData(Map.of("EAGLE;4", safari, "FUTURE_SAFARI;4", safari, "GRANDMA_WOLF;4", permanent), new JsonObject());
            field.set(null, data);
            var pets = List.of(collectionPet("EAGLE"), collectionPet("FUTURE_SAFARI"), collectionPet("GRANDMA_WOLF"));
            assertEquals(List.of(pets.get(2)), dev.vy.betterpv.client.data.PetListRules.visibleOwned(pets));
            assertFalse(dev.vy.betterpv.client.data.PetListRules.showAsMissing("EAGLE", java.util.Set.of()));
            assertFalse(dev.vy.betterpv.client.data.PetListRules.showAsMissing("FUTURE_SAFARI", java.util.Set.of()));
            assertTrue(dev.vy.betterpv.client.data.PetListRules.showAsMissing("GRANDMA_WOLF", java.util.Set.of()));
            var completion = dev.vy.betterpv.client.data.PetListRules.completion(pets, List.of("EAGLE", "FUTURE_SAFARI", "GRANDMA_WOLF", "RIFT_FERRET"));
            assertEquals(1, completion.owned()); assertEquals(1, completion.maxed()); assertEquals(2, completion.total());
            assertEquals(List.of("GRANDMA_WOLF"), dev.vy.betterpv.client.data.PetLoreResolver.petTypes(data).stream().map(t -> t.type()).toList());
        } finally { field.set(null, previous); }
    }

    private static JsonObject accessoryDefinition(String id, String tier) {
        var item = new JsonObject(); item.addProperty("id", id); item.addProperty("internalname", id); item.addProperty("name", id); item.addProperty("category", "ACCESSORY"); item.addProperty("tier", tier); return item;
    }
    private static JsonObject upgradedAccessory(String id, String lower) {
        var item = accessoryDefinition(id, "EPIC"); var recipe = new JsonObject(); recipe.addProperty("A1", lower + ":1"); item.add("recipe", recipe); return item;
    }

    @Test
    public void currentRecipeFamiliesSuppressSupersededHasteAndWolfRecommendations() throws Exception {
        var cf = HypixelItemsCache.class.getDeclaredField("CATALOG"); cf.setAccessible(true); var catalog = cf.get(null);
        var sf = catalog.getClass().getDeclaredField("snapshot"); sf.setAccessible(true); var oldCatalog = sf.get(catalog);
        var nf = dev.vy.betterpv.client.neu.NeuRepoCache.class.getDeclaredField("ITEMS"); nf.setAccessible(true); var oldRepo = nf.get(null);
        try {
            var definitions = new java.util.HashMap<String, JsonObject>();
            for (String id : List.of("HASTE_TALISMAN", "HASTE_RING", "HASTE_ARTIFACT", "WOLF_TALISMAN", "WOLF_RING", "WOLF_ARTIFACT"))
                definitions.put(id, accessoryDefinition(id, id.endsWith("ARTIFACT") ? "EPIC" : id.endsWith("RING") ? "RARE" : "UNCOMMON"));
            sf.set(catalog, definitions);
            nf.set(null, Map.of("HASTE_RING", upgradedAccessory("HASTE_RING", "HASTE_TALISMAN"), "HASTE_ARTIFACT", upgradedAccessory("HASTE_ARTIFACT", "HASTE_RING"), "WOLF_ARTIFACT", upgradedAccessory("WOLF_ARTIFACT", "WOLF_RING")));
            assertEquals(dev.vy.betterpv.client.data.MagicalPowerCalculator.accessoryFamily("HASTE_TALISMAN"), dev.vy.betterpv.client.data.MagicalPowerCalculator.accessoryFamily("HASTE_ARTIFACT"));
            assertEquals(dev.vy.betterpv.client.data.MagicalPowerCalculator.accessoryFamily("WOLF_RING"), dev.vy.betterpv.client.data.MagicalPowerCalculator.accessoryFamily("WOLF_ARTIFACT"));
            var owned = List.of(new dev.vy.betterpv.client.data.MissingAccessories.OwnedAccessory("HASTE_ARTIFACT", "LEGENDARY", true, List.of()), new dev.vy.betterpv.client.data.MissingAccessories.OwnedAccessory("WOLF_ARTIFACT", "LEGENDARY", true, List.of()));
            var result = dev.vy.betterpv.client.data.MissingAccessories.compute(new dev.vy.betterpv.client.data.MissingAccessories.Profile(owned, true, false));
            assertTrue(result.entries().stream().noneMatch(e -> e.name().toUpperCase().contains("HASTE") || e.name().toUpperCase().contains("WOLF")));
        } finally { sf.set(catalog, oldCatalog); nf.set(null, oldRepo); }
    }

    @Test
    public void familyDiscoveryUsesAliasesAndRejectsRecipesCombiningIndependentAccessories() {
        var defs = List.of(accessoryDefinition("LOW", "COMMON"), accessoryDefinition("MID", "UNCOMMON"), accessoryDefinition("HIGH", "RARE"), accessoryDefinition("OTHER", "COMMON"), accessoryDefinition("COMPOSITE", "EPIC"));
        var combined = upgradedAccessory("COMPOSITE", "HIGH"); combined.getAsJsonObject("recipe").addProperty("A2", "OTHER:1");
        var positions = dev.vy.betterpv.client.data.AccessoryFamilyResolver.resolve(Map.of(), Map.of("OLD_MID", "MID"), defs,
            List.of(upgradedAccessory("MID", "LOW"), upgradedAccessory("HIGH", "OLD_MID"), combined), Map.of());
        assertEquals(positions.get("LOW").root(), positions.get("HIGH").root()); assertEquals(2, positions.get("HIGH").rank());
        assertFalse(positions.containsKey("OTHER")); assertFalse(positions.containsKey("COMPOSITE"));
    }

    @Test
    public void distinctBanksSumOnceAndCoinTooltipPreservesZeroAndMissingAccounts() throws Exception {
        var member = new JsonObject(); var profile = new JsonObject(); profile.addProperty("bank_account", 100); member.add("profile", profile);
        var root = new JsonObject(); var banking = new JsonObject(); banking.addProperty("balance", 100); root.add("banking", banking);
        assertEquals(200D, dev.vy.betterpv.client.networth.NetworthCalculator.bank(root, member), 0D);
        assertEquals(200D, dev.vy.betterpv.client.networth.NetworthCalculator.calculate(member, root, null, Map.of()).total(), 0D);
        assertNull(dev.vy.betterpv.client.networth.NetworthCalculator.personalBankBalance(new JsonObject()));
        profile.addProperty("bank_account", 0);
        assertEquals(0D, dev.vy.betterpv.client.networth.NetworthCalculator.personalBankBalance(member), 0D);
        var snapshot = dev.vy.betterpv.client.data.ProfileSnapshot.loading("test").withBankBalances(100D, 200D).withWeightText("test").withNetworthText("test");
        assertEquals(300D, snapshot.bankCoins(), 0D);
        assertEquals(100D, snapshot.bankBalances().personal(), 0D);
        assertEquals(200D, snapshot.bankBalances().coop(), 0D);
        var tooltip = Class.forName("dev.vy.betterpv.client.gui.home.HomeTooltips").getDeclaredMethod("coins", double.class, Double.class, Double.class);
        tooltip.setAccessible(true);
        String text = tooltip.invoke(null, 10D, 0D, 200D).toString();
        assertTrue(text.contains("Personal Bank")); assertTrue(text.contains("Co-op Bank")); assertTrue(text.contains("Total Coins"));
        text = tooltip.invoke(null, 10D, null, 200D).toString();
        assertFalse(text.contains("Personal Bank"));
        var networth = new dev.vy.betterpv.client.networth.NetworthBreakdown(100, List.of(),
            "123 item stacks and 2 pets have unresolved base prices; 72 item stacks have missing optional components; networth is partial. 358 item stacks use estimated prices.");
        assertTrue(networth.note().contains("123"));
        assertFalse(networth.tooltipLines().toString().contains("partial"));
        assertFalse(networth.tooltipLines().toString().contains("123 item"));
    }

    @Test
    public void dungeonHeadsKeepUpgradesAndShardIdentityAvoidsGenericBaseAndDoubleCounting() throws Exception {
        var previous = VyrivPriceCache.market(); var oldSky = SkyHelperPriceCache.snapshot();
        var fallback = SkyHelperPriceCache.class.getDeclaredField("snapshot"); fallback.setAccessible(true);
        var catalogField = HypixelItemsCache.class.getDeclaredField("CATALOG"); catalogField.setAccessible(true);
        var catalog = catalogField.get(null); var field = catalog.getClass().getDeclaredField("snapshot"); field.setAccessible(true);
        var oldCatalog = field.get(catalog);
        try {
            var head = new JsonObject(); head.addProperty("soulbound", "COOP");
            field.set(catalog, Map.of("GOLD_TEST_HEAD", head));
            long now = System.currentTimeMillis();
            VyrivPriceCache.install(new MarketSnapshot(1, Map.of("HOT_POTATO_BOOK", new MarketSnapshot.Bazaar(40_000D, 50_000D, null, null, null, null, null, null)),
                Map.of("GOLD_TEST_HEAD", new MarketSnapshot.Auction(100_000D, null, null, 3),
                    "RAGNAROCK_AXE", new MarketSnapshot.Auction(1_200_000D, null, null, 20)),
                Map.of(), Map.of(), Map.of(), Map.of("auction", new MarketSnapshot.Freshness(now, 420_000L), "bazaar", new MarketSnapshot.Freshness(now, 420_000L))));
            fallback.set(null, new SkyHelperPriceCache.Snapshot(Map.of("ATTRIBUTE_SHARD_TEST_ATTRIBUTE", 83_737.5D, "ATTRIBUTE_SHARD", 5_000D), now, 1));
            var ea = new CompoundTag(); ea.putString("id", "GOLD_TEST_HEAD"); ea.putInt("hot_potato_count", 10);
            var result = ItemWorth.breakdown(new InventoryDecoder.Stack("GOLD_TEST_HEAD", 1, ea, List.of(), true));
            assertEquals(500_000D, result.total(), 0D); assertFalse(result.missingBase());
            ea = new CompoundTag(); ea.putString("id", "ATTRIBUTE_SHARD"); var attributes = new CompoundTag(); attributes.putInt("test_attribute", 1); ea.put("attributes", attributes);
            assertEquals(251_212.5D, ItemWorth.value(new InventoryDecoder.Stack("ATTRIBUTE_SHARD", 3, ea, List.of(), false)), 0D);
            ea = new CompoundTag(); ea.putString("id", "RAGNAROCK_AXE"); attributes = new CompoundTag(); attributes.putInt("unknown_attribute", 3); ea.put("attributes", attributes);
            result = ItemWorth.breakdown(new InventoryDecoder.Stack("RAGNAROCK_AXE", 1, ea, List.of(), false));
            assertEquals(1_200_000D, result.total(), 0D); assertFalse(result.missingBase()); assertTrue(result.missingComponents());
        } finally {
            field.set(catalog, oldCatalog); fallback.set(null, oldSky); VyrivPriceCache.install(previous);
        }
    }

    @org.junit.BeforeClass
    public static void isolatePersistentCaches() throws Exception {
        var directory = java.nio.file.Files.createTempDirectory("betterpv-networth-tests-");
        System.setProperty("betterpv.networthReferences", directory.resolve("prices.json").toString());
        System.setProperty("betterpv.museumCache", directory.resolve("museum.json").toString());
        EconomicClassifier.load();
    }

    @Test
    public void economicIdentityDistinguishesNativeBindingFromMuseumDonationAndUnknownMetadata() throws Exception {
        var catalogField = HypixelItemsCache.class.getDeclaredField("CATALOG"); catalogField.setAccessible(true);
        var catalog = catalogField.get(null); var field = catalog.getClass().getDeclaredField("snapshot"); field.setAccessible(true);
        var previous = field.get(catalog);
        try {
            var tradeable = new JsonObject(); tradeable.addProperty("can_trade", true);
            var nativeBound = new JsonObject(); nativeBound.addProperty("soulbound", "SOLO");
            field.set(catalog, Map.of("TEST_DONATION", tradeable, "TEST_UNKNOWN_BOUND", nativeBound, "BIG_BRAIN_TALISMAN", nativeBound));
            var donated = new CompoundTag(); donated.putLong("donated_museum", 1L);
            var result = EconomicClassifier.classify("TEST_DONATION", donated, List.of("Co-op Soulbound"));
            assertEquals(EconomicClassifier.Tradeability.TRADEABLE, result.tradeability()); assertTrue(result.instanceBound()); assertFalse(result.knownZero());
            assertEquals(EconomicClassifier.Tradeability.UNKNOWN, EconomicClassifier.classify("TEST_NO_FLAGS", null, List.of()).tradeability());
            assertFalse(EconomicClassifier.classify("TEST_UNKNOWN_BOUND", null, List.of()).knownZero());
            assertTrue(EconomicClassifier.classify("BIG_BRAIN_TALISMAN", null, List.of()).knownZero());
            assertNull(NetworthPrices.base("TEST_UNKNOWN_BOUND"));
        } finally { field.set(catalog, previous); }
    }

    @Test
    public void economicConversionsUseVerifiedRatesAndPetPolicyKeepsHeldItems() throws Exception {
        var previous = VyrivPriceCache.market();
        try {
            long now = System.currentTimeMillis();
            VyrivPriceCache.install(new MarketSnapshot(1, Map.of(
                "MAGMA_FISH", new MarketSnapshot.Bazaar(90D, 100D, null, null, null, null, null, null),
                "LOTUS", new MarketSnapshot.Bazaar(9D, 10D, null, null, null, null, null, null),
                "PET_ITEM_TITANIUM_MINECART", new MarketSnapshot.Bazaar(20D, 25D, null, null, null, null, null, null)),
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of("bazaar", new MarketSnapshot.Freshness(now, 420_000L))));
            assertEquals(2_400D, NetworthPrices.base("LAVA_HORSE_DIAMOND").value(), 0D);
            assertEquals(640D, NetworthPrices.material("COMMON_FROG_DIAMOND").value(), 0D);
            assertEquals(16_000D, ItemWorth.value(new InventoryDecoder.Stack("GUSHER_BRONZE", 5, null, List.of(), true)), 0D);
            assertEquals(1_000_000D, NetworthPrices.base("WOLF_PAW").value(), 0D);
            assertEquals(1_000_000D, NetworthPrices.base("WEDDING_RING_9").value(), 0D);
            assertEquals(10_000D, NetworthPrices.base("SOUL_CAMPFIRE_TALISMAN_21").value(), 0D);
            var acquisition = NetworthPrices.base("KUUDRA_FOLLOWER_HELMET");
            assertEquals(10_000_000D, acquisition.value(), 0D); assertFalse(acquisition.complete());
            var pet = new JsonObject(); pet.addProperty("type", "EERIE"); pet.addProperty("tier", "LEGENDARY"); pet.addProperty("exp", 0); pet.addProperty("heldItem", "PET_ITEM_TITANIUM_MINECART");
            assertEquals(25D, PetWorth.quote(pet, true).value(), 0D); assertTrue(PetWorth.quote(pet, true).complete());
            pet.addProperty("type", "KUUDRA"); pet.addProperty("tier", "UNCOMMON"); pet.remove("heldItem");
            assertEquals(ItemWorth.Coverage.KNOWN_ZERO, PetWorth.quote(pet, true).coverage());
        } finally { VyrivPriceCache.install(previous); }
    }

    @Test
    public void enchantmentSourcePlansPreserveTableZeroAndChargeSharedUpgradeOnce() throws Exception {
        var neuField = dev.vy.betterpv.client.neu.NeuRepoCache.class.getDeclaredField("ITEMS"); neuField.setAccessible(true);
        var previousNeu = neuField.get(null); var previousMarket = VyrivPriceCache.market();
        try {
            var book = new JsonObject(); book.addProperty("displayname", "Enchanted Book"); book.addProperty("nbttag", "{enchantments:{turbo_wheat:7}}");
            var lore = new com.google.gson.JsonArray(); for (var text : List.of("Sources:", "- Bazaar (I-V)", "- Turbo Gourd (VI)", "- Enchanted Turbo Gourd (VII)")) lore.add(text); book.add("lore", lore);
            var book2 = book.deepCopy(); book2.addProperty("nbttag", "{enchantments:{turbo_carrot:7}}");
            var tableBook = new JsonObject(); tableBook.addProperty("displayname", "Enchanted Book"); tableBook.addProperty("nbttag", "{enchantments:{protection:5}}");
            var tableLore = new com.google.gson.JsonArray(); tableLore.add("Source:"); tableLore.add("- Enchantment Table (I-V)"); tableBook.add("lore", tableLore);
            var gourd = new JsonObject(); gourd.addProperty("displayname", "Turbo Gourd"); var enchanted = new JsonObject(); enchanted.addProperty("displayname", "Enchanted Turbo Gourd");
            var silex = new JsonObject(); silex.addProperty("displayname", "Silex");
            var efficiency = book.deepCopy(); efficiency.addProperty("nbttag", "{enchantments:{efficiency:10}}");
            var efficiencyLore = new com.google.gson.JsonArray(); efficiencyLore.add("Source:"); efficiencyLore.add("- Silex (VI-X)"); efficiency.add("lore", efficiencyLore);
            neuField.set(null, Map.of("TURBO_WHEAT;7", book, "TURBO_CARROT;7", book2, "PROTECTION;5", tableBook, "TURBO_GOURD", gourd, "ENCHANTED_TURBO_GOURD", enchanted, "SIL_EX", silex, "EFFICIENCY;10", efficiency));
            EnchantmentEconomics.refresh();
            assertTrue(EnchantmentEconomics.tableAcquisition("ENCHANTMENT_PROTECTION_5"));
            assertNull(EnchantmentEconomics.plan("EFFICIENCY", 10));
            var plan = EnchantmentEconomics.plan("TURBO_WHEAT", 7); assertEquals(5, plan.baseLevel()); assertEquals(2, plan.upgrades().size());
            long now = System.currentTimeMillis();
            var products = new java.util.HashMap<String, MarketSnapshot.Bazaar>();
            for (var entry : Map.of("TEST_FARM_TOOL", 1_000D, "TURBO_GOURD", 100D, "ENCHANTED_TURBO_GOURD", 200D, "ENCHANTMENT_TURBO_WHEAT_5", 10D, "ENCHANTMENT_TURBO_CARROT_5", 20D).entrySet())
                products.put(entry.getKey(), new MarketSnapshot.Bazaar(entry.getValue(), entry.getValue(), null, null, null, null, null, null));
            VyrivPriceCache.install(new MarketSnapshot(1, products, Map.of(), Map.of(), Map.of(), Map.of(), Map.of("bazaar", new MarketSnapshot.Freshness(now, 420_000L))));
            var ea = new CompoundTag(); ea.putString("id", "TEST_FARM_TOOL"); var enchants = new CompoundTag(); enchants.putInt("turbo_wheat", 7); enchants.putInt("turbo_carrot", 7); ea.put("enchantments", enchants);
            assertEquals(1_330D, ItemWorth.value(new InventoryDecoder.Stack("TEST_FARM_TOOL", 1, ea, List.of(), false)), 0D);
        } finally { neuField.set(null, previousNeu); EnchantmentEconomics.refresh(); VyrivPriceCache.install(previousMarket); }
    }

    @Test
    public void acquisitionRecipesRespectOutputCountAndRejectCyclesAndUnknownZero() throws Exception {
        var field = HypixelItemsCache.class.getDeclaredField("CATALOG"); field.setAccessible(true);
        var catalog = field.get(null);
        var snapshot = catalog.getClass().getDeclaredField("snapshot"); snapshot.setAccessible(true);
        var previousCatalog = snapshot.get(catalog);
        var neuField = dev.vy.betterpv.client.neu.NeuRepoCache.class.getDeclaredField("ITEMS"); neuField.setAccessible(true);
        var previousNeu = neuField.get(null);
        try {
            var wood = new JsonObject(); wood.addProperty("npc_sell_price", 2);
            var unsellable = new JsonObject(); unsellable.addProperty("npc_sell_price", 0);
            snapshot.set(catalog, Map.of("TEST_RECIPE_WOOD", wood, "TEST_UNSELLABLE", unsellable));
            var recipe = new JsonObject(); recipe.addProperty("A1", "TEST_RECIPE_WOOD:2"); recipe.addProperty("count", 4); recipe.addProperty("type", "crafting");
            var recipes = new com.google.gson.JsonArray(); recipes.add(recipe);
            var stick = new JsonObject(); stick.add("recipes", recipes);
            var loopRecipe = new JsonObject(); loopRecipe.addProperty("A1", "TEST_CYCLE:1");
            var loop = new JsonObject(); loop.add("recipe", loopRecipe);
            neuField.set(null, Map.of("TEST_RECIPE_STICK", stick, "TEST_CYCLE", loop));
            assertEquals(1D, NetworthPrices.base("TEST_RECIPE_STICK").value(), 0D);
            assertTrue(NetworthPrices.base("TEST_RECIPE_STICK").estimated());
            assertNull(NetworthPrices.base("TEST_CYCLE"));
            assertNull(NetworthPrices.base("TEST_UNSELLABLE"));
        } finally {
            snapshot.set(catalog, previousCatalog);
            neuField.set(null, previousNeu);
        }
    }

    @Test
    public void networthAcceptsLowConfidenceEvidenceAndKeepsUnknownSeparateFromZero() throws Exception {
        var previous = VyrivPriceCache.market();
        try {
            long now = System.currentTimeMillis();
            VyrivPriceCache.install(new MarketSnapshot(2, Map.of(), Map.of(), Map.of(
                "TEST_LOW_SALES", new MarketSnapshot.Valuation(4_200_000D, 2, 2, now, "low", 2)),
                Map.of(), Map.of(), Map.of("valuation", new MarketSnapshot.Freshness(now, 1_800_000L))));
            var estimate = NetworthPrices.base("TEST_LOW_SALES");
            assertEquals(4_200_000D, estimate.value(), 0D);
            assertTrue(estimate.estimated());
            VyrivPriceCache.install(MarketSnapshot.empty());
            assertEquals(4_200_000D, NetworthPrices.base("TEST_LOW_SALES").value(), 0D);
            assertNull(NetworthPrices.base("TEST_UNKNOWN_NO_EVIDENCE"));
            var menu = new CompoundTag(); menu.putString("id", "SKYBLOCK_MENU");
            var zero = ItemWorth.breakdown(new InventoryDecoder.Stack("SKYBLOCK_MENU", 1, menu, List.of(), false));
            assertEquals(ItemWorth.Coverage.KNOWN_ZERO, zero.coverage());
            var attributes = new CompoundTag(); attributes.putString("id", "TEST_LOW_SALES");
            var enchants = new CompoundTag(); enchants.putInt("test_unknown_enchant", 1); attributes.put("enchantments", enchants);
            var partial = ItemWorth.breakdown(new InventoryDecoder.Stack("TEST_LOW_SALES", 1, attributes, List.of(), false));
            assertEquals(4_200_000D, partial.total(), 0D);
            assertFalse(partial.missingBase());
            assertTrue(partial.missingComponents());
            assertEquals(ItemWorth.Coverage.PARTIAL, partial.coverage());
        } finally { VyrivPriceCache.install(previous); }
    }

    @Test
    public void museumContentsSurviveReloadFailedRefreshAndRevalueWithoutDuplicates() throws Exception {
        Class<?> type = dev.vy.betterpv.client.data.MuseumCache.class;
        var loaded = type.getDeclaredField("LOADED"); loaded.setAccessible(true);
        ((java.util.concurrent.CompletableFuture<?>) loaded.get(null)).join();
        var uuid = java.util.UUID.randomUUID();
        var contents = new JsonObject(); contents.add("items", new JsonObject());
        dev.vy.betterpv.client.data.MuseumCache.put(uuid, "lime-test", contents, 0);
        dev.vy.betterpv.client.data.MuseumCache.put(uuid, "lime-test", null, 0);
        var io = type.getDeclaredField("IO"); io.setAccessible(true);
        ((java.util.concurrent.ExecutorService) io.get(null)).submit(() -> {}).get();
        var cache = type.getDeclaredField("CACHE"); cache.setAccessible(true);
        ((Map<?, ?>) cache.get(null)).clear();
        var load = type.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(null);
        assertEquals(contents, dev.vy.betterpv.client.data.MuseumCache.get(uuid, "lime-test").museumMember());

        var previous = VyrivPriceCache.market();
        var attributes = new CompoundTag(); attributes.putString("id", "TEST_MUSEUM_ITEM"); attributes.putString("uuid", "unique-donation");
        var stack = new InventoryDecoder.Stack("TEST_MUSEUM_ITEM", 1, attributes, List.of(), true);
        try {
            for (double price : new double[]{100D, 250D}) {
                VyrivPriceCache.install(new MarketSnapshot(3, Map.of(), Map.of("TEST_MUSEUM_ITEM", new MarketSnapshot.Auction(price, null, null, 3)),
                    Map.of(), Map.of(), Map.of(), Map.of("auction", new MarketSnapshot.Freshness(System.currentTimeMillis(), 420_000L))));
                var categories = Map.of("inventory", List.of(stack), "museum", List.of(stack, stack));
                var result = dev.vy.betterpv.client.networth.NetworthCalculator.calculate(new JsonObject(), new JsonObject(), contents, categories);
                assertEquals(price, result.total(), 0D);
                assertEquals(price, result.categories().stream().mapToDouble(c -> c.value()).sum(), 0D);
                var museumOnly = dev.vy.betterpv.client.networth.NetworthCalculator.calculate(new JsonObject(), new JsonObject(), contents, Map.of("museum", List.of(stack, stack)));
                assertEquals(price, museumOnly.total(), 0D);
            }
        } finally { VyrivPriceCache.install(previous); }
    }

    @Test
    public void documentedSoulboundPetReferencesRetainHeldItems() {
        var pet = new JsonObject(); pet.addProperty("type", "GRANDMA_WOLF"); pet.addProperty("tier", "LEGENDARY"); pet.addProperty("exp", 0);
        assertEquals(500_000D, PetWorth.quote(pet, true).value(), 0D);
        assertEquals(ItemWorth.Coverage.ESTIMATED, PetWorth.quote(pet, true).coverage());
        pet.addProperty("type", "RIFT_FERRET"); pet.addProperty("tier", "EPIC");
        assertEquals(50_000D, PetWorth.quote(pet, true).value(), 0D);
    }
    @Test
    public void coldHistoryUsesListingsAndLateExternalPricesWithoutCountingUpgradesTwice() throws Exception {
        long now = System.currentTimeMillis();
        var oldSky = SkyHelperPriceCache.snapshot();
        var oldMarket = VyrivPriceCache.market();
        var fallback = SkyHelperPriceCache.class.getDeclaredField("snapshot");
        fallback.setAccessible(true);
        var changes = new AtomicInteger();
        Runnable unsubscribe = ItemPricer.watchPrices(changes::incrementAndGet);
        try {
            var attributes = new CompoundTag();
            attributes.putString("id", "DIVAN_DRILL");
            attributes.putInt("hot_potato_count", 10);
            var drill = new InventoryDecoder.Stack("DIVAN_DRILL", 1, attributes, List.of(), false);
            var pet = new JsonObject();
            pet.addProperty("type", "GHOUL");
            pet.addProperty("tier", "LEGENDARY");
            pet.addProperty("exp", 22_000_000);
            pet.addProperty("heldItem", "PET_ITEM_TIER_BOOST");
            fallback.set(null, new SkyHelperPriceCache.Snapshot(Map.of(), 0, 0));

            var market = new MarketSnapshot(1, Map.of("HOT_POTATO_BOOK", new MarketSnapshot.Bazaar(35_000D, 50_000D, null, null, null, null, null, null)),
                Map.of("DIVAN_DRILL~ANY", new MarketSnapshot.Auction(2_125_000_000D, null, null, 1)),
                Map.of(), Map.of(), Map.of(), Map.of("auction", new MarketSnapshot.Freshness(now, 420_000L),
                    "bazaar", new MarketSnapshot.Freshness(now, 420_000L)));
            VyrivPriceCache.install(market);
            assertNull(ItemPricer.basePrice("DIVAN_DRILL"));
            assertEquals(2_125_000_000D, ItemWorth.value(drill), 0.0);
            assertEquals(0D, PetWorth.value(pet), 0.0);

            fallback.set(null, new SkyHelperPriceCache.Snapshot(Map.of(
                "LVL_100_LEGENDARY_GHOUL", 8_400_000D, "PET_ITEM_TIER_BOOST", 80_000_000D,
                "DIVAN_DRILL", 2_150_000_000D), now, 1));
            ItemPricer.pricesPublished();
            assertEquals(2, changes.get());
            assertEquals(8_400_000D, PetWorth.value(pet), 0.0);
            assertEquals(2_150_500_000D, ItemWorth.value(drill), 0.0);
            assertTrue(ItemWorth.breakdown(drill).complete());
        } finally {
            unsubscribe.run();
            fallback.set(null, oldSky);
            VyrivPriceCache.install(oldMarket);
        }
    }

    @Test
    public void limeEquipmentBasesAndSkinAndStarredMappingsPreserveUpgrades() throws Exception {
        var oldSky = SkyHelperPriceCache.snapshot();
        var oldMarket = VyrivPriceCache.market();
        var fallback = SkyHelperPriceCache.class.getDeclaredField("snapshot");
        fallback.setAccessible(true);
        try {
            VyrivPriceCache.install(new MarketSnapshot(1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()));
            fallback.set(null, new SkyHelperPriceCache.Snapshot(Map.of(
                "HOT_POTATO_BOOK", 50_000D,
                "INFERNAL_CRIMSON_LEGGINGS", 295_000_000D,
                "INFERNAL_CRIMSON_HELMET", 379_856_000D,
                "INFERNAL_CRIMSON_HELMET_SKINNED_CRIMSON_SPOOKY", 550_000_000D,
                "CRIMSON_SPOOKY", 200_000_000D,
                "STARRED_DAEDALUS_AXE", 160_000_000D,
                "DAEDALUS_AXE", 9_390_000D), System.currentTimeMillis(), 1));
            var ea = new CompoundTag();
            ea.putString("id", "INFERNAL_CRIMSON_LEGGINGS");
            ea.putInt("hot_potato_count", 10);
            var legs = new InventoryDecoder.Stack("INFERNAL_CRIMSON_LEGGINGS", 1, ea, List.of(), true);
            assertEquals(295_500_000D, ItemWorth.value(legs), 0D);
            assertTrue(ItemWorth.breakdown(legs).complete());

            ea = ea.copy();
            ea.putString("id", "INFERNAL_CRIMSON_HELMET");
            ea.putString("skin", "CRIMSON_SPOOKY");
            var helm = new InventoryDecoder.Stack("INFERNAL_CRIMSON_HELMET", 1, ea, List.of(), false);
            assertEquals(550_500_000D, ItemWorth.value(helm), 0D);
            assertEquals(380_356_000D, ItemWorth.value(helm, false), 0D);

            ea = new CompoundTag();
            ea.putString("id", "STARRED_DAEDALUS_AXE");
            var axe = new InventoryDecoder.Stack("STARRED_DAEDALUS_AXE", 1, ea, List.of(), false);
            assertEquals(160_000_000D, ItemWorth.value(axe), 0D);
        } finally {
            fallback.set(null, oldSky);
            VyrivPriceCache.install(oldMarket);
        }
    }

    @Test
    public void toolkitIncludesStoredToolsButNotInUseCopies() throws Exception {
        var ea = new CompoundTag();
        ea.putString("id", "SUNFLOWER_HOE");
        var tag = new CompoundTag();
        tag.put("ExtraAttributes", ea);
        var item = new CompoundTag();
        item.putShort("id", (short) 293);
        item.putByte("Count", (byte) 1);
        item.put("tag", tag);
        var list = new net.minecraft.nbt.ListTag();
        list.add(item);
        var root = new CompoundTag();
        root.put("i", list);
        var bytes = new java.io.ByteArrayOutputStream();
        net.minecraft.nbt.NbtIo.writeCompressed(root, bytes);
        var data = new JsonObject();
        data.addProperty("data", java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()));
        var slots = new JsonObject();
        slots.add("0", data);
        slots.add("1", data.deepCopy());
        var used = new JsonObject();
        used.addProperty("1", true);
        var inUse = new JsonObject();
        inUse.add("SUNFLOWER", used);
        var toolkit = new JsonObject();
        toolkit.add("SUNFLOWER", slots);
        toolkit.add("IN_USE", inUse);
        var garden = new JsonObject();
        garden.add("farming_toolkit", toolkit);
        var member = new JsonObject();
        member.add("garden_player_data", garden);
        var stored = InventoryDecoder.parseCategories(member, null).get("farming_toolkit");
        assertEquals(1, stored.size());
        assertEquals("SUNFLOWER_HOE", stored.get(0).id());
    }
}
