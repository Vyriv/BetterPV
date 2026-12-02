package dev.vy.betterpv.client.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.Test;

/** Maxed attributes must remain in the catalog rows used by search/grid. */
public class AttributeShardMaxedVisibilityTest {
	@Test
	public void maxedRowsStayPresentAndSearchableByName() {
		AttributeShardsData.ensureLoaded();
		List<AttributeShardsData.Def> defs = AttributeShardsData.all();
		// Unit tests run without ~/.betterpv NEU cache; skip when catalog is absent.
		if (defs.isEmpty()) {
			return;
		}
		AttributeShardsData.Def sample = defs.get(0);
		int forMax = AttributeShardsData.shardsForMax(sample.rarity());
		assertTrue(forMax > 0);

		List<ForagingSnapshot.AttributeShardRow> rows = defs.stream().map(def -> {
			int owned = def.stackId().equals(sample.stackId()) ? forMax : 0;
			int level = AttributeShardsData.levelFromShards(def.rarity(), owned);
			int maxLevel = AttributeShardsData.maxLevel(def.rarity());
			int shardsForMax = AttributeShardsData.shardsForMax(def.rarity());
			String name = def.abilityName().isBlank() ? def.displayName() : def.abilityName();
			return new ForagingSnapshot.AttributeShardRow(
				def.stackId(), name, def.iconId(), def.rarity(), def.priceId(),
				level, Math.max(1, maxLevel), owned, shardsForMax, level > 0 || owned > 0
			);
		}).toList();

		assertFalse(rows.isEmpty());
		ForagingSnapshot.AttributeShardRow maxed = rows.stream()
			.filter(r -> r.stackId().equals(sample.stackId()))
			.findFirst()
			.orElseThrow();
		assertEquals(AttributeShardsData.maxLevel(sample.rarity()), maxed.level());
		assertTrue(maxed.level() >= maxed.maxLevel());

		String needle = maxed.name().toLowerCase(Locale.ROOT);
		assertTrue(needle.length() >= 1);
		assertTrue(rows.stream().anyMatch(r ->
			r.name().toLowerCase(Locale.ROOT).contains(needle)
				&& r.level() >= r.maxLevel()
		));
	}
}
