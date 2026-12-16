package dev.vy.betterpv.client.gui.inventories;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;

/**
 * Single draw path for SkyBlock icons.
 * Probes known {@code hypixel_skyblock:} models through {@code ItemModelResolver.appendItemLayers}
 * so remapper mixins can participate, then falls back to official Hypixel PNGs when missing.
 */
public final class SkyBlockIconRenderer {
	private static volatile ModelProbes probes = new ModelProbes();
	private static final ThreadLocal<Boolean> PROBING = ThreadLocal.withInitial(() -> false);
	private static final ThreadLocal<Boolean> LAST_MISSING = new ThreadLocal<>();

	private SkyBlockIconRenderer() {
	}

	public static void invalidateProbeCache() {
		probes = new ModelProbes();
	}

	/** Used by {@link dev.vy.betterpv.mixin.ItemModelResolverIconProbeMixin}. */
	public static boolean isProbing() {
		return Boolean.TRUE.equals(PROBING.get());
	}

	/** Used by {@link dev.vy.betterpv.mixin.ItemModelResolverIconProbeMixin}. */
	public static void recordProbeMissing(boolean missing) {
		if (isProbing()) {
			LAST_MISSING.set(missing);
		}
	}

	public static void draw(GuiGraphicsExtractor g, String skyblockId, int x, int y) {
		draw(g, skyblockId, null, x, y, 16);
	}

	public static void draw(GuiGraphicsExtractor g, String skyblockId, int x, int y, int size) {
		draw(g, skyblockId, null, x, y, size);
	}

	public static void draw(
		GuiGraphicsExtractor g,
		String skyblockId,
		String itemModelOverride,
		int x,
		int y,
		int size
	) {
		if (g == null) return;
		ItemStack stack = skyblockId == null || skyblockId.isBlank()
			? ItemStack.EMPTY
			: SkyBlockItemFactory.iconStack(skyblockId);
		drawIcon(g, stack, skyblockId, itemModelOverride, x, y, size, true);
	}

	public static void draw(GuiGraphicsExtractor g, ItemStack stack, String skyblockId, int x, int y) {
		draw(g, stack, skyblockId, null, x, y, 16);
	}

	public static void draw(
		GuiGraphicsExtractor g,
		ItemStack stack,
		String skyblockId,
		int x,
		int y,
		int size
	) {
		draw(g, stack, skyblockId, null, x, y, size);
	}

	public static void draw(
		GuiGraphicsExtractor g,
		ItemStack stack,
		String skyblockId,
		String itemModelOverride,
		int x,
		int y,
		int size
	) {
		if (g == null) {
			return;
		}
		drawIcon(g, stack, skyblockId, itemModelOverride, x, y, size, false);
	}

	private static void drawIcon(GuiGraphicsExtractor g, ItemStack stack, String skyblockId, String itemModelOverride,
		int x, int y, int size, boolean ownedIcon) {
		String model = resolveModelString(skyblockId, itemModelOverride);
		boolean usePack = model != null && resolvesWithoutMissing(model, skyblockId, stack);
		if (stack == null || stack.isEmpty()) {
			stack = skyblockId == null || skyblockId.isBlank() ? ItemStack.EMPTY : SkyBlockItemFactory.iconStack(skyblockId);
			ownedIcon = true;
		}

		if (!usePack && (stack.isEmpty() || stack.is(Items.PAPER))) {
			Identifier png = officialTexture(skyblockId, model);
			if (png != null) {
				blitOfficial(g, png, model, skyblockId, x, y, size);
				return;
			}
		}

		drawStack(g, prepareStack(stack, skyblockId, usePack ? model : null, ownedIcon), x, y, size);
	}

