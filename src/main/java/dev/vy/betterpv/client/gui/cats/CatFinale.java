package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

final class CatFinale {
	private long start;
	private boolean started;
	private boolean finished;

	boolean started() {
		return started;
	}

	boolean advance(long now, boolean spawningDone, int active) {
		if (finished || !spawningDone || active != 0) return false;
		if (!started) {
			start = now;
			started = true;
		}
		if (elapsed(now) >= FINALE_IN + FINALE_HOLD + FINALE_OUT) finished = true;
		return !finished;
	}

	void cancel() {
		finished = true;
	}

	double opacity(long now) {
		if (!started || finished) return 0;
		double seconds = elapsed(now);
		if (seconds < FINALE_IN) return Math.max(0, seconds / FINALE_IN);
		return Math.clamp(1 - (seconds - FINALE_IN - FINALE_HOLD) / FINALE_OUT, 0, 1);
	}

	private double elapsed(long now) {
		return (now - start) / 1e9;
	}

	static double scale(int width, int height, int imageWidth, int imageHeight) {
		return Math.max((double) width / imageWidth, (double) height / imageHeight);
	}
}
