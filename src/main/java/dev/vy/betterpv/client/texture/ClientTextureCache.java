package dev.vy.betterpv.client.texture;

import com.mojang.blaze3d.platform.NativeImage;
import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;

/** Owns decoded images until the client uploads them. Registered textures belong to TextureManager. */
public final class ClientTextureCache {
	private static final int NEGATIVE_LIMIT = 512;
	private final String path;
	private final Loader loader;
	private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
	private final LinkedHashSet<String> unavailable = new LinkedHashSet<>();
	private final ThreadPoolExecutor worker;
	private final Semaphore slots;
	private long generation;
	private boolean stopped;

	@FunctionalInterface
	public interface Loader {
		NativeImage load(String key) throws IOException;
	}

	/** The loader deferred this key and it may be requested again. */
	public static final class RetryLater extends IOException {}

	public record Ready(Identifier id, int size, ClientAsset.Texture asset) {}

	public ClientTextureCache(String path, int capacity, Loader loader) {
		this.path = path;
		this.loader = loader;
		this.slots = new Semaphore(capacity);
		this.worker = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), task -> {
			Thread thread = new Thread(task, "BetterPV-Texture-" + path);
			thread.setDaemon(true);
			return thread;
		});
		this.worker.allowCoreThreadTimeOut(true);
	}

	public Ready peek(String key) {
		Entry entry = entries.get(key);
		return entry == null ? null : entry.ready;
	}

	public synchronized void evictReady(String key) {
		Entry entry = entries.get(key);
		Minecraft client = Minecraft.getInstance();
		if (entry != null && entry.ready != null && client != null && entries.remove(key, entry)) {
			Identifier id = entry.ready.id();
			client.execute(() -> client.getTextureManager().release(id));
		}
	}

	public Ready request(String key) {
		Entry entry = entries.get(key);
		if (entry != null) return entry.ready;
		return request(key, null);
	}

	// The target is captured at admission so work cannot upload into a replacement client.
	synchronized Ready request(String key, Target target) {
		Entry existing = entries.get(key);
		if (existing != null) return existing.ready;
		if (stopped || unavailable.contains(key) || !slots.tryAcquire()) return null;
		if (target == null) {
			Minecraft client = Minecraft.getInstance();
			if (client == null) {
				slots.release();
				return null;
			}
			target = new MinecraftTarget(client);
		}
		Target owner = target;
		Entry entry = new Entry(generation);
		entries.put(key, entry);
		try {
			entry.task = () -> prepare(key, entry, owner);
			worker.execute(entry.task);
		} catch (RuntimeException exception) {
			entries.remove(key, entry);
			slots.release();
			throw exception;
		}
		return null;
	}

	/** Keep completed textures and discard superseded work for a single-selection consumer. */
	public synchronized void discardPendingExcept(String selected) {
		entries.forEach((key, entry) -> {
			if (key.equals(selected) || entry.ready != null || !entries.remove(key, entry)) return;
			entry.closeStaged();
			if (worker.remove(entry.task)) complete(entry);
		});
	}

	public void retainTexturesOnReload(Predicate<String> retain) {
		Minecraft client = Minecraft.getInstance();
		retainTexturesOnReload(retain, client == null ? null : new MinecraftTarget(client));
	}

	synchronized void retainTexturesOnReload(Predicate<String> retain, Target target) {
		discardPendingExcept(null);
		generation++;
		unavailable.clear();
		var retired = new java.util.ArrayList<Identifier>();
		entries.entrySet().removeIf(mapping -> {
			if (retain.test(mapping.getKey())) return false;
			retired.add(mapping.getValue().ready.id());
			return true;
		});
		if (target != null && !retired.isEmpty()) target.execute(() -> retired.forEach(target::release));
	}

	private void prepare(String key, Entry entry, Target target) {
		boolean posted = false;
		try {
			if (entries.get(key) != entry) return;
			NativeImage image = loader.load(key);
			if (image == null) {
				failed(key, entry);
				return;
			}
			synchronized (this) {
				if (entries.get(key) != entry) {
					image.close();
					return;
				}
				entry.staged = image;
			}
			target.execute(() -> upload(key, entry, target));
			posted = true;
		} catch (RetryLater deferred) {
			entries.remove(key, entry);
		} catch (IOException | RuntimeException exception) {
			failed(key, entry);
			BetterPV.LOGGER.warn("[BetterPV] Texture preparation failed for {}: {}", path, exception.toString());
		} catch (Error error) {
			failed(key, entry);
			throw error;
		} finally {
			if (!posted) {
				synchronized (this) {
					entry.closeStaged();
				}
				complete(entry);
			}
		}
	}

	private synchronized void upload(String key, Entry entry, Target target) {
		try (NativeImage image = entry.takeStaged()) {
			if (image == null || entries.get(key) != entry) return;
			Identifier id = Identifier.fromNamespaceAndPath(BetterPV.MOD_ID, path + "/" + entry.generation + "/"
				+ UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)));
			var result = new Ready(id, Math.max(image.getWidth(), image.getHeight()), new ClientAsset.ResourceTexture(id, id));
			target.register(id, image);
			entry.ready = result;
		} catch (RuntimeException exception) {
			failed(key, entry);
			BetterPV.LOGGER.warn("[BetterPV] Texture upload failed for {}: {}", path, exception.toString());
		} catch (Error error) {
			failed(key, entry);
			throw error;
		} finally {
			complete(entry);
		}
	}

	private synchronized void complete(Entry entry) {
		if (entry.completed) return;
		entry.completed = true;
		entry.task = null;
		slots.release();
	}

	private synchronized void failed(String key, Entry entry) {
		if (!entries.remove(key, entry)) return;
		unavailable.add(key);
		if (unavailable.size() > NEGATIVE_LIMIT) unavailable.removeFirst();
	}

	public void clear() {
		Minecraft client = Minecraft.getInstance();
		clear(client == null ? null : new MinecraftTarget(client), false);
	}

	/** External PNGs already uploaded are independent of Minecraft's selected resource packs. */
	public synchronized void invalidatePending() {
		generation++;
		entries.entrySet().removeIf(mapping -> {
			Entry entry = mapping.getValue();
			if (entry.ready != null) return false;
			entry.closeStaged();
			return true;
		});
		unavailable.clear();
	}

	public void close() {
		Minecraft client = Minecraft.getInstance();
		clear(client == null ? null : new MinecraftTarget(client), true);
	}

	synchronized void clear(Target target, boolean stop) {
		generation++;
		stopped |= stop;
		if (stop) worker.shutdown();
		var retired = new java.util.ArrayList<Identifier>();
		for (Entry entry : entries.values()) {
			entry.closeStaged();
			if (entry.ready != null) retired.add(entry.ready.id());
		}
		entries.clear();
		unavailable.clear();
		if (target != null && !retired.isEmpty()) target.execute(() -> retired.forEach(target::release));
	}

	interface Target {
		void execute(Runnable task);
		void register(Identifier id, NativeImage image);
		void release(Identifier id);
	}

	private record MinecraftTarget(Minecraft client) implements Target {
		@Override public void execute(Runnable task) { client.execute(task); }
		@Override public void register(Identifier id, NativeImage image) { UploadedTexture.register(client, id, image); }
		@Override public void release(Identifier id) { client.getTextureManager().release(id); }
	}

	private static final class Entry {
		private final long generation;
		private Runnable task;
		private NativeImage staged;
		private boolean completed;
		private volatile Ready ready;

		private Entry(long generation) { this.generation = generation; }

		private NativeImage takeStaged() {
			NativeImage image = staged;
			staged = null;
			return image;
		}

		private void closeStaged() {
			NativeImage image = takeStaged();
			if (image != null) image.close();
		}
	}
}
