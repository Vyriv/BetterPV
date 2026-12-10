package dev.vy.betterpv.client.gui.inventories;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import dev.vy.betterpv.client.neu.SkyBlockPackCache;
import dev.vy.betterpv.client.texture.ClientTextureCache;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/** Official PNG fallback for models unavailable through Minecraft's item renderer. */
public final class SkyBlockItemIconCache {
	private static final int MAX_TEXTURE_EDGE = 4096;
	private static final long MAX_TEXTURE_PIXELS = 4L * 1024 * 1024;
	private static final ClientTextureCache CACHE = new ClientTextureCache("dynamic_items", 16,
		model -> composeLayers(SkyBlockPackCache.resolveTextureLayers(model)));

	private SkyBlockItemIconCache() {}

	public static void onResourceReload() { CACHE.invalidatePending(); }

	public static void close() { CACHE.close(); }

	public static void ensurePack() { SkyBlockPackCache.start(); }

	public static Identifier getOrRequest(String itemModel) {
		if (itemModel == null) return null;
		String key = modelKey(itemModel);
		if (!key.startsWith("hypixel_skyblock:")) return null;
		var texture = CACHE.peek(key);
		if (texture != null) return texture.id();
		if (!SkyBlockPackCache.wasPrepared()) return null;
		texture = CACHE.request(key);
		return texture == null ? null : texture.id();
	}

	public static int textureSize(String itemModel) {
		var texture = itemModel == null ? null : CACHE.peek(modelKey(itemModel));
		return texture == null ? 16 : texture.size();
	}

	private static String modelKey(String itemModel) { return itemModel.trim().toLowerCase(Locale.ROOT); }

	static NativeImage composeLayers(List<Path> layers) throws IOException {
		NativeImage composed = null;
		try {
			for (Path layer : layers) {
				try (var image = readLayer(layer)) {
					int width = image.getWidth();
					int height = image.getHeight();
					// Animated sheets use the first frame, at the upper-left in either orientation.
					if (width < height && height % width == 0) height = width;
					if (height < width && width % height == 0) width = height;
					if (composed == null) {
						composed = new NativeImage(width, height, true);
					}
					blitLayer(composed, image, width, height);
				}
			}
			return composed;
		} catch (IOException | RuntimeException | Error exception) {
			if (composed != null) composed.close();
			throw exception;
		}
	}

	private static NativeImage readLayer(Path layer) throws IOException {
		try (var input = Files.newInputStream(layer)) {
			var png = TextureUtil.readResource(input);
			try {
				// PNG stores the IHDR dimensions in big-endian order at offsets 16 and 20.
				if (png.limit() < 33) throw new IOException("Invalid item texture header");
				png.order(ByteOrder.BIG_ENDIAN);
				int width = png.getInt(16);
				int height = png.getInt(20);
				if (width < 1 || height < 1 || width > MAX_TEXTURE_EDGE || height > MAX_TEXTURE_EDGE
					|| (long) width * height > MAX_TEXTURE_PIXELS) {
					throw new IOException("Invalid item texture dimensions");
				}
				return NativeImage.read(png);
			} finally {
				MemoryUtil.memFree(png);
			}
		}
	}

	private static void blitLayer(NativeImage target, NativeImage source, int width, int height) {
		int w = Math.min(target.getWidth(), width);
		int h = Math.min(target.getHeight(), height);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int pixel = source.getPixel(x, y);
				if ((pixel >>> 24) != 0) target.setPixel(x, y, pixel);
			}
		}
	}
}
