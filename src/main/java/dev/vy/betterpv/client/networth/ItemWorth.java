package dev.vy.betterpv.client.networth;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory;
import dev.vy.betterpv.client.price.HypixelItemsCache;
import dev.vy.betterpv.client.price.ItemPricer;
import dev.vy.betterpv.client.price.NetworthPrices;
import dev.vy.betterpv.client.price.EconomicClassifier;
import dev.vy.betterpv.client.price.EnchantmentEconomics;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.Tag;

public final class ItemWorth {
	private static final Map<String, UpgradeEnchant> ENCHANT_UPGRADES = Map.of(
		"SCAVENGER", new UpgradeEnchant("GOLDEN_BOUNTY", 6),
		"PESTERMINATOR", new UpgradeEnchant("PESTHUNTING_GUIDE", 6),
		"LUCK_OF_THE_SEA", new UpgradeEnchant("GOLD_BOTTLE_CAP", 7),
		"PISCARY", new UpgradeEnchant("TROUBLED_BUBBLE", 7),
		"FRAIL", new UpgradeEnchant("SEVERED_PINCER", 7),
		"SPIKED_HOOK", new UpgradeEnchant("OCTOPUS_TENDRIL", 7),
		"CHARM", new UpgradeEnchant("CHAIN_END_TIMES", 6),
		"VENOMOUS", new UpgradeEnchant("FATEFUL_STINGER", 7)
	);

	private static double componentPrice(String id) {
		var price = NetworthPrices.component(id);
		return price == null ? 0 : price.value();
	}

	private ItemWorth() {
	}

	public static double value(InventoryDecoder.Stack stack) {
		return value(stack, true);
	}

	public static double value(InventoryDecoder.Stack stack, boolean includeCosmetics) {
		return breakdown(stack, includeCosmetics).total();
	}

	/**
	 * Labeled coin breakdown for one item (base + priced modifiers).
	 * Uses the same math as {@link #value}; amounts of 0 are omitted.
	 */
	public static Breakdown breakdown(InventoryDecoder.Stack stack) {
		return breakdown(stack, true);
	}

	public static Breakdown breakdown(InventoryDecoder.Stack stack, boolean includeCosmetics) {
		if (stack == null || stack.id() == null) {
			return Breakdown.empty();
		}
		if (!includeCosmetics && isCosmeticItem(stack)) {
			return Breakdown.empty();
		}

		List<Part> parts = new ArrayList<>();
		CompoundTag ea = stack.extraAttributes();
		var economicClass = EconomicClassifier.classify(stack.id(), ea, stack.lore());
		if (ea == null || ea.isEmpty()) {
			var reference = economicClass.knownZero() ? new NetworthPrices.Reference(0, economicClass.evidence(), false) : NetworthPrices.material(stack.id());
			double material = reference == null ? 0 : reference.value() * Math.max(0L, stack.count());
			if (material > 0) {
				parts.add(Part.item(baseItemLabel(stack), material, itemNameColor(stack)));
			} else if (reference == null) {
				parts.add(Part.note(Section.BASE, "Price unavailable"));
			}
			if (reference != null && reference.estimated()) parts.add(Part.note(Section.BASE, "Estimated price: " + reference.basis()));
			return new Breakdown(Math.max(0, material), List.copyOf(parts));
		}

		JsonObject skyblockItem = HypixelItemsCache.get(stack.id());
		String itemId = resolveItemId(stack, skyblockItem, includeCosmetics);
		boolean book = "ENCHANTED_BOOK".equals(stack.id());
		Double cleanBase = book ? null : NetworthPrices.knownZeroBase(itemId);
		if (!book && economicClass.knownZero()) cleanBase = 0D;
		if (!book && cleanBase == null) cleanBase = ItemPricer.basePrice(itemId);
		NetworthPrices.Reference baseReference = null;
		Double wholeFallback = null;
		if (!book && cleanBase == null) {
			boolean cosmeticModifiers = NbtAttrs.has(ea, "skin") || NbtAttrs.has(ea, "dye_item")
				|| NbtAttrs.has(ea, "is_shiny") || NbtAttrs.has(ea, "runes") || NbtAttrs.has(ea, "color");
			boolean wholeComparableAllowed = includeCosmetics || !cosmeticModifiers;
			Double whole = null;
			if (wholeComparableAllowed && !ItemPricer.isBazaarProduct(itemId)) {
				try {
					whole = ItemPricer.comparableVariant(itemId, NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, ea).getAsJsonObject());
				} catch (RuntimeException ignored) { }
			}
			if (whole != null) {
				double wholeValue = whole * stack.count();
				parts.add(Part.item(baseItemLabel(stack), wholeValue, itemNameColor(stack)));
				parts.add(Part.note(Section.BASE, "Matched whole-item variant"));
				return new Breakdown(wholeValue, parts);
			}
			baseReference = NetworthPrices.base(itemId);
			cleanBase = baseReference == null ? null : baseReference.value();
			if (cleanBase == null && wholeComparableAllowed) {
				var reference = NetworthPrices.whole(itemId);
				wholeFallback = reference == null ? null : reference.value();
			}
		}
		double base = cleanBase == null ? 0 : cleanBase * stack.count();
		double total = base;
		if (base > 0) {
			parts.add(Part.item(baseItemLabel(stack), base, itemNameColor(stack)));
		}
		if (baseReference != null && baseReference.estimated()) parts.add(Part.note(Section.BASE, "Estimated price: " + baseReference.basis()));
		if (baseReference != null && !baseReference.complete()) parts.add(Part.note(Section.BASE, "Price unavailable for some acquisition/conversion inputs"));

