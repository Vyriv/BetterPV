package dev.vy.betterpv.client.gui;

import com.mojang.blaze3d.platform.InputConstants;

/**
 * Konami-code easter egg (↑↑↓↓←→←→BA↵) - a nod to Moulberry / NEU PV shenanigans.
 * Enables animated rainbow skill bars, Dinnerbone flip, and a spinning player preview.
 */
public final class MoulberryMode {

	private static final int[] SEQUENCE = {
		InputConstants.KEY_UP, InputConstants.KEY_UP, InputConstants.KEY_DOWN, InputConstants.KEY_DOWN,
		InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT,
		InputConstants.KEY_B, InputConstants.KEY_A, InputConstants.KEY_RETURN
	};

	private static boolean active;
	private static int progress;
	private static int lastKey = Integer.MIN_VALUE;
	private static long lastKeyAtMs;

	private MoulberryMode() {
	}

	public static boolean isActive() {
		return active;
	}

	public static boolean keyPressed(int key) {
		if (key == InputConstants.KEY_NUMPADENTER) {
			key = InputConstants.KEY_RETURN;
		}
		long now = System.currentTimeMillis();
		// Ignore OS key-repeat spam (especially arrows held down).
		if (key == lastKey && now - lastKeyAtMs < 40L) {
			return false;
		}
		lastKey = key;
		lastKeyAtMs = now;

		if (progress < SEQUENCE.length && key == SEQUENCE[progress]) {
			progress++;
			if (progress >= SEQUENCE.length) {
				progress = 0;
				active = !active;
			}
			return true;
		}
		if (key == SEQUENCE[0]) {
			progress = 1;
			return true;
		}
		progress = 0;
		return false;
	}

	/** Letter keys also arrive as typed characters - accept B/A that way if keyPressed missed them. */
	public static boolean charTyped(char ch) {
		char lower = Character.toLowerCase(ch);
		// keyPressed already consumed this letter on the same press.
		if (lower == 'b' && lastKey == InputConstants.KEY_B) {
			return false;
		}
		if (lower == 'a' && lastKey == InputConstants.KEY_A) {
			return false;
		}
		if (lower == 'b') {
			return keyPressed(InputConstants.KEY_B);
		}
		if (lower == 'a') {
			return keyPressed(InputConstants.KEY_A);
		}
		return false;
	}
}
