package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import dev.vy.betterpv.BetterPV;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** A single PV screen owns the invasion. GPU access stays on the Minecraft render thread. */
public final class CatInvasion {
	private static final ThreadPoolExecutor DECODER = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
		new LinkedBlockingQueue<>(1), Thread.ofPlatform().daemon().name("BetterPV Cat Decoder").factory());

	private final Minecraft client;
	private final int benchmarkCount = benchmarkCount();
	private final int limit = this.benchmarkCount < 0 ? MAX_CATS : this.benchmarkCount;
	private final SplittableRandom random = new SplittableRandom();
	private final Cat[] cats = new Cat[this.limit];
	private final List<Texture> textures = new ArrayList<>(MAX_ASSETS);
	private final CatInvasionTimings loading = new CatInvasionTimings();
	private final CatInvasionTimings running = new CatInvasionTimings();
	private final CatInvasionTimings finaleTimings = new CatInvasionTimings();
	private final CatInvasionTimings fullCount = new CatInvasionTimings();
	private final CatTrigger trigger;
	private final CatFinale finale = new CatFinale();
	private Texture finaleTexture;
	private FutureTask<CatAssets.Loaded> decode;
	private CatAssets.Loaded decoded;
	private long loadStarted;
	private long animationStarted;
	private long previousFrame;
	private int spawned;
	private int active;
	private int peakActive;
	private double peakCoverage;
	private double nextCoverageTime;
	private boolean coverageReached;
	private long uploadedBytes;
	private int uploads;
	private boolean firstDraw;
	private boolean closed;

	public CatInvasion(Minecraft client, CatTrigger trigger) {
		this.trigger = trigger;
		this.client = client;
	}

	/** Called after the PV has submitted its last visual layer. */
	public boolean render(GuiGraphicsExtractor graphics, long now, int width, int height,
		float left, float top, float right, float bottom) {
		if (this.closed) return false;
		long interval = this.previousFrame == 0 ? 0 : now - this.previousFrame;
		this.previousFrame = now;
		if (this.limit == 0) {
			if (this.animationStarted == 0) this.animationStarted = now;
			this.running.record(interval, System.nanoTime() - now);
			if (seconds(now - this.animationStarted) >= BASELINE_SECONDS) return finish("baseline complete");
			return true;
		}
		if (width <= 0 || height <= 0) return true;
		try {
			RenderSystem.assertOnRenderThread();
			if (this.animationStarted == 0) {
				boolean ready = prepare(now);
				this.loading.record(interval, System.nanoTime() - now);
				if (this.closed) return false;
				if (ready) {
					this.animationStarted = System.nanoTime();
				}
				return true;
			}
			if (this.finale.started()) return renderFinale(graphics, now, interval, width, height);
			double elapsed = seconds(now - this.animationStarted);
			double step = Math.min(elapsed, seconds(interval));
			double aspect = width / (double) height;
			advanceCats(step, aspect);
			boolean atFullCount = this.active == this.limit;
			draw(graphics, now, width, height);
			if (this.active > 0 && !this.firstDraw) {
				this.firstDraw = true;
				this.trigger.started();
			}
			if (elapsed >= this.nextCoverageTime && this.active > 0) {
				double coverage = coverage(left / width, top / height, right / width, bottom / height);
				this.peakCoverage = Math.max(this.peakCoverage, coverage);
				this.coverageReached |= this.benchmarkCount < 0 && coverage >= TARGET_COVERAGE;
				this.nextCoverageTime = elapsed + COVERAGE_INTERVAL;
			}
			// Check coverage before adding more cats. The first draw starts on the next frame.
			while (!this.coverageReached && this.spawned < this.limit) {
				double birth = SPAWN_SECONDS * this.spawned / this.limit;
				if (birth > elapsed) break;
				Texture texture = this.textures.get(this.spawned % this.textures.size());
				CatMotion motion = new CatMotion(this.random, texture.clip.width() / (double) texture.clip.height(), aspect);
				motion.advance(elapsed - birth);
				if (motion.opacity() > 0) this.cats[this.active++] = new Cat(texture, motion);
				this.spawned++;
			}
			long work = System.nanoTime() - now;
			this.running.record(interval, work);
			if (this.benchmarkCount > 0 && atFullCount) this.fullCount.record(interval, work);
			boolean spawningDone = this.coverageReached || this.spawned == this.limit;
			if (!spawningDone || this.active > 0) return true;
			if (this.finaleTexture == null) return finish("complete");
			return renderFinale(graphics, now, interval, width, height);
		} catch (ExecutionException | RuntimeException exception) {
			BetterPV.LOGGER.warn("[BetterPV Cats] Invasion failed", exception);
			return finish("failed");
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return finish("interrupted");
		}
	}

	private boolean prepare(long now) throws ExecutionException, InterruptedException {
		if (this.loadStarted == 0) {
			this.loadStarted = now;
			this.decode = new FutureTask<>(CatAssets::load);
			DECODER.execute(this.decode);
			return false;
		}
		if (this.decode != null) {
			if (!this.decode.isDone()) return false;
			this.decoded = this.decode.get();
			this.decode = null;
			if (this.decoded.regular().isEmpty()) {
				BetterPV.LOGGER.warn("[BetterPV Cats] No usable cat assets");
				return finish("no assets");
			}
			BetterPV.LOGGER.info("[BetterPV Cats] Decoded {} assets ({} bytes of pixels) in {} ms",
				this.decoded.regular().size(), this.decoded.regular().stream().mapToLong(CatImages.Clip::bytes).sum(),
				TimeUnit.NANOSECONDS.toMillis(now - this.loadStarted));
		}
		int end = Math.min(this.textures.size() + TEXTURES_PER_LOAD_FRAME, this.decoded.regular().size());
		while (this.textures.size() < end) {
			int index = this.textures.size();
			this.textures.add(register(this.decoded.regular().get(index), "cat_" + index, false));
		}
		if (this.textures.size() != this.decoded.regular().size()) return false;
		if (this.decoded.finale() != null) {
			try {
				this.finaleTexture = register(this.decoded.finale(), "finale", true);
			} catch (RuntimeException failure) {
				BetterPV.LOGGER.warn("[BetterPV Cats] Could not preload finale", failure);
			}
		}
		this.decoded = null;
		// Randomize which assets appear first while still cycling through each one.
		Collections.shuffle(this.textures, this.random);
		return true;
	}

	private Texture register(CatImages.Clip clip, String name, boolean linear) {
		var id = Identifier.fromNamespaceAndPath("betterpv", "cats/" + name);
		long phase = clip.plays() == 0 ? this.random.nextLong(clip.durationMs()) : 0;
		var texture = new Texture(id, clip, phase, linear);
		try {
			countUpload(texture.upload(clip.frameAt(phase)));
			this.client.getTextureManager().register(id, texture.dynamic);
			return texture;
		} catch (RuntimeException failure) {
			texture.dynamic.close();
			throw failure;
		}
	}

	private boolean renderFinale(GuiGraphicsExtractor graphics, long now, long interval, int width, int height) {
		if (!this.finale.advance(now, this.coverageReached || this.spawned == this.limit, this.active)) {
			return finish("complete");
		}
		var clip = this.finaleTexture.clip;
		double scale = CatFinale.scale(width, height, clip.width(), clip.height());
		int w = (int) Math.ceil(clip.width() * scale);
		int h = (int) Math.ceil(clip.height() * scale);
		int color = ((int) Math.round(this.finale.opacity(now) * 255) << 24) | 0xffffff;
		graphics.nextStratum();
		graphics.blit(RenderPipelines.GUI_TEXTURED, this.finaleTexture.id, (width - w) / 2, (height - h) / 2,
			0, 0, w, h, clip.width(), clip.height(), clip.width(), clip.height(), color);
		this.finaleTimings.record(interval, System.nanoTime() - now);
		return true;
	}

	private void advanceCats(double step, double aspect) {
		int alive = 0;
		for (int i = 0; i < this.active; i++) {
			Cat cat = this.cats[i];
			cat.motion.resize(aspect);
			cat.motion.advance(step);
			if (cat.motion.opacity() > 0) this.cats[alive++] = cat;
		}
		for (int i = alive; i < this.active; i++) this.cats[i] = null;
		this.active = alive;
		this.peakActive = Math.max(this.peakActive, alive);
	}

	private void draw(GuiGraphicsExtractor graphics, long now, int width, int height) {
		if (this.active == 0) return;
		graphics.nextStratum();
		for (int i = 0; i < this.active; i++) {
			Cat cat = this.cats[i];
			CatMotion motion = cat.motion;
			Texture texture = cat.texture;
			if (texture.updatedAt != now) {
				if (texture.startedAt == 0) texture.startedAt = now;
				long ms = TimeUnit.NANOSECONDS.toMillis(now - texture.startedAt) + texture.phase;
				countUpload(texture.upload(texture.clip.frameAt(ms)));
				texture.updatedAt = now;
			}
			int x = (int) Math.round(motion.x * width);
			int y = (int) Math.round(motion.y * height);
			int w = Math.max(1, (int) Math.round(motion.width * width));
			int h = Math.max(1, (int) Math.round(motion.height * height));
			int color = ((int) Math.round(motion.opacity() * 255) << 24) | 0xffffff;
			graphics.blit(RenderPipelines.GUI_TEXTURED, texture.id, x, y, 0, 0, w, h,
				texture.clip.width(), texture.clip.height(), texture.clip.width(), texture.clip.height(), color);
		}
	}

	private double coverage(double left, double top, double right, double bottom) {
		left = Math.clamp(left, 0, 1);
		top = Math.clamp(top, 0, 1);
		right = Math.clamp(right, left, 1);
		bottom = Math.clamp(bottom, top, 1);
		double total = 0;
		for (int row = 0; row < COVERAGE_ROWS; row++) {
			double y = top + (row + 0.5) * (bottom - top) / COVERAGE_ROWS;
			for (int col = 0; col < COVERAGE_COLUMNS; col++) {
				double x = left + (col + 0.5) * (right - left) / COVERAGE_COLUMNS;
				double remaining = 1;
				for (int i = this.active - 1; i >= 0 && remaining > 0; i--) {
					Cat cat = this.cats[i];
					CatMotion motion = cat.motion;
					double u = (x - motion.x) / motion.width;
					double v = (y - motion.y) / motion.height;
					if (u >= 0 && u < 1 && v >= 0 && v < 1) {
						int imageWidth = cat.texture.clip.width();
						int pixel = (int) (v * cat.texture.clip.height()) * imageWidth + (int) (u * imageWidth);
						double opacity = (cat.texture.uploaded[pixel] >>> 24) / 255.0 * motion.opacity();
						remaining *= 1 - opacity;
					}
				}
				total += 1 - remaining;
			}
		}
		return total / (COVERAGE_COLUMNS * COVERAGE_ROWS);
	}

	private void countUpload(long bytes) {
		if (bytes == 0) return;
		this.uploads++;
		this.uploadedBytes += bytes;
	}

	public void cancel() {
		finish("cancelled");
	}

	private boolean finish(String reason) {
		if (this.closed) return false;
		this.closed = true;
		if (this.decode != null) {
			this.decode.cancel(true);
			DECODER.remove(this.decode);
			this.decode = null;
		}
		this.decoded = null;
		int released = this.textures.size();
		for (Texture texture : this.textures) this.client.getTextureManager().release(texture.id);
		this.textures.clear();
		this.finale.cancel();
		if (this.finaleTexture != null) {
			this.client.getTextureManager().release(this.finaleTexture.id);
			this.finaleTexture = null;
			released++;
		}
		Arrays.fill(this.cats, null);
		this.active = 0;
		BetterPV.LOGGER.info("[BetterPV Cats] {}: peak {}/{} cats, peak PV coverage {}%, {} uploads ({} bytes), {} textures released",
			reason, this.peakActive, this.limit, Math.round(this.peakCoverage * 100), this.uploads, this.uploadedBytes, released);
		this.loading.log("loading");
		this.finaleTimings.log("finale");
		this.running.log(this.limit == 0 ? "baseline" : "invasion");
		if (this.benchmarkCount > 0) this.fullCount.log(this.benchmarkCount + " simultaneous cats");
		return false;
	}

	private static double seconds(long nanos) {
		return nanos / 1e9;
	}

	private record Cat(Texture texture, CatMotion motion) {}

	private static final class FinaleTexture extends DynamicTexture {
		FinaleTexture(Identifier id, CatImages.Clip clip) {
			super(id::toString, clip.width(), clip.height(), false);
			this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		}
	}

	private static final class Texture {
		final Identifier id;
		final CatImages.Clip clip;
		final DynamicTexture dynamic;
		final long phase;
		long startedAt;
		long updatedAt;
		int[] uploaded;

		Texture(Identifier id, CatImages.Clip clip, long phase, boolean linear) {
			this.id = id;
			this.clip = clip;
			this.phase = phase;
			this.dynamic = linear ? new FinaleTexture(id, clip) : new DynamicTexture(id::toString, clip.width(), clip.height(), false);
		}

		long upload(int[] frame) {
			if (frame == this.uploaded) return 0;
			if (Arrays.equals(frame, this.uploaded)) {
				this.uploaded = frame;
				return 0;
			}
			var pixels = this.dynamic.getPixels();
			int i = 0;
			for (int y = 0; y < this.clip.height(); y++) {
				for (int x = 0; x < this.clip.width(); x++) {
					pixels.setPixelABGR(x, y, frame[i++]);
				}
			}
			this.dynamic.upload();
			this.uploaded = frame;
			return (long) frame.length * Integer.BYTES;
		}
	}
}
