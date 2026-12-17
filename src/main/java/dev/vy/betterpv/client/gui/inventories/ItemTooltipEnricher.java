package dev.vy.betterpv.client.gui.inventories;

import dev.vy.betterpv.client.data.ArmorColorClassifier;
import dev.vy.betterpv.client.data.ArmorColorService;
import dev.vy.betterpv.client.data.ArmorColorTooltip;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.data.SkyBlockSymbols;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.networth.ItemWorth;
import dev.vy.betterpv.client.networth.NbtAttrs;
import dev.vy.betterpv.client.util.LegacyChatFormatting;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

/** Tooltip assembly, recombobulator markers, and legacy § lore parsing. */
final class ItemTooltipEnricher {
	private static final Pattern CULTIVATING_LEVEL = Pattern.compile("Cultivating (?:I{1,3}|IV|VI{0,3}|IX|X)");

	private ItemTooltipEnricher() {
	}

	static List<Component> tooltipLines(
		InventorySnapshot.Slot slot,
		ItemStack rendered,
		boolean includeEstimatedValue
	) {
		List<Component> lines = new ArrayList<>();
		Component name = rendered.get(DataComponents.CUSTOM_NAME);
		if (name == null && slot != null && slot.displayName() != null) {
			name = legacyText(slot.displayName());
		}
		if (name == null && slot != null) {
			name = Component.literal(ItemTextFormat.prettyId(NeuItemResolver.canonicalId(slot.id())));
		}
		if (name != null) {
			if (slot != null && slot.count() > 1) {
				lines.add(
					name.copy().append(
						Component.literal(" x" + slot.count()).withStyle(ChatFormatting.DARK_GRAY)
					)
				);
			} else {
				lines.add(name);
			}
		}
		ItemLore lore = rendered.get(DataComponents.LORE);
		if (lore != null) {
			lines.addAll(lore.lines());
		}
		appendCultivatingCount(lines, slot == null ? null : slot.extraAttributes());
		// Re-apply each frame so §k markers and max-enchant rainbow stay live.
		applyRecombobulatorMarkers(lines, slot);
		recolorizeEnchantLines(lines);
		if (includeEstimatedValue) {
			appendEstimatedValueHint(lines, slot);
		}
		appendArmorColor(lines, slot);
		appendCreatedDate(lines, slot);
		return lines;
	}

	static void appendCultivatingCount(List<Component> lore, CompoundTag attributes) {
		if (attributes == null) return;
		var raw = attributes.get("farmed_cultivating");
		if (!(raw instanceof IntTag) && !(raw instanceof LongTag)) return;
		long count = NbtAttrs.longValue(attributes, "farmed_cultivating", -1);
		if (count < 0) return;

		for (int i = 1; i < lore.size(); i++) {
			String line = lore.get(i).getString().strip();
			if (CULTIVATING_LEVEL.matcher(line).matches()) {
				// Hypixel's lower tiers include a blue enchant name and the exact count in dark gray.
				lore.set(i, legacyText("§9" + line + " §8" + String.format(Locale.US, "%,d", count)));
				return;
			}
		}
	}

	/** Leather colour hex plus its classification, directly under the item name. */
	static void appendArmorColor(List<Component> lines, InventorySnapshot.Slot slot) {
		if (lines == null) {
			return;
		}
		ArmorColorClassifier.Result result = ArmorColorService.classify(slot);
		if (result == null) {
			return;
		}
		List<String> plain = new ArrayList<>(lines.size());
		for (Component line : lines) {
			plain.add(line == null ? null : line.getString());
		}
		List<Component> colorLines = new ArrayList<>();
		for (ArmorColorTooltip.Line model : ArmorColorTooltip.lines(result)) {
			MutableComponent line = Component.empty();
			for (ArmorColorTooltip.Segment segment : model.segments()) {
				line.append(Component.literal(segment.text()).withStyle(segmentStyle(segment.rgb())));
			}
			colorLines.add(line);
		}
		ArmorColorTooltip.insertBelowName(lines, colorLines, ArmorColorTooltip.existingColorLine(plain, result.rgb()));
	}

