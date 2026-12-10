package dev.vy.betterpv.client.gui.bestiary;

import com.mojang.blaze3d.platform.NativeImage;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.BestiaryData;
import dev.vy.betterpv.client.texture.ClientTextureCache;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.PngInfo;

/** Static previews for known forms and locally installed Bestiary art. */
public final class BestiaryMobRenders {
	private static final String DIRECTORY = "textures/bestiary/mobs/";
	private static final Pattern KEY = Pattern.compile("[a-z0-9_]{1,48}/[a-z0-9_]{1,72}");
	private static final int MAX_ART = 384;
	private static final int MAX_BYTES = 256 * 1024;
	private static final int MAX_EDGE = 512;
	private static final int MAX_PREVIEW_EDGE = 256;
	private static final int RESIDENT_LIMIT = 24;
	private static final ClientTextureCache CACHE = new ClientTextureCache("bestiary_mobs", 12, BestiaryMobRenders::prepare);
	private static final LinkedHashSet<String> RECENT_SELECTIONS = new LinkedHashSet<>();

	private static final Map<String, String> STOCK_FAMILIES = Map.ofEntries(
		Map.entry("dynamic/forest_island_bat_3", "bat"),
		Map.entry("dynamic/creeper_1", "creeper"),
		Map.entry("dynamic/enderman_1", "enderman"),
		Map.entry("dynamic/skeleton_1", "skeleton"),
		Map.entry("dynamic/slime_1", "slime"),
		Map.entry("dynamic/spider_1", "spider"),
		Map.entry("dynamic/witch_1", "witch"),
		Map.entry("dynamic/zombie_1", "zombie"),
		Map.entry("hub/graveyard_zombie_1", "zombie"),
		Map.entry("farming_1/farming_chicken_1", "chicken"),
		Map.entry("farming_1/farming_cow_1", "cow"),
		Map.entry("farming_1/farming_pig_1", "pig"),
		Map.entry("catacombs/dungeon_secret_bat_1", "bat"),
		Map.entry("foraging_2/cod_2", "cod"),
		Map.entry("foraging_2/salmon_2", "salmon"),
		Map.entry("fishing/pond_squid_1", "squid")
	);
	private static final Map<String, List<Source>> STOCK_MODELS = Map.ofEntries(
		Map.entry("bat", List.of(source(ModelLayers.BAT, "bat/bat"))),
		Map.entry("creeper", List.of(source(ModelLayers.CREEPER, "creeper/creeper"))),
		Map.entry("enderman", List.of(source(ModelLayers.ENDERMAN, "enderman/enderman"),
			new Source(ModelLayers.ENDERMAN, texture("enderman/enderman_eyes"), true, false))),
		Map.entry("skeleton", List.of(source(ModelLayers.SKELETON, "skeleton/skeleton"))),
		Map.entry("slime", List.of(source(ModelLayers.SLIME, "slime/slime"),
			new Source(ModelLayers.SLIME_OUTER, texture("slime/slime"), false, true))),
		Map.entry("spider", List.of(source(ModelLayers.SPIDER, "spider/spider"),
			new Source(ModelLayers.SPIDER, texture("spider/spider_eyes"), true, false))),
		Map.entry("witch", List.of(source(ModelLayers.WITCH, "witch/witch"))),
		Map.entry("zombie", List.of(source(ModelLayers.ZOMBIE, "zombie/zombie"))),
		Map.entry("chicken", List.of(source(ModelLayers.CHICKEN, "chicken/chicken_temperate"))),
		Map.entry("cow", List.of(source(ModelLayers.COW, "cow/cow_temperate"))),
		Map.entry("pig", List.of(source(ModelLayers.PIG, "pig/pig_temperate"))),
		Map.entry("cod", List.of(source(ModelLayers.COD, "fish/cod"))),
		Map.entry("salmon", List.of(source(ModelLayers.SALMON, "fish/salmon"))),
		Map.entry("squid", List.of(source(ModelLayers.SQUID, "squid/squid")))
	);
	private static final WikiPortraits WIKI_PORTRAITS = WikiPortraits.open();
	private static volatile Map<String, Resource> localArt = Map.of();
	private static volatile String selectedKey;

	private record Source(ModelLayerLocation model, Identifier texture, boolean luminous, boolean translucent) {}

	private BestiaryMobRenders() {}

	public static void reload(ResourceManager resources) {
		selectedKey = null;
		CACHE.retainTexturesOnReload(key -> key.length() == 40);
		Map<String, Resource> next = new LinkedHashMap<>();
		for (var entry : resources.listResources("textures/bestiary/mobs", BestiaryMobRenders::isArt).entrySet()) {
			if (next.size() == MAX_ART) break;
			String path = entry.getKey().getPath();
			next.put(path.substring(DIRECTORY.length(), path.length() - 4), entry.getValue());
		}
		localArt = Map.copyOf(next);
	}

	public static void close() {
		selectedKey = null;
		CACHE.close();
		localArt = Map.of();
	}

	private static boolean isArt(Identifier id) {
		String path = id.getPath();
		return BetterPV.MOD_ID.equals(id.getNamespace()) && path.startsWith(DIRECTORY) && path.endsWith(".png")
			&& KEY.matcher(path.substring(DIRECTORY.length(), path.length() - 4)).matches();
	}

