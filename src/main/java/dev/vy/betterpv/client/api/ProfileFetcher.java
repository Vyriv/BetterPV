package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vy.betterpv.client.data.AuctionSnapshot;
import dev.vy.betterpv.client.data.BestiarySnapshot;
import dev.vy.betterpv.client.data.ColeWeight;
import dev.vy.betterpv.client.data.CollectionSnapshot;
import dev.vy.betterpv.client.data.CrimsonSnapshot;
import dev.vy.betterpv.client.data.DungeonSnapshot;
import dev.vy.betterpv.client.data.EventsSnapshot;
import dev.vy.betterpv.client.data.FarmingFortuneEstimate;
import dev.vy.betterpv.client.data.FishingSnapshot;
import dev.vy.betterpv.client.data.ForagingSnapshot;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.GardenData;
import dev.vy.betterpv.client.data.GardenSnapshot;
import dev.vy.betterpv.client.data.MiningHotmData;
import dev.vy.betterpv.client.data.MiningSnapshot;
import dev.vy.betterpv.client.data.MiscStatsSnapshot;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.data.Leveling;
import dev.vy.betterpv.client.data.PetSnapshot;
import dev.vy.betterpv.client.data.PlayerStatsCalculator;
import dev.vy.betterpv.client.data.PlayerStatsSnapshot;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import dev.vy.betterpv.client.data.RepoData;
import dev.vy.betterpv.client.data.RiftSnapshot;
import dev.vy.betterpv.client.dungeons.DungeonXpData;
import dev.vy.betterpv.client.gui.ArmorStacks;
import dev.vy.betterpv.client.gui.nav.PvTab;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.networth.NetworthBreakdown;
import dev.vy.betterpv.client.networth.NetworthCalculator;
import dev.vy.betterpv.client.networth.NetworthMode;
import dev.vy.betterpv.client.price.ItemPricer;
import dev.vy.betterpv.client.weight.WeightBreakdown;
import dev.vy.betterpv.client.weight.WeightCalculator;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.SoftDataFailure;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.item.ItemStack;

public final class ProfileFetcher {
	/** Match worker profiles cache TTL (5 minutes). */
	private static final long CACHE_TTL_MS = 5L * 60L * 1000L;
	private static final ProfileCache<LoadedProfile> CACHE = new ProfileCache<>(
		java.time.Duration.ofMillis(CACHE_TTL_MS), 96, System::nanoTime);
	private static final Pattern MINECRAFT_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
	/** Post-core enrichment / profile-switch parsing (bounded; avoids parse-pool deadlock). */
	private static final ExecutorService ENRICH_EXECUTOR = Executors.newFixedThreadPool(3, r -> {
		Thread t = new Thread(r, "BetterPV-Enrich");
		t.setDaemon(true);
		return t;
	});
	private static final Object ACTIVE_ENRICH_LOCK = new Object();
	private static volatile ProfileEnrichmentSession activeEnrichment;
	private static ViewLoad activeView;
	private static BetterPvSessionAuth.RequestScope cacheScope;
	private static final InFlightRequestRegistry<CoreRequest, LoadedProfile> CORE_LOADS = new InFlightRequestRegistry<>();
	private static final InFlightRequestRegistry<ProfileTarget, LoadedProfile> INITIAL_LOADS = new InFlightRequestRegistry<>();
	private record ProfileTarget(BetterPvSessionAuth.RequestScope scope, UUID uuid, String profileId) {}

	private record CoreRequest(BetterPvSessionAuth.RequestScope scope, UUID uuid, String profileId, JsonObject root) {
		@Override public boolean equals(Object other) {
			return other instanceof CoreRequest key && scope == key.scope && uuid.equals(key.uuid)
				&& java.util.Objects.equals(profileId, key.profileId) && root == key.root;
		}
		@Override public int hashCode() {
			return java.util.Objects.hash(scope, uuid, profileId, System.identityHashCode(root));
		}
	}

	public static final class ViewLoad {
		private final BetterPvSessionAuth.RequestScope scope = BetterPvSessionAuth.requestScope();
		private final long startedNanos = System.nanoTime();
		private final String correlation = UUID.randomUUID().toString();
		private boolean closed;
		private boolean visible;
		private Runnable afterCore;
		private PvTab tab;

		private ViewLoad(PvTab tab) { this.tab = tab; }

		public boolean isOpen() {
			synchronized (ACTIVE_ENRICH_LOCK) {
				return !closed && activeView == this && scope == BetterPvSessionAuth.requestScope();
			}
		}

		public long startedNanos() { return startedNanos; }
		public String correlation() { return correlation; }

		public void showCore() {
			synchronized (ACTIVE_ENRICH_LOCK) {
				if (!isOpen()) return;
				visible = true;
				runAfterCore();
			}
		}

		void afterCore(Runnable task) {
			synchronized (ACTIVE_ENRICH_LOCK) {
				if (!isOpen()) return;
				afterCore = task;
				runAfterCore();
			}
		}

		private void runAfterCore() {
			if (visible && afterCore != null) {
				Runnable task = afterCore;
				afterCore = null;
				task.run();
			}
		}

		public void close() {
			synchronized (ACTIVE_ENRICH_LOCK) {
				closed = true;
				afterCore = null;
				if (activeView == this) {
					if (activeEnrichment != null) activeEnrichment.cancel();
					activeEnrichment = null;
					activeView = null;
				}
			}
		}
	}

