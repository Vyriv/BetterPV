package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;
import net.fabricmc.loader.api.FabricLoader;

/** One gate per screen, with a shared client-wide miss history. */
public final class CatTrigger {
	private static History history;
	private static boolean development;
	private final boolean debug;
	private boolean displayed;

	public static void initialize() {
		var loader = FabricLoader.getInstance();
		development = loader.isDevelopmentEnvironment() || loader.getModContainer("betterpv")
			.orElseThrow().getMetadata().containsCustomValue("betterpv:cat_debug");
		history = new History(loader.getConfigDir().resolve("betterpv/cat-misses-v1"));
		CatAssets.initialize();
	}

	public static boolean isDebug(String argument) {
		return development && TRIGGER.equals(argument);
	}

	public CatTrigger(boolean debug) {
		this.debug = debug;
	}

	public void cancel() {
		displayed = true;
	}

	public boolean firstDisplay() {
		if (displayed) return false;
		return firstDisplay(history, () -> ThreadLocalRandom.current().nextInt(CHANCE_DENOMINATOR));
	}

	boolean firstDisplay(History state, IntSupplier roll) {
		if (displayed || !debug && (state == null || state.misses < 0)) return false;
		displayed = true;
		if (debug) return true;
		return state.roll(roll.getAsInt());
	}

	void started() {
		started(history);
	}

	void started(History state) {
		if (!debug) state.save(0);
	}

	static int chances(int misses) {
		return Math.min(MAX_CHANCE_STEPS, 1 + Math.max(0, misses) / MISSES_PER_STEP);
	}

	static final class History {
		private final Path path;
		private volatile int misses = -1;
		private CompletableFuture<Void> pending;

		History(Path path) {
			this.path = path;
			pending = CompletableFuture.runAsync(() -> misses = read(path));
		}

		private static int read(Path path) {
			try {
				if (Files.size(path) <= 12) return Math.max(0, Integer.parseInt(Files.readString(path).trim()));
			} catch (IOException | NumberFormatException ignored) {
				// First launch or invalid state.
			}
			return 0;
		}

		boolean roll(int value) {
			if (value < chances(misses)) return true;
			save(Math.min(misses, Integer.MAX_VALUE - 1) + 1);
			return false;
		}

		void save(int value) {
			misses = value;
			pending = pending.thenRunAsync(() -> {
				try {
					CatAssets.write(path, Integer.toString(value).getBytes(StandardCharsets.UTF_8));
				} catch (IOException failure) {
					BetterPV.LOGGER.debug("[BetterPV Cats] Could not save history", failure);
				}
			});
		}

		CompletableFuture<Void> pending() {
			return pending;
		}
	}
}
