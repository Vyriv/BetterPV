package dev.vy.betterpv.client.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vy.betterpv.client.neu.NeuRepoCache;
import dev.vy.betterpv.client.price.HypixelItemsCache;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves NEU pet lore placeholders ({@code {STRENGTH}}, {@code {0}}, etc.) using
 * {@code constants/petnums.json}, matching NotEnoughUpdates' interpolation.
 */
public final class PetLoreResolver {
	private static final Pattern PLACEHOLDER = Pattern.compile("([+-])?(?:\\{([^{}]+)\\}|<([A-Za-z0-9_]+)>|\\(([0-9]+)\\))");

	private PetLoreResolver() {
	}

	public record Tooltip(String itemId, String name, List<String> lore) {
	}

	public static List<String> loreFor(PetSnapshot.Entry pet) {
		return pet == null ? List.of() : tooltip(pet, NeuRepoCache.petData()).lore();
	}

	public static String displayNameFor(PetSnapshot.Entry pet) {
		return pet == null ? "" : displayName(pet, NeuRepoCache.petData());
	}

	public static Tooltip tooltip(PetSnapshot.Entry pet, NeuRepoCache.PetData data) {
		String exact = PetRarity.itemId(pet.type(), pet.tierIndex());
		String id = itemId(pet.type(), pet.tierIndex(), data);
		JsonObject item = data.items().get(data.petAliases().getOrDefault(exact, exact));
		String numbersTier = numbersTier(pet.type(), pet.tier(), data);
		Map<String, String> replacements = loreReplacements(data.numbers(), pet.type(), numbersTier, pet.level());
		List<String> lore = new ArrayList<>();
		boolean unavailable = false;
		boolean removedInstruction = false;
		if (item != null && item.get("lore") instanceof JsonArray lines) {
			for (JsonElement line : lines) {
				if (!line.isJsonPrimitive()) continue;
				String raw = line.getAsString();
				String plain = PlayerStatsCalculator.stripFormatting(raw).trim();
				if (plain.equals("Right-click to add this pet to your pet menu!")) {
					removedInstruction = true;
					continue;
				}
				if (removedInstruction && plain.isEmpty() && (lore.isEmpty() || lore.getLast().isEmpty())) continue;
				removedInstruction = false;
				ResolvedLine resolved = apply(raw, replacements, pet.level());
				lore.add(resolved.text());
				unavailable |= resolved.unavailable();
			}
		}
		if (lore.isEmpty() || unavailable) lore.add("§8Some pet details are unavailable.");
		if (pet.hasHeldItem()) {
			lore.add("");
			lore.add("§7Held Item: §a" + heldItemName(pet.heldItem()));
		}
		if (pet.candyUsed() > 0) lore.add("§7Candy Used: §a" + pet.candyUsed());
		return new Tooltip(id, displayName(pet, data), List.copyOf(lore));
	}

	private static String displayName(PetSnapshot.Entry pet, NeuRepoCache.PetData data) {
		String exact = PetRarity.itemId(pet.type(), pet.tierIndex());
		JsonObject item = data.items().get(data.petAliases().getOrDefault(exact, exact));
		if (item != null && item.get("displayname") instanceof com.google.gson.JsonPrimitive name
			&& !name.getAsString().isBlank()) {
			ResolvedLine resolved = apply(name.getAsString(), Map.of(), pet.level());
			if (!resolved.unavailable()) return resolved.text();
		}
		return "§7[Lvl " + pet.level() + "] " + tierColor(pet.tier()) + pet.displayName();
	}

	public static String itemId(String type, int tierIndex, NeuRepoCache.PetData data) {
		String exact = PetRarity.itemId(type, tierIndex);
		if (data.items().containsKey(exact)) return exact;
		String alias = data.petAliases().get(exact);
		if (alias != null) return alias;
		for (int distance = 1; distance < PetRarity.TIERS.size(); distance++) {
			for (int index : new int[] {tierIndex + distance, tierIndex - distance}) {
				if (index < 0 || index >= PetRarity.TIERS.size()) continue;
				String candidate = PetRarity.itemId(type, index);
				if (data.items().containsKey(candidate)) return candidate;
			}
		}
		return exact;
	}

