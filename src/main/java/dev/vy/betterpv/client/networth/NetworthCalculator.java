package dev.vy.betterpv.client.networth;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class NetworthCalculator {
	private NetworthCalculator() {
	}

	public static NetworthBreakdown calculate(JsonObject member, JsonObject profileRoot, JsonObject museumMember) {
		if (member == null) {
			return NetworthBreakdown.empty("No profile member");
		}
		return calculate(
			member,
			profileRoot,
			museumMember,
			InventoryDecoder.parseCategories(member, museumMember),
			true,
			NetworthMode.SoulboundFilter.ALL
		);
	}

	public static NetworthBreakdown calculate(
		JsonObject member,
		JsonObject profileRoot,
		JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> categories
	) {
		return calculate(member, profileRoot, museumMember, categories, true, NetworthMode.SoulboundFilter.ALL);
	}

	public static NetworthBreakdown calculate(
		JsonObject member,
		JsonObject profileRoot,
		JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> categories,
		boolean includeCosmetics
	) {
		return calculate(member, profileRoot, museumMember, categories, includeCosmetics, NetworthMode.SoulboundFilter.ALL);
	}

	public static NetworthBreakdown calculate(
		JsonObject member,
		JsonObject profileRoot,
		JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> categories,
		NetworthMode mode
	) {
		if (mode == null) {
			mode = NetworthMode.NORMAL;
		}
		return calculate(
			member,
			profileRoot,
			museumMember,
			categories,
			mode.includeCosmetics(),
			mode.soulboundFilter()
		);
	}

	public static NetworthBreakdown calculate(
		JsonObject member,
		JsonObject profileRoot,
		JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> categories,
		boolean includeCosmetics,
		NetworthMode.SoulboundFilter filter
	) {
		return calculate(member, profileRoot, museumMember, categories, includeCosmetics, filter, null);
	}

	public record Modes(NetworthBreakdown normal, NetworthBreakdown nonCosmetic,
		NetworthBreakdown unsoulbound, NetworthBreakdown unsoulboundNonCosmetic) {}

	public static Modes calculateModes(JsonObject member, JsonObject profile, JsonObject museum,
		Map<String, List<InventoryDecoder.Stack>> categories) {
		if (member != null && categories == null) categories = InventoryDecoder.parseCategories(member, museum);
		var cosmetic = new Valuations(true);
		var functional = new Valuations(false);
		var all = NetworthMode.SoulboundFilter.ALL;
		var tradable = NetworthMode.SoulboundFilter.ONLY_UNSOULBOUND;
		return new Modes(
			calculate(member, profile, museum, categories, true, all, cosmetic),
			calculate(member, profile, museum, categories, false, all, functional),
			calculate(member, profile, museum, categories, true, tradable, cosmetic),
			calculate(member, profile, museum, categories, false, tradable, functional));
	}

	private static final class Valuations {
		private final boolean cosmetics;
		private final Map<InventoryDecoder.Stack, ItemWorth.Breakdown> items = new IdentityHashMap<>();
		private final Map<JsonObject, PetWorth.PetQuote> pets = new IdentityHashMap<>();

		private Valuations(boolean cosmetics) { this.cosmetics = cosmetics; }

		private ItemWorth.Breakdown breakdown(InventoryDecoder.Stack stack) {
			return items.computeIfAbsent(stack, key -> ItemWorth.breakdown(key, cosmetics));
		}

		private PetWorth.PetQuote quote(JsonObject pet) {
			return pets.computeIfAbsent(pet, key -> PetWorth.quote(key, cosmetics));
		}
	}

	private static NetworthBreakdown calculate(
		JsonObject member, JsonObject profileRoot, JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> categories, boolean includeCosmetics,
		NetworthMode.SoulboundFilter filter, Valuations valuations
	) {
		NetworthData.ensureLoaded();
		if (member == null) {
			return NetworthBreakdown.empty("No profile member");
		}
		if (filter == null) {
			filter = NetworthMode.SoulboundFilter.ALL;
		}
		if (categories == null) {
			categories = InventoryDecoder.parseCategories(member, museumMember);
		}

		List<NetworthBreakdown.Line> lines = new ArrayList<>();
		double total = 0;
		int incompleteItems = 0;
		int partialItems = 0;
		int estimatedItems = 0;
		var liveUuids = new java.util.HashSet<String>();
		for (var entry : categories.entrySet()) if (!"museum".equals(entry.getKey())) {
			for (var stack : entry.getValue()) {
				String uuid = NbtAttrs.string(stack.extraAttributes(), "uuid");
				if (uuid != null && !uuid.isBlank()) liveUuids.add(uuid.replace("-", "").toLowerCase(Locale.ROOT));
			}
		}
		var museumUuids = new java.util.HashSet<String>();

		for (var entry : categories.entrySet()) {
			if ("pets".equals(entry.getKey())) {
				continue;
			}
			boolean museumCategory = "museum".equals(entry.getKey());
			boolean sacksCategory = "sacks".equals(entry.getKey());
			double sum = 0;
			List<NetworthBreakdown.ItemLine> items = new ArrayList<>();
			for (InventoryDecoder.Stack stack : entry.getValue()) {
				if (museumCategory) {
					String uuid = NbtAttrs.string(stack.extraAttributes(), "uuid");
					if (uuid != null && !uuid.isBlank()) {
						uuid = uuid.replace("-", "").toLowerCase(Locale.ROOT);
						if (liveUuids.contains(uuid) || !museumUuids.add(uuid)) continue;
					}
				}
				boolean soulbound = stack.soulbound() || museumCategory;
				if (!filter.accepts(soulbound)) {
					continue;
				}
				ItemWorth.Breakdown value = valuations == null || soulbound ? ItemWorth.breakdown(stack, includeCosmetics) : valuations.breakdown(stack);
				if (value.missingBase()) incompleteItems++;
				else if (value.missingComponents()) partialItems++;
				if (value.coverage() == ItemWorth.Coverage.ESTIMATED) estimatedItems++;
				double worth = value.total();
				if (worth <= 0) {
					continue;
				}
				sum += worth;
				items.add(new NetworthBreakdown.ItemLine(
					stack.id(),
					sacksCategory ? prettyItem(stack.id()) : itemLabel(stack),
					Math.max(0L, stack.count()),
					worth
				));
			}
			if (sum > 0) {
				items.sort((a, b) -> Double.compare(b.value(), a.value()));
				lines.add(new NetworthBreakdown.Line(entry.getKey(), sum, items));
				total += sum;
			}
		}

		List<NetworthBreakdown.ItemLine> petItems = new ArrayList<>();
		PetTotals petTotals = petsValue(member, includeCosmetics, filter, petItems, valuations);
		double pets = petTotals.value();
		if (pets > 0) {
			petItems.sort((a, b) -> Double.compare(b.value(), a.value()));
			lines.add(new NetworthBreakdown.Line("pets", pets, petItems));
			total += pets;
		}

		if (filter.includesLiquid()) {
			double purse = purse(member);
			double bank = bank(profileRoot, member);
			if (purse > 0) {
				lines.add(new NetworthBreakdown.Line("purse", purse));
				total += purse;
			}
			if (bank > 0) {
				lines.add(new NetworthBreakdown.Line("bank", bank));
				total += bank;
			}
		}

		String note = "";
		boolean inventoryAvailable = InventoryDecoder.hasInventoryApi(member);
		boolean museumIncluded = museumMember != null || !categories.getOrDefault("museum", List.of()).isEmpty();
		if (!inventoryAvailable) {
			note = "Inventory data unavailable. Only visible data is included.";
		} else if (filter.accepts(true) && !museumIncluded) {
			note = "Museum values are included after opening Museum.";
		}
		if (incompleteItems > 0 || petTotals.unpriced() > 0 || partialItems > 0) note = (note.isBlank() ? "" : note + " ")
			+ incompleteItems + " item stacks and " + petTotals.unpriced() + " pets have unresolved base prices; "
			+ partialItems + " item stacks have missing optional components; networth is partial.";
		var essence = dev.vy.betterpv.client.data.EssenceBalances.read(member);
		if (filter.accepts(false) && (!essence.containsKey("FOSSIL") || !essence.containsKey("FOREST"))) {
			note += (note.isBlank() ? "" : " ") + "Some essence balances are unavailable from API; networth is partial.";
		}
		if (estimatedItems > 0) note += " " + estimatedItems + " item stacks use estimated prices.";
		lines.sort((a, b) -> Double.compare(b.value(), a.value()));
		return new NetworthBreakdown(total, lines, note);
	}

	private record PetTotals(double value, int unpriced) {}
	private static PetTotals petsValue(
		JsonObject member,
		boolean includeCosmetics,
		NetworthMode.SoulboundFilter filter,
		List<NetworthBreakdown.ItemLine> items,
		Valuations valuations
	) {
		JsonObject petsData = obj(member.get("pets_data"));
		JsonArray pets = petsData != null && petsData.has("pets") && petsData.get("pets").isJsonArray()
			? petsData.getAsJsonArray("pets")
			: (member.has("pets") && member.get("pets").isJsonArray() ? member.getAsJsonArray("pets") : null);
		if (pets == null) {
			return new PetTotals(0, 0);
		}
		double total = 0;
		int unpriced = 0;
		for (JsonElement element : pets) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject pet = element.getAsJsonObject();
			boolean soulbound = PetWorth.isSoulbound(pet);
			if (!filter.accepts(soulbound)) {
				continue;
			}
			PetWorth.PetQuote quote = valuations == null || soulbound ? PetWorth.quote(pet, includeCosmetics) : valuations.quote(pet);
			if (!quote.complete()) unpriced++;
			double worth = quote.value();
			total += worth;
			if (worth > 0) {
				String type = pet.has("type") && pet.get("type").isJsonPrimitive() ? pet.get("type").getAsString() : "";
				String tier = pet.has("tier") && pet.get("tier").isJsonPrimitive() ? pet.get("tier").getAsString() : "";
				String label = (tier.isBlank() ? "" : prettyItem(tier) + " ") + prettyItem(type);
				items.add(new NetworthBreakdown.ItemLine(type, label, 1L, worth));
			}
		}
		return new PetTotals(total, unpriced);
	}

	private static String itemLabel(InventoryDecoder.Stack stack) {
		String name = stack.displayName();
		if (name != null && !name.isBlank()) {
			String plain = name.replaceAll("§.", "").trim();
			if (!plain.isBlank()) {
				return plain;
			}
		}
		return prettyItem(stack.id());
	}

	public static double purse(JsonObject member) {
		JsonObject currencies = obj(member.get("currencies"));
		if (currencies != null) {
			Double purse = num(currencies.get("coin_purse"));
			if (purse != null) {
				return purse;
			}
			Double alt = num(currencies.get("purse"));
			if (alt != null) {
				return alt;
			}
		}
		Double direct = num(member.get("coin_purse"));
		return direct == null ? 0 : direct;
	}

	public static double bank(JsonObject profileRoot) {
		return bank(profileRoot, null);
	}

	/** Distinct personal and co-op accounts, each included once. */
	public static double bank(JsonObject profileRoot, JsonObject member) {
		Double coop = coopBankBalance(profileRoot);
		Double personal = personalBankBalance(member);
		return (coop == null ? 0 : coop) + (personal == null ? 0 : personal);
	}

	public static Double coopBankBalance(JsonObject profileRoot) {
		JsonObject banking = obj(profileRoot == null ? null : profileRoot.get("banking"));
		return validBalance(banking == null ? null : num(banking.get("balance")));
	}

	public static Double personalBankBalance(JsonObject member) {
		JsonObject profile = obj(member == null ? null : member.get("profile"));
		return validBalance(profile == null ? null : num(profile.get("bank_account")));
	}

	private static Double validBalance(Double balance) { return balance != null && Double.isFinite(balance) ? Math.max(0, balance) : null; }

	private static JsonObject obj(JsonElement element) {
		return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
	}

	private static Double num(JsonElement element) {
		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			return null;
		}
		return element.getAsDouble();
	}

	private static String prettyItem(String id) {
		if (id == null || id.isBlank()) {
			return "?";
		}
		String[] parts = id.toLowerCase(Locale.ROOT).replace('-', '_').split("_");
		StringBuilder sb = new StringBuilder();
		for (String part : parts) {
			if (part.isBlank()) {
				continue;
			}
			if (!sb.isEmpty()) {
				sb.append(' ');
			}
			sb.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) {
				sb.append(part.substring(1));
			}
		}
		return sb.toString();
	}
}
