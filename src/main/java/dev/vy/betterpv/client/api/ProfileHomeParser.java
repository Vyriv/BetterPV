package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.AuctionSnapshot;
import dev.vy.betterpv.client.data.BestiarySnapshot;
import dev.vy.betterpv.client.data.CollectionSnapshot;
import dev.vy.betterpv.client.data.CrimsonSnapshot;
import dev.vy.betterpv.client.data.DungeonSnapshot;
import dev.vy.betterpv.client.data.EventsSnapshot;
import dev.vy.betterpv.client.data.FishingSnapshot;
import dev.vy.betterpv.client.data.ForagingSnapshot;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.GardenSnapshot;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.data.Leveling;
import dev.vy.betterpv.client.data.MiningSnapshot;
import dev.vy.betterpv.client.data.MiscStatsSnapshot;
import dev.vy.betterpv.client.data.PetSnapshot;
import dev.vy.betterpv.client.data.PlayerStatsCalculator;
import dev.vy.betterpv.client.data.PlayerStatsSnapshot;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import dev.vy.betterpv.client.data.RepoData;
import dev.vy.betterpv.client.data.RiftSnapshot;
import dev.vy.betterpv.client.data.SoftDataFailure;
import dev.vy.betterpv.client.gui.ArmorStacks;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.networth.NetworthBreakdown;
import dev.vy.betterpv.client.networth.NetworthCalculator;
import dev.vy.betterpv.client.weight.WeightBreakdown;
import dev.vy.betterpv.client.weight.WeightCalculator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.item.ItemStack;

/** Home / core profile parsing helpers. Constructs {@link ProfileFetcher.LoadedProfile} for core loads. */
final class ProfileHomeParser {
	private static final String[] HOME_SKILLS = {
		"combat", "foraging", "farming", "enchanting", "mining", "alchemy", "fishing", "carpentry", "taming", "hunting"
	};
	private static final String[][] HOME_SLAYERS = {
		{"zombie", "Revenant"},
		{"enderman", "Enderman"},
		{"spider", "Tarantula"},
		{"blaze", "Blaze"},
		{"wolf", "Sven"},
		{"vampire", "Vampire"}
	};

	private ProfileHomeParser() {
	}

	static ProfileFetcher.LoadedProfile parseHomeCore(String name, UUID uuid, JsonObject root) {
		return parseHomeCore(name, uuid, root, null);
	}

	/**
	 * Minimum valid Home snapshot only. No inventory UI, tab snapshots, museum, or networth.
	 * Fatal validation failures return {@code !ok()} so the loading egg stays up.
	 */
	static ProfileFetcher.LoadedProfile parseHomeCore(
		String name,
		UUID uuid,
		JsonObject root,
		String preferredProfileId
	) {
		try {
			// Home gear, stats and armor each decode the same inventory fields.
			return InventoryDecoder.withSharedDecode(
				() -> parseHomeCoreUnsafe(name, uuid, root, preferredProfileId)
			);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Core profile parse failed for {}", name, exception);
			return ProfileFetcher.failed(
				name,
				exception.getMessage() == null ? "Parse failed" : exception.getMessage()
			);
		}
	}

