package dev.vy.betterpv.client.cosmetics;

import com.mojang.blaze3d.platform.NativeImage;
import dev.vy.betterpv.client.texture.ClientTextureCache;
import dev.vy.betterpv.http.VyrivHttp;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.util.PngInfo;

final class CapeTextureManager {
	private static final int MAX_CAPE_BYTES = 2 * 1024 * 1024;
	private static final int MAX_CAPE_DIMENSION = 2048;
	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(5))
		.build();
	private static final ClientTextureCache REMOTE_CAPES = new ClientTextureCache("dynamic_capes", 4, CapeTextureManager::downloadCapeImage);
	private static final Map<String, ClientAsset.Texture> RESOURCE_CAPES = new ConcurrentHashMap<>();

	private CapeTextureManager() {
	}

	static ClientAsset.Texture getCapeTexture(String capeResourcePath, String capeUrl) {
		if (capeResourcePath != null && !capeResourcePath.isBlank()) {
			ClientAsset.Texture resourceCape = RESOURCE_CAPES.computeIfAbsent(capeResourcePath, CapeTextureManager::resourceTexture);
			if (resourceCape != null) return resourceCape;
		}

		if (capeUrl == null || capeUrl.isBlank()) return null;
		var texture = REMOTE_CAPES.request(capeUrl);
		return texture == null ? null : texture.asset();
	}

	static void invalidateRemoteCapes() {
		REMOTE_CAPES.clear();
	}

	static void reload() {
		RESOURCE_CAPES.clear();
		REMOTE_CAPES.invalidatePending();
	}

	static void close() {
		RESOURCE_CAPES.clear();
		REMOTE_CAPES.close();
	}

	private static ClientAsset.Texture resourceTexture(String path) {
		Identifier id = Identifier.tryParse(path);
		return id == null ? null : new ClientAsset.ResourceTexture(id, id);
	}

	private static NativeImage downloadCapeImage(String capeUrl) throws IOException {
		try {
			URI uri = URI.create(capeUrl);
			if (!allowedCape(uri)) {
				throw new IOException("Cape URL is outside the approved asset origins");
			}
			HttpRequest request = VyrivHttp.request(uri)
				.timeout(Duration.ofSeconds(15))
				.header("accept", "image/png,image/*;q=0.8,*/*;q=0.1")
				.GET()
				.build();
			HttpResponse<byte[]> response = HTTP.send(request,
				HttpResponse.BodyHandlers.limiting(VyrivHttp.binaryBody(), MAX_CAPE_BYTES));
			if (response.statusCode() != 200) {
				throw new IOException("unexpected HTTP " + response.statusCode());
			}
			byte[] body = response.body();
			if (body == null || body.length == 0) {
				throw new IOException("empty cape response");
			}
			validateDimensions(body);
			return NativeImage.read(body);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IOException("Cape request interrupted", interrupted);
		}
	}

	static boolean allowedCape(URI uri) {
		if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getPort() != -1
			|| uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
		String path = uri.getRawPath();
		if (!path.matches("/[a-zA-Z0-9_./-]+") || !path.equals(uri.normalize().getRawPath())) return false;
		return ("assets.vyriv.dev".equalsIgnoreCase(uri.getHost()) && path.startsWith("/capes/"))
			|| ("vyriv.github.io".equalsIgnoreCase(uri.getHost()) && path.startsWith("/skylist-assets/capes/"));
	}

	static void validateDimensions(byte[] png) throws IOException {
		PngInfo info = PngInfo.fromBytes(png);
		if (info.width() < 1 || info.height() < 1
			|| info.width() > MAX_CAPE_DIMENSION || info.height() > MAX_CAPE_DIMENSION) {
			throw new IOException("Invalid cape dimensions");
		}
	}
}
