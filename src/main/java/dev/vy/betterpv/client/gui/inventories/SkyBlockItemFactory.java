package dev.vy.betterpv.client.gui.inventories;

import com.google.gson.JsonObject;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.HypixelApiClient;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.data.PetLoreResolver;
import dev.vy.betterpv.client.data.PetRarity;
import dev.vy.betterpv.client.data.PetSnapshot;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.networth.NbtAttrs;
import dev.vy.betterpv.client.neu.NeuRepoCache;
import dev.vy.betterpv.client.neu.SkyBlockPackCache;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.block.AbstractSkullBlock;

/**
 * Public item-stack / tooltip facade. Stack building and lore enrichment live in package helpers:
 * {@link NeuItemResolver}, {@link HypixelItemResolver}, {@link SkullTextureApplier},
 * {@link LegacyMaterialMap}, {@link ItemTooltipEnricher}, {@link ItemStackCache}.
 */
public final class SkyBlockItemFactory {
	private static final int ICON_WARNING_LIMIT = 512;
	private static final Set<String> FAILED_ICON_IDS = new HashSet<>();
	/** NEU {@code MINING_2_PORTAL} skull Value (HotM / mining menu stand-in). */
	private static final String HOTM_TAB_SKULL_VALUE =
		"ewogICJ0aW1lc3RhbXAiIDogMTYxODk5OTIyNDk2OSwKICAicHJvZmlsZUlkIiA6ICI1NjY3NWIyMjMyZjA0ZWUwODkxNzllOWM5MjA2Y2ZlOCIsCiAgInByb2ZpbGVOYW1lIiA6ICJUaGVJbmRyYSIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS83NDIxM2RjNmRjNGIxNjQxZGVmZDMzM2Y0YTQ3MzJjYzcxNGRkNjc3NzE4ZmExMGYxNDBhNjkzOWMxMmFhMzJiIgogICAgfQogIH0KfQ==";

