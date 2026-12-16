package dev.vy.betterpv.client.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.price.HypixelItemsCache;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Base64;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class MagicalPowerRequirementsTest {
	private static final String SLAYER = """
		{"type":"SLAYER","slayer_boss_type":"zombie","level":6}
		""";
	private Object catalog;
	private Field snapshot;
	private Object previousSnapshot;

	@Before
	public void rememberCatalog() throws ReflectiveOperationException {
		Field field = HypixelItemsCache.class.getDeclaredField("CATALOG");
		field.setAccessible(true);
		catalog = field.get(null);
		snapshot = catalog.getClass().getDeclaredField("snapshot");
		snapshot.setAccessible(true);
		previousSnapshot = snapshot.get(catalog);
	}

	@After
	public void restoreCatalog() throws IllegalAccessException {
		if (snapshot != null) snapshot.set(catalog, previousSnapshot);
	}

	@Test
	public void selectsUsableFamilyMemberBeforeApplyingRarityAndDuplicateRules() throws Exception {
		snapshot.set(catalog, Map.of(
			"HEALING_TALISMAN", item("COMMON", """
				{"type":"SLAYER","slayer_boss_type":"zombie","level":3}
				"""),
			"HEALING_RING", item("UNCOMMON", SLAYER)));
		JsonObject member = bag(json("""
			{"slayer":{"slayer_bosses":{"zombie":{"xp":19999}}}}
			"""), stack("HEALING_RING", 1), stack("HEALING_TALISMAN", 0), stack("HEALING_TALISMAN", 1));
		assertEquals(5, MagicalPowerCalculator.fromMember(member));
		assertEquals(3, InventoryDecoder.parseCategories(member, null).get("accessories").size());
		member.getAsJsonObject("slayer").getAsJsonObject("slayer_bosses").getAsJsonObject("zombie").addProperty("xp", 20000);
		assertEquals(8, MagicalPowerCalculator.fromMember(member));
	}

	@Test
	public void missingCatalogOrProgressAndUnknownRequirementsLeaveAccessoriesActive() throws Exception {
		JsonObject member = bag(json("""
			{"slayer_bosses":{"zombie":{"xp":"invalid"}}}
			"""), stack("HEALING_RING", 0));
		snapshot.set(catalog, Map.of("HEALING_RING", item("UNCOMMON", SLAYER, "{\"type\":\"FUTURE\"}")));
		assertEquals(5, MagicalPowerCalculator.fromMember(member));
		assertEquals(5, MagicalPowerCalculator.fromMember(bag(new JsonObject(), stack("HEALING_RING", 0))));
		member.getAsJsonObject("slayer_bosses").getAsJsonObject("zombie").addProperty("xp", 0);
		assertEquals(0, MagicalPowerCalculator.fromMember(member));
		snapshot.set(catalog, null);
		assertTrue(MagicalPowerCalculator.fromMember(member) > 0);
	}

	@Test
	public void evaluatesModernAndLegacyHotmXpAtTheLevelBoundary() {
		JsonObject requirement = item("RARE", "{\"type\":\"HEART_OF_THE_MOUNTAIN\",\"tier\":3}");
		assertTrue(AccessoryRequirements.hasUnmetRequirement(requirement,
			json("{\"skill_tree\":{\"experience\":{\"mining\":11999}}}")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(requirement,
			json("{\"mining_core\":{\"experience\":12000}}")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(requirement,
			json("{\"skill_tree\":{\"experience\":{\"foraging\":1}}}")));
	}

	@Test
	public void evaluatesTrophyRewardRanksAndExplicitHarpProgress() {
		JsonObject lava = item("RARE", "{\"type\":\"TROPHY_FISHING\",\"trophy_type\":\"LAVA\",\"reward\":\"GOLD\"}");
		assertTrue(AccessoryRequirements.hasUnmetRequirement(lava, json("{\"trophy_fish\":{\"rewards\":[1,2]}}")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(lava, json("{\"trophy_fish\":{\"rewards\":[4]}}")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(lava, json("{\"trophy_fish\":{\"total_caught\":0}}")));
		JsonObject frog = item("RARE", "{\"type\":\"TROPHY_FISHING\",\"trophy_type\":\"FROG\",\"reward\":\"SILVER\"}");
		assertTrue(AccessoryRequirements.hasUnmetRequirement(frog, json("{\"trophy_frogs\":{\"rewards\":[\"BRONZE\"]}}")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(frog, json("{\"trophy_frog\":{\"rewards\":[\"SILVER\"]}}")));
		JsonObject melody = item("EPIC", "{\"type\":\"MELODY_HAIR\"}");
		assertTrue(AccessoryRequirements.hasUnmetRequirement(melody, json("""
			{"foraging":{"songs":{"harp":{"claimed_talisman":false}}}}
			""")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(melody, json("""
			{"quests":{"harp_quest":{"claimed_talisman":true}}}
			""")));
		assertFalse(AccessoryRequirements.hasUnmetRequirement(melody, new JsonObject()));
	}

	@Test
	public void onlyUnavailableBagsFallBackToTheHistoricalMaximum() throws Exception {
		snapshot.set(catalog, Map.of("HEALING_RING", item("UNCOMMON", SLAYER)));
		String profile = """
			{"accessory_bag_storage":{"highest_magical_power":800,"selected_power":"sighted"},
			 "slayer_bosses":{"zombie":{"xp":0}}}
			""";
		JsonObject excluded = bag(json(profile), stack("HEALING_RING", 0));
		JsonObject empty = bag(json(profile));
		JsonObject corrupt = bag(json(profile));
		corrupt.getAsJsonObject("inventory").getAsJsonObject("bag_contents").addProperty("talisman_bag", "invalid NBT");
		assertEquals(0, MagicalPowerCalculator.fromMemberOrHistorical(excluded));
		assertEquals(0, MagicalPowerCalculator.fromMemberOrHistorical(empty));
		assertEquals(800, MagicalPowerCalculator.fromMemberOrHistorical(json(profile)));
		assertEquals(800, MagicalPowerCalculator.fromMemberOrHistorical(corrupt));
		assertEquals(0, CrimsonKuudraCard.from(excluded, Map.of()).magicalPower());
		assertEquals(800, CrimsonKuudraCard.from(corrupt, Map.of()).magicalPower());
		assertTrue(intelligence(corrupt) > intelligence(excluded));
	}

	@Test
	public void retainsHegemonyRecombobulationAbicaseAndConsumedPrismBonuses() throws Exception {
		snapshot.set(catalog, Map.of("HEGEMONY_ARTIFACT", item("LEGENDARY"), "FIXTURE_ABICASE", item("RARE")));
		JsonObject member = bag(json("""
			{"nether_island_player_data":{"abiphone":{"active_contacts":["a","b","c","d","e","f"]}},
			 "rift":{"access":{"consumed_prism":true}}}
			"""), stack("HEGEMONY_ARTIFACT", 1), stack("FIXTURE_ABICASE", 0), stack("FIXTURE_ABICASE", 0), stack("RIFT_PRISM", 0));
		assertEquals(44 + 8 + 3 + 11, MagicalPowerCalculator.fromMember(member));
	}

	private static double intelligence(JsonObject member) {
		return PlayerStatsCalculator.fromMember(member).entries().stream()
			.filter(entry -> entry.id().equals("intelligence"))
			.findFirst().orElseThrow().value().orElse(0);
	}

	private static JsonObject item(String tier, String... requirements) {
		return json("{\"tier\":\"" + tier + "\",\"requirements\":[" + String.join(",", requirements) + "]}");
	}

	private static JsonObject json(String json) {
		return JsonParser.parseString(json).getAsJsonObject();
	}

	private static CompoundTag stack(String id, int recombobulators) {
		CompoundTag attributes = new CompoundTag();
		attributes.putString("id", id);
		attributes.putInt("rarity_upgrades", recombobulators);
		CompoundTag stack = new CompoundTag();
		stack.put("ExtraAttributes", attributes);
		return stack;
	}

	private static JsonObject bag(JsonObject member, CompoundTag... stacks) throws IOException {
		ListTag slots = new ListTag();
		for (CompoundTag stack : stacks) slots.add(stack);
		CompoundTag root = new CompoundTag();
		root.put("i", slots);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		NbtIo.writeCompressed(root, bytes);
		JsonObject inventory = json("{\"bag_contents\":{\"talisman_bag\":{}}}");
		inventory.getAsJsonObject("bag_contents").getAsJsonObject("talisman_bag")
			.addProperty("data", Base64.getEncoder().encodeToString(bytes.toByteArray()));
		member.add("inventory", inventory);
		return member;
	}
}
