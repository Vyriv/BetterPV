package dev.vy.betterpv.client.dungeons;

import dev.vy.betterpv.client.data.DungeonSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class CataXpCalculator {
	public record FloorEstimate(String id, String label, boolean master, long xpPerRun, long runsNeeded, long completions) {}

	public record Result(float xpNeeded, int targetLevel, List<FloorEstimate> floors, String mayorLabel) {}

	private CataXpCalculator() {}

	public static Result calculate(DungeonSnapshot data, int targetLevel) {
		return calculate(data, targetLevel, new DungeonXpSettings(data));
	}

	public static Result calculate(DungeonSnapshot data, int targetLevel, DungeonXpSettings settings) {
		int target = Math.clamp(targetLevel, 1, CataXpMath.maxLevel());
		float needed = CataXpMath.xpNeeded(data.cataXp(), target);
		List<FloorEstimate> estimates = new ArrayList<>();
		if (needed > 0) {
			for (var floor : DungeonXpData.floors()) {
				if (!DungeonRunXp.eligible(data, floor)) continue;
				long clears = DungeonRunXp.completions(data, floor);
				int variable = DungeonRunXp.temporaryRuns(clears, settings);
				if (settings.value(DungeonXpSettings.Modifier.COMPLETIONS) > 0) {
					variable = Math.max(variable, (int) Math.max(0, DungeonRunXp.completionCap(floor) - clears));
				}
				long runs = DungeonRunXp.runs(needed, variable, run -> DungeonRunXp.cata(floor, clears, run, settings));
				long first = Math.round(DungeonRunXp.cata(floor, clears, 0, settings));
				estimates.add(new FloorEstimate(floor.id(), floor.label(), floor.master(), first, runs, clears));
			}
		}
		estimates.sort(Comparator.comparingLong(FloorEstimate::xpPerRun).reversed()
			.thenComparing(FloorEstimate::label));
		return new Result(needed, target, List.copyOf(estimates.subList(0, Math.min(5, estimates.size()))), data.mayorName());
	}
}