	/**
	 * Classic Flawless gemstone player-head textures (pre-item-model NEU).
	 * Modern gems are paper; these skull Values still render the familiar 3D cubes.
	 */
	private static final Map<String, String> FLAWLESS_GEM_SKULLS = Map.ofEntries(
		Map.entry("JADE", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NTY1NzA0NywKICAicHJvZmlsZUlkIiA6ICIxYWZhZjc2NWI1ZGY0NjA3YmY3ZjY1ZGYzYWIwODhhOCIsCiAgInByb2ZpbGVOYW1lIiA6ICJMb3lfQmxvb2RBbmdlbCIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9mODlmNzVlMGIwMDM3OGE1ODNkYmJhNzI4ZGNkYzZlOTM0NmYzMWRkNjAxZDQ0OGYzZDYwNjE1Yzc0NjVjYzNlIgogICAgfQogIH0KfQ=="),
		Map.entry("AMBER", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NTE3NjQ5NiwKICAicHJvZmlsZUlkIiA6ICJiNWRkZTVmODJlYjM0OTkzYmMwN2Q0MGFiNWY2ODYyMyIsCiAgInByb2ZpbGVOYW1lIiA6ICJsdXhlbWFuIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzlkY2U2MmY3MGFjMDQ2Yjg4MTExM2M2Y2Y4NjI5ODc3Mjc3NzRlMjY1ODg1NTAxYzlhMjQ1YjE4MGRiMDhjMGQiCiAgICB9CiAgfQp9"),
		Map.entry("AMETHYST", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NTQ2NjY1MiwKICAicHJvZmlsZUlkIiA6ICI2MWVhMDkyM2FhNDQ0OTEwYmNlZjViZmQ2ZDNjMGQ1NyIsCiAgInByb2ZpbGVOYW1lIiA6ICJUaGVEYXJ0aEZhdGhlciIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9kMzYyMzUyMWM4MTExYWQyOWU5ZGNmN2FjYzU2MDg1YTlhYjA3ZGE3MzJkMTUxODk3NmFlZTYxZDBiM2UzYmQ2IgogICAgfQogIH0KfQ=="),
		Map.entry("SAPPHIRE", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NjIzMjc2OSwKICAicHJvZmlsZUlkIiA6ICI5MWZlMTk2ODdjOTA0NjU2YWExZmMwNTk4NmRkM2ZlNyIsCiAgInByb2ZpbGVOYW1lIiA6ICJoaGphYnJpcyIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS85NTdjZmE5Yzc1YmE1ODQ2NDVlZTJhZjZkOTg2N2Q3NjdkZGVhNDY2N2NkZmM3MmRjMTA2MWRkMTk3NWNhN2QwIgogICAgfQogIH0KfQ=="),
		Map.entry("TOPAZ", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NjQxMjI5MSwKICAicHJvZmlsZUlkIiA6ICI1N2IzZGZiNWY4YTY0OWUyOGI1NDRlNGZmYzYzMjU2ZiIsCiAgInByb2ZpbGVOYW1lIiA6ICJYaWthcm8iLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZDEwOTY0ZjNjNDc5YWQ3ZDlhZmFmNjhhNDJjYWI3YzEwN2QyZDg4NGY1NzVjYWUyZjA3MGVjNmY5MzViM2JlIgogICAgfQogIH0KfQ=="),
		Map.entry("JASPER", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4NjAzNDI0NywKICAicHJvZmlsZUlkIiA6ICJiMGQ3MzJmZTAwZjc0MDdlOWU3Zjc0NjMwMWNkOThjYSIsCiAgInByb2ZpbGVOYW1lIiA6ICJPUHBscyIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9mZjk5M2QzYTQzZDQwNTk3YjQ3NDQ4NTk3NjE2MGQwY2Y1MmFjNjRkMTU3MzA3ZDNiMWM5NDFkYjIyNGQwYWM2IgogICAgfQogIH0KfQ=="),
		Map.entry("RUBY", "ewogICJ0aW1lc3RhbXAiIDogMTYxODA4MzU3MzU0NywKICAicHJvZmlsZUlkIiA6ICJmZDQ3Y2I4YjgzNjQ0YmY3YWIyYmUxODZkYjI1ZmMwZCIsCiAgInByb2ZpbGVOYW1lIiA6ICJDVUNGTDEyIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzkyNmEyNDhmYmJjMDZjZjA2ZTJjOTIwZWNhMWNhYzhhMmM5NjE2NGQzMjYwNDk0YmVkMTQyZDU1MzAyNmNjNiIKICAgIH0KICB9Cn0="),
		Map.entry("AQUAMARINE", "ewogICJ0aW1lc3RhbXAiIDogMTcwNzY0MDU2MjAxNiwKICAicHJvZmlsZUlkIiA6ICIyNjRkYzBlYjVlZGI0ZmI3OTgxNWIyZGY1NGY0OTgyNCIsCiAgInByb2ZpbGVOYW1lIiA6ICJNb2phbmdIYXNBU3R1ZGlvIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2QzNzY5OWJkZjhjYjQzZWZmMTQ3ZDljZTE5YjE0ODAyZjliYzg4YTIxZTYzYWQyOGI2Njk1MzBlOGEzYzBiNTciCiAgICB9CiAgfQp9"),
		Map.entry("CITRINE", "ewogICJ0aW1lc3RhbXAiIDogMTcwODQ3NzA2NTU2NywKICAicHJvZmlsZUlkIiA6ICJhYWZmMDUwYTExOTk0NzM1YjEyNDVlNDk0MGFlZjY4NCIsCiAgInByb2ZpbGVOYW1lIiA6ICJMYXN0SW1tb3J0YWwiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZjA2YjRmNjNkM2QzYTM5Yzk4NTY1YWY0ODU4YTUxMzViZTc3NGFkNjcyZWIyMzZiYjY1YWRmYzhjYjM0MjVlOCIKICAgIH0KICB9Cn0="),
		Map.entry("ONYX", "ewogICJ0aW1lc3RhbXAiIDogMTcwNzY0MTg1MDQxOSwKICAicHJvZmlsZUlkIiA6ICI0NmNhODkyZTY4ODA0YThmYjFkYzkwYjg0ZTY5ZjVmZSIsCiAgInByb2ZpbGVOYW1lIiA6ICJPbG8xNjA2IiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzFjYTliMjg0MWY3MWJhNmZjNGQ2ZDJlOTdlODBjMTgwMWYzNmNhMzk1OGU1YTlhODFhNGY4Nzg1ZjY0MzQzNjciCiAgICB9CiAgfQp9"),
		Map.entry("OPAL", "ewogICJ0aW1lc3RhbXAiIDogMTcyMDA0MjA1OTQ4NywKICAicHJvZmlsZUlkIiA6ICI1ZTdmY2RjYTU5YzI0NjkwODAwNjg4OTNkODU1ODM3NCIsCiAgInByb2ZpbGVOYW1lIiA6ICJKYWVsbGFyaSIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS81ZDE1ZWQ3MGU3MjAwNDBhZDczMTFlNjkzNTlkZmRmNWUxMTRlYWRkMmE0YzFmOTcxYTk1MDEzNDFhNDUyNjRiIiwKICAgICAgIm1ldGFkYXRhIiA6IHsKICAgICAgICAibW9kZWwiIDogInNsaW0iCiAgICAgIH0KICAgIH0KICB9Cn0="),
		Map.entry("PERIDOT", "ewogICJ0aW1lc3RhbXAiIDogMTcwNzY0MjI2OTYzMSwKICAicHJvZmlsZUlkIiA6ICIxZDIyYmUxYmQ2YTM0NWQ0OTI0Nzc4YmM4YWFlMjYzMCIsCiAgInByb2ZpbGVOYW1lIiA6ICJNQVJTX0hYIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzE4ODRhOGRjYjcxMjgzNDFjZTA5Y2IzNjE2YzExYzNlNDZmODBkMDgzYTZmMmRiYjRkYmUwYmI5MzIzMThiMDkiCiAgICB9CiAgfQp9")
	);

	private SkyBlockItemFactory() {
	}

	public static void clearCache() {
		ItemStackCache.clear();
		SkyBlockIconRenderer.invalidateProbeCache();
		synchronized (FAILED_ICON_IDS) {
			FAILED_ICON_IDS.clear();
		}
	}

	public static Identifier customIcon(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return null;
		}
		String key = skyblockId.toUpperCase(Locale.ROOT);
		String model = ItemStackCache.getItemModel(key);
		if (model == null) {
			ItemStackCache.rememberItemModel(key, HypixelItemResolver.resolveItemModel(key));
			model = ItemStackCache.getItemModel(key);
		}
		return SkyBlockItemIconCache.getOrRequest(model);
	}

	public static Identifier customIconModel(String skyblockId, String itemModel) {
		if (itemModel == null || itemModel.isBlank()) {
			return customIcon(skyblockId);
		}
		if (skyblockId != null && !skyblockId.isBlank()) {
			ItemStackCache.rememberItemModel(skyblockId.toUpperCase(Locale.ROOT), itemModel);
		}
		return SkyBlockItemIconCache.getOrRequest(itemModel);
	}

	public static int customIconSize(String skyblockId) {
		if (skyblockId == null) {
			return 16;
		}
		String model = ItemStackCache.getItemModel(skyblockId.toUpperCase(Locale.ROOT));
		return SkyBlockItemIconCache.textureSize(model);
	}

	/** Hypixel {@code item_model} string for a SkyBlock id, if known. */
	public static String itemModel(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return null;
		}
		String key = skyblockId.toUpperCase(Locale.ROOT);
		String model = ItemStackCache.getItemModel(key);
		if (model == null) {
			ItemStackCache.rememberItemModel(key, HypixelItemResolver.resolveItemModel(key));
			model = ItemStackCache.getItemModel(key);
		}
		return model;
	}

	/** Blocking warm on a worker thread so the first inventory paint already has textures. */
	public static void warmBlocking(InventorySnapshot snapshot) {
		NeuRepoCache.ensureLoadedBlocking();
		SkyBlockPackCache.ensureReadyBlocking();
		prefetch(snapshot);
		if (snapshot == null) {
			return;
		}
		Set<String> ids = new HashSet<>();
		collectIds(snapshot.inventory(), ids);
		for (InventorySnapshot.Page page : snapshot.enderChest()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.backpacks()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.wardrobe()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.equipmentWardrobe()) collectIds(page, ids);
		for (InventorySnapshot.Loadout loadout : snapshot.loadouts()) collectLoadoutIds(loadout, ids);
		for (InventorySnapshot.Page page : snapshot.sacks()) collectIds(page, ids);
		collectIds(snapshot.fishingBag(), ids);
		collectIds(snapshot.potionBag(), ids);
		collectIds(snapshot.quiver(), ids);
		for (InventorySnapshot.Page page : snapshot.accessoryBag()) collectIds(page, ids);
		collectIds(snapshot.timePocket(), ids);
		collectIds(snapshot.personalVault(), ids);
		collectIds(snapshot.carnivalMasks(), ids);
		collectIds(snapshot.candyBag(), ids);
		for (String id : ids) {
			for (String candidate : NeuItemResolver.candidates(id)) {
				if (NeuRepoCache.get(candidate) == null) {
					NeuRepoCache.getOrFetch(candidate);
				}
			}
			baseStack(id);
			customIcon(id);
		}
	}

	/** Prefetch + warm stacks without delaying the profile UI. */
	public static void warmAsync(InventorySnapshot snapshot) {
		prefetch(snapshot);
		HypixelApiClient.parseExecutor().execute(() -> {
			try {
				warmBlocking(snapshot);
			} catch (Exception ignored) {
			}
		});
	}

	/** Prefetch pet skull / held-item icons in the background. */
	public static void warmPetsAsync(PetSnapshot pets) {
		prefetchPets(pets);
		HypixelApiClient.parseExecutor().execute(() -> {
			try {
				warmPetsBlocking(pets);
			} catch (Exception ignored) {
			}
		});
	}

	public static void prefetchPets(PetSnapshot pets) {
		if (pets == null || pets.isEmpty()) {
			return;
		}
		Set<String> ids = new HashSet<>();
		for (PetSnapshot.Entry pet : pets.pets()) {
			if (pet.neuId() != null && !pet.neuId().isBlank()) {
				ids.add(pet.neuId());
			}
			if (pet.hasHeldItem()) {
				ids.add(pet.heldItem());
			}
		}
		prefetchIds(ids);
	}

	/** Prefetch NEU defs for arbitrary SkyBlock item ids (collections / minions). */
	public static void prefetchIds(Collection<String> ids) {
		if (ids == null || ids.isEmpty()) {
			return;
		}
		SkyBlockItemIconCache.ensurePack();
		Set<String> neuIds = new HashSet<>();
		for (String id : ids) {
			if (id == null || id.isBlank()) {
				continue;
			}
			neuIds.addAll(NeuItemResolver.candidates(id));
		}
		NeuRepoCache.prefetch(neuIds);
	}

	private static void warmPetsBlocking(PetSnapshot pets) {
		if (pets == null || pets.isEmpty()) {
			return;
		}
		for (PetSnapshot.Entry pet : pets.pets()) {
			if (pet.neuId() != null && !pet.neuId().isBlank()) {
				baseStack(pet.neuId());
				customIcon(pet.neuId());
			}
			if (pet.hasHeldItem()) {
				baseStack(pet.heldItem());
				customIcon(pet.heldItem());
			}
		}
	}

	public static void prefetch(InventorySnapshot snapshot) {
		if (snapshot == null) {
			return;
		}
		Set<String> ids = new HashSet<>();
		collectIds(snapshot.inventory(), ids);
		for (InventorySnapshot.Page page : snapshot.enderChest()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.backpacks()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.wardrobe()) collectIds(page, ids);
		for (InventorySnapshot.Page page : snapshot.equipmentWardrobe()) collectIds(page, ids);
		for (InventorySnapshot.Loadout loadout : snapshot.loadouts()) collectLoadoutIds(loadout, ids);
		for (InventorySnapshot.Page page : snapshot.sacks()) collectIds(page, ids);
		collectIds(snapshot.fishingBag(), ids);
		collectIds(snapshot.potionBag(), ids);
		collectIds(snapshot.quiver(), ids);
		for (InventorySnapshot.Page page : snapshot.accessoryBag()) collectIds(page, ids);
		collectIds(snapshot.timePocket(), ids);
		collectIds(snapshot.personalVault(), ids);
		collectIds(snapshot.carnivalMasks(), ids);
		collectIds(snapshot.candyBag(), ids);
		// Inventory pane button skulls (backpack / sacks / bags).
		ids.add("JUMBO_BACKPACK");
		ids.add("POCKET_SACK_IN_A_SACK");
		ids.add("LARGE_POTION_BAG");
		ids.add("LARGE_TALISMAN_BAG");
		ids.addAll(NeuRepoCache.sackItemIds());
		SkyBlockItemIconCache.ensurePack();
		Set<String> neuIds = new HashSet<>();
		for (String id : ids) {
			neuIds.addAll(NeuItemResolver.candidates(id));
		}
		NeuRepoCache.prefetch(neuIds);
	}

	private static void collectIds(InventorySnapshot.Page page, Set<String> ids) {
		if (page == null || page.slots() == null) {
			return;
		}
		for (InventorySnapshot.Slot slot : page.slots()) {
			if (slot != null && !slot.isEmpty() && slot.id() != null) {
				ids.add(slot.id());
			}
		}
	}

	private static void collectLoadoutIds(InventorySnapshot.Loadout loadout, Set<String> ids) {
		if (loadout == null) {
			return;
		}
		for (InventorySnapshot.Slot slot : loadout.equipment()) {
			if (slot != null && !slot.isEmpty() && slot.id() != null) {
				ids.add(slot.id());
			}
		}
		for (InventorySnapshot.Slot slot : loadout.armor()) {
			if (slot != null && !slot.isEmpty() && slot.id() != null) {
				ids.add(slot.id());
			}
		}
		if (loadout.pet() != null && !loadout.pet().isEmpty() && loadout.pet().id() != null) {
			ids.add(loadout.pet().id());
		}
	}

	public static ItemStack iconStack(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return ItemStack.EMPTY;
		}
		String key = skyblockId.toUpperCase(Locale.ROOT);
		if ("RUBY_VEILSHROOM".equals(key)) {
			ItemStack veil = baseStack("VEILSHROOM");
			if (!veil.isEmpty() && !veil.is(Items.PAPER)) {
				ItemStack copy = veil.copy();
				applySkyBlockIdentity(copy, key);
				return copy;
			}
			ItemStack mushroom = new ItemStack(Items.RED_MUSHROOM);
			applySkyBlockIdentity(mushroom, key);
			return mushroom;
		}
		List<String> candidates = NeuItemResolver.candidates(skyblockId);
		NeuRepoCache.prefetch(candidates);
		ItemStack stack = baseStack(skyblockId, candidates).copy();
		applySkyBlockIdentity(stack, key);
		return stack;
	}

	public static ItemStack iconStack(String skyblockId, Integer dyeColor) {
		ItemStack stack = iconStack(skyblockId);
		applyDye(stack, dyeColor);
		return stack;
	}

	/**
	 * Heart of the Mountain tab icon - SkyBlock mining skull (Deep Caverns / HotM menu style head).
	 * Token of the Mountain is not in the items API; this is the closest NEU mining portal skull.
	 */
	public static ItemStack hotmTabIcon() {
		ItemStack sky = iconStack("MINING_2_PORTAL");
		if (sky != null && !sky.isEmpty() && sky.is(Items.PLAYER_HEAD)) {
			return sky;
		}
		ItemStack head = new ItemStack(Items.PLAYER_HEAD);
		SkullTextureApplier.applyValue(head, HOTM_TAB_SKULL_VALUE, null);
		return head;
	}

	public static ItemStack gemstoneHead(String gem) {
		if (gem == null || gem.isBlank()) {
			return ItemStack.EMPTY;
		}
		String key = gem.trim().toUpperCase(Locale.ROOT);
		if (key.endsWith("_CRYSTAL")) {
			key = key.substring(0, key.length() - "_CRYSTAL".length());
		}
		if (key.endsWith("_GEM")) {
			key = key.substring(0, key.length() - "_GEM".length());
		}
		String value = FLAWLESS_GEM_SKULLS.get(key);
		if (value == null) {
			return ItemStack.EMPTY;
		}
		ItemStack head = new ItemStack(Items.PLAYER_HEAD);
		SkullTextureApplier.applyValue(head, value, null);
		return head;
	}

	public static ItemStack texturedHead(String value) {
		if (value == null || value.isBlank()) {
			return ItemStack.EMPTY;
		}
		ItemStack head = new ItemStack(Items.PLAYER_HEAD);
		SkullTextureApplier.applyValue(head, value, null);
		return head;
	}

	public static ItemStack trophySkullStack(String id) {
		if (id == null || id.isBlank()) {
			return ItemStack.EMPTY;
		}
		String value = dev.vy.betterpv.client.data.TrophySkulls.value(id);
		if (value == null || value.isBlank()) {
			return new ItemStack(Items.PLAYER_HEAD);
		}
		return texturedHead(value);
	}

	/**
	 * Stack for the home mannequin / worn preview. Unlike {@link #toStack}, body pieces keep a real
	 * armor material (so CIT packs can retexture them) and skull helmets stay as textured heads.
	 * {@code ExtraAttributes.skin} / {@code dye_item} are preserved for cosmetics.
	 */
	public static ItemStack toEquippedStack(InventorySnapshot.Slot slot) {
		return toEquippedStack(slot, true);
	}

	public static ItemStack toEquippedStack(InventorySnapshot.Slot slot, boolean headSlot) {
		if (slot == null || slot.isEmpty()) {
			return ItemStack.EMPTY;
		}
		CompoundTag attrs = slot.extraAttributes();
		ItemStack stack = equippedBase(slot.id()).copy();
		if (stack.isEmpty()) {
			return ItemStack.EMPTY;
		}
		stack.setCount(1);
		if (stack.is(Items.PLAYER_HEAD) || (headSlot && canPromoteToSkull(stack))) {
			stack = applyEquippedSkullTexture(stack, slot, attrs);
		}
		// Worn player heads use PROFILE through the skull layer. These models are for inventory icons.
		if (!stack.is(Items.PLAYER_HEAD)) {
			applyEquippedItemModel(stack, slot.id(), attrs);
		}
		applyDye(stack, slot.dyeColor());
		applySkyBlockIdentity(stack, slot.id(), attrs);
		if (stack.is(Items.PLAYER_HEAD) && !SkullTextureApplier.isTexturedPlayerHead(stack)) {
			return ItemStack.EMPTY;
		}
		return stack;
	}

	public static ItemStack toStack(InventorySnapshot.Slot slot) {
		if (slot == null || slot.isEmpty()) {
			return ItemStack.EMPTY;
		}
		ItemStack base = baseStack(slot.id());
		ItemStack stack = base.copy();
		// Sack totals (and other huge counts) show as a single icon; quantity goes in the tooltip.
		int displayCount = slot.count() > 64 ? 1 : Math.max(1, Math.min(64, slot.count()));
		stack.setCount(displayCount);

		// Prefer live inventory NBT (custom dyes / skulls) over NEU defaults.
		if (slot.skullValue() != null && !slot.skullValue().isBlank()) {
			if (!stack.is(Items.PLAYER_HEAD)) {
				stack = new ItemStack(Items.PLAYER_HEAD, stack.getCount());
			}
			SkullTextureApplier.applyValue(stack, slot.skullValue(), slot.skullSignature());
		}
		applyDye(stack, slot.dyeColor());

		String name = slot.displayName();
		if (name == null || name.isBlank()) {
			JsonObject neu = NeuItemResolver.neuItem(slot.id());
			if (neu != null && neu.has("displayname") && neu.get("displayname").isJsonPrimitive()) {
				name = neu.get("displayname").getAsString();
				// Pets ship as "[Lvl {LVL}] Name" - strip the level placeholder for UI labels.
				name = name.replaceAll("(?i)\\[Lvl\\s*\\{?LVL\\}?\\]\\s*", "").trim();
			}
		}
		if (name == null || name.isBlank()) {
			JsonObject def = HypixelItemResolver.hypixelDef(slot.id());
			if (def != null && def.has("name") && def.get("name").isJsonPrimitive()) {
				name = def.get("name").getAsString();
				if (name != null && !name.contains("§") && def.has("tier") && def.get("tier").isJsonPrimitive()) {
					name = ItemTextFormat.tierColorPrefix(def.get("tier").getAsString()) + name;
				}
			}
		}
		if (name == null || name.isBlank()) {
			name = ItemTextFormat.prettyId(NeuItemResolver.canonicalId(slot.id()));
		}
		stack.set(DataComponents.CUSTOM_NAME, ItemTooltipEnricher.legacyText(name).copy().withStyle(style -> style.withItalic(false)));

		List<Component> loreLines = new ArrayList<>();
		if (slot.lore() != null && !slot.lore().isEmpty()) {
			for (String raw : slot.lore()) {
				String cleaned = ItemTooltipEnricher.cleanLoreLine(raw);
				loreLines.add(cleaned.isBlank() ? Component.empty() : EnchantTooltip.colorize(ItemTooltipEnricher.legacyText(cleaned)));
			}
		} else {
			// Auction PET_* tags often ship with empty lore - resolve NEU pet text.
			InventorySnapshot.Slot petResolved = resolveAuctionPetIfNeeded(slot);
			if (petResolved != null && petResolved.lore() != null && !petResolved.lore().isEmpty()) {
				if (petResolved.displayName() != null && !petResolved.displayName().isBlank()) {
					name = petResolved.displayName();
					stack.set(DataComponents.CUSTOM_NAME, ItemTooltipEnricher.legacyText(name).copy().withStyle(style -> style.withItalic(false)));
				}
				for (String raw : petResolved.lore()) {
					String cleaned = ItemTooltipEnricher.cleanLoreLine(raw);
					loreLines.add(cleaned.isBlank() ? Component.empty() : EnchantTooltip.colorize(ItemTooltipEnricher.legacyText(cleaned)));
				}
			} else {
				JsonObject neu = NeuItemResolver.neuItem(slot.id());
				if (neu != null && neu.has("lore") && neu.get("lore").isJsonArray()) {
					for (var el : neu.getAsJsonArray("lore")) {
						if (el.isJsonPrimitive()) {
							String line = el.getAsString();
							loreLines.add(line == null || line.isBlank()
								? Component.empty()
								: EnchantTooltip.colorize(ItemTooltipEnricher.legacyText(line)));
						}
					}
				}
			}
		}
		ItemTooltipEnricher.restorePetProgressBar(loreLines, slot);
		ItemTooltipEnricher.applyRecombobulatorMarkers(loreLines, slot);
		if (!loreLines.isEmpty()) {
			stack.set(DataComponents.LORE, new ItemLore(loreLines));
		}
		applySkyBlockIdentity(stack, slot.id(), slot.extraAttributes());
		return stack;
	}

	private static void applyDye(ItemStack stack, Integer color) {
		if (color == null) return;
		if (!LegacyMaterialMap.isLeather(stack.getItem())) {
			Equippable equipment = stack.get(DataComponents.EQUIPPABLE);
			Identifier model = dyeableArmorModel(stack);
			if (model == null || equipment == null) return;
			// The icon model and worn equipment asset have independent tint layers.
			stack.set(DataComponents.ITEM_MODEL, model);
			stack.set(DataComponents.EQUIPPABLE, new Equippable(equipment.slot(), equipment.equipSound(),
				Optional.of(EquipmentAssets.LEATHER), equipment.cameraOverlay(), equipment.allowedEntities(),
				equipment.dispensable(), equipment.swappable(), equipment.damageOnHurt(), equipment.equipOnInteract(),
				equipment.canBeSheared(), equipment.shearingSound()));
		}
		stack.set(DataComponents.DYED_COLOR, new DyedItemColor(color & 0xFFFFFF));
	}

	static boolean usesDyedArmorModel(ItemStack stack) {
		if (!stack.has(DataComponents.DYED_COLOR)) return false;
		Identifier model = dyeableArmorModel(stack);
		return model != null && model.equals(stack.get(DataComponents.ITEM_MODEL));
	}

	private static Identifier dyeableArmorModel(ItemStack stack) {
		Equippable equipment = stack.get(DataComponents.EQUIPPABLE);
		if (equipment == null || LegacyMaterialMap.isLeather(stack.getItem()) || !isWearableArmor(stack.getItem())) return null;
		return switch (equipment.slot()) {
			case HEAD -> BuiltInRegistries.ITEM.getKey(Items.LEATHER_HELMET);
			case CHEST -> BuiltInRegistries.ITEM.getKey(Items.LEATHER_CHESTPLATE);
			case LEGS -> BuiltInRegistries.ITEM.getKey(Items.LEATHER_LEGGINGS);
			case FEET -> BuiltInRegistries.ITEM.getKey(Items.LEATHER_BOOTS);
			default -> null;
		};
	}

	/**
	 * Cofl / AH {@code PET_JELLYFISH} → resolved NEU pet slot with PetLoreResolver lore.
	 */
	public static InventorySnapshot.Slot auctionPetSlot(String tag, String displayName, String tier) {
		if (tag == null || tag.isBlank()) {
			return null;
		}
		String key = tag.toUpperCase(Locale.ROOT);
		if (!key.startsWith("PET_") || key.startsWith("PET_ITEM_")) {
			return null;
		}
		String type = key.substring(4);
		if (type.isBlank()) {
			return null;
		}
		String rarity = normalizeTier(tier);
		if (rarity.isBlank()) {
			rarity = normalizeTier(resolveTier(key));
		}
		if (rarity.isBlank()) {
			rarity = "LEGENDARY";
		}
		int tierIndex = PetRarity.index(rarity);
		String neuId = PetRarity.itemId(type, tierIndex);
		int level = parsePetLevel(displayName);
		String pretty = type.replace('_', ' ');
		PetSnapshot.Entry pet = new PetSnapshot.Entry(
			type,
			pretty,
			rarity,
			tierIndex,
			neuId,
			level,
			Math.max(100, level),
			0,
			0,
			0,
			0,
			0f,
			false,
			"",
			0,
			"",
			"",
			0
		);
		var tooltip = PetLoreResolver.tooltip(pet, NeuRepoCache.petData());
		return new InventorySnapshot.Slot(tooltip.itemId(), 1, tooltip.lore(), tooltip.name(), null, null, null);
	}

	private static InventorySnapshot.Slot resolveAuctionPetIfNeeded(InventorySnapshot.Slot slot) {
		if (slot == null || slot.id() == null) {
			return null;
		}
		String key = slot.id().toUpperCase(Locale.ROOT);
		if (!key.startsWith("PET_") || key.startsWith("PET_ITEM_")) {
			return null;
		}
		return auctionPetSlot(key, slot.displayName(), "");
	}

	private static int parsePetLevel(String displayName) {
		if (displayName == null || displayName.isBlank()) {
			return 1;
		}
		Matcher m = Pattern.compile("(?i)\\[Lvl\\s*(\\d+)\\]").matcher(displayName);
		if (m.find()) {
			try {
				return Math.max(1, Integer.parseInt(m.group(1)));
			} catch (NumberFormatException ignored) {
			}
		}
		return 1;
	}

	public static List<Component> tooltipLines(InventorySnapshot.Slot slot, ItemStack rendered) {
		return ItemTooltipEnricher.tooltipLines(slot, rendered, true);
	}

	public static List<Component> tooltipLines(
		InventorySnapshot.Slot slot,
		ItemStack rendered,
		boolean includeEstimatedValue
	) {
		return ItemTooltipEnricher.tooltipLines(slot, rendered, includeEstimatedValue);
	}

	/**
	 * Stamp SkyBlock id onto {@code custom_data} so CIT packs (FurfSky) can match.
	 */
	public static void applySkyBlockIdentity(ItemStack stack, String skyblockId) {
		applySkyBlockIdentity(stack, skyblockId, null);
	}

	/**
	 * Stamp SkyBlock id plus live cosmetics ({@code skin}, {@code dye_item}) for worn preview / CIT.
	 */
	public static void applySkyBlockIdentity(ItemStack stack, String skyblockId, CompoundTag liveAttrs) {
		if (stack == null || stack.isEmpty() || skyblockId == null || skyblockId.isBlank()) {
			return;
		}
		String id = skyblockId.toUpperCase(Locale.ROOT);
		String skin = liveAttrs == null ? null : NbtAttrs.string(liveAttrs, "skin");
		String dyeItem = liveAttrs == null ? null : NbtAttrs.string(liveAttrs, "dye_item");
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
			tag.putString("id", id);
			CompoundTag extra = liveAttrs == null ? tag.getCompoundOrEmpty("ExtraAttributes") : new CompoundTag();
			extra.putString("id", id);
			if (skin != null && !skin.isBlank()) {
				extra.putString("skin", skin);
			}
			if (dyeItem != null && !dyeItem.isBlank()) {
				extra.putString("dye_item", dyeItem);
			}
			tag.put("ExtraAttributes", extra);
		});
	}

	/**
	 * Icon builders often resolve skinned body armor to {@code PLAYER_HEAD}. For worn preview, promote
	 * chest/legs/boots to a real armor item; leave skull helmets as heads (converting them to diamond
	 * helmets is what produced the wrong fin/glow on the mannequin).
	 */
	private static ItemStack equippedBase(String skyblockId) {
		ItemStack base = baseStack(skyblockId);
		if (!base.is(Items.PLAYER_HEAD)) {
			return base;
		}
		Item armor = resolveWearableArmorItem(skyblockId);
		return armor != null ? new ItemStack(armor) : base;
	}

	private static Item resolveWearableArmorItem(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return null;
		}
		JsonObject def = HypixelItemResolver.hypixelDef(skyblockId);
		if (def != null && def.has("material") && def.get("material").isJsonPrimitive()) {
			String material = def.get("material").getAsString();
			int durability = 0;
			if (def.has("durability") && def.get("durability").isJsonPrimitive()) {
				try {
					durability = def.get("durability").getAsInt();
				} catch (RuntimeException ignored) {
				}
			}
			Item fromMaterial = LegacyMaterialMap.resolveMaterial(material, skyblockId, durability);
			if (isWearableArmor(fromMaterial)) {
				return fromMaterial;
			}
			// Explicit skull material → keep PLAYER_HEAD (Spirit Mask, skyblock head helmets, etc.).
			if (material != null) {
				String mat = material.toUpperCase(Locale.ROOT);
				if (mat.contains("SKULL") || mat.equals("PLAYER_HEAD")) {
					return null;
				}
			}
		}
		// Only promote body pieces from a skull icon → armor. Never guess helmets (they stay heads).
		String model = itemModel(skyblockId);
		String upper = skyblockId.toUpperCase(Locale.ROOT);
		boolean bodyPiece = upper.contains("CHESTPLATE") || upper.contains("TUNIC")
			|| upper.contains("LEGGINGS") || upper.contains("PANTS")
			|| upper.contains("BOOTS");
		if (model != null && !model.isBlank() && bodyPiece) {
			Item guessed = LegacyMaterialMap.guessFromId(skyblockId);
			return isWearableBodyArmor(guessed) ? guessed : null;
		}
		return null;
	}

