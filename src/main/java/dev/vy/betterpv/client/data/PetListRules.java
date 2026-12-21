package dev.vy.betterpv.client.data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Which pets the Pets page shows. Networth and other pages still see every pet. */
public final class PetListRules {
	public static final List<String> WISP_LADDER = List.of("DROPLET_WISP", "FROST_WISP", "GLACIAL_WISP", "SUBZERO_WISP");
	private static final Set<String> HIDDEN = Set.of("BINGO");
	private static volatile dev.vy.betterpv.client.neu.NeuRepoCache.PetData lastCatalog;
	private static volatile Set<String> safariOnly = Set.of();

	/** Catalogue scope markers, not saleability: unsellable permanent pets remain collectible. */
	public static synchronized Set<String> safariExclusiveTypes(dev.vy.betterpv.client.neu.NeuRepoCache.PetData data) {
		if (data == lastCatalog) return safariOnly;
		var excluded = new java.util.HashSet<String>();
		for (var entry : data.items().entrySet()) {
			String id = entry.getKey(); int separator = id.lastIndexOf(';');
			if (separator < 1 || !entry.getValue().has("lore")) continue;
			StringBuilder lore = new StringBuilder();
			for (var line : entry.getValue().getAsJsonArray("lore")) lore.append(line.getAsString().replaceAll("\u00a7.", "")).append(' ');
			String text = lore.toString().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
			if (text.contains("safari essence shop") || text.contains("safari-exclusive") || text.contains("only active in the safari"))
				excluded.add(id.substring(0, separator).toUpperCase(Locale.ROOT));
		}
		safariOnly = Set.copyOf(excluded); lastCatalog = data; return safariOnly;
	}

	private static boolean excluded(String type) {
		return HIDDEN.contains(key(type)) || safariExclusiveTypes(dev.vy.betterpv.client.neu.NeuRepoCache.petData()).contains(key(type));
	}

	private PetListRules() {
	}

	public static List<PetSnapshot.Entry> visibleOwned(List<PetSnapshot.Entry> pets) {
		List<PetSnapshot.Entry> out = new ArrayList<>();
		PetSnapshot.Entry bestWisp = null;
		for (PetSnapshot.Entry pet : pets) {
			String type = key(pet.type());
			if (excluded(type)) {
				continue;
			}
			if (wispRank(type) >= 0) {
				if (bestWisp == null || WISP_ORDER.compare(pet, bestWisp) > 0) {
					bestWisp = pet;
				}
				continue;
			}
			out.add(pet);
		}
		if (bestWisp != null) {
			out.add(bestWisp);
		}
		return out;
	}

	/** Whether a pet type the player doesn't own should appear as a "missing" slot. */
	public static boolean showAsMissing(String type, Set<String> ownedTypes) {
		String key = key(type);
		if (excluded(key)) {
			return false;
		}
		int rank = wispRank(key);
		if (rank < 0) {
			return true;
		}
		for (String wisp : WISP_LADDER) {
			if (ownedTypes.contains(wisp)) {
				return false;
			}
		}
		return rank == 0;
	}

	public record Completion(int owned, int maxed, int total) {}

	public static Completion completion(List<PetSnapshot.Entry> pets, List<String> catalog) {
		Set<String> all = new java.util.HashSet<>();
		Set<String> owned = new java.util.HashSet<>();
		Set<String> maxed = new java.util.HashSet<>();
		for (String type : catalog) {
			String species = species(type);
			if (!species.isBlank() && !excluded(species)) {
				all.add(species);
			}
		}
		for (PetSnapshot.Entry pet : pets) {
			String species = species(pet.type());
			if (species.isBlank() || excluded(species)) {
				continue;
			}
			all.add(species);
			owned.add(species);
			if (pet.maxLevel() > 0 && pet.level() >= pet.maxLevel()) {
				maxed.add(species);
			}
		}
		return new Completion(owned.size(), maxed.size(), all.size());
	}

	private static String species(String type) {
		return wispRank(type) >= 0 ? WISP_LADDER.getFirst() : key(type);
	}

	public static int wispRank(String type) {
		return WISP_LADDER.indexOf(key(type));
	}

	// Highest wisp type, then rarity, then XP; uuid keeps duplicates deterministic.
	private static final Comparator<PetSnapshot.Entry> WISP_ORDER = Comparator
		.comparingInt((PetSnapshot.Entry p) -> wispRank(p.type()))
		.thenComparingInt(PetSnapshot.Entry::tierIndex)
		.thenComparingDouble(PetSnapshot.Entry::exp)
		.thenComparing(PetSnapshot.Entry::uuid, Comparator.reverseOrder());

	private static String key(String type) {
		return type == null ? "" : type.toUpperCase(Locale.ROOT);
	}
}
