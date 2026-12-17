package dev.vy.betterpv.client.gui.inventories;

import static org.junit.Assert.assertEquals;

import java.util.List;
import net.minecraft.network.chat.Component;
import org.junit.Test;

public class GemstoneSackTooltipTest {
	@Test
	public void sumsOnlyStorableTiersAndKeepsTheirColours() {
		int[] counts = {Integer.MAX_VALUE, 1, 2, 3, 999};
		int[] colours = {0xaaaaaa, 0x55ff55, 0x5555ff, 0xaa00aa, 0xffaa00};
		for (String gem : List.of("RUBY", "PERIDOT", "CITRINE")) {
			var lines = InventoryPage.gemstoneSackTooltip(gem, counts);
			assertEquals(List.of("Rough: 2,147,483,647", "Flawed: 1", "Fine: 2", "Flawless: 3",
				"Total: 2,147,483,653"), lines.stream().skip(1).map(Component::getString).toList());
			for (int i = 0; i < colours.length; i++) {
				assertEquals(colours[i], lines.get(i + 1).getStyle().getColor().getValue());
			}
		}
	}
}
