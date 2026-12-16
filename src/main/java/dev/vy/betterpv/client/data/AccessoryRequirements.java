package dev.vy.betterpv.client.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Locale;

final class AccessoryRequirements {
	private static final List<String> TROPHY_TIERS = List.of("BRONZE", "SILVER", "GOLD", "DIAMOND");

	private AccessoryRequirements() {
	}

	/** A missing or unsupported requirement is insufficient evidence to disable an accessory. */
	static boolean hasUnmetRequirement(JsonObject definition, JsonObject member) {
		JsonElement requirements = field(definition, "requirements");
		if (member == null || requirements == null || !requirements.isJsonArray()) return false;
		for (JsonElement entry : requirements.getAsJsonArray()) {
			JsonObject requirement = Leveling.obj(entry);
			boolean unmet = switch (key(field(requirement, "type"))) {
				case "SLAYER" -> slayerUnmet(requirement, member);
				case "HEART_OF_THE_MOUNTAIN" -> hotmUnmet(requirement, member);
				case "TROPHY_FISHING" -> trophyUnmet(requirement, member);
				case "MELODY_HAIR" -> melodyUnmet(member);
				default -> false;
			};
			if (unmet) return true;
		}
		return false;
	}

	private static boolean slayerUnmet(JsonObject requirement, JsonObject member) {
		String boss = key(requirement.get("slayer_boss_type")).toLowerCase(Locale.ROOT);
		JsonObject progress = Leveling.slayerBossObject(member, boss);
		return belowXpRequirement(RepoData.slayerXp(boss), requirement.get("level"), field(progress, "xp"), true);
	}

	private static boolean hotmUnmet(JsonObject requirement, JsonObject member) {
		JsonObject tree = object(member, "skill_tree");
		JsonElement xp = field(object(tree, "experience"), "mining");
		if (xp == null) xp = field(object(member, "mining_core"), "experience");
		JsonElement table = field(RepoData.leveling(), "HOTM");
		return table != null && table.isJsonArray()
			&& belowXpRequirement(table.getAsJsonArray(), requirement.get("tier"), xp, false);
	}

	private static boolean belowXpRequirement(JsonArray table, JsonElement required, JsonElement experience, boolean cumulative) {
		Double level = finiteNonnegative(required);
		Double xp = finiteNonnegative(experience);
		return table != null && level != null && level >= 1 && level <= table.size() && level == Math.rint(level)
			&& xp != null && xp < Leveling.xpRequiredForLevel(table, level.intValue(), cumulative);
	}

	private static boolean trophyUnmet(JsonObject requirement, JsonObject member) {
		JsonObject progress = switch (key(requirement.get("trophy_type"))) {
			case "LAVA" -> object(member, "trophy_fish");
			case "FROG" -> {
				JsonObject frogs = object(member, "trophy_frog");
				yield frogs == null ? object(member, "trophy_frogs") : frogs;
			}
			default -> null;
		};
		int required = TROPHY_TIERS.indexOf(key(requirement.get("reward"))) + 1;
		JsonElement rewards = field(progress, "rewards");
		if (required == 0 || rewards == null || !rewards.isJsonArray()) return false;
		for (JsonElement reward : rewards.getAsJsonArray()) {
			Double number = finiteNonnegative(reward);
			int rank = number != null && number <= TROPHY_TIERS.size() && number == Math.rint(number)
				? number.intValue() : TROPHY_TIERS.indexOf(key(reward)) + 1;
			if (rank == 0 || rank >= required) return false;
		}
		return true;
	}

	private static boolean melodyUnmet(JsonObject member) {
		JsonObject foraging = object(member, "foraging");
		JsonObject songs = object(foraging, "songs");
		JsonObject legacy = object(object(member, "quests"), "harp_quest");
		// A positive claim in any exposed shape takes precedence over an older false flag.
		boolean unclaimed = false;
		for (JsonObject harp : new JsonObject[] {object(songs, "harp"), object(foraging, "harp"), songs, legacy}) {
			JsonElement claimed = field(harp, "claimed_talisman");
			if (claimed == null || !claimed.isJsonPrimitive() || !claimed.getAsJsonPrimitive().isBoolean()) continue;
			if (claimed.getAsBoolean()) return false;
			unclaimed = true;
		}
		return unclaimed;
	}

	private static Double finiteNonnegative(JsonElement element) {
		Double value = Leveling.numDouble(element);
		return value != null && Double.isFinite(value) && value >= 0 ? value : null;
	}

	private static String key(JsonElement element) {
		return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
			? element.getAsString().trim().toUpperCase(Locale.ROOT) : "";
	}

	private static JsonObject object(JsonObject parent, String key) {
		return Leveling.obj(field(parent, key));
	}

	private static JsonElement field(JsonObject object, String key) {
		return object == null ? null : object.get(key);
	}
}
