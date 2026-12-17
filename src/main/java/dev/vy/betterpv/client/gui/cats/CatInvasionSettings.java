package dev.vy.betterpv.client.gui.cats;

final class CatInvasionSettings {
	static final String TRIGGER = "CATEASTEREGG";
	static final int MAX_CATS = 60;
	static final int MAX_BENCHMARK_CATS = 100;
	static final double SPEED = 0.35;
	static final double MIN_SPEED_MULTIPLIER = 0.75;
	static final double MAX_SPEED_MULTIPLIER = 1.25;
	static final double MIN_SIZE = 0.21;
	static final double MAX_SIZE = 0.38;
	static final double MAX_AXIS_FRACTION = 0.65;
	static final double MAX_ENTRY_ANGLE = Math.PI / 3;
	static final double MIN_LIFETIME_SECONDS = 5;
	static final double MAX_LIFETIME_SECONDS = 7;
	static final double FINALE_IN = 1.5;
	static final double FINALE_HOLD = 1;
	static final double FINALE_OUT = 1.5;
	static final int CHANCE_DENOMINATOR = 200;
	static final int MISSES_PER_STEP = 5;
	static final int MAX_CHANCE_STEPS = 10;
	static final double SPAWN_SECONDS = 3;
	static final double FADE_SECONDS = 2;
	static final double TARGET_COVERAGE = 0.90;
	static final double COVERAGE_INTERVAL = 0.20;
	static final int COVERAGE_COLUMNS = 32;
	static final int COVERAGE_ROWS = 20;
	static final int MAX_ASSETS = 24;
	static final long MAX_COLLECTION_BYTES = 80L << 20;
	static final int MAX_MANIFEST_BYTES = 32 << 10;
	static final int MAX_FINALE_DIMENSION = 1024;
	static final long MAX_GIF_WORK = 64_000_000L;
	static final int MAX_SOURCE_DIMENSION = 4096;
	static final long MAX_FILE_BYTES = 16L << 20;
	static final int MAX_SOURCE_GIF_PIXELS = 4 << 20;
	static final int MAX_SOURCE_FRAMES = 1024;
	static final int MAX_DIMENSION = 192;
	static final int MAX_FPS = 15;
	static final int MIN_FRAME_INTERVAL_MS = (1000 + MAX_FPS - 1) / MAX_FPS;
	static final int DEFAULT_DELAY_MS = 100;
	static final long MAX_CLIP_BYTES = 4L << 20;
	static final long FRAME_BUDGET_BYTES = 64L << 20;
	static final int TEXTURES_PER_LOAD_FRAME = 2;
	static final int BASELINE_SECONDS = 15;
	static final int MAX_TIMING_SAMPLES = 8192;

	private CatInvasionSettings() {}

	static int benchmarkCount() {
		int count = Integer.getInteger("betterpv.cats.count", -1);
		return count < 0 ? -1 : Math.min(count, MAX_BENCHMARK_CATS);
	}
}
