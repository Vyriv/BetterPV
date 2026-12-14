package dev.vy.betterpv.client.data;

import java.util.List;
import java.util.Locale;

/** NEU pet item ID suffixes, in repository order. */
public final class PetRarity {
	public static final List<String> TIERS = List.of(
		"COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC", "DIVINE", "SPECIAL", "VERY_SPECIAL"
	);

	private PetRarity() {
	}

	public static int index(String tier) {
		if (tier == null) return 0;
		int index = TIERS.indexOf(tier.toUpperCase(Locale.ROOT));
		return index < 0 ? 4 : index;
	}

	public static String itemId(String type, int index) {
		return type.toUpperCase(Locale.ROOT) + ";" + index;
	}
}