	static String numbersTier(String type, String tier, NeuRepoCache.PetData data) {
		String requested = tier.toUpperCase(Locale.ROOT);
		int index = PetRarity.TIERS.indexOf(requested);
		if (index < 0) return requested;
		String alias = data.petAliases().get(PetRarity.itemId(type, index));
		if (alias == null) return requested;
		if (data.numbers().get(type.toUpperCase(Locale.ROOT)) instanceof JsonObject tiers && !tiers.has(requested)) {
			return PetRarity.TIERS.get(alias.charAt(alias.length() - 1) - '0');
		}
		return requested;
	}

	public record PetType(String type, String name, String tier, int tierIndex, String neuId) {
	}

	/** Highest repository rarity per species, including pets with static lore. */
	public static List<PetType> petTypes() {
		return petTypes(NeuRepoCache.petData());
	}

	public static List<PetType> petTypes(NeuRepoCache.PetData data) {
		Map<String, Integer> highest = new HashMap<>();
		Map<String, Integer> declaredTiers = new HashMap<>();
		data.petAliases().forEach((canonical, alias) -> declaredTiers.put(alias, canonical.charAt(canonical.length() - 1) - '0'));
		for (var entry : data.numbers().entrySet()) {
			if (!(entry.getValue() instanceof JsonObject tiers)) continue;
			for (int index = 0; index < PetRarity.TIERS.size(); index++) {
				if (tiers.get(PetRarity.TIERS.get(index)) instanceof JsonObject) {
					highest.merge(entry.getKey(), declaredTiers.getOrDefault(PetRarity.itemId(entry.getKey(), index), index), Math::max);
				}
			}
		}
		for (var entry : data.items().entrySet()) {
			String id = entry.getKey();
			int separator = id.lastIndexOf(';');
			if (separator < 1 || separator != id.length() - 2) continue;
			int index = Character.digit(id.charAt(separator + 1), 10);
			if (index < 0 || index >= PetRarity.TIERS.size()) continue;
			if (entry.getValue().get("displayname") instanceof com.google.gson.JsonPrimitive name
				&& name.getAsString().toUpperCase(Locale.ROOT).contains("[LVL {LVL}]")) {
				highest.merge(id.substring(0, separator), declaredTiers.getOrDefault(id, index), Math::max);
			}
		}
		List<PetType> result = new ArrayList<>();
		var safariOnly = PetListRules.safariExclusiveTypes(data);
		highest.forEach((type, index) -> {
			if (safariOnly.contains(type.toUpperCase(Locale.ROOT))) return;
			String exact = PetRarity.itemId(type, index);
			String id = data.petAliases().getOrDefault(exact, exact);
			String name = prettyId(type);
			JsonObject item = data.items().get(id);
			if (item != null && item.get("displayname") instanceof com.google.gson.JsonPrimitive display) {
				String raw = display.getAsString();
				int bracket = raw.indexOf("] ");
				String stripped = (bracket >= 0 ? raw.substring(bracket + 2) : raw).replaceAll("§.", "").trim();
				if (!stripped.isEmpty()) name = stripped;
			}
			result.add(new PetType(type, name, PetRarity.TIERS.get(index), index, id));
		});
		result.sort(java.util.Comparator.comparing(PetType::name, String.CASE_INSENSITIVE_ORDER).thenComparing(PetType::type));
		return result;
	}

	/** Follow documented same-species Kat recipes, including recipes requiring an upgrade item. */
	public static boolean canUpgrade(PetType target, int ownedTier) {
		return canUpgrade(target, ownedTier, NeuRepoCache.petData());
	}

	public static boolean canUpgrade(PetType target, int ownedTier, NeuRepoCache.PetData data) {
		return canUpgrade(target, ownedTier, data.items()::get);
	}

