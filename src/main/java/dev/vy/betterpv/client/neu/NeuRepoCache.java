package dev.vy.betterpv.client.neu;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.PetRarity;
import com.mojang.brigadier.StringReader;
import dev.vy.betterpv.client.data.AttributeShardsData;
import dev.vy.betterpv.client.data.BestiaryData;
import dev.vy.betterpv.client.data.ForagingHotfData;
import dev.vy.betterpv.client.data.HoppityRabbitsData;
import dev.vy.betterpv.client.data.MiningHotmData;
import dev.vy.betterpv.client.data.TrophyFishData;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * NotEnoughUpdates-REPO item definitions (skull textures, leather colors, itemids).
 * Full zip is cached under {@code ~/.betterpv/neu-repo}; individual items can be fetched on demand.
 */
public final class NeuRepoCache {
	private static final long MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024;
	private static final long MAX_EXTRACTED_BYTES = 128L * 1024 * 1024;
	private static final long MAX_REPO_FILE_BYTES = 8L * 1024 * 1024;
	private static final int MAX_ENTRIES = 50_000;
	private static final String REPO_USER = "NotEnoughUpdates";
	private static final String REPO_NAME = "NotEnoughUpdates-REPO";
	private static final String REPO_BRANCH = "master";
	private static final String RAW_ITEM =
		"https://raw.githubusercontent.com/" + REPO_USER + "/" + REPO_NAME + "/" + REPO_BRANCH + "/items/";
	private static final Duration TIMEOUT = Duration.ofSeconds(90);
	private static final Duration ITEM_TIMEOUT = Duration.ofSeconds(8);
	private static final long REFRESH_HOURS = 24L;
	private static final String UPDATED_AT = "updated-at.txt";
	private static final String REPO_REVISION = "revision.txt";

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(10))
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();
	private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "BetterPV-NeuRepo");
		t.setDaemon(true);
		return t;
	});
	private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "BetterPV-NeuRepoRefresh");
		t.setDaemon(true);
		return t;
	});

	private static volatile Map<String, JsonObject> ITEMS = new ConcurrentHashMap<>();
	private static final Map<String, Boolean> MISS = new ConcurrentHashMap<>();
	private static final AtomicBoolean FULL_LOAD_STARTED = new AtomicBoolean(false);
	private static final AtomicBoolean REFRESH_IN_FLIGHT = new AtomicBoolean(false);
	private static final Object FULL_LOAD_LOCK = new Object();
	private static volatile boolean fullLoadDone;
	private static volatile PetData petData = PetData.empty();

	/** A coherent, in-memory view. Item JSON and constants are read-only to consumers. */
	public record PetData(Map<String, JsonObject> items, JsonObject numbers, Map<String, String> petAliases) {
		private static final java.util.regex.Pattern PET_INFO = java.util.regex.Pattern.compile(
			"(?:\\{|,)\\s*(?:petInfo|\"petInfo\")\\s*:\\s*");

		public PetData(Map<String, JsonObject> items, JsonObject numbers) {
			this(Map.copyOf(items), numbers, findPetAliases(items));
		}

		static PetData empty() {
			return new PetData(Map.of(), new JsonObject());
		}

		// Old NEU items sometimes encode the right pet and tier inside petInfo
		// while their filename and numeric definitions use the wrong tier.
		private static Map<String, String> findPetAliases(Map<String, JsonObject> items) {
			Map<String, String> aliases = new java.util.HashMap<>();
			for (var entry : items.entrySet()) {
				String id = entry.getKey();
				int suffix = id.lastIndexOf(';');
				if (suffix < 1 || suffix != id.length() - 2) continue;
				int fileTier = id.charAt(suffix + 1) - '0';
				if (fileTier < 0 || fileTier >= PetRarity.TIERS.size()) continue;
				if (!(entry.getValue().get("nbttag") instanceof com.google.gson.JsonPrimitive tag)) continue;
				var name = PET_INFO.matcher(tag.getAsString());
				if (!name.find()) continue;
				try {
					StringReader reader = new StringReader(tag.getAsString());
					reader.setCursor(name.end());
					if (!(JsonParser.parseString(reader.readQuotedString()) instanceof JsonObject pet)
						|| !(pet.get("type") instanceof com.google.gson.JsonPrimitive type)
						|| !(pet.get("tier") instanceof com.google.gson.JsonPrimitive tier)
						|| !id.substring(0, suffix).equals(type.getAsString())) continue;
					int index = PetRarity.TIERS.indexOf(tier.getAsString());
					if (index < 0) continue;
					String declaredId = PetRarity.itemId(type.getAsString(), index);
					if (!items.containsKey(declaredId)) aliases.merge(declaredId, id, (first, second) -> "");
				} catch (com.mojang.brigadier.exceptions.CommandSyntaxException | com.google.gson.JsonParseException ignored) {
					// A malformed identity cannot authorize a rarity alias.
				}
			}
			aliases.values().removeIf(String::isEmpty);
			return Map.copyOf(aliases);
		}
	}

	public static PetData petData() {
		return petData;
	}

	private NeuRepoCache() {
	}

	public static void start() {
		if (!FULL_LOAD_STARTED.compareAndSet(false, true)) {
			return;
		}
		EXECUTOR.execute(NeuRepoCache::loadFullRepoSafely);
		SCHEDULER.scheduleAtFixedRate(
			NeuRepoCache::refreshIfStaleSafely, 15, 15, TimeUnit.MINUTES
		);
	}

	/** Wait for the zip index (or finish a sync load) before warming item stacks. */
	public static void ensureLoadedBlocking() {
		start();
		synchronized (FULL_LOAD_LOCK) {
			long deadline = System.currentTimeMillis() + 120_000L;
			while (!fullLoadDone && System.currentTimeMillis() < deadline) {
				try {
					FULL_LOAD_LOCK.wait(500L);
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	public static boolean isReady() {
		return !ITEMS.isEmpty();
	}

	/** True after the initial zip load attempt finishes (success or failure). */
	public static boolean isFullLoadDone() {
		return fullLoadDone;
	}

	public static int size() {
		return ITEMS.size();
	}

	/**
	 * Resolve a NEU constants file under {@code ~/.betterpv/neu-repo}.
	 * Reads from the live cache or its last complete backup during a rename.
	 */
	public static Path constantsFile(String fileName) {
		if (fileName == null || !fileName.matches("[a-zA-Z0-9_-]+\\.json")) return null;
		Path base = Path.of(System.getProperty("user.home"), ".betterpv", "neu-repo");
		Path live = constant(base.resolve("repo"), fileName);
		if (live != null) return live;
		start();
		return constant(base.resolve("repo.prev"), fileName);
	}

	private static Path constant(Path repo, String name) {
		try {
			return RepositoryArchive.regularFile(repo.resolve("constants"), name);
		} catch (IOException invalid) {
			return null;
		}
	}

	/** Sack name → item ids (from NEU {@code constants/sacks.json}). */
	public static Map<String, List<String>> sackDefinitions() {
		ensureSacksLoaded();
		return SACKS;
	}

	/**
	 * NEU skull / item id for a sack display name (e.g. {@code Agronomy} → {@code LARGE_AGRONOMY_SACK}).
	 * Also accepts titles like {@code Rune Sack}.
	 */
	public static String sackItemId(String sackName) {
		ensureSacksLoaded();
		if (sackName == null || sackName.isBlank()) {
			return null;
		}
		String direct = SACK_ITEMS.get(sackName);
		if (direct != null) {
			return direct;
		}
		if (sackName.regionMatches(true, sackName.length() - 5, " Sack", 0, 5)) {
			return SACK_ITEMS.get(sackName.substring(0, sackName.length() - 5));
		}
		for (var entry : SACK_ITEMS.entrySet()) {
			if (entry.getKey().equalsIgnoreCase(sackName)) {
				return entry.getValue();
			}
		}
		return null;
	}

	/** All NEU sack icon item ids (for prefetch). */
	public static Set<String> sackItemIds() {
		ensureSacksLoaded();
		return Set.copyOf(SACK_ITEMS.values());
	}

	/** Minion internal name (e.g. {@code WHEAT_GENERATOR}) → max tier from NEU {@code constants/misc.json}. */
	public static Map<String, Integer> minionMaxTiers() {
		ensureMinionsLoaded();
		return MINIONS;
	}

	/** Accessory id → every higher tier it upgrades into (NEU {@code misc.json} {@code talisman_upgrades}). */
	public static Map<String, List<String>> talismanUpgrades() {
		ensureTalismansLoaded();
		return TALISMAN_UPGRADES;
	}

	/** Accessories NEU excludes from missing-accessory lists ({@code misc.json} {@code ignored_talisman}). */
	public static Set<String> ignoredTalismans() {
		ensureTalismansLoaded();
		return IGNORED_TALISMANS;
	}

	private static volatile JsonObject abiphoneContacts;

	/** Contact display name → {@code requirement} / {@code callNames} (NEU {@code constants/abiphone.json}). */
	public static JsonObject abiphoneContacts() {
		JsonObject cached = abiphoneContacts;
		if (cached != null) {
			return cached;
		}
		Path path = constantsPath("abiphone.json");
		if (path == null) {
			return new JsonObject();
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			cached = JsonParser.parseReader(reader).getAsJsonObject();
			abiphoneContacts = cached;
			return cached;
		} catch (Exception exception) {
			BetterPV.LOGGER.debug("Failed loading NEU abiphone.json", exception);
			return new JsonObject();
		}
	}

	private static final Map<String, List<String>> TALISMAN_UPGRADES = new java.util.concurrent.ConcurrentHashMap<>();
	private static final Set<String> IGNORED_TALISMANS = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static volatile boolean talismansLoaded;

	private static void ensureTalismansLoaded() {
		if (talismansLoaded) {
			return;
		}
		synchronized (TALISMAN_UPGRADES) {
			if (talismansLoaded) {
				return;
			}
			Path path = constantsPath("misc.json");
			if (path == null) {
				return;
			}
			try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
				if (root.has("talisman_upgrades") && root.get("talisman_upgrades").isJsonObject()) {
					for (var entry : root.getAsJsonObject("talisman_upgrades").entrySet()) {
						if (!entry.getValue().isJsonArray()) {
							continue;
						}
						List<String> upgrades = new java.util.ArrayList<>();
						for (var el : entry.getValue().getAsJsonArray()) {
							if (el.isJsonPrimitive()) {
								upgrades.add(el.getAsString().toUpperCase(Locale.ROOT));
							}
						}
						TALISMAN_UPGRADES.put(entry.getKey().toUpperCase(Locale.ROOT), List.copyOf(upgrades));
					}
				}
				if (root.has("ignored_talisman") && root.get("ignored_talisman").isJsonArray()) {
					for (var el : root.getAsJsonArray("ignored_talisman")) {
						if (el.isJsonPrimitive()) {
							IGNORED_TALISMANS.add(el.getAsString().toUpperCase(Locale.ROOT));
						}
					}
				}
				talismansLoaded = true;
			} catch (Exception exception) {
				BetterPV.LOGGER.debug("Failed loading NEU misc.json talismans", exception);
			}
		}
	}

	private static final Map<String, List<String>> SACKS = new java.util.LinkedHashMap<>();
	/** Sack display name → NEU item id (player-head sack skins). */
	private static final Map<String, String> SACK_ITEMS = new java.util.LinkedHashMap<>();
	private static final Map<String, Integer> MINIONS = new java.util.LinkedHashMap<>();

	private static void ensureSacksLoaded() {
		if (!SACKS.isEmpty() && !SACK_ITEMS.isEmpty()) {
			return;
		}
		synchronized (SACKS) {
			if (!SACKS.isEmpty() && !SACK_ITEMS.isEmpty()) {
				return;
			}
			loadSacksFromDisk();
		}
	}

	private static void ensureMinionsLoaded() {
		if (!MINIONS.isEmpty()) {
			return;
		}
		synchronized (MINIONS) {
			if (!MINIONS.isEmpty()) {
				return;
			}
			loadMinionsFromDisk();
		}
	}

	private static void loadSacksFromDisk() {
		Path path = constantsPath("sacks.json");
		if (path == null) {
			return;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
			JsonObject sacks = root.has("sacks") && root.get("sacks").isJsonObject()
				? root.getAsJsonObject("sacks")
				: root;
			for (var entry : sacks.entrySet()) {
				if (!entry.getValue().isJsonObject()) {
					continue;
				}
				JsonObject def = entry.getValue().getAsJsonObject();
				if (def.has("contents") && def.get("contents").isJsonArray()) {
					List<String> contents = new java.util.ArrayList<>();
					for (var el : def.getAsJsonArray("contents")) {
						if (el.isJsonPrimitive()) {
							contents.add(el.getAsString());
						}
					}
					if (!contents.isEmpty()) {
						SACKS.put(entry.getKey(), List.copyOf(contents));
					}
				}
				if (def.has("item") && def.get("item").isJsonPrimitive()) {
					String item = def.get("item").getAsString();
					if (item != null && !item.isBlank()) {
						SACK_ITEMS.put(entry.getKey(), item);
					}
				}
			}
		} catch (Exception exception) {
			BetterPV.LOGGER.debug("Failed loading NEU sacks.json", exception);
		}
	}

	private static void loadMinionsFromDisk() {
		Path path = constantsPath("misc.json");
		if (path == null) {
			return;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
			if (!root.has("minions") || !root.get("minions").isJsonObject()) {
				return;
			}
			for (var entry : root.getAsJsonObject("minions").entrySet()) {
				if (!entry.getValue().isJsonPrimitive()) {
					continue;
				}
				try {
					int max = entry.getValue().getAsInt();
					if (max > 0) {
						MINIONS.put(entry.getKey().toUpperCase(Locale.ROOT), max);
					}
				} catch (Exception ignored) {
				}
			}
		} catch (Exception exception) {
			BetterPV.LOGGER.debug("Failed loading NEU misc.json minions", exception);
		}
	}

	private static Path constantsPath(String fileName) {
		return constantsFile(fileName);
	}

	public static Collection<JsonObject> items() {
		return java.util.Collections.unmodifiableCollection(ITEMS.values());
	}

	public static JsonObject get(String internalName) {
		if (internalName == null || internalName.isBlank()) {
			return null;
		}
		return ITEMS.get(internalName.toUpperCase(Locale.ROOT));
	}

	private static volatile Map<String, List<String>> displayNameIndex = Map.of();
	private static volatile int displayNameIndexSize = -1;

	/**
	 * Item id whose NEU display name (formatting stripped) matches exactly, ignoring case.
	 * Null when unknown or when several items share the name.
	 */
	public static String idForDisplayName(String name) {
		List<String> ids = idsForDisplayName(name);
		return ids.size() == 1 ? ids.get(0) : null;
	}

	/** Every item id sharing that NEU display name (formatting stripped, case ignored), sorted. */
	public static List<String> idsForDisplayName(String name) {
		if (name == null || name.isBlank()) {
			return List.of();
		}
		int size = ITEMS.size();
		if (size != displayNameIndexSize) {
			Map<String, List<String>> index = new java.util.HashMap<>();
			for (var entry : ITEMS.entrySet()) {
				JsonObject item = entry.getValue();
				if (item == null || !item.has("displayname") || !item.get("displayname").isJsonPrimitive()) {
					continue;
				}
				String key = item.get("displayname").getAsString()
					.replaceAll("\u00a7.", "").trim().toLowerCase(Locale.ROOT);
				if (!key.isEmpty()) {
					index.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(entry.getKey());
				}
			}
			index.replaceAll((k, v) -> v.stream().sorted().toList());
			displayNameIndex = index;
			displayNameIndexSize = size;
		}
		return displayNameIndex.getOrDefault(name.trim().toLowerCase(Locale.ROOT), List.of());
	}

	/** Prefetch many ids (off-thread). Safe to call from API/parse threads. */
	public static void prefetch(Collection<String> ids) {
		if (ids == null || ids.isEmpty()) {
			return;
		}
		for (String id : ids) {
			if (id == null || id.isBlank()) {
				continue;
			}
			String key = id.toUpperCase(Locale.ROOT);
			if (ITEMS.containsKey(key) || MISS.containsKey(key)) {
				continue;
			}
			EXECUTOR.execute(() -> fetchOne(key));
		}
	}

	/**
	 * Blocking lookup for a single item (used when painting before the full zip is indexed).
	 * Prefer {@link #prefetch} + {@link #get} on the render thread.
	 */
	public static JsonObject getOrFetch(String internalName) {
		JsonObject cached = get(internalName);
		if (cached != null) {
			return cached;
		}
		if (internalName == null || internalName.isBlank()) {
			return null;
		}
		String key = internalName.toUpperCase(Locale.ROOT);
		if (MISS.containsKey(key)) {
			return null;
		}
		return fetchOne(key);
	}

	private static JsonObject fetchOne(String key) {
		Map<String, JsonObject> items = ITEMS;
		JsonObject existing = items.get(key);
		if (existing != null) {
			return existing;
		}
		if (MISS.containsKey(key)) {
			return null;
		}
		try {
			String encoded = URLEncoder.encode(key, StandardCharsets.UTF_8).replace("+", "%20");
			HttpRequest request = HttpRequest.newBuilder(URI.create(RAW_ITEM + encoded + ".json"))
				.timeout(ITEM_TIMEOUT)
				.GET()
				.build();
			HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), 4L * 1024 * 1024));
			if (response.statusCode() == 404) {
				if (items == ITEMS) MISS.put(key, true);
				return null;
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null || response.body().isBlank()) {
				return null;
			}
			JsonObject object = JsonParser.parseString(response.body()).getAsJsonObject();
			items.putIfAbsent(key, object);
			return object;
		} catch (Exception exception) {
			BetterPV.LOGGER.debug("NEU item fetch failed for {}", key, exception);
			return null;
		}
	}

	private static void loadFullRepoSafely() {
		try {
			loadFullRepo();
		} catch (Exception exception) {
			BetterPV.LOGGER.warn("Failed to load NEU-REPO zip (on-demand item fetch still works)", exception);
		} finally {
			synchronized (FULL_LOAD_LOCK) {
				fullLoadDone = true;
				FULL_LOAD_LOCK.notifyAll();
			}
		}
	}

	private static void loadFullRepo() throws Exception {
		Path base = Path.of(System.getProperty("user.home"), ".betterpv", "neu-repo");
		Files.createDirectories(base);
		Path repoRoot = NeuRepoStore.liveRoot(base);
		NeuRepoStore.withExclusiveLock(base, () -> {
			boolean diskOk = NeuRepoStore.isValidRepoContent(repoRoot);
			if (!diskOk) {
				boolean recovered = NeuRepoStore.recover(base);
				if (recovered) {
					BetterPV.LOGGER.info("Recovered NotEnoughUpdates-REPO from interrupted refresh");
				}
				if (!recovered) {
					BetterPV.LOGGER.info("Downloading NotEnoughUpdates-REPO…");
					downloadAndExtract(base, upstreamRevision());
				}
				writeUpdatedAt(base);
			}
		});
		int before = ITEMS.size();
		int indexed = NeuRepoStore.withExclusiveLock(base, () -> indexRepoItems(repoRoot));
		BetterPV.LOGGER.info("NEU-REPO ready ({} items, +{})", indexed, Math.max(0, indexed - before));
		reloadDependentCaches();
		if (petData.numbers().isEmpty() || needsRefresh(base)) {
			refreshInBackground(base);
		}
	}

	private static void refreshIfStaleSafely() {
		try {
			Path base = Path.of(System.getProperty("user.home"), ".betterpv", "neu-repo");
			if (!fullLoadDone || (!petData.numbers().isEmpty() && !needsRefresh(base))) {
				return;
			}
			refreshInBackground(base);
		} catch (Exception exception) {
			BetterPV.LOGGER.warn("Failed to check NEU-REPO for updates", exception);
		}
	}

	private static void refreshInBackground(Path base) {
		if (!REFRESH_IN_FLIGHT.compareAndSet(false, true)) {
			return;
		}
		EXECUTOR.execute(() -> {
			try {
				BetterPV.LOGGER.info("Updating NotEnoughUpdates-REPO…");
				int indexed = NeuRepoStore.withExclusiveLock(base, () -> {
					Path live = NeuRepoStore.liveRoot(base);
					String revision = upstreamRevision();
					if (!hasRevision(live, revision)) {
						downloadAndExtract(base, revision);
					}
					int count = indexRepoItems(live);
					writeUpdatedAt(base);
					return count;
				});
				reloadDependentCaches();
				BetterPV.LOGGER.info("NEU-REPO updated ({} items)", indexed);
			} catch (Exception exception) {
				BetterPV.LOGGER.warn("Failed to update NEU-REPO (using cached copy)", exception);
			} finally {
				REFRESH_IN_FLIGHT.set(false);
			}
		});
	}

	static boolean needsRefresh(Path base) {
		if (repoRevision(NeuRepoStore.liveRoot(base)) == null) return true;
		try {
			Path marker = RepositoryArchive.regularFile(base, UPDATED_AT);
			if (marker == null || Files.size(marker) > 32) return true;
			long updated = Long.parseLong(Files.readString(marker, StandardCharsets.UTF_8).trim());
			return System.currentTimeMillis() - updated > Duration.ofHours(REFRESH_HOURS).toMillis();
		} catch (Exception ignored) {
			return true;
		}
	}

	private static boolean hasRevision(Path root, String revision) {
		if (!revision.equals(repoRevision(root)) || !NeuRepoStore.isValidRepoContent(root)) return false;
		try {
			readPetNumbers(root);
			return true;
		} catch (IOException invalid) {
			return false;
		}
	}

	private static String repoRevision(Path root) {
		try {
			Path file = RepositoryArchive.regularFile(root, REPO_REVISION);
			if (file != null && Files.size(file) <= 64) {
				String revision = Files.readString(file, StandardCharsets.UTF_8).trim();
				if (revision.matches("[a-f0-9]{40}")) return revision;
			}
		} catch (IOException ignored) {
		}
		return null;
	}

	private static String upstreamRevision() throws IOException, InterruptedException {
		URI uri = URI.create("https://api.github.com/repos/" + REPO_USER + "/" + REPO_NAME + "/commits/" + REPO_BRANCH);
		HttpRequest request = HttpRequest.newBuilder(uri).timeout(ITEM_TIMEOUT)
			.header("Accept", "application/vnd.github.sha")
			.header("Cache-Control", "no-cache")
			.GET().build();
		var response = HTTP.send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), 4096));
		String revision = response.body().trim();
		if (response.statusCode() != 200 || !revision.matches("[a-f0-9]{40}")) {
			throw new IOException("Could not resolve NEU repository revision (HTTP " + response.statusCode() + ")");
		}
		return revision;
	}

	private static void writeUpdatedAt(Path base) throws IOException {
		Path pending = Files.createTempFile(base, "updated-at-", ".part");
		try {
			Files.writeString(pending, Long.toString(System.currentTimeMillis()), StandardCharsets.UTF_8);
			Files.move(pending, base.resolve(UPDATED_AT), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(pending);
		}
	}

	static int indexRepoItems(Path repoRoot) throws IOException {
		Map<String, JsonObject> next = new ConcurrentHashMap<>();
		try (var paths = Files.walk(repoRoot.resolve("items"))) {
			paths.filter(path -> path.toString().endsWith(".json")).forEach(path -> {
				try {
					Path items = repoRoot.resolve("items");
					if (RepositoryArchive.regularFile(items, items.relativize(path).toString().replace('\\', '/')) == null
						|| Files.size(path) > 4L * 1024 * 1024) return;
					try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
						JsonObject object = JsonParser.parseReader(reader).getAsJsonObject();
						String internal = object.has("internalname")
							? object.get("internalname").getAsString()
							: path.getFileName().toString().replace(".json", "");
						next.put(internal.toUpperCase(Locale.ROOT), object);
					}
				} catch (Exception ignored) {
				}
			});
		}
		if (next.isEmpty()) throw new IOException("NEU repository item index is empty");
		PetData nextPetData = petData;
		try {
			nextPetData = readPetData(repoRoot, next);
		} catch (IOException exception) {
			BetterPV.LOGGER.warn("Could not read NEU pet data (keeping the previous pet snapshot)", exception);
		}
		ITEMS = next;
		petData = nextPetData;
		MISS.clear();
		displayNameIndexSize = -1;
		dev.vy.betterpv.client.price.NetworthPrices.catalogReady();
		return next.size();
	}

	static PetData readPetData(Path repoRoot, Map<String, JsonObject> items) throws IOException {
		return new PetData(items, readPetNumbers(repoRoot));
	}

	private static JsonObject readPetNumbers(Path repoRoot) throws IOException {
		Path path = constant(repoRoot, "petnums.json");
		if (path == null || Files.size(path) > MAX_REPO_FILE_BYTES) {
			throw new IOException("NEU petnums.json is missing or too large");
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			if (JsonParser.parseReader(reader) instanceof JsonObject numbers && !numbers.isEmpty()
				&& numbers.entrySet().stream().anyMatch(entry -> entry.getValue() instanceof JsonObject tiers
					&& tiers.entrySet().stream().anyMatch(tier -> tier.getValue() instanceof JsonObject levels
						&& levels.get("1") instanceof JsonObject && levels.get("100") instanceof JsonObject))) {
				return numbers;
			}
			throw new IOException("NEU petnums.json has no level definitions");
		} catch (com.google.gson.JsonParseException exception) {
			throw new IOException("Invalid NEU petnums.json", exception);
		}
	}

	private static void reloadDependentCaches() {
		synchronized (SACKS) {
			SACKS.clear();
			SACK_ITEMS.clear();
		}
		synchronized (MINIONS) {
			MINIONS.clear();
		}
		BestiaryData.reload();
		AttributeShardsData.reload();
		HoppityRabbitsData.reload();
		TrophyFishData.reload();
		ForagingHotfData.reload();
		MiningHotmData.reload();
		dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory.clearCache();
	}

	/** Dynamic repository trusted via the canonical GitHub repository over HTTPS. */
	private static void downloadAndExtract(Path base, String revision) throws IOException, InterruptedException {
		URI uri = URI.create("https://codeload.github.com/" + REPO_USER + "/" + REPO_NAME + "/zip/" + revision);
		Path zip = Files.createTempFile(base, "repo-download-", ".part");
		Path extracted = null;
		try {
			HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build();
			var response = HTTP.send(request, HttpResponse.BodyHandlers.limiting(
				HttpResponse.BodyHandlers.ofFile(zip), MAX_DOWNLOAD_BYTES));
			if (response.statusCode() != 200) throw new IOException("NEU archive HTTP " + response.statusCode());
			extracted = Files.createTempDirectory(base, "repo-extract-");
			String wrapper = REPO_NAME + "-" + revision + "/";
			RepositoryArchive.extract(zip, extracted, name -> name.endsWith(".json")
				&& (name.startsWith(wrapper + "items/") || name.startsWith(wrapper + "constants/")),
				MAX_EXTRACTED_BYTES, MAX_ENTRIES, MAX_REPO_FILE_BYTES);
			Path staged = extracted.resolve(REPO_NAME + "-" + revision);
			if (!NeuRepoStore.isValidRepoContent(staged)) throw new IOException("NEU archive missing items/constants");
			readPetNumbers(staged);
			Files.writeString(staged.resolve(REPO_REVISION), revision, StandardCharsets.UTF_8);
			NeuRepoStore.promote(staged, base);
		} finally {
			try {
				if (extracted != null) NeuRepoStore.deleteRecursive(extracted);
			} finally {
				Files.deleteIfExists(zip);
			}
		}
	}
}
