package dev.vy.betterpv.client.networth;

import com.google.gson.JsonObject;
import dev.vy.betterpv.client.price.ItemPricer;
import dev.vy.betterpv.client.price.NetworthPrices;
import dev.vy.betterpv.client.price.EconomicClassifier;
import dev.vy.pricing.PricingClient;
import com.google.gson.JsonNull;
import java.util.function.Function;
import java.util.List;
import java.util.Map;

public final class PetWorth {
	private PetWorth() {
	}

	public static int level(JsonObject pet) {
		return levelInfo(pet).level();
	}

	public static LevelInfo levelInfo(JsonObject pet) {
		if (pet == null || !pet.has("type") || !pet.has("tier") || !pet.has("exp")) {
			return new LevelInfo(1, 100, 0, 0, 0, 0, 0f);
		}
		String type = pet.get("type").getAsString();
		String tier = pet.get("tier").getAsString();
		double exp = pet.get("exp").getAsDouble();
		String heldItem = pet.has("heldItem") && !pet.get("heldItem").isJsonNull() ? pet.get("heldItem").getAsString() : null;
		List<String> tiers = NetworthData.tiers();
		int tierIndex = Math.max(0, tiers.indexOf(tier));
		boolean tierBoost = "PET_ITEM_TIER_BOOST".equals(heldItem);
		int boostedIndex = Math.min(tiers.size() - 1, tierIndex + (tierBoost ? 1 : 0));
		return getPetLevel(type, tiers.get(boostedIndex), exp);
	}

	public record LevelInfo(
		int level,
		int maxLevel,
		double exp,
		double xpMax,
		double xpIntoLevel,
		double xpToNext,
		float progressToNext
	) {
	}

	public static boolean isSoulbound(JsonObject pet) {
		if (pet == null) {
			return false;
		}
		if (pet.has("soulbound") && pet.get("soulbound").isJsonPrimitive() && pet.get("soulbound").getAsBoolean()) {
			return true;
		}
		if (!pet.has("type") || pet.get("type").isJsonNull()) {
			return false;
		}
		return NetworthData.soulboundPets().contains(pet.get("type").getAsString());
	}

	public static double value(JsonObject pet) {
		return value(pet, true);
	}

	public static double value(JsonObject pet, boolean includeCosmetics) {
		return quote(pet, includeCosmetics).value();
	}

	public record PetQuote(double value, boolean complete, boolean estimated) {
		public PetQuote(double value, boolean complete) { this(value, complete, false); }
		public ItemWorth.Coverage coverage() {
			return !complete ? (value > 0 ? ItemWorth.Coverage.PARTIAL : ItemWorth.Coverage.UNAVAILABLE)
				: value == 0 ? ItemWorth.Coverage.KNOWN_ZERO : estimated ? ItemWorth.Coverage.ESTIMATED : ItemWorth.Coverage.VALUED;
		}
	}

