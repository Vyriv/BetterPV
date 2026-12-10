package dev.vy.betterpv.client.gui.bestiary;

import dev.vy.betterpv.client.data.BestiarySnapshot;
import dev.vy.betterpv.client.data.SkyBlockSymbols;
import java.util.ArrayList;
import java.util.List;

/** Cumulative family rewards, based on the Wiki's Bestiary Rewards Table. */
final class BestiaryBonuses {
	private static final int[] HUNTING_COMBAT = {0, 2, 4, 6, 8, 10, 13, 16, 19, 22, 25};

	enum Stat {
		STRENGTH("Strength", 0xE00D, 0xFFFF5555, ""),
		MAGIC_FIND("Magic Find", 0xE01A, 0xFF55FFFF, ""),
		HUNTING_FORTUNE("Hunting Fortune", 0xE05B, 0xFF55FF55, ""),
		FARMING_FORTUNE("Farming Fortune", 0xE051, 0xFFFFAA00, ""),
		COINS("Bonus coins", 0, 0xFFFFAA00, "%"),
		ORBS("Experience orbs", 0, 0xFF55FF55, ""),
		HUNTING_XP("Hunting XP", 0, 0xFF55FFFF, "%"),
		SKYBLOCK_XP("SkyBlock XP", 0, 0xFF55FFFF, "");

		final String label;
		final int color;
		final String suffix;
		final String symbol;

		Stat(String label, int icon, int color, String suffix) {
			this.label = label;
			this.color = color;
			this.suffix = suffix;
			this.symbol = icon == 0 ? "" : " " + SkyBlockSymbols.glyph(icon);
		}

		String value(int tenths) {
			String fraction = tenths % 10 == 0 ? "" : "." + tenths % 10;
			return "+" + tenths / 10 + fraction + this.suffix + this.symbol;
		}
	}

	private enum Table {
		COMBAT(25, Stat.STRENGTH, Stat.MAGIC_FIND, Stat.COINS),
		GARDEN(15, Stat.FARMING_FORTUNE, Stat.COINS),
		HUNTING(10, Stat.HUNTING_FORTUNE, Stat.HUNTING_XP),
		HUNTING_COMBAT(10, Stat.STRENGTH, Stat.MAGIC_FIND, Stat.HUNTING_XP),
		HUNTING_COINS(5, Stat.HUNTING_FORTUNE, Stat.COINS);

		final int tiers;
		final Stat[] stats;

		Table(int tiers, Stat... stats) {
			this.tiers = tiers;
			this.stats = stats;
		}

		int tenths(Stat stat, int tier) {
			return switch (stat) {
				case STRENGTH, MAGIC_FIND -> 10 * (this == HUNTING_COMBAT
					? BestiaryBonuses.HUNTING_COMBAT[tier] : 3 * tier);
				case HUNTING_FORTUNE, SKYBLOCK_XP -> 10 * tier;
				case FARMING_FORTUNE -> 4 * tier;
				case COINS -> 20 * tier + (this == COMBAT && (tier == 7 || tier == 8) ? 20 : 0);
				case HUNTING_XP -> 100 * tier;
				case ORBS -> 5 * tier;
			};
		}
	}

	record Reward(Stat stat, int current, int maximum, int nextGain) {}

	private BestiaryBonuses() {}

	static List<Reward> forFamily(BestiarySnapshot.FamilyProgress progress) {
		return atTier(progress, progress.tier());
	}

	static List<Reward> atTier(BestiarySnapshot.FamilyProgress progress, int tier) {
		var family = progress.family();
		var table = switch (BestiaryMobRenders.familyKey(family)) {
			case "foraging_3/beeheemoth_158", "foraging_3/parched_58" -> Table.HUNTING_COMBAT;
			case "foraging_3/queen_ant_69", "lotus_atoll/sea_shine_12", "lotus_atoll/tewtil_10" -> Table.HUNTING_COINS;
			default -> family.categoryId().equals("garden") ? Table.GARDEN
				: switch (family.bracketType()) {
					case "CRITTERS" -> Table.HUNTING;
					case "" -> Table.COMBAT;
					default -> null;
				};
		};
		if (table == null || progress.tiersMax() <= 0 || progress.tiersMax() > table.tiers) return List.of();
		int max = progress.tiersMax();
		int current = Math.clamp(tier, 0, max);
		var rewards = new ArrayList<Reward>(table.stats.length + 2);
		for (Stat stat : table.stats) rewards.add(reward(table, stat, current, max));
		rewards.add(reward(table, Stat.ORBS, current, max));
		rewards.add(reward(table, Stat.SKYBLOCK_XP, current, max));
		return List.copyOf(rewards);
	}

	private static Reward reward(Table table, Stat stat, int current, int max) {
		int earned = table.tenths(stat, current);
		int next = current == max ? -1 : table.tenths(stat, current + 1) - earned;
		return new Reward(stat, earned, table.tenths(stat, max), next);
	}
}
