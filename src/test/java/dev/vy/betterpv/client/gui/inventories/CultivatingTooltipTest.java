package dev.vy.betterpv.client.gui.inventories;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import org.junit.Test;

public class CultivatingTooltipTest {
	@Test
	public void showsTheFullLongCountUsingNativeColors() {
		var attributes = new CompoundTag();
		attributes.putLong("farmed_cultivating", 3_580_300_001L);
		var lines = tooltip("§9Cultivating X");
		ItemTooltipEnricher.appendCultivatingCount(lines, attributes);
		var line = lines.get(1);
		assertEquals("Cultivating X 3,580,300,001", line.getString());
		assertEquals(0x5555ff, line.getSiblings().get(0).getStyle().getColor().getValue());
		assertEquals(0x555555, line.getSiblings().get(1).getStyle().getColor().getValue());
	}

	@Test
	public void preservesExistingLoreAndRequiresARealCounter() {
		var attributes = new CompoundTag();
		var missing = tooltip("§9Cultivating X");
		ItemTooltipEnricher.appendCultivatingCount(missing, attributes);
		assertEquals("Cultivating X", missing.get(1).getString());

		attributes.putInt("farmed_cultivating", 703_618);
		var existing = tooltip("§9Cultivating VI §8703,618");
		var nativeLine = existing.get(1);
		ItemTooltipEnricher.appendCultivatingCount(existing, attributes);
		assertSame(nativeLine, existing.get(1));
		ItemTooltipEnricher.appendCultivatingCount(missing, attributes);
		assertEquals("Cultivating X 703,618", missing.get(1).getString());
	}

	private static List<Component> tooltip(String enchant) {
		return new ArrayList<>(List.of(Component.literal("Farming tool"), ItemTooltipEnricher.legacyText(enchant)));
	}
}
