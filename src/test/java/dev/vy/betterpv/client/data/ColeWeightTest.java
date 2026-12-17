package dev.vy.betterpv.client.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.gui.mining.MiningUi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ColeWeightTest {
	@Test
	public void revisedDivisorsYieldOnePointEach() {
		JsonObject member = JsonParser.parseString("""
			{
			  "player_data": {"experience": {"SKILL_MINING": 2400000}},
			  "mining_core": {
			    "powder_mithril": 700000, "powder_gemstone": 700000, "powder_glacite": 700000,
			    "crystals": {"jade_crystal": {"total_placed": 4}}
			  },
			  "collection": {
			    "GOLD_INGOT": 1450000, "DIAMOND": 500000, "COAL": 850000, "GRAVEL": 425000,
			    "QUARTZ": 600000, "TUNGSTEN": 67000, "UMBER": 65000
			  }
			}
			""").getAsJsonObject();
		var result = ColeWeight.calculate(MiningSnapshot.fromMember(member), collections(member), member);
		var expected = Map.ofEntries(
			Map.entry("Mining Experience", 2_400_000), Map.entry("Mithril Powder", 700_000),
			Map.entry("Gemstone Powder", 700_000), Map.entry("Glacite Powder", 700_000),
			Map.entry("Gold Ingot", 1_450_000), Map.entry("Diamond", 500_000),
			Map.entry("Coal", 850_000), Map.entry("Gravel", 425_000), Map.entry("Quartz", 600_000),
			Map.entry("Tungsten", 67_000), Map.entry("Umber", 65_000), Map.entry("Nucleus Runs", 4)
		);
		var lines = result.lines().stream().collect(Collectors.toMap(ColeWeight.Line::label, Function.identity()));
		expected.forEach((label, divisor) -> {
			assertEquals(label, divisor.doubleValue(), lines.get(label).perUnit(), 0.0);
			assertEquals(label, 1.0, lines.get(label).weight(), 0.0);
		});
		assertEquals(9_999_999_999d, lines.get("Sulphur").perUnit(), 0.0);
		assertEquals(expected.size(), result.total(), 0.0);
	}

	@Test
	public void timiteAndCopperUseProfileCollectionIdsAndAppearInTooltip() {
		JsonObject member = JsonParser.parseString("""
			{"collection": {"TIMITE": 525, "COPPER_INGOT": 1700000}}
			""").getAsJsonObject();
		var collections = collections(member);
		assertEquals(525L, collections.viewedAmount("TIMITE"));
		assertEquals(1_700_000L, collections.viewedAmount("COPPER_INGOT"));
		var result = ColeWeight.calculate(MiningSnapshot.empty(), collections, member);
		assertEquals(3.5, result.total(), 0.0);
		var byCategory = result.byCategory();
		assertTrue(byCategory.get("collection").contains(new ColeWeight.Line("collection", "Timite", 1.5, 525, 350)));
		assertTrue(byCategory.get("collection").contains(new ColeWeight.Line("collection", "Copper", 2.0, 1_700_000, 850_000)));
		assertTrue(tooltipText(result, false).contains("Overall: 3.5"));
		assertTrue(tooltipText(result, true).containsAll(List.of("Timite: 1.5", "Copper: 2.0")));
	}

	private static CollectionSnapshot collections(JsonObject member) {
		UUID player = UUID.fromString("00000000-0000-0000-0000-000000000001");
		JsonObject members = new JsonObject();
		members.add(player.toString().replace("-", ""), member);
		return CollectionSnapshot.fromAvailableCatalog(null, members, player, "Fixture");
	}

	private static List<String> tooltipText(ColeWeight.Result result, boolean shift) {
		return MiningUi.coleWeightHover(result, shift).stream()
			.map(PvTooltip.Line::toComponent)
			.map(line -> line.getString())
			.toList();
	}
}
