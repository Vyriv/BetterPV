package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.BetterPvApiEndpoint;
import dev.vy.betterpv.client.api.HypixelApiClient;
import dev.vy.betterpv.http.VyrivHttp;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;

final class CatAssets {
	static final String PREFIX = "/v1/betterpv/cats/";
	static final String MANIFEST = "manifest.json";
	private static final int TIMEOUT_SECONDS = 25;
	private static final int REFRESH_SECONDS = 120;
	private static volatile CompletableFuture<Void> refresh;
	private static CatAssets cache;
	private final Path directory;

	record Asset(String id, String hash, String url, int size, boolean finale) {
		String file() {
			return url.substring(PREFIX.length());
		}
	}
	record Loaded(List<CatImages.Clip> regular, CatImages.Clip finale) {}

	@FunctionalInterface
	interface Fetch {
		byte[] get(String path, int limit) throws Exception;
	}

	CatAssets(Path directory) {
		this.directory = directory;
	}

	static void initialize() {
		cache = new CatAssets(FabricLoader.getInstance().getGameDir().resolve("betterpv/cache/cats"));
		refresh = CompletableFuture.runAsync(() -> {
			try {
				cache.update(CatAssets::download);
			} catch (Exception failure) {
				BetterPV.LOGGER.debug("[BetterPV Cats] Using local cache: {}", failure.toString());
			}
		}, task -> Thread.ofVirtual().name("BetterPV Cat Assets").start(task));
	}

	static Loaded load() throws Exception {
		if (!refresh.isDone()) {
			try {
				var local = cache.read();
				if (!local.regular().isEmpty()) return local;
			} catch (IOException invalid) {
				// Allow the background refresh to repair an incomplete cache.
			}
			refresh.get();
		}
		return cache.read();
	}

	private static byte[] download(String path, int limit) throws Exception {
		var request = VyrivHttp.request(BetterPvApiEndpoint.base().resolve(path))
			.timeout(Duration.ofSeconds(TIMEOUT_SECONDS)).GET().build();
		var response = HypixelApiClient.http().sendAsync(request, info ->
			HttpResponse.BodySubscribers.limiting(HttpResponse.BodySubscribers.ofByteArray(), limit));
		try {
			var result = response.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			if (result.statusCode() != 200) throw new IOException("HTTP " + result.statusCode());
			return result.body();
		} finally {
			response.cancel(true);
		}
	}

	static List<Asset> parse(byte[] json) throws IOException {
		if (json.length > MAX_MANIFEST_BYTES) throw new IOException("Manifest too large");
		try {
			var root = JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
			var entries = root.getAsJsonArray("assets");
			if (!root.get("version").toString().equals("1") || entries.size() > MAX_ASSETS + 1) {
				throw new IOException("Unsupported manifest");
			}
			Set<String> ids = new HashSet<>();
			Set<String> hashes = new HashSet<>();
			List<Asset> assets = new ArrayList<>();
			long total = 0;
			boolean hasFinale = false;
			for (var item : entries) {
				var entry = item.getAsJsonObject();
				String id = entry.get("id").getAsString();
				String hash = entry.get("sha256").getAsString();
				String url = entry.get("url").getAsString();
				String role = entry.get("role").getAsString();
				int size = Integer.parseInt(entry.get("size").toString());
				boolean finale = role.equals("finale");
				if (!id.matches("[a-zA-Z0-9_-]{1,64}") || !ids.add(id)
					|| !hash.matches("[a-f0-9]{64}") || !hashes.add(hash)
					|| !(url.equals(PREFIX + hash + ".png") || !finale &&
						(url.equals(PREFIX + hash + ".jpg") || url.equals(PREFIX + hash + ".gif")))
					|| (finale ? hasFinale : !role.equals("regular"))
					|| size <= 0 || size > MAX_FILE_BYTES || (total += size) > MAX_COLLECTION_BYTES) {
					throw new IOException("Invalid cat asset");
				}
				hasFinale |= finale;
				assets.add(new Asset(id, hash, url, size, finale));
			}
			int count = assets.size() - (hasFinale ? 1 : 0);
			if (count < 1 || count > MAX_ASSETS) throw new IOException("Invalid regular cat count");
			return assets;
		} catch (RuntimeException malformed) {
			throw new IOException("Invalid cat manifest", malformed);
		}
	}

