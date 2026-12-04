package dev.vy.betterpv.client.data;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MinionSlotsTest {
	@Test
	public void tracksCoopCraftBracketsAlongsideCommunitySlots() {
		assertEquals(1, CollectionSnapshot.MinionSlots.fromCrafts(14, 2).remaining());
		assertEquals(9, CollectionSnapshot.MinionSlots.fromCrafts(15, 2).slots());
		assertEquals(30, CollectionSnapshot.MinionSlots.fromCrafts(15, 2).nextThreshold());
		assertEquals(32, CollectionSnapshot.MinionSlots.fromCrafts(700, 5).slots());
		assertEquals(0, CollectionSnapshot.MinionSlots.fromCrafts(700, 5).remaining());
	}
}