	public static ViewLoad beginView(PvTab tab) {
		synchronized (ACTIVE_ENRICH_LOCK) {
			if (activeView != null) activeView.close();
			ViewLoad view = new ViewLoad(tab);
			if (cacheScope != view.scope) {
				CACHE.clear();
				lastAuctionFutures = null;
				cacheScope = view.scope;
			}
			activeView = view;
			return view;
		}
	}

	public static void disconnectView() {
		synchronized (ACTIVE_ENRICH_LOCK) {
			if (activeView != null) activeView.close();
		}
	}

	private ProfileFetcher() {
	}

	// joinedMs is coop_invitation.confirmed_timestamp, 0 for the profile creator.
	public record CoopMemberRef(String uuid, String fallbackName, long joinedMs) {
		public CoopMemberRef {
			uuid = uuid == null ? "" : uuid.replace("-", "").toLowerCase(Locale.ROOT);
			fallbackName = fallbackName == null || fallbackName.isBlank()
				? ProfileCoopIndex.shortCoopUuid(uuid)
				: fallbackName;
			joinedMs = Math.max(0L, joinedMs);
		}
	}

	public record CoopSummary(
		int currentOthers,
		int formerCount,
		List<CoopMemberRef> currentMembers,
		List<CoopMemberRef> formerMembers
	) {
		public CoopSummary {
			currentMembers = currentMembers == null ? List.of() : List.copyOf(currentMembers);
			formerMembers = formerMembers == null ? List.of() : List.copyOf(formerMembers);
			currentOthers = Math.max(0, currentOthers);
			formerCount = Math.max(0, formerCount);
		}

		public static CoopSummary solo() {
			return new CoopSummary(0, 0, List.of(), List.of());
		}

		public boolean soloProfile() {
			return currentOthers == 0 && formerCount == 0;
		}
	}

	public record ProfileChoice(
		String cuteName,
		String profileId,
		boolean selected,
		String gameMode,
		long createdAtMs,
		CoopSummary coop
	) {
		public ProfileChoice {
			cuteName = cuteName == null || cuteName.isBlank() ? "Unknown" : cuteName;
			profileId = profileId == null ? "" : profileId;
			gameMode = gameMode == null ? "" : gameMode.trim();
			createdAtMs = Math.max(0L, createdAtMs);
			coop = coop == null ? CoopSummary.solo() : coop;
		}

		public ProfileChoice(
			String cuteName,
			String profileId,
			boolean selected,
			String gameMode,
			long createdAtMs
		) {
			this(cuteName, profileId, selected, gameMode, createdAtMs, CoopSummary.solo());
		}

		public String gameModeLabel() {
			if (gameMode.isBlank()) {
				return "";
			}
			return switch (gameMode.toLowerCase(java.util.Locale.ROOT)) {
				case "ironman" -> "Ironman";
				case "stranded" -> "Stranded";
				case "bingo" -> "Bingo";
				default -> {
					String lower = gameMode.toLowerCase(java.util.Locale.ROOT);
					yield Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
				}
			};
		}
	}

	public record LoadedProfile(
		ProfileSnapshot snapshot,
		DungeonSnapshot dungeons,
		InventorySnapshot inventories,
		PetSnapshot pets,
		AuctionSnapshot auctions,
		CollectionSnapshot collections,
		GardenSnapshot garden,
		MiningSnapshot mining,
		ForagingSnapshot foraging,
		FishingSnapshot fishing,
		CrimsonSnapshot crimson,
		RiftSnapshot rift,
		BestiarySnapshot bestiary,
		EventsSnapshot events,
		MiscStatsSnapshot misc,
		JsonObject museumMember,
		String profileId,
		JsonObject profilesRoot,
		List<ProfileChoice> profiles,
		WeightBreakdown senither,
		WeightBreakdown lily,
		NetworthBreakdown networthNormal,
		NetworthBreakdown networthNonCosmetic,
		NetworthBreakdown networthUnsoulbound,
		NetworthBreakdown networthUnsoulboundNonCosmetic,
		ItemStack[] armor,
		PlayerStatsSnapshot playerStats,
		String error
	) {
		public LoadedProfile {
			profiles = profiles == null ? List.of() : List.copyOf(profiles);
		}

		public boolean ok() {
			return error == null || error.isBlank();
		}

		public NetworthBreakdown networth(NetworthMode mode) {
			if (mode == null) {
				return networthNormal;
			}
			return switch (mode) {
				case NORMAL -> networthNormal;
				case NON_COSMETIC -> networthNonCosmetic;
				case UNSOULBOUND -> networthUnsoulbound;
				case UNSOULBOUND_NON_COSMETIC -> networthUnsoulboundNonCosmetic;
			};
		}
	}

