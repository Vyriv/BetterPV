package dev.vy.betterpv.client;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class HypixelProfileSpyButtonTest {
    @Test
    public void acceptsRegularPossessive() {
        assertEquals("PekkaE342", HypixelProfileSpyButton.playerNameFromTitle("PekkaE342's Profile"));
        assertEquals("Mimoichthys", HypixelProfileSpyButton.playerNameFromTitle("Mimoichthys's Profile"));
    }

    @Test
    public void acceptsTrailingApostropheForNamesEndingInS() {
        assertEquals("Mimoichthys", HypixelProfileSpyButton.playerNameFromTitle("Mimoichthys' Profile"));
        assertEquals("ExampleS", HypixelProfileSpyButton.playerNameFromTitle("ExampleS' Profile"));
    }

    @Test
    public void rejectsUnrelatedOrInvalidTitles() {
        assertNull(HypixelProfileSpyButton.playerNameFromTitle("PekkaE342' Profile"));
        assertNull(HypixelProfileSpyButton.playerNameFromTitle("npc's Profile"));
        assertNull(HypixelProfileSpyButton.playerNameFromTitle("Player's Inventory"));
        assertNull(HypixelProfileSpyButton.playerNameFromTitle("ab's Profile"));
        assertNull(HypixelProfileSpyButton.playerNameFromTitle("abcdefghijklmnopq's Profile"));
        assertNull(HypixelProfileSpyButton.playerNameFromTitle(null));
    }
}