	public static PetQuote quote(JsonObject pet, boolean includeCosmetics) {
		if (pet == null || !pet.has("type") || !pet.has("tier") || !pet.has("exp")) {
			return new PetQuote(0, false);
		}
		String type = pet.get("type").getAsString();
		String tier = pet.get("tier").getAsString();
		double exp = pet.get("exp").getAsDouble();
		String skin = pet.has("skin") && !pet.get("skin").isJsonNull() ? pet.get("skin").getAsString() : null;
		String heldItem = pet.has("heldItem") && !pet.get("heldItem").isJsonNull() ? pet.get("heldItem").getAsString() : null;
		int candyUsed = pet.has("candyUsed") ? pet.get("candyUsed").getAsInt() : 0;

		List<String> tiers = NetworthData.tiers();
		int tierIndex = Math.max(0, tiers.indexOf(tier));
		boolean tierBoost = "PET_ITEM_TIER_BOOST".equals(heldItem);
		int boostedIndex = Math.min(tiers.size() - 1, tierIndex + (tierBoost ? 1 : 0));
		String boostedTier = tiers.get(boostedIndex);

		// Price keys use the pet's actual tier (SkyHelper); XP table uses boosted tier.
		String basePetId = tier + "_" + type;
		boolean useSkin = includeCosmetics && skin != null && !skin.isBlank();
		String petId = basePetId + (useSkin ? "_SKINNED_" + skin : "");

		LevelInfo level = getPetLevel(type, boostedTier, exp);
		String prefix = useSkin ? petId : basePetId;
		boolean zeroPolicy = EconomicClassifier.zeroBasePet(type);
		double basePrice = zeroPolicy ? 0 : estimatePet(prefix, level, ItemPricer::basePrice);
		boolean hasSkinnedMarket = useSkin && basePrice > 0;
		if (basePrice <= 0 && !zeroPolicy) {
			// SkyHelper anchors are whole-pet comparables. Their upgrades cannot be added again.
			double external = estimatePet(prefix, level, ItemPricer::externalPrice);
			if (external > 0) return new PetQuote(external, true, true);
			if (heldItem != null || candyUsed > 0 || useSkin) {
				JsonObject properties = new JsonObject();
				properties.addProperty("levelBand", levelBand(level.level()));
				properties.add("skin", useSkin ? new com.google.gson.JsonPrimitive(skin) : JsonNull.INSTANCE);
				properties.addProperty("heldItem", heldItem);
				properties.addProperty("candyUsed", candyUsed);
				Double exact = ItemPricer.specializedPrice(PricingClient.variantKey("LVL_" + levelBand(level.level()) + "_" + basePetId, properties));
				if (exact != null) return new PetQuote(exact, true);
			}
			if (useSkin) basePrice = estimatePet(basePetId, level, ItemPricer::basePrice);
			if (basePrice <= 0 && useSkin) {
				double unskinned = estimatePet(basePetId, level, ItemPricer::externalPrice);
				if (unskinned > 0) {
					double skinValue = ItemPricer.price("PET_SKIN_" + skin);
					return new PetQuote(unskinned + skinValue * (isSoulbound(pet) ? NetworthData.worth("soulboundPetSkins", 0.8) : 1), skinValue > 0);
				}
			}
			if (basePrice <= 0 && !isSoulbound(pet) && (includeCosmetics || skin == null)) {
				Double listing = ItemPricer.currentListing("PET-" + type + "-" + tier);
				if (listing != null) return new PetQuote(listing, true, true);
			}
			if (basePrice <= 0) {
				double reference = estimatePet(prefix, level, id -> {
					var price = NetworthPrices.base(id);
					return price == null ? null : price.value();
				});
				// Historical pet anchors remain whole-pet comparables, including their upgrades.
				if (reference > 0) return new PetQuote(reference, true, true);
			}
		}
		boolean acquisitionEstimate = false;
		boolean knownZero = zeroPolicy;
		if (basePrice <= 0 && "GRANDMA_WOLF".equals(type)) {
			// Rusty's replacement cost. https://hypixelskyblock.minecraft.wiki/w/Grandma_Wolf_Pet
			basePrice = 500_000;
			acquisitionEstimate = true;
		} else if (basePrice <= 0 && "RIFT_FERRET".equals(type) && "EPIC".equals(tier)) {
			// George's coin offer, not a made-up conversion from Motes. https://hypixelskyblock.minecraft.wiki/w/George
			basePrice = 50_000;
			acquisitionEstimate = true;
		}
		boolean complete = basePrice > 0 || knownZero;

		double mods = 0;
		if (heldItem != null && !heldItem.isBlank()) {
			var heldReference = NetworthPrices.component(heldItem);
			double heldValue = heldReference == null ? 0 : heldReference.value();
			mods += heldValue * NetworthData.worth("petItem", 1);
			complete &= heldValue > 0;
		}
		boolean soulbound = isSoulbound(pet);
		if (useSkin) {
			double skinItem = ItemPricer.price("PET_SKIN_" + skin);
			if (skinItem > 0) {
				if (soulbound && !hasSkinnedMarket) {
					mods += skinItem * NetworthData.worth("soulboundPetSkins", 0.8);
				} else if (!hasSkinnedMarket) {
					mods += skinItem;
				}
			}
			if (!hasSkinnedMarket && skinItem <= 0) complete = false;
		}
		if (candyUsed > 0 && !NetworthData.blockedCandyPets().contains(type)) {
			double maxPetCandyXp = candyUsed * 1_000_000.0;
			double xpLess = exp - maxPetCandyXp;
			if (xpLess < level.xpMax()) {
				double reduce = basePrice * (1.0 - NetworthData.worth("petCandy", 0.65));
				double maxReduction = level.level() == 100 ? 5_000_000 : 2_500_000;
				mods -= Math.min(reduce, maxReduction);
			}
		}
		return new PetQuote(Math.max(0, basePrice + mods), complete, acquisitionEstimate);
	}

