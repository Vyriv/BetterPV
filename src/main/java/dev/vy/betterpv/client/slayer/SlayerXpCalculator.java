package dev.vy.betterpv.client.slayer;

import com.google.gson.JsonArray;
import dev.vy.betterpv.client.data.Leveling;
import dev.vy.betterpv.client.data.RepoData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

public final class SlayerXpCalculator {
	private static final int[] QUEST_COSTS = { 2_000, 7_500, 20_000, 50_000, 100_000 };
	private static final int[] BLAZE_QUEST_COSTS = { 10_000, 25_000, 60_000, 150_000 };
	private static final int[] VAMPIRE_QUEST_COSTS = { 2_000, 4_000, 5_000, 7_000, 10_000 };

	public static int baseQuestCost(String slayerId, int tier) {
		int[] costs = switch (slayerId) {
			case "blaze" -> BLAZE_QUEST_COSTS;
			case "vampire" -> VAMPIRE_QUEST_COSTS;
			default -> QUEST_COSTS;
		};
		if ("enderman".equals(slayerId) && tier > 4) return 0;
		return tier > 0 && tier <= costs.length ? costs[tier - 1] : 0;
	}

	private SlayerXpCalculator() {
	}

	public record TierLine(int tier, long bosses, long cost, int color) {
	}

	public record Result(
		String slayerId,
		String slayerName,
		String bossName,
		Item item,
		int currentLevel,
		int targetLevel,
		float xpNeeded,
		List<TierLine> tiers,
		SlayerMayorMods mods
	) {
	}

	public static int maxLevel(String slayerId) {
		if ("vampire".equalsIgnoreCase(slayerId)) {
			return 5;
		}
		JsonArray table = RepoData.slayerXp(slayerId);
		if (table == null || table.isEmpty()) {
			return 9;
		}
		return Math.min(9, table.size());
	}

	public static Result calculate(
		String slayerId,
		String slayerName,
		float currentXp,
		int currentLevel,
		int targetLevel,
		SlayerMayorMods mods
	) {
		String id = slayerId == null ? "" : slayerId.toLowerCase(Locale.ROOT);
		SlayerMayorMods used = mods == null ? SlayerMayorMods.none() : mods;
		int max = maxLevel(id);
		int target = Math.max(1, Math.min(max, targetLevel));
		JsonArray table = RepoData.slayerXp(id);
		float needXp = Math.max(0F, Leveling.xpRequiredForLevel(table, target, true) - Math.max(0F, currentXp));
		JsonArray bossXp = RepoData.slayerBossXp(id);
		int highest = RepoData.slayerHighestTier(id);
		double xpMult = used.xpMultiplier();
		double priceMult = used.priceMultiplier();
		List<TierLine> lines = new ArrayList<>();
		int limit = Math.max(1, Math.min(highest, QUEST_COSTS.length));
		if (bossXp != null) {
			limit = Math.min(limit, bossXp.size());
		}
		for (int i = 0; i < limit; i++) {
			int cost = baseQuestCost(id, i + 1);
			if (cost == 0) break;
			float baseXp = bossXp == null ? 0F : bossXp.get(i).getAsFloat();
			float perBoss = (float) (baseXp * xpMult);
			long bosses = 0L;
			if (needXp > 0F && perBoss > 0F) {
				bosses = (long) Math.ceil(needXp / perBoss);
			}
			long questCost = Math.round(bosses * cost * priceMult);
			lines.add(new TierLine(i + 1, bosses, questCost, tierColor(i)));
		}
		return new Result(
			id,
			slayerName == null ? "" : slayerName,
			bossName(id),
			item(id),
			Math.max(0, currentLevel),
			target,
			needXp,
			List.copyOf(lines),
			used
		);
	}

	public static String bossName(String slayerId, int tier) {
		return tier == 5 && "wolf".equalsIgnoreCase(slayerId) ? "Packmaster Soul" : bossName(slayerId);
	}

	public static String bossName(String slayerId) {
		return switch (slayerId == null ? "" : slayerId.toLowerCase(Locale.ROOT)) {
			case "zombie" -> "Revenant Horror";
			case "spider" -> "Tarantula Broodfather";
			case "wolf" -> "Sven Packmaster";
			case "enderman" -> "Voidgloom Seraph";
			case "blaze" -> "Inferno Demonlord";
			case "vampire" -> "Riftstalker Bloodfiend";
			default -> "Slayer";
		};
	}

	public static Item item(String slayerId) {
		return switch (slayerId == null ? "" : slayerId.toLowerCase(Locale.ROOT)) {
			case "zombie" -> Items.ROTTEN_FLESH;
			case "spider" -> Items.STRING;
			case "wolf" -> Items.BONE;
			case "enderman" -> Items.ENDER_PEARL;
			case "blaze" -> Items.BLAZE_POWDER;
			case "vampire" -> Items.REDSTONE;
			default -> Items.PAPER;
		};
	}

	private static int tierColor(int index) {
		return switch (index) {
			case 0 -> 0xFF55FF55;
			case 1 -> 0xFFFFFF55;
			case 2 -> 0xFFFF5555;
			case 3 -> 0xFFAA0000;
			default -> 0xFFAA00AA;
		};
	}
}
