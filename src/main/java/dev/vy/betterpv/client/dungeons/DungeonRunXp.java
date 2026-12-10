package dev.vy.betterpv.client.dungeons;

import dev.vy.betterpv.client.data.DungeonSnapshot;
import java.util.function.LongToDoubleFunction;

import static dev.vy.betterpv.client.dungeons.DungeonXpSettings.Modifier.*;

final class DungeonRunXp {
	private static final int FIRST_CLEAR_LIMIT = 5;

	private DungeonRunXp() {}

	static long completions(DungeonSnapshot.ModeStats mode, int floor) {
		String id = Integer.toString(floor);
		for (var entry : mode.floors()) {
			if (id.equals(entry.id())) return entry.completions();
		}
		return 0;
	}

	static long completions(DungeonSnapshot data, DungeonXpData.FloorDef floor) {
		return completions(floor.master() ? data.master() : data.normal(), floor.floor());
	}

	static boolean eligible(DungeonSnapshot data, DungeonXpData.FloorDef floor) {
		if (data.cataLevel() < floor.unlockCata()) return false;
		if (floor.floor() == 0) return data.combatLevel() >= 15 || data.cataXp() > 0 || completions(data, floor) > 0;
		if (floor.master() && completions(data.normal(), 7) == 0) return false;
		if (floor.floor() == 1 || completions(data, floor) > 0) return true;
		return completions(floor.master() ? data.master() : data.normal(), floor.floor() - 1) > 0;
	}

	static int completionCap(DungeonXpData.FloorDef floor) {
		if (floor.master() || floor.floor() == 7) return 25;
		return floor.floor() == 6 ? 50 : 75;
	}

	static int temporaryRuns(long clears, DungeonXpSettings mods) {
		int early = mods.value(FIRST_CLEARS) == 0
			? 0 : (int) Math.max(0, FIRST_CLEAR_LIMIT - clears);
		return Math.max(early, mods.value(DAILY));
	}

	static double cata(DungeonXpData.FloorDef floor, long clears, long run, DungeonXpSettings mods) {
		double completion = mods.value(COMPLETIONS) == 0 ? 1
			: 1 + 0.02 * Math.min(completionCap(floor), clears + run);
		double extras = 1;
		if (!floor.master() && floor.floor() > 0 && floor.floor() < 7) {
			int threshold = switch (floor.floor()) {
				case 1 -> 30;
				case 2 -> 40;
				case 3 -> 50;
				case 4 -> 60;
				case 5 -> 70;
				default -> 85;
			};
			extras += (100 - threshold) * mods.value(SECRETS) / 100.0 * 0.005;
		}
		double gear = 1 + mods.value(RING) * DungeonXpData.expertRingBonus()
			+ DungeonXpData.hecatombBonus(mods.value(HECATOMB));
		return floor.baseXp() * gear * completion * extras * limited(clears, run, mods)
			* (1 + mods.value(MAYOR) / 100.0) * (1 + mods.value(EVENT) / 100.0);
	}

	static double classXp(DungeonXpData.FloorDef floor, String id, long clears, long run, DungeonXpSettings mods) {
		double steady = ClassXpCalculator.classXpPerRun(floor.baseXp(), mods.value(HECATOMB),
			mods.value(SCARF) * 0.02, mods.value(GRADUATE) * 0.02, mods.essence(id),
			1 + mods.value(MAYOR) / 100.0, mods.value(EVENT) / 100.0);
		return steady * limited(clears, run, mods);
	}

	private static double limited(long clears, long run, DungeonXpSettings mods) {
		double early = mods.value(FIRST_CLEARS) > 0 && clears + run < FIRST_CLEAR_LIMIT ? 2 : 1;
		return early * (run < mods.value(DAILY) ? 1.4 : 1);
	}

	static long runs(double needed, int variableRuns, LongToDoubleFunction xp) {
		int index = 0;
		while (index < variableRuns && needed > 0) {
			needed -= Math.round(xp.applyAsDouble(index++));
		}
		return index + (long) Math.ceil(Math.max(0, needed) / Math.max(1, Math.round(xp.applyAsDouble(index))));
	}
}
