package dev.vy.betterpv.client.data;

import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Session-lifetime museum cache. Fetched only when the Museum tab is opened (or refreshed).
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
		CACHE.put(k, new Entry(museumMember, System.currentTimeMillis(), itemCount));
	}

	public static boolean canRefresh(UUID uuid, String profileId) {
		return refreshReadyInMs(uuid, profileId) == 0L;
	}

	public static long refreshReadyInMs(UUID uuid, String profileId) {
		Entry entry = get(uuid, profileId);
		return entry == null ? 0L : Math.max(0L, entry.fetchedAtMs() + REFRESH_COOLDOWN_MS - System.currentTimeMillis());
	}

	/** Clear everything (e.g. when viewing a different profile). */
	public static void clearAll() {
		CACHE.clear();
	}
}
