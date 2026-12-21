package dev.vy.betterpv.client.data;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.ProfileFetcher;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistent museum contents. Fetched only when the Museum tab is opened (or refreshed).
 * Refresh is rate-limited to once per {@link #REFRESH_COOLDOWN_MS}.
 */
public final class MuseumCache {
	public static final long REFRESH_COOLDOWN_MS = 30L * 60L * 1000L;

	public record Entry(JsonObject museumMember, long fetchedAtMs, int itemCount) {
		public Entry {
			museumMember = museumMember == null ? new JsonObject() : museumMember;
			itemCount = Math.max(0, itemCount);
		}
	}

	private static final ConcurrentHashMap<String, Entry> CACHE = new ConcurrentHashMap<>();
	private static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
		Thread thread = new Thread(r, "BetterPV-MuseumCache"); thread.setDaemon(true); return thread;
	});
	private static final Path FILE = Path.of(System.getProperty("betterpv.museumCache",
		Path.of(System.getProperty("user.home"), ".betterpv", "museum-cache.json").toString()));
	private static final java.util.concurrent.CompletableFuture<Void> LOADED = java.util.concurrent.CompletableFuture.runAsync(MuseumCache::load, IO);
	private static void load() {
		try {
			if (!Files.isRegularFile(FILE)) return;
			JsonObject root = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
			JsonObject entries = root.get("entries") instanceof JsonObject object ? object : root;
			for (var value : entries.entrySet()) {
				if (!(value.getValue() instanceof JsonObject object) || !(object.get("museumMember") instanceof JsonObject)) continue;
				Entry entry = new Gson().fromJson(object, Entry.class);
				if (entry != null) CACHE.putIfAbsent(value.getKey(), entry);
			}
		} catch (Exception e) { BetterPV.LOGGER.warn("Could not read cached museum contents", e); }
	}
	static {
		LOADED.thenRun(() -> CACHE.forEach((key, entry) -> {
			try {
				String[] parts = key.split("\\|", 2);
				if (parts.length != 2) return;
				String uuid = parts[0].replaceFirst("^(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})$", "$1-$2-$3-$4-$5");
				ProfileFetcher.museumLoaded(UUID.fromString(uuid), parts[1], entry.museumMember());
			} catch (IllegalArgumentException ignored) { }
		}));
	}

	private MuseumCache() {
	}

	public static String key(UUID uuid, String profileId) {
		String u = uuid == null ? "" : uuid.toString().replace("-", "").toLowerCase();
		String p = profileId == null ? "" : profileId.trim().toLowerCase();
		return u + "|" + p;
	}

	public static Entry get(UUID uuid, String profileId) {
		return CACHE.get(key(uuid, profileId));
	}

	public static boolean has(UUID uuid, String profileId) {
		return get(uuid, profileId) != null;
	}

	public static void put(UUID uuid, String profileId, JsonObject museumMember, int itemCount) {
		String k = key(uuid, profileId);
		if (museumMember == null) return; // A failed refresh must not erase the last successful contents.
		CACHE.put(k, new Entry(museumMember.deepCopy(), System.currentTimeMillis(), itemCount));
		save();
	}

	public static boolean canRefresh(UUID uuid, String profileId) {
		return refreshReadyInMs(uuid, profileId) == 0L;
	}

	public static long refreshReadyInMs(UUID uuid, String profileId) {
		Entry entry = get(uuid, profileId);
		return entry == null ? 0L : Math.max(0L, entry.fetchedAtMs() + REFRESH_COOLDOWN_MS - System.currentTimeMillis());
	}

	/** Explicit manual reset only. Switching profiles must retain cached donations. */
	public static void clearAll() {
		LOADED.thenRunAsync(() -> { CACHE.clear(); write(); }, IO);
	}

	private static void save() { LOADED.thenRunAsync(MuseumCache::write, IO); }
	private static void write() {
		try {
			Files.createDirectories(FILE.getParent());
			Path temp = Files.createTempFile(FILE.getParent(), "museum-cache-", ".tmp");
			var root = new JsonObject();
			root.addProperty("schema", 1);
			root.add("entries", new Gson().toJsonTree(CACHE));
			Files.writeString(temp, new Gson().toJson(root));
			try { Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
			catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING); }
		} catch (Exception e) { BetterPV.LOGGER.warn("Could not persist museum contents", e); }
	}
}
