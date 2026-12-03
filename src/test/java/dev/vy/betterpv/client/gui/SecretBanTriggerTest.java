package dev.vy.betterpv.client.gui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class SecretBanTriggerTest {
	@Test
	public void matchesOnlyTheExactSecretNameIgnoringCase() {
		assertTrue(SecretBanTrigger.matches("banme"));
		assertTrue(SecretBanTrigger.matches("BANME"));
		assertTrue(SecretBanTrigger.matches("BaNmE"));
		assertFalse(SecretBanTrigger.matches(null));
		assertFalse(SecretBanTrigger.matches("banme2"));
		assertFalse(SecretBanTrigger.matches("notbanme"));
		assertFalse(SecretBanTrigger.matches("ban me"));
		assertFalse(SecretBanTrigger.matches(" banme"));
	}

	@Test
	public void waitsForLoadingAndCannotStartAgainWhileScheduledOrActive() {
		assertFalse(SecretBanTrigger.readyToStart(0, false, false));
		assertFalse(SecretBanTrigger.readyToStart(899, false, false));
		assertTrue(SecretBanTrigger.readyToStart(900, false, false));
		assertFalse(SecretBanTrigger.readyToStart(900, true, false));
		assertFalse(SecretBanTrigger.readyToStart(900, false, true));
	}
}