	private static Style segmentStyle(int rgb) {
		return Style.EMPTY.withColor(rgb).withItalic(false);
	}

	/** Rebuild T7 rainbow enchants from current time (cached lore bakes a static rainbow). */
	static void recolorizeEnchantLines(List<Component> lines) {
		if (lines == null || lines.isEmpty()) {
			return;
		}
		for (int i = 0; i < lines.size(); i++) {
			Component line = lines.get(i);
			if (line == null) {
				continue;
			}
			Component colored = EnchantTooltip.colorize(line);
			if (colored != line) {
				lines.set(i, colored);
			}
		}
	}

	/** Hypixel {@code timestamp} on extraAttributes (item craft / obtain time). */
	static void appendCreatedDate(List<Component> lines, InventorySnapshot.Slot slot) {
		if (slot == null || slot.isEmpty() || lines == null) {
			return;
		}
		CompoundTag ea = slot.extraAttributes();
		if (ea == null) {
			return;
		}
		long ms = NbtAttrs.longValue(ea, "timestamp", 0L);
		if (ms <= 0L) {
			ms = NbtAttrs.longValue(ea, "TIMESTAMP", 0L);
		}
		if (ms <= 0L) {
			return;
		}
		// Some payloads store seconds.
		if (ms < 10_000_000_000L) {
			ms *= 1000L;
		}
		String date = FormatUtil.prettyDate(ms);
		if (date.isBlank()) {
			return;
		}
		lines.add(Component.literal("Created " + date)
			.withStyle(Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(false)));
	}

	/** Inserts estimated value + click hint under the rarity line when the item has a price. */
	static void appendEstimatedValueHint(List<Component> lines, InventorySnapshot.Slot slot) {
		if (slot == null || slot.isEmpty() || lines == null) {
			return;
		}
		appendEstimatedValue(lines, itemBreakdown(slot), false, false);
	}

	static ItemWorth.Breakdown itemBreakdown(InventorySnapshot.Slot slot) {
		return ItemWorth.breakdown(new InventoryDecoder.Stack(
			slot.id(), slot.count(), slot.extraAttributes(), slot.lore(), slot.soulbound(),
			slot.displayName(), slot.dyeColor(), slot.skullValue(), slot.skullSignature()
		));
	}

	static void appendWardrobeValue(List<Component> lines, ItemWorth.Breakdown item, boolean loading) {
		appendEstimatedValue(lines, item, true, loading);
	}

	private static void appendEstimatedValue(
		List<Component> lines, ItemWorth.Breakdown item, boolean showCoverage, boolean loading
	) {
		double value = item == null ? 0 : item.total();
		int rarityIndex = findRarityLineIndex(lines);
		int insertAt = rarityIndex >= 0 ? rarityIndex + 1 : lines.size();
		if (value <= 0) {
			if (showCoverage) {
				lines.add(insertAt, Component.literal(loading ? "Loading prices" : "Price unavailable")
					.withStyle(ChatFormatting.GRAY));
			}
			return;
		}
		String coins = FormatUtil.shortCoins(Math.round(value));
		// Fixed colours so this line does not steal the rarity / name colour.
		MutableComponent estimated = Component.literal("Estimated value: ")
			.withStyle(Style.EMPTY.withColor(ChatFormatting.GRAY).withItalic(false))
			.append(Component.literal(coins).withStyle(Style.EMPTY.withColor(ChatFormatting.GOLD).withItalic(false)));
		MutableComponent hint = Component.literal("Click to view value breakdown")
			.withStyle(Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(true));

		lines.add(insertAt, estimated);
		lines.add(insertAt + 1, hint);
	}

	/** Sack contents value in place of the sack item's own price; nothing when no contents are priced. */
	static void appendSackValue(List<Component> lines, SackValue value) {
		if (lines == null || value == null || !value.known()) {
			return;
		}
		int rarityIndex = findRarityLineIndex(lines);
		int insertAt = rarityIndex >= 0 ? rarityIndex + 1 : lines.size();
		for (Component line : sackValueLines(value, false)) {
			lines.add(insertAt++, line);
		}
	}