	private static boolean isWearableArmor(Item item) {
		return isWearableBodyArmor(item) || isWearableHelmet(item);
	}

	private static boolean isWearableHelmet(Item item) {
		if (item == null || item == Items.PLAYER_HEAD || item == Items.PAPER) {
			return false;
		}
		return BuiltInRegistries.ITEM.getKey(item).getPath().endsWith("_helmet");
	}

	private static boolean isWearableBodyArmor(Item item) {
		if (item == null || item == Items.PLAYER_HEAD || item == Items.PAPER) {
			return false;
		}
		String path = BuiltInRegistries.ITEM.getKey(item).getPath();
		return path.endsWith("_chestplate")
			|| path.endsWith("_leggings")
			|| path.endsWith("_boots");
	}

	private static boolean canPromoteToSkull(ItemStack stack) {
		return !isWearableArmor(stack.getItem()) && !stack.has(DataComponents.EQUIPPABLE)
			&& !(stack.getItem() instanceof BlockItem item && item.getBlock() instanceof AbstractSkullBlock);
	}

	private static ItemStack applyEquippedSkullTexture(
		ItemStack stack,
		InventorySnapshot.Slot slot,
		CompoundTag attrs
	) {
		String value = slot.skullValue();
		String signature = slot.skullSignature();
		if ((value == null || value.isBlank()) && attrs != null) {
			String skinId = NbtAttrs.string(attrs, "skin");
			if (skinId != null && !skinId.isBlank()) {
				JsonObject skinDef = HypixelItemResolver.hypixelDef(skinId);
				value = HypixelItemResolver.extractHypixelSkinValue(skinDef);
				signature = HypixelItemResolver.extractHypixelSkinSignature(skinDef);
				if (HypixelItemResolver.isBrokenHypixelPlaceholderSkin(value)) {
					value = null;
					signature = null;
				}
			}
		}
		if (value == null || value.isBlank()) {
			return stack;
		}
		if (stack.is(Items.PLAYER_HEAD)) {
			SkullTextureApplier.applyValue(stack, value, signature);
			return stack;
		}
		ItemStack skull = stack.transmuteCopy(Items.PLAYER_HEAD);
		skull.set(DataComponents.ITEM_MODEL, BuiltInRegistries.ITEM.getKey(Items.PLAYER_HEAD));
		SkullTextureApplier.applyValue(skull, value, signature);
		return SkullTextureApplier.isTexturedPlayerHead(skull) ? skull : stack;
	}