	private List<Asset> cached() throws IOException {
		Path manifest = directory.resolve(MANIFEST);
		if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) || Files.size(manifest) > MAX_MANIFEST_BYTES) {
			return List.of();
		}
		return parse(Files.readAllBytes(manifest));
	}

	// One refresh per launch. Keep the last working snapshot until replacements are ready.
	void update(Fetch fetch) throws Exception {
		Files.createDirectories(directory);
		List<Asset> old;
		try {
			old = cached();
		} catch (IOException invalid) {
			old = List.of();
		}
		prune(old);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(REFRESH_SECONDS);
		byte[] json = fetch.get(PREFIX + MANIFEST, MAX_MANIFEST_BYTES);
		List<Asset> next = parse(json);
		boolean available = false;
		boolean incomplete = false;
		for (Asset asset : next) {
			try {
				if (!valid(asset)) {
					if (System.nanoTime() >= deadline) throw new IOException("Refresh timeout");
					byte[] bytes = fetch.get(asset.url(), asset.size());
					if (bytes.length != asset.size() || !digest(bytes).equals(asset.hash())) throw new IOException("Hash mismatch");
					checkSignature(asset, bytes);
					CatImages.validateHeader(bytes, asset.finale());
					write(directory.resolve(asset.file()), bytes);
				}
				available |= !asset.finale();
			} catch (InterruptedException cancelled) {
				throw cancelled;
			} catch (Exception failure) {
				incomplete |= !asset.finale();
				BetterPV.LOGGER.debug("[BetterPV Cats] Unavailable {}: {}", asset.id(), failure.toString());
			}
		}
		if (!available || incomplete && old.stream().anyMatch(a -> !a.finale() && valid(a))) {
			prune(old);
			return;
		}
		if (!next.equals(old)) write(directory.resolve(MANIFEST), json);
		prune(next);
	}

	private void prune(List<Asset> assets) throws IOException {
		Set<String> keep = new HashSet<>();
		var frames = new CatFrames(directory, assets);
		for (Asset asset : assets) {
			keep.add(asset.file());
			if (asset.url().endsWith(".gif")) keep.add(frames.entry(asset).getFileName().toString());
		}
		try (var files = Files.newDirectoryStream(directory)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				if (!keep.contains(name) && name.matches("[a-f0-9]{64}\\.(gif|jpg|png|frames)|cat-\\d+\\.tmp")) {
					Files.deleteIfExists(file);
				}
			}
		}
	}

	static void write(Path path, byte[] data) throws IOException {
		Files.createDirectories(path.getParent());
		Path temporary = Files.createTempFile(path.getParent(), "cat-", ".tmp");
		try {
			Files.write(temporary, data);
			try {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private boolean valid(Asset asset) {
		try {
			Path file = directory.resolve(asset.file());
			if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != asset.size()) return false;
			byte[] data = Files.readAllBytes(file);
			checkSignature(asset, data);
			return digest(data).equals(asset.hash());
		} catch (IOException invalid) {
			return false;
		}
	}

	private static void checkSignature(Asset asset, byte[] bytes) throws IOException {
		String magic = asset.url().endsWith(".png") ? "89504e470d0a1a0a" :
			asset.url().endsWith(".gif") ? "47494638" : "ffd8ff";
		if (bytes.length < 10 || !HexFormat.of().formatHex(bytes, 0, magic.length() / 2).equals(magic)) {
			throw new IOException("Wrong image format");
		}
	}

	static String digest(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}

	Loaded read() throws IOException, InterruptedException {
		List<Asset> assets = cached();
		var frames = new CatFrames(directory, assets);
		List<CatImages.Clip> regular = new ArrayList<>();
		CatImages.Clip finale = null;
		for (Asset asset : assets) {
			if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
			if (!valid(asset)) continue;
			try {
				Path path = directory.resolve(asset.file());
				if (asset.finale()) finale = CatImages.finale(path);
				else regular.add(frames.load(asset));
			} catch (IOException | RuntimeException invalid) {
				BetterPV.LOGGER.warn("[BetterPV Cats] Skipping {}: {}", asset.id(), invalid.toString());
			}
		}
		return new Loaded(regular, finale);
	}
}
