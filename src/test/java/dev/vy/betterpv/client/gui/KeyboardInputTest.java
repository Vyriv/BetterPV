package dev.vy.betterpv.client.gui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import org.junit.Test;

public final class KeyboardInputTest {
	@Test
	public void directionalKeysUseTheCurrentMinecraftBackend() {
		assertTrue(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_UP));
		assertTrue(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_DOWN));
		assertTrue(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_LEFT));
		assertTrue(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_RIGHT));
		assertFalse(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_RETURN));
		assertFalse(ProfileViewerScreen.isDirectionalKey(InputConstants.KEY_ESCAPE));
		if (InputConstants.KEY_DOWN != 264) {
			assertFalse(ProfileViewerScreen.isDirectionalKey(264));
		}
	}

	@Test
	public void moulberrySequenceAcceptsBackendKeysAndNumpadEnter() throws InterruptedException {
		int[] sequence = {
			InputConstants.KEY_UP, InputConstants.KEY_UP,
			InputConstants.KEY_DOWN, InputConstants.KEY_DOWN,
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT,
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT,
			InputConstants.KEY_B, InputConstants.KEY_A,
			InputConstants.KEY_NUMPADENTER
		};
		for (int i = 0; i < sequence.length; i++) {
			if (i > 0 && sequence[i] == sequence[i - 1]) Thread.sleep(45L);
			assertTrue(MoulberryMode.keyPressed(sequence[i]));
		}
		assertTrue(MoulberryMode.isActive());
	}
}
