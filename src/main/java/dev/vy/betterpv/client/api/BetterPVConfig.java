package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;

public final class BetterPVConfig {
	private static final String FILE_NAME = "betterpv.json";
	private static final String PROFILE_SCALE_KEY = "profileViewerScalePercent";
	// Finished layout trials; drop their old keys from existing configs.
	static final String[] REMOVED_TRIAL_KEYS = { "trialEssenceTab", "trialSkillOverviews", "trialFishingTrophies" };
	private static final String SEARCH_HISTORY_KEY = "searchHistory";
	private static final String SEEN_ANNOUNCEMENTS_KEY = "seenAnnouncements";
	private static volatile int profileViewerScalePercent = 100;
	private static volatile SearchHistory searchHistory = SearchHistory.empty();
	private static JsonObject document = new JsonObject();
	private static Set<UUID> seenAnnouncements = new LinkedHashSet<>();
	private static boolean announcementHistoryDirty;

	private BetterPVConfig() {
	}

	public static synchronized void load() {
		Path path = configPath();
		if (Files.isRegularFile(path)) {
			try {
				JsonObject loaded = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
				document = loaded;
				if (loaded.has(PROFILE_SCALE_KEY) && loaded.get(PROFILE_SCALE_KEY).isJsonPrimitive()) {
					profileViewerScalePercent = normalizeProfileScale(loaded.get(PROFILE_SCALE_KEY).getAsInt());
				}
				searchHistory = readSearchHistory(loaded);
				seenAnnouncements = readSeenAnnouncements(loaded);
			} catch (Exception exception) {
				BetterPV.LOGGER.warn("Could not load BetterPV config", exception);
				document = new JsonObject();
				profileViewerScalePercent = 100;
				searchHistory = SearchHistory.empty();
				seenAnnouncements.clear();
			}
		}
		if (dropRemovedTrialKeys(document)) {
			save();
		}
		BetterPV.LOGGER.info("Hypixel: {} via Minecraft session JWT", BetterPvApiEndpoint.base());
	}

	public static int profileViewerScalePercent() {
		return profileViewerScalePercent;
	}

	public static synchronized void setProfileViewerScalePercent(int percent) {
		int normalized = normalizeProfileScale(percent);
		if (normalized == profileViewerScalePercent) {
			return;
		}
		profileViewerScalePercent = normalized;
		document.addProperty(PROFILE_SCALE_KEY, normalized);
		save();
	}

	public static SearchHistory searchHistory() {
		return searchHistory;
	}

	public static synchronized boolean markAnnouncementSeen(UUID id) {
		boolean added = seenAnnouncements.add(id);
		announcementHistoryDirty |= added;
		return added;
	}

	public static synchronized void flushAnnouncementHistory() {
		if (!announcementHistoryDirty) return;
		writeSeenAnnouncements(document, seenAnnouncements);
		if (save()) announcementHistoryDirty = false;
	}

	static Set<UUID> readSeenAnnouncements(JsonObject doc) {
		Set<UUID> ids = new LinkedHashSet<>();
		if (!(doc.get(SEEN_ANNOUNCEMENTS_KEY) instanceof JsonArray entries)) return ids;
		for (JsonElement item : entries) {
			if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) continue;
			String raw = item.getAsString();
			try {
				UUID id = UUID.fromString(raw);
				if (id.toString().equals(raw)) ids.add(id);
			} catch (IllegalArgumentException ignored) {
			}
		}
		return ids;
	}

	static void writeSeenAnnouncements(JsonObject doc, Set<UUID> ids) {
		JsonArray entries = new JsonArray(ids.size());
		for (UUID id : ids) entries.add(id.toString());
		doc.add(SEEN_ANNOUNCEMENTS_KEY, entries);
	}

	public static synchronized void recordSearch(UUID uuid, String name) {
		SearchHistory next = searchHistory.record(uuid, name);
		if (next.entries().equals(searchHistory.entries())) {
			return;
		}
		searchHistory = next;
		writeSearchHistory(document, next);
		save();
	}

	static SearchHistory readSearchHistory(JsonObject doc) {
		return SearchHistory.fromJson(doc.get(SEARCH_HISTORY_KEY));
	}

	static void writeSearchHistory(JsonObject doc, SearchHistory history) {
		doc.add(SEARCH_HISTORY_KEY, history.toJson());
	}

	static boolean dropRemovedTrialKeys(JsonObject doc) {
		boolean removed = false;
		for (String key : REMOVED_TRIAL_KEYS) {
			removed |= doc.remove(key) != null;
		}
		return removed;
	}

	static int normalizeProfileScale(int percent) {
		int clamped = Math.max(75, Math.min(150, percent));
		return Math.round(clamped / 5.0F) * 5;
	}

	private static Path configPath() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	private static boolean save() {
		Path path = configPath();
		Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
		try {
			Files.createDirectories(path.getParent());
			Files.writeString(temporary, document.toString(), StandardCharsets.UTF_8);
			try {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException ignored) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
			}
			return true;
		} catch (IOException exception) {
			BetterPV.LOGGER.warn("Could not save BetterPV config", exception);
			try {
				Files.deleteIfExists(temporary);
			} catch (IOException ignored) {
			}
			return false;
		}
	}
}