	/**
	 * Whether a SkyBlock id has a known model or official texture.
	 * Used when picking among alternate collection keys.
	 */
	public static boolean hasKnownIcon(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return false;
		}
		if (SkyBlockItemFactory.itemModel(skyblockId) != null) {
			return true;
		}
		return SkyBlockItemFactory.customIcon(skyblockId) != null;
	}

	static boolean resolvesWithoutMissing(String model, String skyblockId, ItemStack template) {
		if (model == null || model.isBlank()) {
			return false;
		}
		String key = model.trim();
		ModelProbes current = probes;
		if (current.resolved.containsKey(key)) return true;
		if (current.isMissing(key)) return false;
		Identifier modelId = Identifier.tryParse(key);
		if (modelId == null) {
			current.rememberMissing(key);
			return false;
		}

		Minecraft client = Minecraft.getInstance();
		if (client == null || client.getItemModelResolver() == null) {
			return false;
		}

		ItemStack probe = template != null && !template.isEmpty()
			? template.copy()
			: new ItemStack(Items.PAPER);
		applyHypixelModel(probe, modelId, skyblockId);

		PROBING.set(true);
		LAST_MISSING.remove();
		try {
			ItemStackRenderState state = new ItemStackRenderState();
			client.getItemModelResolver().appendItemLayers(
				state,
				probe,
				ItemDisplayContext.GUI,
				null,
				null,
				0
			);
			Boolean missing = LAST_MISSING.get();
			boolean ok = missing != null && !missing;
			if (ok) current.resolved.put(key, modelId);
			else current.rememberMissing(key);
			return ok;
		} catch (Exception ignored) {
			current.rememberMissing(key);
			return false;
		} finally {
			PROBING.set(false);
			LAST_MISSING.remove();
		}
	}

	private static String resolveModelString(String skyblockId, String itemModelOverride) {
		if (itemModelOverride != null && !itemModelOverride.isBlank()) {
			if (skyblockId != null && !skyblockId.isBlank()) {
				SkyBlockItemFactory.customIconModel(skyblockId, itemModelOverride);
			}
			return itemModelOverride.trim();
		}
		return SkyBlockItemFactory.itemModel(skyblockId);
	}

	private static Identifier officialTexture(String skyblockId, String model) {
		if (model != null && !model.isBlank()) {
			Identifier byModel = SkyBlockItemIconCache.getOrRequest(model);
			if (byModel != null) {
				return byModel;
			}
		}
		return SkyBlockItemFactory.customIcon(skyblockId);
	}

	private static void blitOfficial(
		GuiGraphicsExtractor g,
		Identifier png,
		String model,
		String skyblockId,
		int x,
		int y,
		int size
	) {
		int tex = model != null
			? SkyBlockItemIconCache.textureSize(model)
			: SkyBlockItemFactory.customIconSize(skyblockId);
		int draw = Math.max(1, size);
		g.blit(RenderPipelines.GUI_TEXTURED, png, x, y, 0, 0, draw, draw, tex, tex, tex, tex);
	}

	// Only iconStack results are owned and already carry the requested SkyBlock identity.
	static ItemStack prepareStack(ItemStack stack, String skyblockId, String model, boolean ownedIcon) {
		boolean empty = stack.isEmpty();
		ItemStack drawn = empty ? new ItemStack(Items.PAPER) : ownedIcon ? stack : stack.copy();
		Identifier modelId = null;
		if (model != null && !model.isBlank()) {
			String key = model.trim();
			modelId = probes.resolved.get(key);
			if (modelId == null) modelId = Identifier.tryParse(key);
		}
		if (!ownedIcon || empty) {
			SkyBlockItemFactory.applySkyBlockIdentity(drawn, skyblockId);
		}
		if (modelId != null) {
			Identifier fallback = drawn.get(DataComponents.ITEM_MODEL);
			boolean needsDye = SkyBlockItemFactory.usesDyedArmorModel(drawn) && !modelId.equals(fallback);
			drawn.set(DataComponents.ITEM_MODEL, modelId);
			if (needsDye && !respondsToDye(drawn)) drawn.set(DataComponents.ITEM_MODEL, fallback);
		}
		return drawn;
	}

	private static boolean respondsToDye(ItemStack stack) {
		Minecraft client = Minecraft.getInstance();
		if (client == null || client.getItemModelResolver() == null) return false;
		var resolver = client.getItemModelResolver();
		var original = new TrackingItemStackRenderState();
		var alternate = new TrackingItemStackRenderState();
		ItemStack probe = stack.copy();
		probe.set(DataComponents.DYED_COLOR, new DyedItemColor(stack.get(DataComponents.DYED_COLOR).rgb() ^ 0xFFFFFF));
		// Vanilla includes resolved tints in the model identity. Changing only the dye also tests remapped models.
		try {
			resolver.appendItemLayers(original, stack, ItemDisplayContext.GUI, null, null, 0);
			resolver.appendItemLayers(alternate, probe, ItemDisplayContext.GUI, null, null, 0);
			return !original.getModelIdentity().equals(alternate.getModelIdentity());
		} catch (RuntimeException ignored) {
			return false;
		}
	}

	private static void applyHypixelModel(ItemStack stack, Identifier modelId, String skyblockId) {
		stack.set(DataComponents.ITEM_MODEL, modelId);
		SkyBlockItemFactory.applySkyBlockIdentity(stack, skyblockId);
	}

	private static final class ModelProbes {
		private static final int NEGATIVE_LIMIT = 512;
		private final Map<String, Identifier> resolved = new ConcurrentHashMap<>();
		private final LinkedHashSet<String> missing = new LinkedHashSet<>();

		private synchronized boolean isMissing(String key) { return missing.contains(key); }

		private synchronized void rememberMissing(String key) {
			missing.add(key);
			if (missing.size() > NEGATIVE_LIMIT) missing.removeFirst();
		}
	}

	private static void drawStack(GuiGraphicsExtractor g, ItemStack stack, int x, int y, int size) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		int draw = Math.max(1, size);
		if (draw == 16) {
			g.item(stack, x, y);
			return;
		}
		float scale = draw / 16f;
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(scale, scale);
		g.item(stack, 0, 0);
		g.pose().popMatrix();
	}
}