	static ProfileFetcher.LoadedProfile parseHomeCoreUnsafe(
		String name,
		UUID uuid,
		JsonObject root,
		String preferredProfileId
	) {
		JsonArray profiles = root.has("profiles") && root.get("profiles").isJsonArray()
			? root.getAsJsonArray("profiles")
			: null;
		if (profiles == null || profiles.isEmpty()) {
			return ProfileFetcher.failed(name, "No SkyBlock profiles");
		}
		JsonObject best = ProfileCoopIndex.pickProfile(profiles, preferredProfileId);
		String cuteName = "Unknown";
		String undashed = HypixelApiClient.undashed(uuid);
		String profileId = null;
		if (best != null) {
			cuteName = best.has("cute_name") ? best.get("cute_name").getAsString() : cuteName;
			profileId = best.has("profile_id") ? best.get("profile_id").getAsString() : profileId;
		}
		List<ProfileFetcher.ProfileChoice> choices = ProfileCoopIndex.listProfileChoices(profiles, profileId, undashed);
		if (best == null) {
			return ProfileFetcher.failed(name, "No usable profile");
		}
		JsonObject members = best.has("members") && best.get("members").isJsonObject()
			? best.getAsJsonObject("members")
			: null;
		JsonObject member = ProfileMuseumLookup.findMember(members, undashed);
		if (member == null) {
			return ProfileFetcher.failed(name, "Member data missing");
		}

		ProfileCoopIndex.warmCoopMemberNames(choices, undashed, name, null);

		BetterPV.LOGGER.info("Parsing home core for {} ({})", name, cuteName);

		Map<String, Leveling.Progress> weightLevels = WeightCalculator.buildLevels(member);
		WeightBreakdown senither = WeightCalculator.senither(member, weightLevels);
		WeightBreakdown lily = WeightCalculator.lily(member, weightLevels);

		List<ProfileSnapshot.SkillEntry> skills = buildHomeSkills(member);
		ProfileSnapshot.SkillEntry social = buildSocial(members, member);
		ProfileSnapshot.SkillEntry runecrafting = buildRunecrafting(member);
		List<ProfileSnapshot.SlayerEntry> slayers = buildHomeSlayers(member);
		ProfileSnapshot.ActiveSlayerQuest activeSlayer = parseActiveSlayerQuest(member);

		int sbLevel = 0;
		int sbXp = 0;
		JsonObject leveling = Leveling.obj(member.get("leveling"));
		if (leveling != null) {
			Float experience = Leveling.num(leveling.get("experience"));
			if (experience != null) {
				sbLevel = (int) Math.floor(experience / 100F);
				sbXp = Math.round(experience % 100F);
			}
		}
		ProfileSnapshot.EmblemInfo emblems = parseEmblems(leveling);

		double purseCoins = NetworthCalculator.purse(member);
		double bankCoins = NetworthCalculator.bank(best, member);
		List<ProfileSnapshot.BankTransaction> bankTransactions = parseBankTransactions(best);

		ProfileSnapshot snapshot = new ProfileSnapshot(
			name,
			uuid,
			cuteName,
			sbLevel,
			sbXp,
			FormatUtil.weight(senither.total()),
			"...",
			purseCoins,
			bankCoins,
			bankTransactions,
			skills,
			slayers,
			social,
			runecrafting,
			activeSlayer,
			emblems
		);

		Map<String, List<InventoryDecoder.Stack>> homeGear = InventoryDecoder.parseHomeGear(member);
		PlayerStatsSnapshot playerStats = PlayerStatsCalculator.fromMember(member, homeGear);
		ItemStack[] armor = ArmorStacks.fromMember(member);

		MiscStatsSnapshot misc;
		try {
			misc = MiscStatsSnapshot.from(best, member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Misc stats parse failed for {}", name, exception);
			misc = MiscStatsSnapshot.empty();
		}

		return new ProfileFetcher.LoadedProfile(
			snapshot,
			DungeonSnapshot.empty(),
			InventorySnapshot.empty(),
			PetSnapshot.empty(),
			AuctionSnapshot.empty(),
			CollectionSnapshot.empty(),
			GardenSnapshot.empty(),
			MiningSnapshot.empty(),
			ForagingSnapshot.empty(),
			FishingSnapshot.empty(),
			CrimsonSnapshot.empty().withPlayerStats(playerStats),
			RiftSnapshot.empty(),
			BestiarySnapshot.empty(),
			EventsSnapshot.empty(),
			misc,
			null,
			profileId,
			root,
			choices,
			senither,
			lily,
			NetworthBreakdown.empty("Loading networth"),
			NetworthBreakdown.empty("Loading networth"),
			NetworthBreakdown.empty("Loading networth"),
			NetworthBreakdown.empty("Loading networth"),
			armor,
			playerStats,
			null
		);
	}

	static List<ProfileSnapshot.SkillEntry> buildHomeSkills(JsonObject member) {
		List<ProfileSnapshot.SkillEntry> skills = new ArrayList<>();
		for (String skill : HOME_SKILLS) {
			int cap = Leveling.skillCap(skill, member);
			Leveling.Progress progress = Leveling.getLevel(
				Leveling.skillTable(skill), Leveling.readSkillXpDouble(member, skill), cap, false
			);
			skills.add(new ProfileSnapshot.SkillEntry(
				skill,
				ProfileParseSupport.title(skill),
				progress.cappedLevel(),
				progress.fill(),
				progress.maxed(),
				progress.skillHover(ProfileParseSupport.title(skill)),
				progress.skillHoverLines(ProfileParseSupport.title(skill)),
				progress.overflowLevel()
			));
		}
		return skills;
	}

	static ProfileSnapshot.SkillEntry buildSocial(JsonObject members, JsonObject member) {
		double socialXp = coopSocialXp(members, member);
		int socialCap = Leveling.skillCap("social", member);
		Leveling.Progress socialProgress = Leveling.getLevel(Leveling.skillTable("social"), socialXp, socialCap, false);
		return new ProfileSnapshot.SkillEntry(
			"social",
			"Social",
			socialProgress.cappedLevel(),
			socialProgress.fill(),
			socialProgress.maxed(),
			socialProgress.skillHover("Social"),
			socialProgress.skillHoverLines("Social")
		);
	}

	static double coopSocialXp(JsonObject members, JsonObject member) {
		if (members == null) {
			return Leveling.readSkillXpDouble(member, "social");
		}
		double total = 0D;
		for (var entry : members.entrySet()) {
			JsonObject coopMember = Leveling.obj(entry.getValue());
			if (coopMember != null) {
				total += Leveling.readSkillXpDouble(coopMember, "social");
			}
		}
		return total;
	}

	static ProfileSnapshot.SkillEntry buildRunecrafting(JsonObject member) {
		float xp = (float) Leveling.readSkillXpDouble(member, "runecrafting");
		int cap = Leveling.skillCap("runecrafting", member);
		Leveling.Progress progress = Leveling.getLevel(Leveling.skillTable("runecrafting"), xp, cap, false);
		return new ProfileSnapshot.SkillEntry(
			"runecrafting",
			"Runecrafting",
			progress.cappedLevel(),
			progress.fill(),
			progress.maxed(),
			progress.skillHover("Runecrafting"),
			progress.skillHoverLines("Runecrafting")
		);
	}

	static ProfileSnapshot.ActiveSlayerQuest parseActiveSlayerQuest(JsonObject member) {
		JsonObject slayer = Leveling.obj(member == null ? null : member.get("slayer"));
		JsonObject quest = slayer == null ? null : Leveling.obj(slayer.get("slayer_quest"));
		if (quest == null) {
			return null;
		}
		String type = ProfileParseSupport.str(quest.get("type"));
		if (type.isBlank()) {
			return null;
		}
		Float tierRaw = Leveling.num(quest.get("tier"));
		if (tierRaw == null) {
			return null;
		}
		int tier = Math.max(0, Math.round(tierRaw)) + 1;
		boolean spawned = Leveling.num(quest.get("spawn_timestamp")) != null;
		boolean solo = ProfileParseSupport.bool(quest, "solo");
		Float combat = Leveling.num(quest.get("combat_xp"));
		String island = InventoryDecoder.prettyWords(ProfileParseSupport.str(quest.get("last_killed_mob_island")));
		return new ProfileSnapshot.ActiveSlayerQuest(
			type.toLowerCase(Locale.ROOT),
			slayerDisplayName(type),
			tier,
			spawned,
			solo,
			combat == null ? 0F : Math.max(0F, combat),
			island
		);
	}

	static String slayerDisplayName(String type) {
		if (type == null || type.isBlank()) {
			return "";
		}
		String key = type.trim().toLowerCase(Locale.ROOT);
		for (String[] pair : HOME_SLAYERS) {
			if (pair[0].equals(key)) {
				return pair[1];
			}
		}
		return ProfileParseSupport.title(key);
	}

	static ProfileSnapshot.EmblemInfo parseEmblems(JsonObject leveling) {
		if (leveling == null) {
			return ProfileSnapshot.EmblemInfo.empty();
		}
		java.util.LinkedHashSet<String> unlocked = new java.util.LinkedHashSet<>();
		addEmblemIds(unlocked, leveling.get("emblem_unlocks"));
		addEmblemIds(unlocked, leveling.get("unlocked_emblems"));
		addEmblemIds(unlocked, leveling.get("emblems"));
		if (leveling.has("completed_tasks") && leveling.get("completed_tasks").isJsonArray()) {
			for (JsonElement el : leveling.getAsJsonArray("completed_tasks")) {
				String id = emblemId(el);
				if (id.isBlank()) {
					continue;
				}
				String upper = id.toUpperCase(Locale.ROOT);
				if (upper.contains("EMBLEM") || upper.contains("SYMBOL")) {
					unlocked.add(id);
				}
			}
		}
		String selected = ProfileParseSupport.str(leveling.get("selected_symbol"));
		if (selected.isBlank()) {
			selected = ProfileParseSupport.str(leveling.get("selected_emblem"));
		}
		if (!selected.isBlank()) {
			unlocked.add(selected);
		}
		if (unlocked.isEmpty() && selected.isBlank()) {
			return ProfileSnapshot.EmblemInfo.empty();
		}
		return new ProfileSnapshot.EmblemInfo(selected, List.copyOf(unlocked));
	}

	static void addEmblemIds(java.util.Set<String> out, JsonElement raw) {
		if (raw == null || raw.isJsonNull()) {
			return;
		}
		if (raw.isJsonArray()) {
			for (JsonElement el : raw.getAsJsonArray()) {
				String id = emblemId(el);
				if (!id.isBlank()) {
					out.add(id);
				}
			}
			return;
		}
		if (raw.isJsonObject()) {
			for (var entry : raw.getAsJsonObject().entrySet()) {
				String id = emblemId(entry.getValue());
				if (id.isBlank()) {
					id = entry.getKey() == null ? "" : entry.getKey().trim();
				}
				if (!id.isBlank()) {
					out.add(id);
				}
			}
		}
	}

	static String emblemId(JsonElement el) {
		if (el == null || el.isJsonNull()) {
			return "";
		}
		if (el.isJsonPrimitive()) {
			return ProfileParseSupport.str(el);
		}
		if (!el.isJsonObject()) {
			return "";
		}
		JsonObject obj = el.getAsJsonObject();
		String id = ProfileParseSupport.str(obj.get("id"));
		if (id.isBlank()) {
			id = ProfileParseSupport.str(obj.get("emblem"));
		}
		if (id.isBlank()) {
			id = ProfileParseSupport.str(obj.get("symbol"));
		}
		if (id.isBlank()) {
			id = ProfileParseSupport.str(obj.get("name"));
		}
		return id;
	}

	static List<ProfileSnapshot.SlayerEntry> buildHomeSlayers(JsonObject member) {
		List<ProfileSnapshot.SlayerEntry> slayers = new ArrayList<>();
		List<dev.vy.betterpv.client.gui.PvTooltip.Line> estimates = slayerFailureLines(member);
		for (String[] pair : HOME_SLAYERS) {
			float xp = Leveling.readSlayerXp(member, pair[0]);
			JsonArray slayerTable = RepoData.slayerXp(pair[0]);
			int slayerCap = slayerTable == null || slayerTable.isEmpty() ? 9 : slayerTable.size();
			Leveling.Progress progress = Leveling.getLevel(slayerTable, xp, slayerCap, true);
			int[] kills = Leveling.readSlayerBossKills(member, pair[0]);
			List<Integer> killList = new ArrayList<>(kills.length);
			for (int kill : kills) {
				killList.add(kill);
			}
			var tooltip = new ArrayList<>(progress.slayerHoverLinesWithKills(pair[1], pair[0], kills));
			tooltip.addAll(estimates);
			slayers.add(new ProfileSnapshot.SlayerEntry(
				pair[0],
				pair[1],
				(int) Math.floor(progress.level()),
				progress.fill(),
				progress.maxed(),
				(float) progress.totalXp(),
				progress.slayerHoverWithKills(pair[1], pair[0], kills),
				killList,
				List.copyOf(tooltip)
			));
		}
		return slayers;
	}

	record SlayerFailureEstimate(long failures, long coins, boolean available, boolean partial) {}

	static SlayerFailureEstimate estimateSlayerFailures(JsonObject member) {
		var active = parseActiveSlayerQuest(member);
		long failures = 0;
		long coins = 0;
		boolean available = false;
		boolean partial = false;
		for (String[] entry : HOME_SLAYERS) {
			JsonObject boss = Leveling.slayerBossObject(member, entry[0]);
			if (boss == null) {
				continue;
			}
			for (int index = 0; index < 5; index++) {
				Float attempts = Leveling.num(boss.get("boss_attempts_tier_" + index));
				Float kills = Leveling.num(boss.get("boss_kills_tier_" + index));
				if (attempts == null || kills == null || attempts < kills || kills < 0) {
					partial |= attempts != null || kills != null;
					continue;
				}
				boolean ongoing = active != null && entry[0].equals(active.typeId()) && active.tier() == index + 1;
				long failed = Math.max(0, Math.round(attempts) - (long) Math.round(kills) - (ongoing ? 1 : 0));
				available = true;
				failures += failed;
				if ("vampire".equals(entry[0])) {
					partial |= failed > 0;
				} else {
					coins += failed * dev.vy.betterpv.client.slayer.SlayerXpCalculator.baseQuestCost(index + 1);
				}
			}
		}
		return new SlayerFailureEstimate(failures, coins, available, partial);
	}

	private static List<dev.vy.betterpv.client.gui.PvTooltip.Line> slayerFailureLines(JsonObject member) {
		var estimate = estimateSlayerFailures(member);
		var lines = new ArrayList<dev.vy.betterpv.client.gui.PvTooltip.Line>();
		lines.add(dev.vy.betterpv.client.gui.PvTooltip.Line.meta("Failed Quests: "
			+ (estimate.available() ? "~" + dev.vy.betterpv.client.data.FormatUtil.commas(estimate.failures()) : "Unknown")));
		lines.add(dev.vy.betterpv.client.gui.PvTooltip.Line.meta("Coins Wasted: "
			+ (estimate.available() ? "~" + dev.vy.betterpv.client.data.FormatUtil.commas(estimate.coins()) : "Unknown")));
		return lines;
	}

	static List<ProfileSnapshot.BankTransaction> parseBankTransactions(JsonObject profileRoot) {
		if (profileRoot == null) {
			return List.of();
		}
		JsonObject banking = Leveling.obj(profileRoot.get("banking"));
		if (banking == null || !(banking.get("transactions") instanceof JsonArray arr) || arr.isEmpty()) {
			return List.of();
		}
		List<ProfileSnapshot.BankTransaction> out = new ArrayList<>(arr.size());
		for (JsonElement el : arr) {
			if (el == null || !el.isJsonObject()) {
				continue;
			}
			JsonObject tx = el.getAsJsonObject();
			String action = tx.has("action") && tx.get("action").isJsonPrimitive()
				? tx.get("action").getAsString()
				: "";
			double amount = 0D;
			if (tx.has("amount") && tx.get("amount").isJsonPrimitive()) {
				try {
					amount = tx.get("amount").getAsDouble();
				} catch (IllegalStateException | ClassCastException | NumberFormatException | UnsupportedOperationException ignored) {
					amount = 0D;
				}
			}
			String initiator = "";
			if (tx.has("initiator_name") && tx.get("initiator_name").isJsonPrimitive()) {
				initiator = tx.get("initiator_name").getAsString();
				if (initiator != null) {
					initiator = initiator.replaceAll("§.", "").replaceAll("&[0-9a-fk-or]", "").trim();
				} else {
					initiator = "";
				}
			}
			long ts = 0L;
			if (tx.has("timestamp") && tx.get("timestamp").isJsonPrimitive()) {
				try {
					ts = tx.get("timestamp").getAsLong();
				} catch (IllegalStateException | ClassCastException | NumberFormatException | UnsupportedOperationException ignored) {
					ts = 0L;
				}
			}
			if (action.isBlank() && amount <= 0D && ts <= 0L) {
				continue;
			}
			out.add(new ProfileSnapshot.BankTransaction(action, amount, initiator, ts));
		}
		out.sort((a, b) -> Long.compare(b.timestampMs(), a.timestampMs()));
		if (out.size() > 24) {
			return List.copyOf(out.subList(0, 24));
		}
		return List.copyOf(out);
	}
}