	/**
	 * {@code preferredProfileId} keeps a co-op member switch on the same SkyBlock profile instead of
	 * the member's own selected one. Falls back to their selected profile if they aren't in it.
	 */
	public static CompletableFuture<LoadedProfile> fetch(
		String playerName,
		String preferredProfileId,
		ViewLoad view,
		Consumer<LoadedProfile> onUpdate,
		String correlationId,
		long requestStartedNanos
	) {
		long startedNanos = requestStartedNanos > 0L ? requestStartedNanos : System.nanoTime();
		String correlation = normalizeCorrelationId(correlationId);
		String cleaned = playerName == null ? "" : playerName.trim();
		String preferred = preferredProfileId == null || preferredProfileId.isBlank() ? null : preferredProfileId;
		LoadedProfile cached = getCached(nameKey(cleaned));
		if (cached != null) {
			BetterPV.LOGGER.info("Profile cache hit for {}", cleaned);
			logStage(cleaned, "core_ready", startedNanos, correlation);
			return cachedOnProfile(cached, preferred, view, onUpdate);
		}
		var authScope = view.scope;
		HypixelApiClient.UuidName local = localUuid(cleaned);
		var uuidFut = local != null
			? CompletableFuture.completedFuture(new HypixelApiClient.UuidResolution(Optional.of(local), false))
			: HypixelApiClient.lookupUuid(cleaned, authScope);
		return uuidFut.thenCompose(resolution -> {
			if (!view.isOpen()) return CompletableFuture.completedFuture(fail(cleaned, "Profile load cancelled"));
			logStage(cleaned, local != null ? "uuid_local" : "uuid", startedNanos, correlation);
			if (resolution.found().isEmpty()) {
				String message = HypixelApiClient.reportAuthFailure(authScope, HypixelApiClient.uuidLookupPath(cleaned), startedNanos)
					.orElse(resolution.unavailable() ? "Player lookup temporarily unavailable" : "Player not found");
				return CompletableFuture.completedFuture(fail(cleaned, message));
			}
			HypixelApiClient.UuidName id = resolution.found().get();
			LoadedProfile byUuid = getCached(uuidKey(id.uuid()));
			if (byUuid != null) {
				synchronized (ACTIVE_ENRICH_LOCK) {
					if (view.isOpen()) CACHE.putFrom(uuidKey(id.uuid()), nameKey(cleaned), byUuid, old -> old == byUuid);
				}
				BetterPV.LOGGER.info("Profile cache hit for {} ({})", id.name(), id.uuid());
				logStage(cleaned, "core_ready", startedNanos, correlation);
				return cachedOnProfile(byUuid, preferred, view, onUpdate);
			}
			LoadedProfile variant = preferred == null ? null : getCached(profileKey(id.uuid(), preferred));
			if (variant != null) return cachedOnProfile(variant, preferred, view, onUpdate);
			var load = INITIAL_LOADS.share(new ProfileTarget(authScope, id.uuid(), preferred), correlation,
				() -> HypixelApiClient.loadSkyblockProfiles(id.uuid(), correlation, authScope)
				.thenCompose(profilesResult -> {
					logStage(cleaned, "profiles", startedNanos, correlation);
					if (profilesResult.payload().isEmpty()) {
						String authMessage = "Profiles request failed".equals(profilesResult.failure())
							? HypixelApiClient.reportAuthFailure(authScope,
								HypixelApiClient.profilePath(id.uuid().toString().replace("-", "")), startedNanos).orElse(profilesResult.failure())
							: profilesResult.failure();
						return CompletableFuture.completedFuture(fail(id.name(), authMessage));
					}
					JsonObject root = profilesResult.payload().get();
					logProfileShape(cleaned, root);
					return parseCore(authScope, id.name(), id.uuid(), root, preferred, correlation);
				}));
			return load.future().thenApply(core -> {
				logStage(cleaned, "core_ready", startedNanos, correlation);
				synchronized (ACTIVE_ENRICH_LOCK) {
					if (!view.isOpen() || !core.ok()) return core;
					putCache(profileKey(id.uuid(), core.profileId()), core);
					if (preferred == null) {
						putCache(uuidKey(id.uuid()), core);
						putCache(nameKey(id.name()), core);
						putCache(nameKey(cleaned), core);
					}
					view.afterCore(() -> startProgressiveEnrichment(view, core, nameKey(cleaned), onUpdate));
				}
				return core;
			});
		});
	}

	private static CompletableFuture<LoadedProfile> cachedOnProfile(
		LoadedProfile cached,
		String preferredProfileId,
		ViewLoad view,
		Consumer<LoadedProfile> onUpdate
	) {
		if (preferredProfileId == null
			|| preferredProfileId.equals(cached.profileId())
			|| cached.profilesRoot() == null
			|| cached.snapshot() == null
			|| cached.snapshot().playerUuid() == null) {
			view.afterCore(() -> startProgressiveEnrichment(view, cached, null, onUpdate));
			return CompletableFuture.completedFuture(cached);
		}
		return switchToProfile(
			cached.snapshot().playerName(),
			cached.snapshot().playerUuid(),
			cached.profilesRoot(),
			cached.profileId(),
			preferredProfileId,
			view,
			onUpdate
		);
	}

	private static CompletableFuture<LoadedProfile> parseCore(BetterPvSessionAuth.RequestScope scope, String name, UUID uuid, JsonObject root,
		String preferred, String correlation) {
		return CORE_LOADS.share(new CoreRequest(scope, uuid, preferred, root), correlation, () ->
			CompletableFuture.supplyAsync(() -> {
				RepoData.ensureLoaded();
				DungeonXpData.ensureLoaded();
				GardenData.ensureLoaded();
				MiningHotmData.ensureLoaded();
				return ProfileHomeParser.parseHomeCore(name, uuid, root, preferred);
			}, HypixelApiClient.parseExecutor())).future();
	}

