package dev.vy.betterpv.client.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.junit.Test;

public final class FakeBanScreenTest {
	@Test
	public void banMessageKeepsFixedDurationAndAppealFormatting() {
		Component message = FakeBanScreen.reasonMessage("ABC1234");
		assertEquals("You are temporarily banned for 29d 23h 59m 58s from this server!\n\n"
			+ "Reason: Suspicious account activity/Other\n"
			+ "Find out more: https://www.hypixel.net/appeal\n"
			+ "Ban ID: #ABC1234\n"
			+ "Sharing your Ban ID may affect the processing of your appeal!", message.getString());
		assertEquals(0xFF5555, message.getSiblings().get(0).getStyle().getColor().getValue());
		assertEquals(0xFFFFFF, message.getSiblings().get(1).getStyle().getColor().getValue());
		assertEquals(0xAAAAAA, message.getSiblings().get(4).getStyle().getColor().getValue());
		Component appeal = message.getSiblings().get(8);
		assertEquals(0x55FFFF, appeal.getStyle().getColor().getValue());
		assertTrue(appeal.getStyle().isUnderlined());
		assertTrue(appeal.getStyle().getClickEvent() instanceof ClickEvent.OpenUrl);
	}
}
