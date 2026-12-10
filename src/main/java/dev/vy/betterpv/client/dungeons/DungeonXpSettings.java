package dev.vy.betterpv.client.dungeons;

import dev.vy.betterpv.client.data.DungeonSnapshot;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;

public final class DungeonXpSettings {
	public enum Modifier {
		RING("Expert Ring", 1, 1), HECATOMB("Hecatomb", 10, 1), SCARF("Scarf accessory", 3, 1),
		GRADUATE("Catacombs Graduate", 10, 1),
		HEALER("Healer essence", 5, 1), MAGE("Mage essence", 5, 1), BERSERK("Berserk essence", 5, 1),
		ARCHER("Archer essence", 5, 1), TANK("Tank essence", 5, 1),
		MAYOR("Mayor boost", 100, 5), DAILY("Daily bonus runs", 5, 1),
		FIRST_CLEARS("First 5 clears", 1, 1), COMPLETIONS("Floor completions", 1, 1),
		SECRETS("Extra secrets", 100, 5), EVENT("Event bonus", 1000, 5);

		public final String label;
		public final int max;
		public final int step;

		Modifier(String label, int max, int step) {
			this.label = label;
			this.max = max;
			this.step = step;
		}

		public String display(int value) {
			if (value == 0) return "Off";
			return switch (this) {
				case RING, FIRST_CLEARS, COMPLETIONS -> "On";
				case MAYOR, EVENT -> "+" + value + "%";
				case SECRETS -> value + "%";
				default -> Integer.toString(value);
			};
		}
	}

	private final EnumMap<Modifier, Integer> defaults = new EnumMap<>(Modifier.class);
	private final EnumMap<Modifier, Integer> manual = new EnumMap<>(Modifier.class);

	public DungeonXpSettings(DungeonSnapshot data) {
		updateDetected(data);
	}

	public void updateDetected(DungeonSnapshot data) {
		this.defaults.clear();
		if (data.expertRing()) this.defaults.put(Modifier.RING, 1);
		putPositive(Modifier.HECATOMB, data.hecatombLevel());
		putPositive(Modifier.SCARF, (int) Math.round(data.scarfBonus() * 50));
		putPositive(Modifier.GRADUATE, (int) Math.round(data.catacombsGraduateBonus() * 50));
		for (Modifier perk : List.of(Modifier.HEALER, Modifier.MAGE, Modifier.BERSERK, Modifier.ARCHER, Modifier.TANK)) {
			putPositive(perk, (int) Math.round(data.classEssenceBonus(perk.name().toLowerCase(Locale.ROOT)) * 50));
		}
		if (!data.mayorName().isBlank()) this.defaults.put(Modifier.MAYOR, (int) Math.round((data.mayorFactor() - 1) * 100));
		if (data.dailyBonusRuns() >= 0) this.defaults.put(Modifier.DAILY, data.dailyBonusRuns());
		this.defaults.put(Modifier.FIRST_CLEARS, 1);
		this.defaults.put(Modifier.COMPLETIONS, 1);
	}

	private void putPositive(Modifier modifier, int value) {
		if (value > 0) this.defaults.put(modifier, Math.min(value, modifier.max));
	}

	public int value(Modifier modifier) {
		return this.manual.getOrDefault(modifier, this.defaults.getOrDefault(modifier, 0));
	}

	public void set(Modifier modifier, int value) {
		this.manual.put(modifier, Math.clamp(value, 0, modifier.max));
	}

	public void reset() {
		this.manual.clear();
	}

	public String source(Modifier modifier) {
		if (this.manual.containsKey(modifier)) return "Manual";
		if (modifier == Modifier.FIRST_CLEARS || modifier == Modifier.COMPLETIONS) return "Profile clears";
		if (modifier == Modifier.EVENT || modifier == Modifier.SECRETS) return "Assumed";
		if (!this.defaults.containsKey(modifier)) return "Unverified";
		return switch (modifier) {
			case RING, HECATOMB, SCARF -> "Found gear";
			default -> "Detected";
		};
	}

	public double essence(String classId) {
		return classId == null ? 0 : value(Modifier.valueOf(classId.toUpperCase(Locale.ROOT))) * 0.02;
	}
}