	// Skips the Mojang lookup when the client already knows the player. Tab entries are
	// only trusted for real accounts (version 4 UUIDs); Hypixel NPCs and fake tab rows
	// use version 2.
	private static HypixelApiClient.UuidName localUuid(String name) {
		Minecraft client = Minecraft.getInstance();
		if (client == null || !client.isSameThread() || !MINECRAFT_NAME.matcher(name).matches()) {
			return null;
		}
		GameProfile profile = null;
		if (client.player != null && name.equalsIgnoreCase(client.player.getGameProfile().name())) {
			profile = client.player.getGameProfile();
		} else if (client.getConnection() != null) {
			PlayerInfo info = client.getConnection().getPlayerInfoIgnoreCase(name);
			if (info != null && info.getProfile().id() != null && info.getProfile().id().version() == 4) {
				profile = info.getProfile();
			}
		}
		if (profile == null || profile.id() == null || !name.equalsIgnoreCase(profile.name())) {
			return null;
		}
		return new HypixelApiClient.UuidName(profile.id(), profile.name());
	}

	private static void logProfileShape(String name, JsonObject root) {
		JsonArray profiles = root.has("profiles") && root.get("profiles").isJsonArray()
			? root.getAsJsonArray("profiles")
			: new JsonArray();
		int totalMembers = 0;
		int selectedMembers = 0;
		StringBuilder perProfile = new StringBuilder();
		for (var element : profiles) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject profile = element.getAsJsonObject();
			int members = profile.has("members") && profile.get("members").isJsonObject()
				? profile.getAsJsonObject("members").size()
				: 0;
			totalMembers += members;
			boolean selected = profile.has("selected") && profile.get("selected").isJsonPrimitive()
				&& profile.get("selected").getAsBoolean();
			if (selected) {
				selectedMembers = members;
			}
			if (!perProfile.isEmpty()) {
				perProfile.append(',');
			}
			perProfile.append(members).append(selected ? "*" : "");
		}
		BetterPV.LOGGER.info(
			"[PV timing] {} shape profiles={} members={} selectedMembers={} perProfile=[{}]",
			name, profiles.size(), totalMembers, selectedMembers, perProfile
		);
	}

	private static void logStage(String name, String stage, long startedNanos, String correlationId) {
		BetterPV.LOGGER.info(
			"[PV timing] event={} correlation_id={} player={} elapsed_ms={}",
			stage,
			correlationId,
			name,
			(System.nanoTime() - startedNanos) / 1_000_000L
		);
	}

	private static String normalizeCorrelationId(String correlationId) {
		if (correlationId != null && correlationId.matches("[A-Za-z0-9._:-]{1,80}")) {
			return correlationId;
		}
		return UUID.randomUUID().toString();
	}

	/**
	 * Prefer loading the clicked tab next while background enrichment is still running.
	 */
	public static void prioritizeTab(dev.vy.betterpv.client.gui.nav.PvTab tab) {
		synchronized (ACTIVE_ENRICH_LOCK) {
			if (activeView != null) activeView.tab = tab;
			if (activeEnrichment != null) activeEnrichment.prioritize(tab);
		}
	}

	static boolean publishEnriched(ProfileEnrichmentSession session, String cleanedNameKey, LoadedProfile loaded, boolean complete) {
		synchronized (ACTIVE_ENRICH_LOCK) {
			if (activeEnrichment != session || activeView == null || !activeView.isOpen()) return false;
			UUID uuid = loaded.snapshot().playerUuid();
			String variant = profileKey(uuid, loaded.profileId());
			if (complete) {
				if (!session.finishIfDrained(loaded, () -> CACHE.markComplete(variant, loaded))) return false;
				logStage(loaded.snapshot().playerName(), "enrichment_queue_drained", activeView.startedNanos, activeView.correlation);
			} else {
				java.util.function.Predicate<LoadedProfile> matches = previous -> previous.profilesRoot() == loaded.profilesRoot()
					&& java.util.Objects.equals(previous.profileId(), loaded.profileId());
				CACHE.update(variant, loaded, matches);
				CACHE.update(uuidKey(uuid), loaded, matches);
				CACHE.update(nameKey(loaded.snapshot().playerName()), loaded, matches);
				if (cleanedNameKey != null) CACHE.update(cleanedNameKey, loaded, matches);
			}
			return true;
		}
	}

	static DungeonSnapshot parseDungeonsPublic(
		JsonObject member,
		JsonObject museumMember,
		JsonObject electionRoot,
		Map<String, List<InventoryDecoder.Stack>> inventoryCategories
	) {
		return ProfileDungeonParser.parseDungeons(member, museumMember, electionRoot, inventoryCategories);
	}

	static JsonObject findMuseumMemberPublic(JsonObject museumRoot, String profileId, String undashed) {
		return ProfileMuseumLookup.findMuseumMember(museumRoot, profileId, undashed);
	}

	/**
	 * Called after the Museum tab fetched museum data, so networth can include it
	 * without /pv ever requesting museum itself.
	 */
	public static void museumLoaded(UUID uuid, String profileId, JsonObject museumMember) {
		if (uuid == null || profileId == null || museumMember == null) {
			return;
		}
		synchronized (ACTIVE_ENRICH_LOCK) {
			ProfileEnrichmentSession session = activeEnrichment;
			if (session != null && session.matches(uuid, profileId)) {
				CACHE.markIncomplete(profileKey(uuid, profileId));
				session.requeueNetworth();
			}
		}
	}

	private static void startProgressiveEnrichment(
		ViewLoad view,
		LoadedProfile core,
		String cleanedNameKey,
		Consumer<LoadedProfile> onUpdate
	) {
		JsonObject root = core.profilesRoot();
		if (root == null || core.snapshot() == null || core.snapshot().playerUuid() == null) return;
		UUID uuid = core.snapshot().playerUuid();
		boolean complete = CACHE.complete(profileKey(uuid, core.profileId()), core);
		JsonArray profiles = root.has("profiles") && root.get("profiles").isJsonArray()
			? root.getAsJsonArray("profiles")
			: null;
		JsonObject best = ProfileCoopIndex.pickProfile(profiles, core.profileId());
		if (best == null || core.snapshot() == null || core.snapshot().playerUuid() == null) {
			return;
		}
		String undashed = HypixelApiClient.undashed(core.snapshot().playerUuid());
		JsonObject members = best.has("members") && best.get("members").isJsonObject()
			? best.getAsJsonObject("members")
			: null;
		JsonObject member = ProfileMuseumLookup.findMember(members, undashed);
		if (member == null) {
			return;
		}
		if (!complete) ProfileCoopIndex.warmCoopMemberNames(core.profiles(), undashed, core.snapshot().playerName(), null);
		var auction = complete ? null : playerAuctionFutures(uuid);
		if (!complete) ItemPricer.prefetchCatalogs(view.scope);
		ProfileEnrichmentSession session = new ProfileEnrichmentSession(
			core,
			cleanedNameKey,
			root,
			best,
			members,
			member,
			complete ? null : HypixelApiClient.skyblockElection(),
			auction == null ? null : auction.auction(),
			auction == null ? null : auction.sold(),
			auction == null ? null : auction.bids(),
			onUpdate,
			ENRICH_EXECUTOR,
			complete
		);
		activeEnrichment = session;
		if (!complete) {
			session.prioritize(view.tab);
			session.start();
		} else {
			session.requeueNetworth();
		}
	}

	/**
	 * Async re-parse for profile switching. Publishes core first when {@code onUpdate} is set,
	 * then enrichment. Caller must ignore stale results via its own generation counter.
	 */
	public static CompletableFuture<LoadedProfile> switchToProfile(
		String name,
		UUID uuid,
		JsonObject root,
		String sourceProfileId,
		String profileId,
		ViewLoad view,
		Consumer<LoadedProfile> onUpdate
	) {
		LoadedProfile cached = getCached(profileKey(uuid, profileId));
		if (cached != null && cached.profilesRoot() == root) {
			view.afterCore(() -> startProgressiveEnrichment(view, cached, null, onUpdate));
			return CompletableFuture.completedFuture(cached);
		}
		return parseCore(view.scope, name, uuid, root, profileId, view.correlation).thenApply(core -> {
			synchronized (ACTIVE_ENRICH_LOCK) {
				if (!view.isOpen() || !core.ok()) return core;
				// A parsed variant inherits the age of the source snapshot.
				String key = profileKey(uuid, core.profileId());
				CACHE.putFrom(profileKey(uuid, sourceProfileId), key, core, old -> old.profilesRoot() == root);
				view.afterCore(() -> startProgressiveEnrichment(view, core, null, onUpdate));
			}
			return core;
		});
	}

	public static void resumeView(ViewLoad view, LoadedProfile displayed, Consumer<LoadedProfile> onUpdate) {
		if (displayed == null || !displayed.ok()) return;
		view.afterCore(() -> startProgressiveEnrichment(view, displayed, null, onUpdate));
		view.showCore();
	}

	// Hypixel auctions and Cofl history are per player, not per profile, so profile
	// switches reuse the last player's requests instead of fetching them again.
	private record PlayerAuctionFutures(
		UUID uuid,
		long createdAtMillis,
		CompletableFuture<Optional<JsonObject>> auction,
		CompletableFuture<Optional<JsonArray>> sold,
		CompletableFuture<Optional<JsonArray>> bids
	) {
	}

	private static volatile PlayerAuctionFutures lastAuctionFutures;

	private static PlayerAuctionFutures playerAuctionFutures(UUID uuid) {
		long now = System.currentTimeMillis();
		PlayerAuctionFutures last = lastAuctionFutures;
		if (last != null
			&& last.uuid().equals(uuid)
			&& now - last.createdAtMillis() < CACHE_TTL_MS
			&& !HypixelApiClient.failed(last.auction())
			&& !HypixelApiClient.failed(last.sold())
			&& !HypixelApiClient.failed(last.bids())) {
			return last;
		}
		PlayerAuctionFutures next = new PlayerAuctionFutures(
			uuid,
			now,
			HypixelApiClient.skyblockAuction(uuid),
			CoflnetApiClient.playerAuctions(uuid, 0),
			CoflnetApiClient.playerBids(uuid, 0)
		);
		lastAuctionFutures = next;
		return next;
	}

	private static String nameKey(String name) {
		return "n:" + (name == null ? "" : name.trim().toLowerCase(Locale.ROOT));
	}

	private static String uuidKey(UUID uuid) {
		return "u:" + HypixelApiClient.undashed(uuid);
	}

	private static String profileKey(UUID uuid, String profileId) {
		return "p:" + HypixelApiClient.undashed(uuid) + ":" + profileId;
	}

	private static LoadedProfile getCached(String key) {
		if (key == null || key.isBlank()) {
			return null;
		}
		return CACHE.get(key);
	}

	private static void putCache(String key, LoadedProfile profile) {
		if (key == null || key.isBlank() || profile == null || !profile.ok()) {
			return;
		}
		CACHE.put(key, profile);
	}

	public static LoadedProfile failed(String name, String error) {
		return new LoadedProfile(
			ProfileSnapshot.loading(name),
			DungeonSnapshot.empty(),
			InventorySnapshot.empty(),
			PetSnapshot.empty(),
			AuctionSnapshot.empty(),
			CollectionSnapshot.empty(),
			GardenSnapshot.empty(),
			MiningSnapshot.empty(),
			ForagingSnapshot.empty(),
			FishingSnapshot.empty(),
			CrimsonSnapshot.empty(),
			RiftSnapshot.empty(),
			BestiarySnapshot.empty(),
			EventsSnapshot.empty(),
			MiscStatsSnapshot.empty(),
			null,
			null,
			null,
			List.of(),
			WeightBreakdown.empty(dev.vy.betterpv.client.weight.WeightSystem.SENITHER),
			WeightBreakdown.empty(dev.vy.betterpv.client.weight.WeightSystem.LILY),
			NetworthBreakdown.empty(error),
			NetworthBreakdown.empty(error),
			NetworthBreakdown.empty(error),
			NetworthBreakdown.empty(error),
			emptyArmor(),
			PlayerStatsSnapshot.empty(),
			error
		);
	}

	private static LoadedProfile fail(String name, String error) {
		return failed(name, error);
	}

	private static ItemStack[] emptyArmor() {
		return new ItemStack[] { ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY };
	}

	public static LoadedProfile parseByProfileId(String name, UUID uuid, JsonObject root, String profileId) {
		if (root == null || profileId == null || profileId.isBlank()) {
			return fail(name, "Missing profile");
		}
		try {
			return InventoryDecoder.withSharedDecode(() -> parseUnsafe(
				name, uuid, root, null, null, AuctionSnapshot.empty(), true, profileId
			));
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Profile re-parse failed for {} ({})", name, profileId, exception);
			return fail(name, exception.getMessage() == null ? "Parse failed" : exception.getMessage());
		}
	}

	private static LoadedProfile parseUnsafe(
		String name,
		UUID uuid,
		JsonObject root,
		JsonObject museumRoot,
		JsonObject electionRoot,
		AuctionSnapshot auctions,
		boolean includeNetworth,
		String preferredProfileId
	) {
		JsonArray profiles = root.has("profiles") && root.get("profiles").isJsonArray()
			? root.getAsJsonArray("profiles")
			: null;
		if (profiles == null || profiles.isEmpty()) {
			return fail(name, "No SkyBlock profiles");
		}
		List<ProfileChoice> choices;
		JsonObject best = ProfileCoopIndex.pickProfile(profiles, preferredProfileId);
		String cuteName = "Unknown";
		String undashed = HypixelApiClient.undashed(uuid);
		String profileId = null;
		if (best != null) {
			cuteName = best.has("cute_name") ? best.get("cute_name").getAsString() : cuteName;
			profileId = best.has("profile_id") ? best.get("profile_id").getAsString() : profileId;
		}
		choices = ProfileCoopIndex.listProfileChoices(profiles, profileId, undashed);
		if (best == null) {
			return fail(name, "No usable profile");
		}
		JsonObject members = best.has("members") && best.get("members").isJsonObject()
			? best.getAsJsonObject("members")
			: null;
		JsonObject member = ProfileMuseumLookup.findMember(members, undashed);
		if (member == null) {
			return fail(name, "Member data missing");
		}

		ProfileCoopIndex.warmCoopMemberNames(choices, undashed, name, null);

		Map<String, Leveling.Progress> weightLevels = WeightCalculator.buildLevels(member);
		WeightBreakdown senither = WeightCalculator.senither(member, weightLevels);
		WeightBreakdown lily = WeightCalculator.lily(member, weightLevels);

		// Never block first paint on prices. Brief wait only during enrichment.
		if (includeNetworth && !ItemPricer.isReady()) {
			ItemPricer.awaitReady(1_500L);
		}
		JsonObject museumMember = includeNetworth
			? ProfileMuseumLookup.findMuseumMember(museumRoot, profileId, undashed)
			: null;
		BetterPV.LOGGER.info("Parsing profile {} ({})", name, cuteName);

		Map<String, List<InventoryDecoder.Stack>> inventoryCategories =
			InventoryDecoder.parseCategories(member, museumMember);

		boolean pricesReady = includeNetworth && ItemPricer.isReady();
		NetworthBreakdown networthNormal = pricesReady
			? NetworthCalculator.calculate(member, best, museumMember, inventoryCategories, NetworthMode.NORMAL)
			: NetworthBreakdown.empty("Loading networth");
		NetworthBreakdown networthNonCosmetic = pricesReady
			? NetworthCalculator.calculate(member, best, museumMember, inventoryCategories, NetworthMode.NON_COSMETIC)
			: NetworthBreakdown.empty("Loading networth");
		NetworthBreakdown networthUnsoulbound = pricesReady
			? NetworthCalculator.calculate(member, best, museumMember, inventoryCategories, NetworthMode.UNSOULBOUND)
			: NetworthBreakdown.empty("Loading networth");
		NetworthBreakdown networthUnsoulboundNonCosmetic = pricesReady
			? NetworthCalculator.calculate(
				member, best, museumMember, inventoryCategories, NetworthMode.UNSOULBOUND_NON_COSMETIC
			)
			: NetworthBreakdown.empty("Loading networth");

		List<ProfileSnapshot.SkillEntry> skills = ProfileHomeParser.buildHomeSkills(member);
		ProfileSnapshot.SkillEntry social = ProfileHomeParser.buildSocial(members, member);
		ProfileSnapshot.SkillEntry runecrafting = ProfileHomeParser.buildRunecrafting(member);
		List<ProfileSnapshot.SlayerEntry> slayers = ProfileHomeParser.buildHomeSlayers(member);
		ProfileSnapshot.ActiveSlayerQuest activeSlayer = ProfileHomeParser.parseActiveSlayerQuest(member);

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
		ProfileSnapshot.EmblemInfo emblems = ProfileHomeParser.parseEmblems(leveling);

		String nwText = !includeNetworth || !pricesReady
			? "..."
			: networthNormal.total() > 0
			? FormatUtil.shortCoins(networthNormal.total())
			: "-";

		double purseCoins = NetworthCalculator.purse(member);
		double bankCoins = NetworthCalculator.bank(best, member);
		List<ProfileSnapshot.BankTransaction> bankTransactions = ProfileHomeParser.parseBankTransactions(best);

		ProfileSnapshot snapshot = new ProfileSnapshot(
			name,
			uuid,
			cuteName,
			sbLevel,
			sbXp,
			FormatUtil.weight(senither.total()),
			nwText,
			purseCoins,
			bankCoins,
			bankTransactions,
			skills,
			slayers,
			social,
			runecrafting,
			activeSlayer,
			emblems,
			dev.vy.betterpv.client.slayer.SlayerMayorMods.from(electionRoot)
		);

		DungeonSnapshot dungeons = ProfileDungeonParser.parseDungeons(
			member, museumMember, electionRoot, inventoryCategories
		);

		InventorySnapshot inventories;
		try {
			inventories = InventoryDecoder.parseUi(member);
			dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory.warmAsync(inventories);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Inventory decode failed for {}", name, exception);
			inventories = InventorySnapshot.empty();
		}

		PetSnapshot pets;
		try {
			pets = PetSnapshot.fromMember(member);
			dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory.warmPetsAsync(pets);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Pets decode failed for {}", name, exception);
			pets = PetSnapshot.empty();
		}

		CollectionSnapshot collections;
		try {
			collections = CollectionSnapshot.fromProfile(best, members, uuid, name);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Collections decode failed for {}", name, exception);
			collections = CollectionSnapshot.empty();
		}

		GardenSnapshot garden;
		try {
			garden = GardenSnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Garden member parse failed for {}", name, exception);
			garden = GardenSnapshot.empty();
		}

		MiningSnapshot mining;
		try {
			mining = MiningSnapshot.fromMember(member);
			mining = mining.withColeWeight(ColeWeight.calculate(mining, collections, member));
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Mining member parse failed for {}", name, exception);
			mining = MiningSnapshot.empty();
		}
		ForagingSnapshot foraging;
		try {
			foraging = ForagingSnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Foraging member parse failed for {}", name, exception);
			foraging = ForagingSnapshot.empty();
		}
		FishingSnapshot fishing;
		try {
			fishing = FishingSnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Fishing member parse failed for {}", name, exception);
			fishing = FishingSnapshot.empty();
		}
		CrimsonSnapshot crimson;
		try {
			crimson = CrimsonSnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Crimson member parse failed for {}", name, exception);
			crimson = CrimsonSnapshot.empty();
		}
		RiftSnapshot rift;
		try {
			rift = RiftSnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Rift member parse failed for {}", name, exception);
			rift = RiftSnapshot.empty();
		}
		BestiarySnapshot bestiary;
		try {
			bestiary = BestiarySnapshot.fromMember(member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Bestiary member parse failed for {}", name, exception);
			bestiary = BestiarySnapshot.empty();
		}
		EventsSnapshot events;
		try {
			events = EventsSnapshot.fromMember(member, root, uuid);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			BetterPV.LOGGER.warn("Events member parse failed for {}", name, exception);
			events = EventsSnapshot.empty();
		}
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
		BetterPV.LOGGER.info("Profile ready for {} (nw={})", name, nwText);
		AuctionSnapshot auctionSnapshot = auctions == null ? AuctionSnapshot.empty() : auctions;
		auctionSnapshot = auctionSnapshot.withStats(AuctionSnapshot.Stats.fromMember(member));
		PlayerStatsSnapshot playerStats = FarmingFortuneEstimate.attach(PlayerStatsCalculator.fromMember(member), member, inventoryCategories);
		crimson = crimson.withPlayerStats(playerStats);

		LoadedProfile loaded = new LoadedProfile(
			snapshot,
			dungeons,
			inventories,
			pets,
			auctionSnapshot,
			collections,
			garden,
			mining,
			foraging,
			fishing,
			crimson,
			rift,
			bestiary,
			events,
			misc,
			museumMember,
			profileId,
			root,
			choices,
			senither,
			lily,
			networthNormal,
			networthNonCosmetic,
			networthUnsoulbound,
			networthUnsoulboundNonCosmetic,
			ArmorStacks.fromMember(member),
			playerStats,
			null
		);

		if (includeNetworth && !pricesReady) {
			scheduleNetworthRefresh(loaded, member, best, museumMember, inventoryCategories, null);
		}
		return loaded;
	}

	private static void scheduleNetworthRefresh(
		LoadedProfile base,
		JsonObject member,
		JsonObject profile,
		JsonObject museumMember,
		Map<String, List<InventoryDecoder.Stack>> inventoryCategories,
		Consumer<LoadedProfile> onUpdate
	) {
		if (base == null || !base.ok() || base.snapshot() == null || base.snapshot().playerUuid() == null) {
			return;
		}
		var scope = BetterPvSessionAuth.requestScope();
		String name = base.snapshot().playerName();
		CompletableFuture.runAsync(() -> {
			ItemPricer.awaitReady(30_000L);
			if (!ItemPricer.isReady() || !BetterPvSessionAuth.isCurrent(scope)) {
				return;
			}
			try {
				NetworthBreakdown normal = NetworthCalculator.calculate(
					member, profile, museumMember, inventoryCategories, NetworthMode.NORMAL
				);
				NetworthBreakdown nonCosmetic = NetworthCalculator.calculate(
					member, profile, museumMember, inventoryCategories, NetworthMode.NON_COSMETIC
				);
				NetworthBreakdown unsoulbound = NetworthCalculator.calculate(
					member, profile, museumMember, inventoryCategories, NetworthMode.UNSOULBOUND
				);
				NetworthBreakdown unsoulboundNonCosmetic = NetworthCalculator.calculate(
					member, profile, museumMember, inventoryCategories, NetworthMode.UNSOULBOUND_NON_COSMETIC
				);
				String nwText = normal.total() > 0 ? FormatUtil.shortCoins(normal.total()) : "-";
				LoadedProfile refreshed = new LoadedProfile(
					base.snapshot().withNetworthText(nwText),
					base.dungeons(),
					base.inventories(),
					base.pets(),
					base.auctions(),
					base.collections(),
					base.garden(),
					base.mining(),
					base.foraging(),
					base.fishing(),
					base.crimson(),
					base.rift(),
					base.bestiary(),
					base.events(),
					base.misc(),
					museumMember != null ? museumMember : base.museumMember(),
					base.profileId(),
					base.profilesRoot(),
					base.profiles(),
					base.senither(),
					base.lily(),
					normal,
					nonCosmetic,
					unsoulbound,
					unsoulboundNonCosmetic,
					base.armor(),
					base.playerStats(),
					null
				);
				if (!BetterPvSessionAuth.isCurrent(scope)) return;
				if (onUpdate != null) {
					onUpdate.accept(refreshed);
				}
				for (Consumer<LoadedProfile> listener : NETWORTH_LISTENERS) {
					try {
						listener.accept(refreshed);
					} catch (RuntimeException listenerError) {
						BetterPV.LOGGER.debug("Networth listener failed for {}", name, listenerError);
					}
				}
			} catch (RuntimeException exception) {
				if (!SoftDataFailure.isSoft(exception)) {
					throw exception;
				}
				BetterPV.LOGGER.warn("Deferred networth refresh failed for {}", name, exception);
			}
		}, ENRICH_EXECUTOR);
	}

	private static final java.util.concurrent.CopyOnWriteArrayList<Consumer<LoadedProfile>> NETWORTH_LISTENERS =
		new java.util.concurrent.CopyOnWriteArrayList<>();

	/** Registers a listener for deferred networth refreshes (screen generation must filter stale). */
	public static void addNetworthListener(Consumer<LoadedProfile> listener) {
		if (listener != null) {
			NETWORTH_LISTENERS.addIfAbsent(listener);
		}
	}

	public static void removeNetworthListener(Consumer<LoadedProfile> listener) {
		if (listener != null) {
			NETWORTH_LISTENERS.remove(listener);
		}
	}

	public static String coopMemberDisplayName(CoopMemberRef member) {
		return ProfileCoopIndex.coopMemberDisplayName(member);
	}

	public static boolean coopNameResolved(CoopMemberRef member) {
		return ProfileCoopIndex.coopNameResolved(member);
	}

	public static void warmCoopMemberNames(
		List<ProfileChoice> choices,
		String viewedUuidUndashed,
		String viewedName,
		Runnable onResolved
	) {
		ProfileCoopIndex.warmCoopMemberNames(choices, viewedUuidUndashed, viewedName, onResolved);
	}

	public static JsonObject findMuseumMember(JsonObject museumRoot, String profileId, String undashed) {
		return ProfileMuseumLookup.findMuseumMember(museumRoot, profileId, undashed);
	}
}
