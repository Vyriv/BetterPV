package dev.vy.betterpv.client.neu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.fabricmc.loader.api.FabricLoader;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Official Hypixel SkyBlock resource pack (custom {@code hypixel_skyblock:} item textures).
 * Cached under {@code ~/.betterpv/skyblock-pack}.
 */
public final class SkyBlockPackCache {
	private static final String PACK_ORIGIN =
		"https://resourcepacks.hypixel.net/SkyBlock/7eb928fa-e9ce-4b23-a5d4-cdeceb32c694/";
	// Direct official HTTPS downloads, independently matched to the Minecraft server-pack cache.
	private static final Pack PACK_262 = new Pack("88", "abaa17f06788e25072f1c29cef8f6151c31247dcc06da0876f090f1851b20413");
	private static final Pack PACK_263 = new Pack("97", "6a62e43e1463ad2ce60571d3147048b66cfe2068c063d86ef654e639e1ebefd4");

	private record Pack(String format, String sha256) {
		URI url() { return URI.create(PACK_ORIGIN + format + ".zip"); }
	}

	private static final Duration TIMEOUT = Duration.ofSeconds(120);
	private static final long MAX_DOWNLOAD_BYTES = 32L * 1024 * 1024;
	private static final long MAX_EXTRACTED_BYTES = 64L * 1024 * 1024;
	private static final int MAX_ENTRIES = 25_000;
	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(15))
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();
	private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "BetterPV-SkyBlockPack");
		t.setDaemon(true);
		return t;
	});

	private static final AtomicBoolean STARTED = new AtomicBoolean(false);
	private static final Object LOCK = new Object();
	private static volatile boolean ready;
	private static boolean finished;
	/** {@code .../extracted/assets/hypixel_skyblock} */
	private static volatile Path assetsRoot;

	private SkyBlockPackCache() {
	}

	public static void start() {
		if (!STARTED.compareAndSet(false, true)) {
			return;
		}
		EXECUTOR.execute(SkyBlockPackCache::ensureReadySafely);
	}

	public static void ensureReadyBlocking() {
		start();
		synchronized (LOCK) {
			long deadline = System.currentTimeMillis() + 180_000L;
			while (!finished && System.currentTimeMillis() < deadline) {
				try {
					LOCK.wait(500L);
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	public static boolean isReady() {
		return ready && assetsRoot != null && Files.isDirectory(assetsRoot);
	}

	/** Cheap readiness hint for render callers. The worker verifies the directory when resolving. */
	public static boolean wasPrepared() { return ready; }

	/**
	 * Resolve GUI texture layers for an item model id such as
	 * {@code hypixel_skyblock:item/uncategorized/magma_chunk} or a composite drill / attuned dagger.
	 */
	public static List<Path> resolveTextureLayers(String itemModel) {
		if (!isReady() || itemModel == null || itemModel.isBlank()) {
			return List.of();
		}
		LinkedHashSet<Path> layers = new LinkedHashSet<>();
		resolveRef(itemModel.trim(), layers, new HashSet<>(), 0);
		return List.copyOf(layers);
	}

	private static void resolveRef(String ref, LinkedHashSet<Path> out, Set<String> seen, int depth) {
		if (ref == null || ref.isBlank() || depth > 16) {
			return;
		}
		String key = ref.trim().toLowerCase(Locale.ROOT);
		if (!key.startsWith("hypixel_skyblock:")) {
			return;
		}
		if (!seen.add(key)) {
			return;
		}

		String rest = key.substring("hypixel_skyblock:".length());
		if (!rest.startsWith("item/")) {
			return;
		}

		Path direct = existingAsset("textures", rest + ".png");
		if (direct != null) {
			out.add(direct);
			return;
		}

		Path itemDef = existingAsset("items", rest + ".json");
		if (itemDef != null) {
			JsonObject root = readJson(itemDef);
			if (root != null) {
				JsonElement model = root.get("model");
				if (model != null) {
					walkModelNode(model, out, seen, depth + 1);
					if (!out.isEmpty()) {
						return;
					}
				}
			}
		}

		Path modelDef = existingAsset("models", rest + ".json");
		if (modelDef != null) {
			collectModelTextures(modelDef, out, seen, depth + 1);
		}
	}

	private static void walkModelNode(JsonElement element, LinkedHashSet<Path> out, Set<String> seen, int depth) {
		if (element == null || !element.isJsonObject() || depth > 16) {
			return;
		}
		JsonObject obj = element.getAsJsonObject();
		String type = obj.has("type") && obj.get("type").isJsonPrimitive()
			? obj.get("type").getAsString().toLowerCase(Locale.ROOT).replace("minecraft:", "")
			: "model";

		switch (type) {
			case "model" -> {
				if (obj.has("model") && obj.get("model").isJsonPrimitive()) {
					resolveRef(obj.get("model").getAsString(), out, seen, depth + 1);
				}
			}
			case "condition" -> {
				if (obj.has("on_false")) {
					walkModelNode(obj.get("on_false"), out, seen, depth + 1);
				}
				if (out.isEmpty() && obj.has("on_true")) {
					walkModelNode(obj.get("on_true"), out, seen, depth + 1);
				}
			}
			case "composite" -> {
				if (obj.has("models") && obj.get("models").isJsonArray()) {
					for (JsonElement child : obj.getAsJsonArray("models")) {
						walkModelNode(child, out, seen, depth + 1);
					}
				}
			}
			case "select" -> {
				if (obj.has("fallback")) {
					walkModelNode(obj.get("fallback"), out, seen, depth + 1);
				}
				if (out.isEmpty() && obj.has("cases") && obj.get("cases").isJsonArray()) {
					JsonArray cases = obj.getAsJsonArray("cases");
					if (!cases.isEmpty() && cases.get(0).isJsonObject()) {
						JsonObject first = cases.get(0).getAsJsonObject();
						if (first.has("model")) {
							walkModelNode(first.get("model"), out, seen, depth + 1);
						}
					}
				}
			}
			case "range_dispatch" -> {
				if (obj.has("fallback")) {
					walkModelNode(obj.get("fallback"), out, seen, depth + 1);
				}
				if (out.isEmpty() && obj.has("entries") && obj.get("entries").isJsonArray()) {
					JsonArray entries = obj.getAsJsonArray("entries");
					if (!entries.isEmpty() && entries.get(0).isJsonObject()) {
						JsonObject first = entries.get(0).getAsJsonObject();
						if (first.has("model")) {
							walkModelNode(first.get("model"), out, seen, depth + 1);
						}
					}
				}
			}
			default -> {
				if (obj.has("model") && obj.get("model").isJsonPrimitive()) {
					resolveRef(obj.get("model").getAsString(), out, seen, depth + 1);
				}
			}
		}
	}

	private static void collectModelTextures(Path modelDef, LinkedHashSet<Path> out, Set<String> seen, int depth) {
		JsonObject root = readJson(modelDef);
		if (root == null) {
			return;
		}
		if (root.has("textures") && root.get("textures").isJsonObject()) {
			JsonObject textures = root.getAsJsonObject("textures");
			List<String> keys = new ArrayList<>();
			for (String key : textures.keySet()) {
				keys.add(key);
			}
			keys.sort((a, b) -> {
				int ra = layerRank(a);
				int rb = layerRank(b);
				if (ra != rb) {
					return Integer.compare(ra, rb);
				}
				return a.compareTo(b);
			});
			for (String key : keys) {
				JsonElement value = textures.get(key);
				if (value != null && value.isJsonPrimitive()) {
					resolveTextureId(value.getAsString(), out, seen, depth);
				}
			}
		}
		if (out.isEmpty() && root.has("parent") && root.get("parent").isJsonPrimitive()) {
			String parent = root.get("parent").getAsString();
			if (parent.toLowerCase(Locale.ROOT).startsWith("hypixel_skyblock:")) {
				resolveRef(parent, out, seen, depth);
			}
		}
	}

	private static int layerRank(String key) {
		if (key == null) {
			return 100;
		}
		if (key.equals("layer0") || key.equals("particle")) {
			return 0;
		}
		if (key.startsWith("layer")) {
			try {
				return Integer.parseInt(key.substring(5));
			} catch (NumberFormatException ignored) {
				return 50;
			}
		}
		return 40;
	}

	private static void resolveTextureId(String textureId, LinkedHashSet<Path> out, Set<String> seen, int depth) {
		if (textureId == null || textureId.isBlank()) {
			return;
		}
		String id = textureId.trim().toLowerCase(Locale.ROOT);
		if (id.startsWith("hypixel_skyblock:")) {
			String rest = id.substring("hypixel_skyblock:".length());
			Path file = existingAsset("textures", rest + ".png");
			if (file != null) {
				out.add(file);
				return;
			}
			// Sometimes texture ids omit the item/ prefix or point at another model.
			resolveRef(id.startsWith("hypixel_skyblock:item/") ? id : "hypixel_skyblock:item/" + rest, out, seen, depth + 1);
			return;
		}
		if (!id.contains(":")) {
			Path file = existingAsset("textures/item", id + ".png");
			if (file != null) {
				out.add(file);
			}
		}
	}

	private static Path existingAsset(String directory, String path) {
		try {
			return RepositoryArchive.regularFile(assetsRoot.resolve(directory), path);
		} catch (IOException invalid) {
			return null;
		}
	}

	private static JsonObject readJson(Path path) {
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			JsonElement el = JsonParser.parseReader(reader);
			return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
		} catch (Exception exception) {
			return null;
		}
	}

	private static void ensureReadySafely() {
		try {
			String minecraft = FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
				.getMetadata().getVersion().getFriendlyString();
			Pack pack;
			if (minecraft.equals("26.2") || minecraft.startsWith("26.2.")) pack = PACK_262;
			else if (minecraft.equals("26.3") || minecraft.startsWith("26.3.")) pack = PACK_263;
			else return;

			Path root = Path.of(System.getProperty("user.home"), ".betterpv", "skyblock-pack");
			Files.createDirectories(root);
			if (!RepositoryArchive.isPlainDirectory(root)) throw new IOException("Unsafe SkyBlock pack cache directory");
			Path archive = root.resolve("verified-" + pack.format() + "-" + pack.sha256() + ".zip");
			if (!reuseCachedArchive(root, archive, pack.sha256())) downloadPack(pack, archive);
			Path stage = Files.createTempDirectory(root, "assets-v3-");
			boolean published = false;
			try {
				extractVerified(archive, stage, pack.sha256());
				Path assets = stage.resolve("assets/hypixel_skyblock");
				if (!RepositoryArchive.isPlainDirectory(assets)) throw new IOException("SkyBlock pack has no assets");
				Runtime.getRuntime().addShutdownHook(new Thread(() -> {
					try {
						NeuRepoStore.deleteRecursive(stage);
					} catch (IOException ignored) {
						// A failed cleanup cannot make this staging directory trusted on a later start.
					}
				}, "BetterPV-SkyBlockPackCleanup"));
				assetsRoot = assets;
				ready = true;
				published = true;
			} finally {
				if (!published) NeuRepoStore.deleteRecursive(stage);
			}
		} catch (Exception exception) {
			if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
			BetterPV.LOGGER.warn("[BetterPV] Verified SkyBlock pack unavailable: {}", exception.toString());
		} finally {
			synchronized (LOCK) {
				finished = true;
				LOCK.notifyAll();
			}
		}
	}

	static boolean reuseCachedArchive(Path root, Path archive, String expected) throws IOException {
		Path marker = root.resolve("pack.ok");
		if (Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(marker)) {
			Files.deleteIfExists(marker);
		}
		Path legacy = root.resolve("pack.zip");
		boolean cached = verified(archive, expected);
		boolean legacyMatches = verified(legacy, expected);
		if (!legacyMatches && Files.isRegularFile(legacy, LinkOption.NOFOLLOW_LINKS)
			&& !verified(legacy, PACK_262.sha256()) && !verified(legacy, PACK_263.sha256())) {
			Files.deleteIfExists(legacy);
		}
		if (!cached && legacyMatches) {
			Path pending = Files.createTempFile(root, "verified-", ".part");
			try {
				Files.copy(legacy, pending, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
				promoteArchive(pending, archive, expected);
				return true;
			} finally {
				Files.deleteIfExists(pending);
			}
		}
		return cached;
	}

	static boolean verified(Path archive, String expected) throws IOException {
		if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS) || Files.size(archive) > MAX_DOWNLOAD_BYTES) return false;
		try (var input = Files.newInputStream(archive, LinkOption.NOFOLLOW_LINKS)) {
			var digest = MessageDigest.getInstance("SHA-256");
			byte[] buffer = new byte[16 * 1024];
			long total = 0;
			for (int n; (n = input.read(buffer)) != -1;) {
				if ((total += n) > MAX_DOWNLOAD_BYTES) return false;
				digest.update(buffer, 0, n);
			}
			return HexFormat.of().formatHex(digest.digest()).equals(expected);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static void downloadPack(Pack pack, Path archive) throws IOException, InterruptedException {
		Path pending = Files.createTempFile(archive.getParent(), "download-", ".part");
		try {
			HttpRequest request = HttpRequest.newBuilder(pack.url()).timeout(TIMEOUT)
				.header("User-Agent", "BetterPV/" + BetterPV.MOD_ID).GET().build();
			var response = HTTP.send(request, HttpResponse.BodyHandlers.limiting(
				HttpResponse.BodyHandlers.ofFile(pending, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
					LinkOption.NOFOLLOW_LINKS), MAX_DOWNLOAD_BYTES));
			if (response.statusCode() != 200) throw new IOException("Official pack HTTP " + response.statusCode());
			promoteArchive(pending, archive, pack.sha256());
		} finally {
			Files.deleteIfExists(pending);
		}
	}

	static void promoteArchive(Path pending, Path archive, String expected) throws IOException {
		if (!verified(pending, expected)) throw new IOException("SkyBlock pack SHA-256 mismatch");
		try {
			Files.move(pending, archive, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException unavailable) {
			Files.move(pending, archive, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	static void extractVerified(Path archive, Path output, String expected) throws IOException {
		if (!verified(archive, expected)) throw new IOException("SkyBlock pack SHA-256 mismatch");
		RepositoryArchive.extract(archive, output, SkyBlockPackCache::supportedAsset,
			MAX_EXTRACTED_BYTES, MAX_ENTRIES, 2L * 1024 * 1024);
	}

	static boolean supportedAsset(String name) {
		return (name.startsWith("assets/hypixel_skyblock/textures/") && name.endsWith(".png"))
			|| ((name.startsWith("assets/hypixel_skyblock/models/") || name.startsWith("assets/hypixel_skyblock/items/"))
				&& name.endsWith(".json"));
	}
}
