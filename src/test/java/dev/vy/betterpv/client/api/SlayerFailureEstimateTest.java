package dev.vy.betterpv.client.api;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SlayerFailureEstimateTest {
	@Test
	public void combinesTiersAndExcludesAnOngoingQuest() {
		JsonObject member = JsonParser.parseString("""
			{"slayer":{"slayer_quest":{"type":"zombie","tier":0},"slayer_bosses":{
				"zombie":{"boss_attempts_tier_0":10,"boss_kills_tier_0":6,
					"boss_attempts_tier_1":4,"boss_kills_tier_1":3},
				"wolf":{"boss_kills_tier_3":40}
			}}}
			""").getAsJsonObject();
		assertEquals(new ProfileHomeParser.SlayerFailureEstimate(4, 13500, true, true),
			ProfileHomeParser.estimateSlayerFailures(member));
	}

	@Test
	public void distinguishesMissingDataFromZeroFailures() {
		assertEquals(new ProfileHomeParser.SlayerFailureEstimate(0, 0, false, false),
			ProfileHomeParser.estimateSlayerFailures(new JsonObject()));
	}
}