	static boolean canUpgrade(PetType target, int ownedTier, java.util.function.Function<String, JsonObject> catalog) {
		if (ownedTier < 0 || target.tierIndex() > 5 || ownedTier >= target.tierIndex()) return false;
		for (int next = target.tierIndex(); next > ownedTier; next--) {
			String output = target.type() + ";" + next;
			String input = target.type() + ";" + (next - 1);
			JsonObject item = catalog.apply(output);
			JsonArray recipes = item != null && item.get("recipes") instanceof JsonArray entries ? entries : new JsonArray();
			boolean found = false;
			for (JsonElement entry : recipes) {
				if (entry instanceof JsonObject recipe
					&& new com.google.gson.JsonPrimitive("katgrade").equals(recipe.get("type"))
					&& new com.google.gson.JsonPrimitive(input).equals(recipe.get("input"))
					&& new com.google.gson.JsonPrimitive(output).equals(recipe.get("output"))) {
					found = true;
					break;
				}
			}
			if (!found && !(next == target.tierIndex() && next <= 4 && next == ownedTier + 1
				&& PetListRules.wispRank(target.type()) < 0)) return false;
		}
		return true;
	}

	private record LevelNumbers(JsonObject low, JsonObject high, Scale scale) {
	}

	private static LevelNumbers levelNumbers(JsonObject numbers, String type, String tier, int level) {
		if (!(numbers.get(type.toUpperCase(Locale.ROOT)) instanceof JsonObject tiers)
			|| !(tiers.get(tier.toUpperCase(Locale.ROOT)) instanceof JsonObject definition)
			|| !(definition.get("1") instanceof JsonObject low)
			|| !(definition.get("100") instanceof JsonObject high)) return null;
		Scale scale = scale(definition, level);
		return scale == null ? null : new LevelNumbers(low, high, scale);
	}

	static Map<String, BigDecimal> namedNumbers(JsonObject numbers, String type, String tier, int level) {
		return namedNumbers(levelNumbers(numbers, type, tier, level));
	}

	private static Map<String, BigDecimal> namedNumbers(LevelNumbers numbers) {
		Map<String, BigDecimal> result = new HashMap<>();
		if (numbers != null && numbers.low().get("statNums") instanceof JsonObject from
			&& numbers.high().get("statNums") instanceof JsonObject to) {
			// At the last anchor, a stat may be present only in the high definition.
			var keys = numbers.scale().step() == numbers.scale().steps() ? to.keySet() : from.keySet();
			for (String key : keys) {
				BigDecimal value = interpolate(from.get(key), to.get(key), numbers.scale());
				if (value != null) result.put(key.toUpperCase(Locale.ROOT), value);
			}
		}
		return result;
	}

	private static Map<String, String> loreReplacements(JsonObject numbers, String type, String tier, int level) {
		LevelNumbers values = levelNumbers(numbers, type, tier, level);
		if (values == null) return Map.of();
		Map<String, String> result = new HashMap<>();
		namedNumbers(values).forEach((key, value) -> result.put(key, format(value)));
		if (values.low().get("otherNums") instanceof JsonArray from && values.high().get("otherNums") instanceof JsonArray to) {
			int count = Math.max(from.size(), to.size());
			for (int index = 0; index < count; index++) {
				JsonElement a = index < from.size() ? from.get(index) : null;
				JsonElement b = index < to.size() ? to.get(index) : null;
				BigDecimal value = interpolate(a, b, values.scale());
				if (value != null) result.put(Integer.toString(index), format(value));
			}
		}
		return result;
	}

	private record Scale(int step, int steps, boolean zero) {
	}

