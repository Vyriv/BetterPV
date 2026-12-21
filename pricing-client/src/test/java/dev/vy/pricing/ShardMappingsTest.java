package dev.vy.pricing;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShardMappingsTest {
    @Test void abilityAndCreatureNamesResolveBazaarWithoutChangingAuctionIdentityOrUnits() {
        assertEquals("SHARD_BURNINGSOUL", ShardMappings.bazaarId("ATTRIBUTE_SHARD_ATTACK_SPEED;1"));
        assertEquals("SHARD_MATCHO", ShardMappings.bazaarId("ATTRIBUTE_SHARD_MATCHO"));
        assertEquals("ATTRIBUTE_SHARD_IGNITION;7", ShardMappings.bazaarId("ATTRIBUTE_SHARD_IGNITION;7"));
        assertEquals("ATTRIBUTE_SHARD_UNKNOWN;1", ShardMappings.bazaarId("ATTRIBUTE_SHARD_UNKNOWN;1"));
        var product = new MarketSnapshot.Bazaar(10D, 12D, null, null, null, null, null, null);
        var auction = new MarketSnapshot.Auction(15D, null, null, 1);
        var snapshot = new MarketSnapshot(1, Map.of("SHARD_BURNINGSOUL", product),
            Map.of("ATTRIBUTE_SHARD_ATTACK_SPEED;1", auction), Map.of(), Map.of(), Map.of(), Map.of());
        assertSame(product, snapshot.bazaar("ATTRIBUTE_SHARD_ATTACK_SPEED;1"));
        assertSame(auction, snapshot.cleanAuction("ATTRIBUTE_SHARD_ATTACK_SPEED;1"));
        assertEquals("ATTRIBUTE_SHARD_ATTACK_SPEED;1", snapshot.canonical("ATTRIBUTE_SHARD_ATTACK_SPEED;1"));
    }
}
