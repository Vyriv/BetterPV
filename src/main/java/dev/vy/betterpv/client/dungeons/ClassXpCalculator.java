package dev.vy.betterpv.client.dungeons;

import dev.vy.betterpv.client.data.DungeonSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ClassXpCalculator {
	private static final double OFF_CLASS_RATE = 0.25;

	public record FloorEstimate(String id, String label, boolean master, long xpPerRun, long runsNeeded, long completions) {}

	public record Result(String classId, String className, int currentLevel, float xpNeeded,
		int targetLevel, List<FloorEstimate> floors, String modsLabel) {}

	public record ClassRuns(String classId, String className, int currentLevel, long selectedRuns) {}

	public record AverageResult(int targetLevel, String floorLabel, long totalRuns, List<ClassRuns> classes,
		String modsLabel, boolean timedOut, List<FloorEstimate> floors) {}

	private ClassXpCalculator() {}

	public static Result calculate(DungeonSnapshot data, ClassLevelQuery.Parsed query) {
		return calculate(data, query, new DungeonXpSettings(data));
	}

	public static Result calculate(DungeonSnapshot data, ClassLevelQuery.Parsed query, DungeonXpSettings settings) {
		if (query == null || query.classAverage()) return null;
		var clazz = data.classes().stream().filter(c -> c.id().equals(query.classId())).findFirst().orElse(null);
		int target = Math.clamp(query.targetLevel(), 1, CataXpMath.maxLevel());
		float needed = CataXpMath.xpNeeded(clazz == null ? 0 : clazz.xp(), target);
		List<FloorEstimate> estimates = new ArrayList<>();
		if (needed > 0) {
			for (var floor : DungeonXpData.floors()) {
				if (!DungeonRunXp.eligible(data, floor)) continue;
				long clears = DungeonRunXp.completions(data, floor);
				long runs = DungeonRunXp.runs(needed, DungeonRunXp.temporaryRuns(clears, settings),
					run -> DungeonRunXp.classXp(floor, query.classId(), clears, run, settings));
				long first = Math.round(DungeonRunXp.classXp(floor, query.classId(), clears, 0, settings));
				estimates.add(new FloorEstimate(floor.id(), floor.label(), floor.master(), first, runs, clears));
			}
		}
		estimates.sort(Comparator.comparingLong(FloorEstimate::xpPerRun).reversed()
			.thenComparing(FloorEstimate::label));
		return new Result(query.classId(), query.displayName(), clazz == null ? 0 : clazz.level(), needed,
			target, List.copyOf(estimates.subList(0, Math.min(5, estimates.size()))), "");
	}

	public static AverageResult calculateAverage(DungeonSnapshot data, int targetLevel) {
		return calculateAverage(data, targetLevel, new DungeonXpSettings(data));
	}

	/** Plans for a party covering all five classes, with each class reaching the target. */
	public static AverageResult calculateAverage(DungeonSnapshot data, int targetLevel, DungeonXpSettings settings) {
		int target = Math.clamp(targetLevel, 1, CataXpMath.SOFT_CAP);
		float targetXp = CataXpMath.xpForLevel(target);
		var classes = data.classes();
		if (classes.isEmpty()) return new AverageResult(target, "-", 0, List.of(), "Class data unavailable", false, List.of());

		List<FloorEstimate> estimates = new ArrayList<>();
		long best = 0;
		double bestRate = -1;
		String bestFloor = "-";
		long[] bestCounts = new long[classes.size()];
		for (var floor : DungeonXpData.floors()) {
			if (!DungeonRunXp.eligible(data, floor)) continue;
			long clears = DungeonRunXp.completions(data, floor);
			int temporary = DungeonRunXp.temporaryRuns(clears, settings);
			double[] remaining = new double[classes.size()];
			double[] steady = new double[classes.size()];
			long[] selected = new long[classes.size()];
			double sumRate = 0;
			for (int i = 0; i < classes.size(); i++) {
				remaining[i] = Math.max(0, targetXp - classes.get(i).xp());
				steady[i] = Math.max(1, Math.round(DungeonRunXp.classXp(floor, classes.get(i).id(), clears, temporary, settings)));
				sumRate += steady[i];
			}

			// Spend the short-lived bonuses on the class requiring the most steady runs.
			int run = 0;
			for (; run < temporary; run++) {
				int neediest = -1;
				double largest = 0;
				for (int i = 0; i < remaining.length; i++) {
					if (remaining[i] / steady[i] > largest) {
						largest = remaining[i] / steady[i];
						neediest = i;
					}
				}
				if (neediest < 0) break;
				selected[neediest]++;
				for (int i = 0; i < remaining.length; i++) {
					double rate = DungeonRunXp.classXp(floor, classes.get(i).id(), clears, run, settings);
					remaining[i] -= Math.round(rate * (i == neediest ? 1 : OFF_CLASS_RATE));
				}
			}

			long tail = steadyPlan(remaining, steady, selected);
			long total = run + tail;
			estimates.add(new FloorEstimate(floor.id(), floor.label(), floor.master(), 0, total, clears));
			if (sumRate > bestRate) {
				bestRate = sumRate;
				best = total;
				bestFloor = floor.label();
				bestCounts = selected;
			}
		}
		sort(estimates);
		List<ClassRuns> breakdown = new ArrayList<>();
		if (bestRate >= 0) {
			for (int i = 0; i < classes.size(); i++) {
				var clazz = classes.get(i);
				breakdown.add(new ClassRuns(clazz.id(), ClassLevelQuery.displayName(clazz.id()), clazz.level(), bestCounts[i]));
			}
		}
		return new AverageResult(target, bestFloor, best, List.copyOf(breakdown),
			"Assumes a party with all 5 classes", false, List.copyOf(estimates));
	}

	private static long steadyPlan(double[] remaining, double[] steady, long[] selected) {
		long hi = 0;
		for (int i = 0; i < remaining.length; i++) hi += (long) Math.ceil(Math.max(0, remaining[i]) / steady[i]);
		long lo = 0;
		while (lo < hi) {
			long mid = lo + (hi - lo) / 2;
			long needed = 0;
			for (int i = 0; i < remaining.length; i++) needed += selectedNeeded(remaining[i], steady[i], mid);
			if (needed <= mid) hi = mid;
			else lo = mid + 1;
		}
		long assigned = 0;
		for (int i = 0; i < remaining.length; i++) {
			long count = selectedNeeded(remaining[i], steady[i], lo);
			selected[i] += count;
			assigned += count;
		}
		selected[0] += lo - assigned;
		return lo;
	}

	private static long selectedNeeded(double remaining, double rate, long runs) {
		double off = Math.round(rate * OFF_CLASS_RATE);
		return (long) Math.ceil(Math.max(0, remaining - runs * off) / (rate - off));
	}

	private static void sort(List<FloorEstimate> estimates) {
		estimates.sort(Comparator.comparingLong(FloorEstimate::runsNeeded)
			.thenComparing(Comparator.comparingLong(FloorEstimate::xpPerRun).reversed()));
	}

	/** Verified S+ model at a score of 300 and full milestone. Event bonus is additive for Class XP. */
	public static double classXpPerRun(double baseXp, int hecatombLevel, double scarfBonus,
		double graduateBonus, double essenceBonus, double mayorXpFactor, double globalBoost) {
		double boosts = 1.1 + 2 * DungeonXpData.hecatombBonus(hecatombLevel) + Math.max(0, scarfBonus)
			+ Math.max(0, graduateBonus) + Math.max(0, essenceBonus) + Math.max(0, globalBoost);
		return baseXp * boosts * (mayorXpFactor > 0 ? mayorXpFactor : 1);
	}
}