	static List<Component> sackValueLines(SackValue value, boolean clickHint) {
		List<Component> out = new ArrayList<>();
		if (value == null || !value.known()) {
			return out;
		}
		out.add(Component.literal("Sack value: ")
			.withStyle(Style.EMPTY.withColor(ChatFormatting.GRAY).withItalic(false))
			.append(Component.literal(FormatUtil.shortCoins(Math.round(value.total())))
				.withStyle(Style.EMPTY.withColor(ChatFormatting.GOLD).withItalic(false))));
		if (!value.unpriced().isEmpty()) {
			int n = value.unpriced().size();
			out.add(Component.literal(n + (n == 1 ? " item has" : " items have") + " no price")
				.withStyle(Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(false)));
		}
		if (clickHint) {
			out.add(Component.literal("Click to view value breakdown")
				.withStyle(Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(true)));
		}
		return out;
	}

	/** Rarity / item-name colour for recombobulated rarity lines. */
	static int estimatedHeaderColor(List<Component> lines, InventorySnapshot.Slot slot) {
		int rarityIndex = findRarityLineIndex(lines);
		if (rarityIndex >= 0) {
			Integer styled = firstNonWhiteColor(lines.get(rarityIndex));
			if (styled != null) {
				return styled;
			}
			String plain = lines.get(rarityIndex).getString();
			Matcher matcher = NeuItemResolver.RARITY_WORD.matcher(plain == null ? "" : plain);
			if (matcher.find()) {
				return SkyBlockItemFactory.tierArgb(matcher.group(1));
			}
		}
		if (slot != null && slot.id() != null) {
			return SkyBlockItemFactory.tierArgb(SkyBlockItemFactory.resolveTier(slot.id()));
		}
		return 0xFF55FF55;
	}

	private static Integer firstNonWhiteColor(Component component) {
		if (component == null) {
			return null;
		}
		Style style = component.getStyle();
		if (style.getColor() != null) {
			int rgb = style.getColor().getValue() & 0xFFFFFF;
			if (rgb != 0xFFFFFF && rgb != 0xE8E8F0) {
				return 0xFF000000 | rgb;
			}
		}
		for (Component sibling : component.getSiblings()) {
			Integer nested = firstNonWhiteColor(sibling);
			if (nested != null) {
				return nested;
			}
		}
		return null;
	}

