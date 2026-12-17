package dev.vy.betterpv.client.gui;

import static org.junit.Assert.*;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.Test;

public class PvTooltipStyleTest {
	@Test
	public void preservesTheStruckSpacesThatFormTheNativeProgressBar() {
		var bar = Component.literal("       ").withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD, ChatFormatting.STRIKETHROUGH)
			.append(Component.literal("                  ").withStyle(
				ChatFormatting.WHITE, ChatFormatting.BOLD, ChatFormatting.STRIKETHROUGH));
		var lore = Component.empty().append(bar).append(Component.literal(" 29.02%").withStyle(ChatFormatting.YELLOW));
		var line = PvTooltip.lineFromComponent(lore);

		assertFalse(line.isBlank());
		var spans = line.spans();
		assertEquals("       ", spans.get(0).text());
		assertEquals("                  ", spans.get(1).text());
		assertEquals(0xff55ff55, spans.get(0).color());
		assertEquals(0xffffffff, spans.get(1).color());
		assertTrue(spans.get(0).toComponent().getStyle().isBold());
		assertTrue(spans.get(0).toComponent().getStyle().isStrikethrough());
		assertTrue(spans.get(1).toComponent().getStyle().isStrikethrough());
		assertFalse(spans.get(2).toComponent().getStyle().isStrikethrough());
	}
}
