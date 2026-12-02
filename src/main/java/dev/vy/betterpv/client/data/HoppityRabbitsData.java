package dev.vy.betterpv.client.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.neu.NeuRepoCache;
import java.io.Reader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** NEU {@code hoppity.json} rabbit id → rarity (COMMON … DIVINE). */
public final class HoppityRabbitsData {
	private static volatile boolean loaded;
	private static Map<String, String> rarityById = Map.of();

	private HoppityRabbitsData() {
	}

	public static void ensureLoaded() {
		if (loaded && !rarityById.isEmpty()) {
			return;
		}
		if (loaded && NeuRepoCache.isFullLoadDone()) {
			return;
		}
		synchronized (HoppityRabbitsData.class) {
			if (loaded && !rarityById.isEmpty()) {
				return;
			}
			if (loaded && NeuRepoCache.isFullLoadDone()) {
				return;
			}
			loadFromDisk();
			if (!rarityById.isEmpty() || NeuRepoCache.isFullLoadDone()) {
				loaded = true;
			}
		}
	}

	/** Reload after NEU-REPO updates. */
	public static void reload() {
		synchronized (HoppityRabbitsData.class) {
			loaded = false;
			loadFromDisk();
			loaded = true;
		}
	}

	/** Uppercase rarity, or {@code COMMON} when unknown. */
	public static String rarityOf(String rabbitId) {
		ensureLoaded();
		if (rabbitId == null || rabbitId.isBlank()) {
			return "COMMON";
		}
		String hit = rarityById.get(rabbitId.toLowerCase(Locale.ROOT));
		return hit == null ? "COMMON" : hit;
	}

	private static void loadFromDisk() {
		Path path = NeuRepoCache.constantsFile("hoppity.json");
		if (path == null || !Files.isRegularFile(path)) {
			BetterPV.LOGGER.warn("hoppity.json missing");
			rarityById = Map.of();
			return;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
			JsonObject hoppity = root.has("hoppity") && root.get("hoppity").isJsonObject()
				? root.getAsJsonObject("hoppity")
				: root;
			Map<String, String> map = new HashMap<>();
			JsonObject rarities = hoppity.has("rarities") && hoppity.get("rarities").isJsonObject()
				? hoppity.getAsJsonObject("rarities")
				: null;
			if (rarities != null) {
				for (var entry : rarities.entrySet()) {
					String rarityKey = entry.getKey();
					if (rarityKey == null || !entry.getValue().isJsonObject()) {
						continue;
					}
					String tier = rarityKey.toUpperCase(Locale.ROOT);
					JsonArray rabbits = entry.getValue().getAsJsonObject().has("rabbits")
						&& entry.getValue().getAsJsonObject().get("rabbits").isJsonArray()
						? entry.getValue().getAsJsonObject().getAsJsonArray("rabbits")
						: null;
					if (rabbits == null) {
						continue;
					}
					for (JsonElement el : rabbits) {
						if (el != null && el.isJsonPrimitive()) {
							map.put(el.getAsString().toLowerCase(Locale.ROOT), tier);
						}
					}
				}
			}
			// Specials are mythic/divine named rabbits; keep existing rarity if listed, else MYTHIC.
			JsonObject special = hoppity.has("special") && hoppity.get("special").isJsonObject()
				? hoppity.getAsJsonObject("special")
				: null;
			if (special != null) {
				for (var entry : special.entrySet()) {
					String id = entry.getKey();
					if (id == null || id.isBlank()) {
						continue;
					}
					map.putIfAbsent(id.toLowerCase(Locale.ROOT), "MYTHIC");
				}
			}
			rarityById = Collections.unmodifiableMap(map);
			BetterPV.LOGGER.info("Loaded {} chocolate rabbits from hoppity.json", rarityById.size());
		} catch (IOException | RuntimeException exception) {
			if (exception instanceof RuntimeException runtime && !SoftDataFailure.isSoft(runtime)) {
				throw runtime;
			}
			BetterPV.LOGGER.warn("Failed loading hoppity.json", exception);
			rarityById = Map.of();
		}
	}
}