	static int findRarityLineIndex(List<Component> lines) {
		for (int i = lines.size() - 1; i >= 0; i--) {
			String plain = lines.get(i).getString();
			if (plain != null && NeuItemResolver.RARITY_WORD.matcher(plain).find()) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Hypixel API lore often keeps the recomb "a" glyphs but drops {@code obfuscated:true}.
	 * Rebuild the rarity line from {@code rarity_upgrades} (or placeholder a's) with real obfuscation.
	 */
	static void applyRecombobulatorMarkers(List<Component> loreLines, InventorySnapshot.Slot slot) {
		if (loreLines == null || loreLines.isEmpty() || slot == null) {
			return;
		}
		int rarityIndex = findRarityLineIndex(loreLines);
		if (rarityIndex < 0) {
			return;
		}
		boolean recombed = NbtAttrs.intValue(slot.extraAttributes(), "rarity_upgrades", 0) > 0
			|| looksLikeRecombPlaceholders(loreLines.get(rarityIndex).getString());
		if (!recombed) {
			return;
		}
		loreLines.set(rarityIndex, recombobulatedRarityLine(loreLines.get(rarityIndex)));
	}

	private static boolean looksLikeRecombPlaceholders(String plain) {
		if (plain == null) {
			return false;
		}
		String trimmed = plain.trim();
		return trimmed.length() >= 5
			&& (trimmed.charAt(0) == 'a' || trimmed.charAt(0) == 'A')
			&& Character.isWhitespace(trimmed.charAt(1))
			&& (trimmed.charAt(trimmed.length() - 1) == 'a' || trimmed.charAt(trimmed.length() - 1) == 'A')
			&& Character.isWhitespace(trimmed.charAt(trimmed.length() - 2))
			&& NeuItemResolver.RARITY_WORD.matcher(trimmed).find();
	}

	private static Component recombobulatedRarityLine(Component line) {
		if (line == null) {
			return Component.empty();
		}
		String plain = line.getString();
		if (plain == null || plain.isBlank()) {
			return line;
		}
		String core = stripRecombPlaceholders(plain.trim());
		if (core.isBlank()) {
			return line;
		}
		int colorRgb = estimatedHeaderColor(List.of(line), null);
		Style body = Style.EMPTY
			.withItalic(false)
			.withBold(true)
			.withColor(colorRgb)
			.withObfuscated(false);
		Style marker = body.withObfuscated(true);
		return Component.empty()
			.append(Component.literal("a").withStyle(marker))
			.append(Component.literal(" " + core + " ").withStyle(body))
			.append(Component.literal("a").withStyle(marker));
	}

	private static final java.util.regex.Pattern PET_PROGRESS =
		java.util.regex.Pattern.compile("^Progress to Level [0-9]+:\\s*([0-9]+(?:\\.[0-9]+)?)%");

	static void restorePetProgressBar(List<Component> lore, InventorySnapshot.Slot slot) {
		if (!NbtAttrs.has(slot.extraAttributes(), "petInfo")) return;
		for (int i = 0; i < lore.size(); i++) {
			var matcher = PET_PROGRESS.matcher(lore.get(i).getString().strip());
			if (!matcher.find() || i + 1 >= lore.size()) continue;
			String following = lore.get(i + 1).getString().strip();
			int first = 0;
			while (first < following.length() && (Character.isDigit(following.charAt(first))
				|| following.charAt(first) == ',' || following.charAt(first) == '.')) first++;
			if (first > 0 && following.substring(first).stripLeading().startsWith("/")) {
				int filled = Math.clamp((int) Math.floor(Double.parseDouble(matcher.group(1)) / 5), 0, 20);
				Component bar = Component.literal("▬".repeat(filled)).withColor(0x00AA00)
					.append(Component.literal("▬".repeat(20 - filled)).withColor(0xFFFFFF))
					.append(Component.literal(" "));
				lore.set(i + 1, bar.copy().append(lore.get(i + 1)));
			}
			return;
		}
	}

	/** Removes static leading/trailing recomb "a" placeholders left by API lore. */
	private static String stripRecombPlaceholders(String plain) {
		String core = plain;
		if (core.length() >= 2 && (core.charAt(0) == 'a' || core.charAt(0) == 'A')
			&& Character.isWhitespace(core.charAt(1))) {
			core = core.substring(2).stripLeading();
		}
		if (core.length() >= 2 && (core.charAt(core.length() - 1) == 'a' || core.charAt(core.length() - 1) == 'A')
			&& Character.isWhitespace(core.charAt(core.length() - 2))) {
			core = core.substring(0, core.length() - 1).stripTrailing();
		}
		return core;
	}

	static Component legacyLine(String text) {
		return EnchantTooltip.colorize(legacyText(text));
	}

	static Component legacyText(String text) {
		if (text == null || text.isEmpty()) {
			return Component.empty();
		}
		text = SkyBlockSymbols.replace(text);
		MutableComponent root = Component.empty();
		Style style = Style.EMPTY.withItalic(false);
		StringBuilder buf = new StringBuilder();
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if ((c == '§' || c == '&') && i + 1 < text.length()) {
				if (!buf.isEmpty()) {
					root.append(Component.literal(buf.toString()).withStyle(style));
					buf.setLength(0);
				}
				char code = Character.toLowerCase(text.charAt(++i));
				if (code == 'k') {
					style = style.withObfuscated(true);
					continue;
				}
				ChatFormatting formatting = ChatFormatting.getByCode(code);
				if (formatting != null) {
					if (LegacyChatFormatting.isColor(formatting) || formatting == ChatFormatting.RESET) {
						style = Style.EMPTY.withItalic(false);
					}
					style = style.applyFormat(formatting);
				}
			} else {
				buf.append(c);
			}
		}
		if (!buf.isEmpty()) {
			root.append(Component.literal(buf.toString()).withStyle(style));
		}
		return root;
	}

	static String cleanLoreLine(String raw) {
		return InventoryDecoder.cleanJsonText(raw);
	}
}