	private static Scale scale(JsonObject definition, int level) {
		JsonElement curve = definition.get("stats_levelling_curve");
		if (curve == null) return new Scale(Math.clamp(level - 1, 0, 99), 99, false);
		if (!curve.isJsonPrimitive()) return null;
		String[] fields = curve.getAsString().split(":", -1);
		if (fields.length != 3) return null;
		try {
			int start = Integer.parseInt(fields[0]);
			int end = Integer.parseInt(fields[1]);
			int mode = Integer.parseInt(fields[2]);
			if (start < 1 || end <= start || (mode != 0 && mode != 1)) return null;
			return new Scale(Math.clamp(level, start, end) - start, end - start, mode == 1 && level < start);
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private static BigDecimal interpolate(JsonElement from, JsonElement to, Scale scale) {
		BigDecimal low = number(from);
		BigDecimal high = number(to);
		if (!scale.zero() && scale.step() == 0) return low;
		if (scale.step() == scale.steps()) return high;
		if (low == null || high == null) return null;
		if (scale.zero()) return BigDecimal.ZERO;
		return low.multiply(BigDecimal.valueOf(scale.steps() - scale.step()))
			.add(high.multiply(BigDecimal.valueOf(scale.step())))
			.divide(BigDecimal.valueOf(scale.steps()), java.math.MathContext.DECIMAL128);
	}

	private static String format(BigDecimal value) {
		// NEU floors to one decimal. Decimal arithmetic preserves exact tenth boundaries.
		return value.setScale(1, RoundingMode.FLOOR).stripTrailingZeros().toPlainString();
	}

	private static BigDecimal number(JsonElement element) {
		if (element == null || !element.isJsonPrimitive()) return null;
		try {
			BigDecimal value = element.getAsBigDecimal();
			// Bound the precision and exponent before doing arithmetic on repository data.
			return value.precision() <= 32 && Math.abs((long) value.scale()) <= 32 ? value : null;
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private record ResolvedLine(String text, boolean unavailable) {
	}

	private static ResolvedLine apply(String line, Map<String, String> replacements, int level) {
		Matcher matcher = PLACEHOLDER.matcher(line);
		StringBuilder result = new StringBuilder();
		boolean unavailable = false;
		while (matcher.find()) {
			String key = matcher.group(2);
			if (key == null) key = matcher.group(3);
			if (key == null) key = matcher.group(4);
			String value = key.equalsIgnoreCase("LVL") ? Integer.toString(level) : replacements.get(key.toUpperCase(Locale.ROOT));
			String sign = matcher.group(1);
			if (value == null && matcher.group(4) != null) {
				// Parenthesized numerals can be literal text.
				value = matcher.group();
			} else if (value == null) {
				unavailable = true;
				value = "?";
			} else if (sign != null && !value.startsWith("-")) {
				value = sign + value;
			}
			matcher.appendReplacement(result, Matcher.quoteReplacement(value));
		}
		matcher.appendTail(result);
		return new ResolvedLine(result.toString(), unavailable);
	}

	private static String tierColor(String tier) {
		if (tier == null) return "§f";
		return switch (tier.toUpperCase(Locale.ROOT)) {
			case "DIVINE" -> "§b";
			case "SPECIAL", "VERY_SPECIAL" -> "§c";
			case "MYTHIC" -> "§d";
			case "LEGENDARY" -> "§6";
			case "EPIC" -> "§5";
			case "RARE" -> "§9";
			case "UNCOMMON" -> "§a";
			default -> "§f";
		};
	}

	private static String heldItemName(String id) {
		JsonObject catalog = HypixelItemsCache.get(id);
		JsonObject definition = catalog == null ? NeuRepoCache.get(id) : catalog;
		JsonElement name = definition == null ? null : definition.get(catalog == null ? "displayname" : "name");
		if (name != null && name.isJsonPrimitive()) {
			String label = PlayerStatsCalculator.stripFormatting(name.getAsString());
			if (!label.isBlank()) {
				return label;
			}
		}
		return prettyId(id);
	}

	private static String prettyId(String id) {
		if (id == null || id.isBlank()) return "";
		String[] parts = id.replace('-', '_').split("_");
		StringBuilder sb = new StringBuilder();
		for (String part : parts) {
			if (part.isBlank()) continue;
			if (!sb.isEmpty()) sb.append(' ');
			sb.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) sb.append(part.substring(1).toLowerCase(Locale.ROOT));
		}
		return sb.toString();
	}

}
