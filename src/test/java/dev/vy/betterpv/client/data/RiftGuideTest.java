package dev.vy.betterpv.client.data;

import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class RiftGuideTest {
	@Test
	public void countsVerminAsDepositsAndKeepsMissingObjectivesUnknown() {
		var member = JsonParser.parseString("""
			{"rift":{"west_village":{"kat_house":{"bin_collected_spider":81}}},
			"objectives":{"rift_unhinged_kloon":{"status":"COMPLETE"},"rift_complete_okron":{"status":"ACTIVE"}}}
			""").getAsJsonObject();
		var west = RiftSnapshot.fromMember(member).questRegions().stream()
			.filter(region -> region.title().equals("West Village")).findFirst().orElseThrow();
		assertTrue(west.lines().stream().anyMatch(line -> line.label().equals("Cleanup the Infested House")
			&& line.value().startsWith("Unknown") && line.value().contains("81 vermin deposited")));
		assertTrue(west.lines().stream().anyMatch(line -> line.label().equals("Hacking for dummies")
			&& line.value().startsWith("Complete")));
		assertTrue(west.lines().stream().anyMatch(line -> line.label().equals("Ward against the fireball")
			&& line.value().startsWith("Incomplete")));
	}
}