	private static void applyEquippedItemModel(ItemStack stack, String skyblockId, CompoundTag attrs) {
		String model = null;
		String skinId = attrs == null ? null : NbtAttrs.string(attrs, "skin");
		if (skinId != null && !skinId.isBlank()) {
			model = itemModel(skinId);
		}
		if (model == null || model.isBlank()) {
			model = itemModel(skyblockId);
		}
		if (model == null || model.isBlank()) {
			return;
		}
		Identifier modelId = Identifier.tryParse(model.trim());
		if (modelId != null) {
			stack.set(DataComponents.ITEM_MODEL, modelId);
		}
	}

	private static ItemStack baseStack(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return new ItemStack(Items.PAPER);
		}
		return baseStack(skyblockId, NeuItemResolver.candidates(skyblockId));
	}

	private static ItemStack baseStack(String skyblockId, List<String> candidates) {
		try {
			return resolveBaseStack(skyblockId, candidates);
		} catch (RuntimeException exception) {
			if (firstIconWarning(skyblockId)) {
				BetterPV.LOGGER.warn("[BetterPV] Icon fallback for {}: {}", skyblockId, exception.toString());
			}
			return new ItemStack(Items.PAPER);
		}
	}

	private static boolean firstIconWarning(String id) {
		synchronized (FAILED_ICON_IDS) {
			return FAILED_ICON_IDS.size() < ICON_WARNING_LIMIT && FAILED_ICON_IDS.add(id);
		}
	}

	private static ItemStack resolveBaseStack(String skyblockId, List<String> candidates) {
		String key = skyblockId.toUpperCase(Locale.ROOT);
		for (String candidate : candidates) {
			ItemStack cached = ItemStackCache.getBase(candidate);
			if (cached != null) {
				ItemStackCache.copyItemModel(candidate, key);
				return cached;
			}
			ItemStack built = NeuItemResolver.buildFromNeu(candidate);
			if (built != null) {
				// Callers copy the template before applying live components. Aliases can share it.
				ItemStack template = built.copy();
				ItemStackCache.putBase(candidate, template);
				if (!key.equals(candidate)) {
					ItemStackCache.putBase(key, template);
				}
				ItemStackCache.copyItemModel(candidate, key);
				return built;
			}
		}
		// Don't cache Hypixel fallbacks - NEU may still be downloading.
		return HypixelItemResolver.buildFromHypixel(key);
	}

	public static int tierArgb(String tier) {
		String key = normalizeTier(tier);
		if (key.isBlank()) {
			return PvDraw.COLOR_TEXT;
		}
		return switch (key) {
			case "COMMON" -> 0xFFFFFFFF;
			case "UNCOMMON" -> 0xFF55FF55;
			case "RARE" -> 0xFF5555FF;
			case "EPIC" -> 0xFFAA00AA;
			case "LEGENDARY" -> 0xFFFFAA00;
			case "MYTHIC" -> 0xFFFF55FF;
			case "DIVINE" -> 0xFF55FFFF;
			case "SPECIAL", "VERY_SPECIAL" -> 0xFFFF5555;
			case "ULTIMATE" -> 0xFFAA0000;
			default -> PvDraw.COLOR_TEXT;
		};
	}

	public static int tierArgbFromFormattedName(String formattedName) {
		return tierArgb(ItemTextFormat.tierFromFormattingPrefix(formattedName));
	}

	public static String neuTier(String skyblockId) {
		JsonObject neu = NeuItemResolver.neuItem(skyblockId);
		if (neu == null) {
			return "";
		}
		if (neu.has("tier") && neu.get("tier").isJsonPrimitive()) {
			String tier = normalizeTier(neu.get("tier").getAsString());
			if (!tier.isBlank()) {
				return tier;
			}
		}
		return NeuItemResolver.tierFromNeuItem(neu);
	}

	/**
	 * Resolve rarity from Hypixel items definitions, then NEU.
	 * Cofl pet tags ({@code PET_JELLYFISH}) omit rarity - do not guess from {@code TYPE;n} NEU files.
	 */
	public static String resolveTier(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return "";
		}
		String key = skyblockId.toUpperCase(Locale.ROOT);
		boolean petAuctionTag = key.startsWith("PET_") && !key.startsWith("PET_ITEM_");
		String hypixelTier = HypixelItemResolver.hypixelTier(skyblockId);
		if (!hypixelTier.isBlank()) {
			return hypixelTier;
		}
		if (!petAuctionTag) {
			String neu = neuTier(skyblockId);
			if (!neu.isBlank()) {
				return neu;
			}
		}
		return "";
	}

	public static String normalizeTier(String tier) {
		if (tier == null || tier.isBlank()) {
			return "";
		}
		String t = ItemTextFormat.stripFormatting(tier).trim().toUpperCase(Locale.ROOT).replace(' ', '_');
		if (t.startsWith("VERY_SPECIAL")) {
			return "VERY_SPECIAL";
		}
		return switch (t) {
			case "COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC", "DIVINE", "SPECIAL", "ULTIMATE" -> t;
			default -> {
				Matcher m = NeuItemResolver.RARITY_WORD.matcher(t);
				yield m.find() ? m.group(1).toUpperCase(Locale.ROOT).replace(' ', '_') : "";
			}
		};
	}

	public static String plainDisplayName(String skyblockId) {
		if (skyblockId == null || skyblockId.isBlank()) {
			return "";
		}
		JsonObject neu = NeuItemResolver.neuItem(skyblockId);
		if (neu != null && neu.has("displayname") && neu.get("displayname").isJsonPrimitive()) {
			String name = neu.get("displayname").getAsString();
			if (name != null && !name.isBlank()) {
				name = name.replaceAll("(?i)\\[Lvl\\s*\\{?LVL\\}?\\]\\s*", "").trim();
				return ItemTextFormat.stripFormatting(name);
			}
		}
		String hypixelName = HypixelItemResolver.hypixelDisplayName(skyblockId);
		if (hypixelName != null && !hypixelName.isBlank()) {
			return ItemTextFormat.stripFormatting(hypixelName);
		}
		return ItemTextFormat.prettyId(NeuItemResolver.canonicalId(skyblockId));
	}

	/** True when a player head has a non-blank textures property (not a Steve placeholder). */
	public static boolean isTexturedPlayerHead(ItemStack stack) {
		return SkullTextureApplier.isTexturedPlayerHead(stack);
	}

	public static Component legacyLine(String text) {
		return ItemTooltipEnricher.legacyLine(text);
	}
}
