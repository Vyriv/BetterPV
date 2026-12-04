package dev.vy.betterpv.client.gui.museum;

import static org.junit.Assert.assertEquals;

import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.BeforeClass;
import org.junit.Test;

public final class MuseumPageTest {
	@BeforeClass
	public static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	public void refreshCooldownKeepsTheLoadedMuseumVisible() {
		MuseumPage page = new MuseumPage();
		page.applyMuseum(new JsonObject());
		page.showRefreshCooldown(60_000L);
		assertEquals(MuseumPage.LoadState.READY, page.state());
	}
}
