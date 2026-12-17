package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.MAX_TIMING_SAMPLES;

import dev.vy.betterpv.BetterPV;
import java.util.Arrays;
import java.util.Locale;

final class CatInvasionTimings {
	private final double[] intervalMs = new double[MAX_TIMING_SAMPLES];
	private int samples;
	private long extractionNanos;
	private long maxExtractionNanos;

	void record(long interval, long extraction) {
		if (interval <= 0 || this.samples == this.intervalMs.length) return;
		this.intervalMs[this.samples++] = interval / 1e6;
		this.extractionNanos += extraction;
		this.maxExtractionNanos = Math.max(this.maxExtractionNanos, extraction);
	}

	void log(String phase) {
		if (this.samples == 0) return;
		Arrays.sort(this.intervalMs, 0, this.samples);
		BetterPV.LOGGER.info("[BetterPV Cats] {}: {} frames, frame ms p50/p95/p99/max {}, PV extraction ms mean/max {}",
			phase, this.samples, String.format(Locale.ROOT, "%.2f/%.2f/%.2f/%.2f",
				percentile(0.50), percentile(0.95), percentile(0.99), this.intervalMs[this.samples - 1]),
			String.format(Locale.ROOT, "%.2f/%.2f", this.extractionNanos / 1e6 / this.samples, this.maxExtractionNanos / 1e6));
	}

	private double percentile(double quantile) {
		return this.intervalMs[(int) Math.ceil(this.samples * quantile) - 1];
	}
}
