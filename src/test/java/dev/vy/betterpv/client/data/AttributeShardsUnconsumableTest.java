package dev.vy.betterpv.client.data;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AttributeShardsUnconsumableTest {
	@Test
	public void chameleonIsExcludedFromConsumableCatalog() {
		AttributeShardsData.reload();
		boolean sawChameleon = AttributeShardsData.all().stream().anyMatch(def ->
			"chameleon".equalsIgnoreCase(def.displayName())
				|| (def.bazaarName() != null && "SHARD_CHAMELEON".equalsIgnoreCase(def.bazaarName()))
		);
		// Catalog may be empty without a local NEU repo; only assert exclusion when data loaded.
		if (AttributeShardsData.all().isEmpty()) {
			return;
		}
		assertFalse("Chameleon must not appear in consumable attribute shards", sawChameleon);
		assertTrue(AttributeShardsData.all().stream().anyMatch(def ->
			def.displayName() != null && !def.displayName().isBlank()
		));
	}
}