		total += addPotatoParts(parts, ea);
		double recombVal = recomb(stack, skyblockItem, ea);
		if (recombVal > 0) {
			parts.add(Part.upgrade("Recombobulator", "", recombVal));
			total += recombVal;
		}

		total += addCounted(parts, ea, "art_of_war_count", "Art of War", "THE_ART_OF_WAR",
			NetworthData.worth("artOfWar", 0.6));
		total += addCounted(parts, ea, "artOfPeaceApplied", "Art of Peace", "THE_ART_OF_PEACE",
			NetworthData.worth("artOfPeace", 0.8));
		total += addStarParts(parts, skyblockItem, ea);

		double reforgeVal = reforge(stack, skyblockItem, ea);
		if (reforgeVal > 0) {
			String modifier = NbtAttrs.string(ea, "modifier");
			String stone = NetworthData.reforgeItem(modifier);
			String stoneName = stone == null || stone.isBlank()
				? InventoryDecoder.prettyWords(modifier)
				: SkyBlockItemFactory.plainDisplayName(stone);
			parts.add(Part.upgrade("Reforge", stoneName, reforgeVal));
			total += reforgeVal;
		}

		total += addFlag(parts, ea, "ethermerge", "Etherwarp", "ETHERWARP_CONDUIT",
			NetworthData.worth("etherwarp", 1));
		total += addCounted(parts, ea, "tuned_transmission", "Transmission Tuner", "TRANSMISSION_TUNER",
			NetworthData.worth("tunedTransmission", 0.7));
		total += addCounted(parts, ea, "wood_singularity_count", "Wood Singularity", "WOOD_SINGULARITY",
			NetworthData.worth("woodSingularity", 0.5));
		total += addCounted(parts, ea, "divan_powder_coating", "Divan Powder Coating", "DIVAN_POWDER_COATING",
			NetworthData.worth("divanPowderCoating", 0.8));
		total += addCounted(parts, ea, "farming_for_dummies_count", "Farming for Dummies", "FARMING_FOR_DUMMIES",
			NetworthData.worth("farmingForDummies", 0.5));
		total += addCounted(parts, ea, "jalapeno_count", "Jalapeno Book", "JALAPENO_BOOK",
			NetworthData.worth("jalapenoBook", 0.8));
		total += addCounted(parts, ea, "mana_disintegrator", "Mana Disintegrator", "MANA_DISINTEGRATOR",
			NetworthData.worth("manaDisintegrator", 0.8));
		total += addCounted(parts, ea, "polarvoid", "Polarvoid Book", "POLARVOID_BOOK",
			NetworthData.worth("polarvoidBook", 1));

		double enrichVal = enrichment(ea);
		if (enrichVal > 0) {
			String enrich = NbtAttrs.string(ea, "talisman_enrichment");
			parts.add(Part.other("Enrichment", InventoryDecoder.prettyWords(enrich), enrichVal));
			total += enrichVal;
		}

		total += addGemParts(parts, stack, ea);
		total += addScrollParts(parts, ea);
		total += addDrillParts(parts, ea);
		total += addRodParts(parts, ea);
		total += addEnchantParts(parts, stack, ea);
		total += addBookParts(parts, stack, ea);
		for (var attribute : NbtAttrs.intMap(ea, "attributes").entrySet()) {
			if ("ATTRIBUTE_SHARD".equals(stack.id())) continue; // The shard itself is the base, not an applied upgrade.
			var reference = NetworthPrices.attribute(attribute.getKey(), attribute.getValue());
			double value = reference == null ? 0 : reference.value();
			if (value > 0) {
				parts.add(Part.other("Attribute", InventoryDecoder.prettyWords(attribute.getKey()), value));
				total += value;
			} else parts.add(Part.note(Section.OTHER, "Component unavailable: " + InventoryDecoder.prettyWords(attribute.getKey())));
		}

