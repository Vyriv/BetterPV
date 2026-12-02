package dev.vy.betterpv.client.gui.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import org.junit.Test;

public final class HomePageNetworthClickTest {
	@Test
	public void leftClickTogglesCosmeticsAndRightClickTogglesUnsoulbound() {
		HomePage page = new HomePage(ProfileSnapshot.loading("Notch"));
		page.setNetworthHitForTest(10, 20, 40, 9);

		assertTrue(page.networthIncludesCosmetics());
		assertFalse(page.networthUnsoulboundOnly());

		assertTrue(page.clickNetworth(15, 24, InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(page.networthIncludesCosmetics());
		assertFalse(page.networthUnsoulboundOnly());

		assertTrue(page.clickNetworth(15, 24, InputConstants.MOUSE_BUTTON_RIGHT));
		assertFalse(page.networthIncludesCosmetics());
		assertTrue(page.networthUnsoulboundOnly());

		assertTrue(page.clickNetworth(15, 24, InputConstants.MOUSE_BUTTON_LEFT));
		assertTrue(page.networthIncludesCosmetics());
		assertTrue(page.networthUnsoulboundOnly());
	}

	@Test
	public void middleClickAndMissesDoNotToggle() {
		HomePage page = new HomePage(ProfileSnapshot.loading("Notch"));
		page.setNetworthHitForTest(10, 20, 40, 9);

		assertFalse(page.clickNetworth(15, 24, InputConstants.MOUSE_BUTTON_MIDDLE));
		assertTrue(page.networthIncludesCosmetics());
		assertFalse(page.networthUnsoulboundOnly());

		assertFalse(page.clickNetworth(0, 0, InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(page.clickNetworth(0, 0, InputConstants.MOUSE_BUTTON_RIGHT));
		assertTrue(page.networthIncludesCosmetics());
		assertFalse(page.networthUnsoulboundOnly());
	}
}