	static String familyKey(BestiaryData.Family family) {
		if (family == null || family.mobIds().isEmpty()) return "";
		String first = family.mobIds().getFirst();
		for (String id : family.mobIds()) {
			if (id.compareTo(first) < 0) first = id;
		}
		String key = family.categoryId() + "/" + first;
		return KEY.matcher(key).matches() ? key : "";
	}

	static String stockKey(String familyKey) {
		return STOCK_FAMILIES.get(familyKey);
	}

	static boolean draw(GuiGraphicsExtractor graphics, String key, int x, int y, int size) {
		ClientTextureCache.Ready ready = key == null ? null : CACHE.peek(key);
		if (ready == null) return false;
		int edge = ready.size();
		graphics.blit(RenderPipelines.GUI_TEXTURED, ready.id(), x, y, 0, 0, size, size, edge, edge, edge, edge);
		return true;
	}

	static String select(String familyKey) {
		String key = null;
		if (familyKey != null) {
			key = localArt.containsKey(familyKey) ? familyKey
				: WIKI_PORTRAITS != null ? WIKI_PORTRAITS.key(familyKey) : stockKey(familyKey);
		}
		selectedKey = key;
		CACHE.discardPendingExcept(key);
		if (key != null) {
			RECENT_SELECTIONS.remove(key);
			RECENT_SELECTIONS.add(key);
			if (RECENT_SELECTIONS.size() > RESIDENT_LIMIT) CACHE.evictReady(RECENT_SELECTIONS.removeFirst());
			CACHE.request(key);
		}
		return key;
	}

	private static NativeImage prepare(String key) throws IOException {
		Resource art = localArt.get(key);
		if (art != null) {
			try (NativeImage image = decode(art.open())) {
				return fit(image);
			}
		}
		if (WIKI_PORTRAITS != null && key.length() == 40) {
			try (NativeImage image = WIKI_PORTRAITS.load(key, () -> key.equals(selectedKey))) {
				return image == null ? null : fit(image);
			}
		}
		Minecraft client = Minecraft.getInstance();
		return client == null ? null : bakeStock(key, client.getEntityModels(), client.getResourceManager());
	}

	static NativeImage bakeStock(String key, EntityModelSet models, ResourceProvider resources) throws IOException {
		List<Source> sources = STOCK_MODELS.get(key);
		if (sources == null) return null;
		List<MobPortrait.Layer> layers = new ArrayList<>(sources.size());
		Map<Identifier, NativeImage> images = new LinkedHashMap<>();
		try {
			for (Source source : sources) {
				NativeImage image = images.get(source.texture());
				if (image == null) {
					Resource resource = resources.getResource(source.texture()).orElse(null);
					if (resource == null) return null;
					image = decode(resource.open());
					images.put(source.texture(), image);
				}
				layers.add(new MobPortrait.Layer(source.model(), image, source.luminous(), source.translucent()));
			}
			return MobPortrait.bake(models, layers);
		} finally {
			images.values().forEach(NativeImage::close);
		}
	}

	static NativeImage decode(InputStream input) throws IOException {
		try (input) {
			byte[] png = input.readNBytes(MAX_BYTES + 1);
			if (png.length > MAX_BYTES) throw new IOException("Mob PNG exceeds the byte limit");
			PngInfo info = PngInfo.fromBytes(png);
			if (info.width() < 1 || info.height() < 1 || info.width() > MAX_EDGE || info.height() > MAX_EDGE) {
				throw new IOException("Mob PNG dimensions exceed the limit");
			}
			return NativeImage.read(png);
		}
	}

	/** Crop transparent margins and fit inside the same square as local model portraits. */
	static NativeImage fit(NativeImage image) {
		int left = image.getWidth(), top = image.getHeight(), right = -1, bottom = -1;
		for (int y = 0; y < image.getHeight(); y++) {
			for (int x = 0; x < image.getWidth(); x++) {
				if ((image.getPixel(x, y) >>> 24) == 0) continue;
				left = Math.min(left, x);
				right = Math.max(right, x);
				top = Math.min(top, y);
				bottom = Math.max(bottom, y);
			}
		}
		if (right < left || bottom < top) return null;
		int width = right - left + 1, height = bottom - top + 1;
		int longest = Math.max(width, height);
		int edge = Math.clamp(longest + 6, MobPortrait.SIZE, MAX_PREVIEW_EDGE);
		double scale = (edge - 6.0) / longest;
		int w = Math.max(1, (int) Math.round(width * scale));
		int h = Math.max(1, (int) Math.round(height * scale));
		int dx = (edge - w) / 2, dy = (edge - h) / 2;
		NativeImage result = new NativeImage(edge, edge, true);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				result.setPixel(dx + x, dy + y, image.getPixel(left + (2 * x + 1) * width / (2 * w),
					top + (2 * y + 1) * height / (2 * h)));
			}
		}
		return result;
	}

	private static Source source(ModelLayerLocation model, String path) {
		return new Source(model, texture(path), false, false);
	}

	private static Identifier texture(String path) {
		return Identifier.withDefaultNamespace("textures/entity/" + path + ".png");
	}
}