		if (includeCosmetics) {
			double dyeVal = dye(ea);
			if (dyeVal > 0) {
				String dyeId = NbtAttrs.string(ea, "dye_item");
				parts.add(Part.other("Dye", SkyBlockItemFactory.plainDisplayName(dyeId), dyeVal));
				total += dyeVal;
			}
			double runeVal = runeOnItem(stack, ea);
			if (runeVal > 0) {
				CompoundTag runes = NbtAttrs.compound(ea, "runes");
				String type = runes == null || runes.isEmpty() ? "Rune" : runes.keySet().iterator().next();
				int tier = runes == null ? 1 : NbtAttrs.intValue(runes, type, 1);
				parts.add(Part.other("Rune", InventoryDecoder.prettyWords(type) + " " + tier, runeVal));
				total += runeVal;
			}
			double skinVal = itemId.contains("_SKINNED_") ? 0 : soulboundSkin(stack, ea);
			if (skinVal > 0) {
				String skin = NbtAttrs.string(ea, "skin");
				parts.add(Part.other("Skin", SkyBlockItemFactory.plainDisplayName(skin), skinVal));
				total += skinVal;
			}
			if (NbtAttrs.has(ea, "is_shiny")) parts.add(Part.note(Section.OTHER, "Component unavailable: shiny premium"));
		}