	private static int levelBand(int level) {
		return level == 1 || level == 100 || level == 200 ? level : Math.max(2, level / 10 * 10);
	}

	static double estimatePet(String id, LevelInfo info, Function<String, Double> prices) {
		int level = info.level();
		int band = levelBand(level);
		double comparable = anchor(prices, band, id);
		if (comparable > 0) return comparable;
		int lower = level <= 100 ? 1 : 100;
		int upper = level <= 100 ? 100 : 200;
		double minimum = anchor(prices, lower, id);
		double maximum = anchor(prices, upper, id);
		if (minimum > 0 && maximum > 0) {
			double fraction = (level - lower) / (double) (upper - lower);
			return minimum + (maximum - minimum) * fraction;
		}
		// One observed anchor still values the correct type and rarity. Calling it a level premium would overstate the evidence.
		return minimum > 0 ? minimum : maximum;
	}

	private static double anchor(Function<String, Double> prices, int level, String id) {
		Double value = prices.apply("LVL_" + level + "_" + id);
		return value == null ? 0 : value;
	}

	private static LevelInfo getPetLevel(String type, String tierName, double exp) {
		Map<String, Integer> special = NetworthData.specialLevels();
		int maxPetLevel = special.getOrDefault(type, 100);
		Map<String, Integer> offsets = NetworthData.rarityOffset();
		String offsetTier = "BINGO".equals(type) ? "COMMON" : tierName;
		int offset = offsets.getOrDefault(offsetTier, 0);
		List<Integer> all = NetworthData.petLevels();
		int end = Math.min(all.size(), offset + maxPetLevel - 1);
		List<Integer> petLevels = all.subList(Math.min(offset, all.size()), Math.max(Math.min(offset, all.size()), end));

		int level = 1;
		double totalExp = 0;
		double xpIntoLevel = exp;
		int nextCost = petLevels.isEmpty() ? 0 : petLevels.get(0);
		for (int i = 0; i < maxPetLevel && i < petLevels.size(); i++) {
			int cost = petLevels.get(i);
			if (totalExp + cost > exp) {
				xpIntoLevel = exp - totalExp;
				nextCost = cost;
				break;
			}
			totalExp += cost;
			level++;
			xpIntoLevel = 0;
			nextCost = i + 1 < petLevels.size() ? petLevels.get(i + 1) : 0;
		}
		double xpMax = 0;
		for (int v : petLevels) {
			xpMax += v;
		}
		int capped = Math.min(level, maxPetLevel);
		float progress = capped >= maxPetLevel || nextCost <= 0
			? 1f
			: (float) Math.max(0, Math.min(1, xpIntoLevel / nextCost));
		return new LevelInfo(capped, maxPetLevel, exp, xpMax, xpIntoLevel, nextCost, progress);
	}
}