		if (!book && cleanBase == null) {
			double wholeValue = wholeFallback == null ? 0 : wholeFallback * stack.count();
			if (wholeValue > 0 && wholeValue >= total) {
				return new Breakdown(wholeValue, List.of(Part.item(baseItemLabel(stack), wholeValue, itemNameColor(stack)),
					Part.note(Section.BASE, "Whole-item market estimate includes comparable upgrades")));
			}
			parts.add(Part.note(Section.BASE, "Price unavailable for clean base"));
		}
		return new Breakdown(Math.max(0, total), List.copyOf(parts));
	}

	public record Breakdown(double total, List<Part> parts) {
		public Breakdown {
			parts = parts == null ? List.of() : List.copyOf(parts);
		}

		public static Breakdown empty() {
			return new Breakdown(0, List.of());
		}

		public boolean complete() {
			return !missingBase() && !missingComponents();
		}
		public boolean missingBase() { return parts.stream().anyMatch(part -> part.section() == Section.BASE && part.label().startsWith("Price unavailable")); }
		public boolean missingComponents() { return parts.stream().anyMatch(part -> part.label().startsWith("Component unavailable")); }
		public Coverage coverage() {
			if (missingBase() || missingComponents()) return total > 0 ? Coverage.PARTIAL : Coverage.UNAVAILABLE;
			if (total == 0) return Coverage.KNOWN_ZERO;
			return parts.stream().anyMatch(part -> part.label().startsWith("Estimated price") || part.label().startsWith("Whole-item market estimate"))
				? Coverage.ESTIMATED : Coverage.VALUED;
		}
	}
	public enum Coverage { VALUED, ESTIMATED, KNOWN_ZERO, PARTIAL, UNAVAILABLE }

	public enum Section {
		BASE("Base item"),
		UPGRADES("Upgrades"),
		GEMSTONES("Gemstones"),
		ENCHANTMENTS("Enchantments"),
		CONTENTS("Contents"),
		OTHER("Other");

		private final String title;

		Section(String title) {
			this.title = title;
		}

		public String title() {
			return this.title;
		}
	}

	public enum Role {
		/** Catalog base item name. */
		ITEM,
		/** Summary upgrade line (HPB's 10/10, Stars 5/5). */
		UPGRADE,
		/** Nested contributor under a section. */
		DETAIL,
		/** Collapsed remainder note. */
		NOTE
	}

	/** One priced row in an item breakdown. */
	public record Part(Section section, Role role, String label, String detail, double amount, int accentColor) {
		public Part {
			section = section == null ? Section.OTHER : section;
			role = role == null ? Role.DETAIL : role;
			label = label == null ? "" : label;
			detail = detail == null ? "" : detail;
		}

		public static Part item(String name, double amount, int rarityColor) {
			return new Part(Section.BASE, Role.ITEM, name, "", amount, rarityColor);
		}

		public static Part upgrade(String label, String detail, double amount) {
			return new Part(Section.UPGRADES, Role.UPGRADE, label, detail, amount, 0);
		}

		public static Part detail(Section section, String label, double amount) {
			return new Part(section, Role.DETAIL, label, "", amount, 0);
		}

		public static Part other(String label, String detail, double amount) {
			return new Part(Section.OTHER, Role.DETAIL, label, detail == null ? "" : detail, amount, 0);
		}

		public static Part note(Section section, String text) {
			return new Part(section, Role.NOTE, text == null ? "" : text, "", 0, 0);
		}
	}

	private static String displayName(InventoryDecoder.Stack stack) {
		if (stack.displayName() != null && !stack.displayName().isBlank()) {
			return stripCodes(stack.displayName());
		}
		return SkyBlockItemFactory.plainDisplayName(stack.id());
	}

	/** Catalog name without reforge prefix (e.g. Dark Claymore, not Withered Dark Claymore). */
	private static String baseItemLabel(InventoryDecoder.Stack stack) {
		String plain = SkyBlockItemFactory.plainDisplayName(stack.id());
		if (plain != null && !plain.isBlank()) {
			return plain;
		}
		return displayName(stack);
	}

	private static String stripCodes(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.replaceAll("§.", "").trim();
	}

	private static int itemNameColor(InventoryDecoder.Stack stack) {
		String last = stack.lore().isEmpty() ? "" : stack.lore().get(stack.lore().size() - 1);
		String upper = last.toUpperCase(Locale.ROOT);
		for (String tier : List.of(
			"MYTHIC", "LEGENDARY", "EPIC", "RARE", "UNCOMMON", "COMMON",
			"DIVINE", "SPECIAL", "VERY SPECIAL", "SUPREME", "ULTIMATE"
		)) {
			if (upper.contains(tier)) {
				return SkyBlockItemFactory.tierArgb(tier.replace(' ', '_'));
			}
		}
		return SkyBlockItemFactory.tierArgb(SkyBlockItemFactory.resolveTier(stack.id()));
	}

	private static double addPotatoParts(List<Part> parts, CompoundTag ea) {
		int count = NbtAttrs.intValue(ea, "hot_potato_count", 0);
		if (count <= 0) {
			return 0;
		}
		double total = 0;
		int hot = Math.min(count, 10);
		double hotVal = componentPrice("HOT_POTATO_BOOK") * hot * NetworthData.worth("hotPotatoBook", 1);
		if (hotVal > 0) {
			parts.add(Part.upgrade("HPB's", hot + "/10", hotVal));
			total += hotVal;
		}
		if (count > 10) {
			int fuming = count - 10;
			double fumVal = componentPrice("FUMING_POTATO_BOOK") * fuming * NetworthData.worth("fumingPotatoBook", 0.6);
			if (fumVal > 0) {
				parts.add(Part.upgrade("Fuming", fuming + "/5", fumVal));
				total += fumVal;
			}
		}
		return total;
	}

	private static final int MAX_ENCHANT_DETAILS = 7;

	private static double addEnchantParts(List<Part> parts, InventoryDecoder.Stack stack, CompoundTag ea) {
		if ("ENCHANTED_BOOK".equals(stack.id())) {
			return 0;
		}
		Map<String, Integer> enchants = NbtAttrs.intMap(ea, "enchantments");
		if (enchants.isEmpty()) {
			return 0;
		}
		double total = 0;
		List<Part> children = new ArrayList<>();
		Map<String, List<String>> blocked = NetworthData.blockedEnchants();
		Map<String, Integer> ignored = NetworthData.ignoredEnchants();
		List<String> stacking = NetworthData.stackingEnchants();
		List<String> ignoreSilex = NetworthData.ignoreSilex();
		var appliedUpgradeItems = new java.util.HashSet<String>();
		for (var entry : enchants.entrySet()) {
			String name = entry.getKey().toUpperCase(Locale.ROOT);
			int value = entry.getValue();
			List<String> blockedForItem = blocked.get(stack.id());
			if (blockedForItem != null && blockedForItem.contains(name)) {
				continue;
			}
			if (ignored.getOrDefault(name, Integer.MIN_VALUE) == value) {
				continue;
			}
			int displayLevel = stacking.contains(name) ? 1 : value;
			double line = 0;
			boolean missingUpgrade = false;
			int baseEnchantLevel = stacking.contains(name) ? 1 : value;
			if ("EFFICIENCY".equals(name) && value >= 6 && !ignoreSilex.contains(stack.id())) {
				int efficiencyLevel = value - ("STONK_PICKAXE".equals(stack.id()) ? 6 : 5);
				if (efficiencyLevel > 0) {
					line += componentPrice("SIL_EX") * efficiencyLevel * NetworthData.worth("silex", 0.75);
					baseEnchantLevel = value - efficiencyLevel;
				}
			}
			var plan = EnchantmentEconomics.plan(name, value);
			if (plan != null) {
				baseEnchantLevel = plan.baseLevel();
				for (var upgrade : plan.upgrades()) if (appliedUpgradeItems.add(upgrade.item())) {
					var price = NetworthPrices.component(upgrade.item());
					if (price == null) missingUpgrade = true;
					else line += price.value() * NetworthData.worth("enchantmentUpgrades", 0.8);
				}
			} else {
				UpgradeEnchant upgrade = ENCHANT_UPGRADES.get(name);
				if (upgrade != null && value >= upgrade.tier()) {
					var price = NetworthPrices.component(upgrade.item());
					if (price == null) missingUpgrade = true;
					else line += price.value() * NetworthData.worth("enchantmentUpgrades", 0.8);
					baseEnchantLevel = upgrade.tier() - 1;
				}
			}
			var bookReference = NetworthPrices.component("ENCHANTMENT_" + name + "_" + baseEnchantLevel);
			if (bookReference != null) line += bookReference.value();
			if (line > 0) {
				children.add(Part.detail(Section.ENCHANTMENTS, enchantLabel(name, displayLevel), line));
				total += line;
			}
			if (bookReference == null || missingUpgrade) parts.add(Part.note(Section.ENCHANTMENTS, "Component unavailable: " + enchantLabel(name, displayLevel)));
		}
		if (total > 0) {
			children.sort((a, b) -> Double.compare(b.amount(), a.amount()));
			int shown = Math.min(MAX_ENCHANT_DETAILS, children.size());
			parts.addAll(children.subList(0, shown));
			int hidden = children.size() - shown;
			if (hidden > 0) {
				parts.add(Part.note(Section.ENCHANTMENTS, "+" + hidden + " more enchant" + (hidden == 1 ? "" : "s")));
			}
		}
		return total;
	}

	private static double addBookParts(List<Part> parts, InventoryDecoder.Stack stack, CompoundTag ea) {
		if (!"ENCHANTED_BOOK".equals(stack.id())) {
			return 0;
		}
		Map<String, Integer> enchants = NbtAttrs.intMap(ea, "enchantments");
		if (enchants.isEmpty()) {
			return 0;
		}
		double total = 0;
		for (var entry : enchants.entrySet()) {
			String name = entry.getKey().toUpperCase(Locale.ROOT);
			int value = entry.getValue();
			var reference = NetworthPrices.component("ENCHANTMENT_" + name + "_" + value);
			double line = reference == null ? 0 : reference.value();
			if (line > 0) {
				parts.add(Part.detail(Section.ENCHANTMENTS, enchantLabel(name, value), line));
				total += line;
			} else if (reference == null) parts.add(Part.note(Section.BASE, "Price unavailable for book enchantment " + enchantLabel(name, value)));
		}
		return total;
	}

	private static double addStarParts(List<Part> parts, JsonObject skyblockItem, CompoundTag ea) {
		double master = masterStars(skyblockItem, ea);
		double essence = essenceStars(skyblockItem, ea);
		if (essence <= 0 && master <= 0) {
			return 0;
		}
		int level = upgradeLevel(ea);
		double total = 0;
		if (essence > 0) {
			int starShow = Math.min(level, 5);
			parts.add(Part.upgrade("Stars", starShow + "/5", essence));
			total += essence;
		}
		if (master > 0) {
			int masters = Math.min(Math.max(0, level - 5), 5);
			parts.add(Part.upgrade("Master Stars", masters + "/5", master));
			total += master;
		}
		return total;
	}

	private static double addGemParts(List<Part> parts, InventoryDecoder.Stack stack, CompoundTag ea) {
		CompoundTag gems = NbtAttrs.compound(ea, "gems");
		if (gems == null || gems.isEmpty()) {
			return 0;
		}
		double total = 0;
		Map<String, GemBucket> buckets = new LinkedHashMap<>();
		for (String key : gems.keySet()) {
			if ("unlocked_slots".equals(key) || key.endsWith("_gem")) {
				continue;
			}
			String tier;
			Tag value = gems.get(key);
			if (value instanceof CompoundTag compound) {
				tier = NbtAttrs.string(compound, "quality");
			} else {
				tier = NbtAttrs.string(gems, key);
			}
			if (tier == null || tier.isBlank()) {
				continue;
			}
			String type = NbtAttrs.string(gems, key + "_gem");
			if (type == null || type.isBlank()) {
				int underscore = key.indexOf('_');
				type = underscore > 0 ? key.substring(0, underscore) : key;
			}
			String id = (tier + "_" + type + "_GEM").toUpperCase(Locale.ROOT);
			double line = componentPrice(id) * NetworthData.worth("gemstone", 1);
			if (line > 0) {
				String label = InventoryDecoder.prettyWords(tier) + " " + InventoryDecoder.prettyWords(type);
				buckets.merge(id, new GemBucket(label, line, 1), GemBucket::plus);
				total += line;
			}
		}
		if (total > 0) {
			for (GemBucket bucket : buckets.values()) {
				String label = bucket.count > 1 ? bucket.label + " (x" + bucket.count + ")" : bucket.label;
				parts.add(Part.detail(Section.GEMSTONES, label, bucket.value));
			}
		}
		return total;
	}

	private record GemBucket(String label, double value, int count) {
		GemBucket plus(GemBucket other) {
			return new GemBucket(this.label, this.value + other.value, this.count + other.count);
		}
	}

	private static double addScrollParts(List<Part> parts, CompoundTag ea) {
		List<String> scrolls = NbtAttrs.stringList(ea, "ability_scroll");
		if (scrolls.isEmpty()) {
			return 0;
		}
		double total = 0;
		for (String id : scrolls) {
			double line = componentPrice(id.toUpperCase(Locale.ROOT)) * NetworthData.worth("necronBladeScroll", 1);
			if (line > 0) {
				parts.add(Part.other("Scroll", SkyBlockItemFactory.plainDisplayName(id), line));
				total += line;
			}
		}
		return total;
	}

	private static double addCounted(
		List<Part> parts,
		CompoundTag ea,
		String key,
		String label,
		String itemId,
		double mult
	) {
		int count = NbtAttrs.intValue(ea, key, 0);
		if (count <= 0) {
			return 0;
		}
		double val = componentPrice(itemId) * count * mult;
		if (val > 0) {
			parts.add(Part.upgrade(label, count > 1 ? "x" + count : "", val));
		}
		return val;
	}

	private static double addFlag(
		List<Part> parts,
		CompoundTag ea,
		String key,
		String label,
		String itemId,
		double mult
	) {
		if (!NbtAttrs.has(ea, key)) {
			return 0;
		}
		double val = componentPrice(itemId) * mult;
		if (val > 0) {
			parts.add(Part.upgrade(label, "", val));
		}
		return val;
	}

	private static double addDrillParts(List<Part> parts, CompoundTag ea) {
		double total = 0;
		for (String key : List.of("drill_part_upgrade_module", "drill_part_fuel_tank", "drill_part_engine")) {
			String part = NbtAttrs.string(ea, key);
			if (part == null || part.isBlank()) {
				continue;
			}
			double line = componentPrice(part.toUpperCase(Locale.ROOT)) * NetworthData.worth("drillPart", 1);
			if (line > 0) {
				parts.add(Part.other("Drill Part", SkyBlockItemFactory.plainDisplayName(part), line));
				total += line;
			}
		}
		return total;
	}

	private static double addRodParts(List<Part> parts, CompoundTag ea) {
		double total = 0;
		for (String key : List.of("line", "hook", "sinker")) {
			CompoundTag part = NbtAttrs.compound(ea, key);
			if (part == null) {
				continue;
			}
			String id = NbtAttrs.string(part, "part");
			if (id == null || id.isBlank()) {
				continue;
			}
			double line = componentPrice(id.toUpperCase(Locale.ROOT)) * NetworthData.worth("rodPart", 1);
			if (line > 0) {
				parts.add(Part.other(InventoryDecoder.prettyWords(key), SkyBlockItemFactory.plainDisplayName(id), line));
				total += line;
			}
		}
		return total;
	}

	private static String enchantLabel(String name, int level) {
		return InventoryDecoder.prettyWords(name) + " " + roman(level);
	}

	private static String roman(int value) {
		if (value <= 0) {
			return String.valueOf(value);
		}
		int[] nums = {10, 9, 5, 4, 1};
		String[] glyphs = {"X", "IX", "V", "IV", "I"};
		StringBuilder sb = new StringBuilder();
		int n = Math.min(value, 20);
		for (int i = 0; i < nums.length; i++) {
			while (n >= nums[i]) {
				sb.append(glyphs[i]);
				n -= nums[i];
			}
		}
		return sb.toString();
	}

	/** Standalone cosmetic items (skins, dyes, furniture, etc.) - zeroed when cosmetics off. */
	private static boolean isCosmeticItem(InventoryDecoder.Stack stack) {
		String id = stack.id().toUpperCase(Locale.ROOT);
		if (id.contains("_SKIN") || id.startsWith("PET_SKIN_") || id.endsWith("_DYE") || id.contains("DYE_")) {
			return true;
		}
		if ("RUNE".equals(id) || "UNIQUE_RUNE".equals(id) || id.startsWith("RUNE_")) {
			return true;
		}
		JsonObject hypixel = HypixelItemsCache.get(id);
		if (hypixel != null && hypixel.has("category") && hypixel.get("category").isJsonPrimitive()) {
			String cat = hypixel.get("category").getAsString();
			if ("COSMETIC".equalsIgnoreCase(cat)) {
				return true;
			}
		}
		return false;
	}

	private static String resolveItemId(InventoryDecoder.Stack stack, JsonObject skyblockItem, boolean includeCosmetics) {
		String itemId = stack.id();
		CompoundTag ea = stack.extraAttributes();
		if (NetworthPrices.knownZeroBase(itemId) != null) return itemId;
		if ("ATTRIBUTE_SHARD".equals(itemId)) {
			var attributes = NbtAttrs.intMap(ea, "attributes");
			if (attributes.size() == 1) {
				var attribute = attributes.entrySet().iterator().next();
				String exact = "ATTRIBUTE_SHARD_" + attribute.getKey().toUpperCase(Locale.ROOT) + ";" + attribute.getValue();
				if (ItemPricer.networthBasePrice(exact) != null) return exact;
				if (attribute.getValue() == 1) {
					var definition = dev.vy.betterpv.client.data.AttributeShardsData.def(attribute.getKey());
					if (definition != null && ItemPricer.networthBasePrice(definition.priceId()) != null) return definition.priceId();
					String reference = "ATTRIBUTE_SHARD_" + attribute.getKey().toUpperCase(Locale.ROOT);
					if (ItemPricer.networthBasePrice(reference) != null) return reference;
				}
				return exact;
			}
		}
		String skin = NbtAttrs.string(ea, "skin");
		if (includeCosmetics && skin != null && !skin.isBlank()) {
			String skinned = itemId + "_SKINNED_" + skin;
			Double skinnedBase = ItemPricer.networthBasePrice(skinned);
			Double plainBase = ItemPricer.networthBasePrice(itemId);
			if (skinnedBase != null && (plainBase == null || skinnedBase > plainBase)) return skinned;
		}
		if ("RUNE".equals(itemId) || "UNIQUE_RUNE".equals(itemId)) {
			CompoundTag runes = NbtAttrs.compound(ea, "runes");
			if (runes != null && !runes.isEmpty()) {
				String type = runes.keySet().iterator().next();
				int tier = NbtAttrs.intValue(runes, type, 1);
				return ("RUNE_" + type + "_" + tier).toUpperCase(Locale.ROOT);
			}
		}
		if ("NEW_YEAR_CAKE".equals(itemId)) {
			return "NEW_YEAR_CAKE_" + NbtAttrs.intValue(ea, "new_years_cake", 0);
		}
		if (itemId.startsWith("STARRED_") && ItemPricer.networthBasePrice(itemId) == null) {
			String unstarred = itemId.substring("STARRED_".length());
			if (ItemPricer.networthBasePrice(unstarred) != null) {
				return unstarred;
			}
		}
		return itemId;
	}

	private static double recomb(InventoryDecoder.Stack stack, JsonObject skyblockItem, CompoundTag ea) {
		int upgrades = NbtAttrs.intValue(ea, "rarity_upgrades", 0);
		if (upgrades <= 0 || NbtAttrs.has(ea, "item_tier")) {
			return 0;
		}
		boolean hasEnchants = !NbtAttrs.intMap(ea, "enchantments").isEmpty();
		String category = skyblockItem != null && skyblockItem.has("category")
			? skyblockItem.get("category").getAsString()
			: "";
		boolean allows = NetworthData.allowedRecombCategories().contains(category)
			|| NetworthData.allowedRecombIds().contains(stack.id());
		String lastLore = stack.lore().isEmpty() ? "" : stack.lore().get(stack.lore().size() - 1);
		boolean accessory = lastLore.contains("ACCESSORY") || lastLore.contains("HATCESSORY");
		if (!(hasEnchants || allows || accessory)) {
			return 0;
		}
		return componentPrice("RECOMBOBULATOR_3000") * NetworthData.worth("recombobulator", 0.8);
	}

	private static int upgradeLevel(CompoundTag ea) {
		String dungeon = String.valueOf(NbtAttrs.intValue(ea, "dungeon_item_level", 0));
		String upgrade = String.valueOf(NbtAttrs.intValue(ea, "upgrade_level", 0));
		int d = Integer.parseInt(dungeon.replaceAll("\\D", "").isEmpty() ? "0" : dungeon.replaceAll("\\D", ""));
		int u = Integer.parseInt(upgrade.replaceAll("\\D", "").isEmpty() ? "0" : upgrade.replaceAll("\\D", ""));
		return Math.max(d, u);
	}

	private static double masterStars(JsonObject skyblockItem, CompoundTag ea) {
		int level = upgradeLevel(ea);
		if (level <= 5) {
			return 0;
		}
		JsonArray costs = skyblockItem != null && skyblockItem.has("upgrade_costs")
			? skyblockItem.getAsJsonArray("upgrade_costs")
			: null;
		if (costs != null && costs.size() > 5) {
			return 0;
		}
		int starsUsed = Math.min(level - 5, 5);
		List<String> stars = NetworthData.masterStars();
		double total = 0;
		for (int i = 0; i < starsUsed && i < stars.size(); i++) {
			total += componentPrice(stars.get(i)) * NetworthData.worth("masterStar", 1);
		}
		return total;
	}

	private static double essenceStars(JsonObject skyblockItem, CompoundTag ea) {
		if (skyblockItem == null || !skyblockItem.has("upgrade_costs")) {
			return 0;
		}
		int level = upgradeLevel(ea);
		if (level <= 0) {
			return 0;
		}
		JsonArray costs = skyblockItem.getAsJsonArray("upgrade_costs");
		double total = 0;
		for (int i = 0; i < Math.min(level, costs.size()); i++) {
			JsonElement step = costs.get(i);
			if (step.isJsonArray()) {
				for (JsonElement cost : step.getAsJsonArray()) {
					total += starCost(cost.getAsJsonObject());
				}
			} else if (step.isJsonObject()) {
				total += starCost(step.getAsJsonObject());
			}
		}
		return total;
	}

	private static double starCost(JsonObject upgrade) {
		if (upgrade == null) {
			return 0;
		}
		int amount = upgrade.has("amount") ? upgrade.get("amount").getAsInt() : 0;
		if (upgrade.has("essence_type")) {
			String type = upgrade.get("essence_type").getAsString().toUpperCase(Locale.ROOT);
			return componentPrice("ESSENCE_" + type) * amount * NetworthData.worth("essence", 0.75);
		}
		if (upgrade.has("item_id")) {
			return componentPrice(upgrade.get("item_id").getAsString()) * amount;
		}
		return 0;
	}

	private static double enrichment(CompoundTag ea) {
		String enrichment = NbtAttrs.string(ea, "talisman_enrichment");
		if (enrichment == null || enrichment.isBlank()) {
			return 0;
		}
		double min = Double.POSITIVE_INFINITY;
		for (String id : NetworthData.enrichments()) {
			double price = componentPrice(id);
			if (price > 0) {
				min = Math.min(min, price);
			}
		}
		if (!Double.isFinite(min)) {
			return 0;
		}
		return min * NetworthData.worth("enrichment", 0.5);
	}

	private static double reforge(InventoryDecoder.Stack stack, JsonObject skyblockItem, CompoundTag ea) {
		String modifier = NbtAttrs.string(ea, "modifier");
		if (modifier == null || modifier.isBlank()) {
			return 0;
		}
		String category = skyblockItem != null && skyblockItem.has("category")
			? skyblockItem.get("category").getAsString()
			: "";
		if ("ACCESSORY".equals(category)) {
			return 0;
		}
		String item = NetworthData.reforgeItem(modifier);
		if (item == null) {
			return 0;
		}
		return componentPrice(item) * NetworthData.worth("reforge", 1);
	}

	private static double dye(CompoundTag ea) {
		String dye = NbtAttrs.string(ea, "dye_item");
		if (dye == null || dye.isBlank()) {
			return 0;
		}
		return componentPrice(dye) * NetworthData.worth("dye", 0.9);
	}

	private static double runeOnItem(InventoryDecoder.Stack stack, CompoundTag ea) {
		if (stack.id().startsWith("RUNE") || "UNIQUE_RUNE".equals(stack.id())) {
			return 0;
		}
		CompoundTag runes = NbtAttrs.compound(ea, "runes");
		if (runes == null || runes.isEmpty()) {
			return 0;
		}
		String type = runes.keySet().iterator().next();
		int tier = NbtAttrs.intValue(runes, type, 1);
		String id = ("RUNE_" + type + "_" + tier).toUpperCase(Locale.ROOT);
		return componentPrice(id) * NetworthData.worth("runes", 0.6);
	}

	private static double soulboundSkin(InventoryDecoder.Stack stack, CompoundTag ea) {
		String skin = NbtAttrs.string(ea, "skin");
		if (skin == null || skin.isBlank()) {
			return 0;
		}
		if (stack.id().contains(skin)) {
			return 0;
		}
		return componentPrice(skin) * (stack.soulbound() ? NetworthData.worth("soulboundSkins", 0.8) : 1.0);
	}

	private record UpgradeEnchant(String item, int tier) {
	}
}
