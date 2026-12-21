package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.SoftDataFailure;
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
import dev.vy.betterpv.client.data.GardenSnapshot;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.data.MiningSnapshot;
import dev.vy.betterpv.client.data.MuseumCache;
import dev.vy.betterpv.client.data.PetSnapshot;
import dev.vy.betterpv.client.data.PlayerStatsCalculator;
import dev.vy.betterpv.client.data.PlayerStatsSnapshot;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import dev.vy.betterpv.client.data.RiftSnapshot;
import dev.vy.betterpv.client.price.HypixelCollectionsCache;
import dev.vy.betterpv.client.price.HypixelItemsCache;
import dev.vy.betterpv.client.gui.nav.PvTab;
import dev.vy.betterpv.client.networth.InventoryDecoder;
import dev.vy.betterpv.client.networth.NetworthBreakdown;
import dev.vy.betterpv.client.networth.NetworthCalculator;
import dev.vy.betterpv.client.price.ItemPricer;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * After Home core is shown, fills remaining tabs one job at a time.
 * Clicking a tab moves that job to the front of the pending queue.
 */
final class ProfileEnrichmentSession {
	enum Job {
		INVENTORY,
		DUNGEONS,
		PETS,
		COLLECTIONS,
		MINING,
		GARDEN,
		FORAGING,
		FISHING,
		CRIMSON,
		RIFT,
		BESTIARY,
		EVENTS,
		AUCTIONS,
		AUCTION_HISTORY,
		MUSEUM,
		NETWORTH
	}

	private static final Job[] DEFAULT_ORDER = {
		Job.DUNGEONS,
		Job.INVENTORY,
		Job.PETS,
		Job.COLLECTIONS,
		Job.MINING,
		Job.GARDEN,
		Job.FORAGING,
		Job.FISHING,
		Job.CRIMSON,
		Job.RIFT,
		Job.BESTIARY,
		Job.EVENTS,
		Job.AUCTIONS,
		Job.MUSEUM,
		Job.NETWORTH
	};

	private final Object lock = new Object();
	private final ArrayDeque<Job> pending = new ArrayDeque<>();
	private final EnumSet<Job> done = EnumSet.noneOf(Job.class);
	private final EnumSet<Job> started = EnumSet.noneOf(Job.class);
	private final EnumSet<Job> waitedForItems = EnumSet.noneOf(Job.class);

	private final String name;
	private final UUID uuid;
	private final String cleanedNameKey;
	private final JsonObject root;
	private final JsonObject best;
	private final JsonObject members;
	private final JsonObject member;
	private final String profileId;
	private final Consumer<ProfileFetcher.LoadedProfile> onUpdate;
	private final Executor executor;

	private final CompletableFuture<Optional<JsonObject>> electionFut;
	private final CompletableFuture<Optional<JsonObject>> auctionFut;
	private final CompletableFuture<Optional<JsonArray>> soldFut;
	private final CompletableFuture<Optional<JsonArray>> bidsFut;

	private ProfileFetcher.LoadedProfile current;
	private Map<String, List<InventoryDecoder.Stack>> inventoryCategories;
	private volatile boolean cancelled;
	private Runnable cancelPriceWatch;
	private int waiting;
	private boolean incomplete;
	private boolean waitedForCollections;
	private boolean collectionsPublished;
	private boolean miningWaiting;
	/** Guarded by {@link #lock}; false once the loop has drained the queue. */
	private boolean running = true;

	ProfileEnrichmentSession(
		ProfileFetcher.LoadedProfile core,
		String cleanedNameKey,
		JsonObject root,
		JsonObject best,
		JsonObject members,
		JsonObject member,
		CompletableFuture<Optional<JsonObject>> electionFut,
		CompletableFuture<Optional<JsonObject>> auctionFut,
		CompletableFuture<Optional<JsonArray>> soldFut,
		CompletableFuture<Optional<JsonArray>> bidsFut,
		Consumer<ProfileFetcher.LoadedProfile> onUpdate,
		Executor executor,
		boolean complete
	) {
		this.current = core;
		this.name = core.snapshot().playerName();
		this.uuid = core.snapshot().playerUuid();
		this.cleanedNameKey = cleanedNameKey;
		this.root = root;
		this.best = best;
		this.members = members;
		this.member = member;
		this.profileId = core.profileId();
		this.electionFut = electionFut;
		this.auctionFut = auctionFut;
		this.soldFut = soldFut;
		this.bidsFut = bidsFut;
		this.onUpdate = onUpdate;
		this.executor = executor;
		this.running = !complete;
		if (complete) this.done.addAll(java.util.List.of(DEFAULT_ORDER));
		else for (Job job : DEFAULT_ORDER) this.pending.addLast(job);
	}

	void cancel() {
		synchronized (this.lock) {
			this.cancelled = true;
			if (this.cancelPriceWatch != null) {
				this.cancelPriceWatch.run();
				this.cancelPriceWatch = null;
			}
		}
	}

	void start() {
		this.executor.execute(this::runLoop);
	}

	void prioritize(PvTab tab) {
		Job job = jobForTab(tab);
		if (job == null) {
			return;
		}
		synchronized (this.lock) {
			if (this.cancelled || this.done.contains(job) || this.started.contains(job)) {
				return;
			}
			// Dependencies go in front of the requested job, so add the job first.
			this.pending.remove(job);
			this.pending.addFirst(job);
			if (job == Job.MINING && !this.done.contains(Job.COLLECTIONS) && !this.started.contains(Job.COLLECTIONS)) {
				this.pending.remove(Job.COLLECTIONS);
				this.pending.addFirst(Job.COLLECTIONS);
			}
		}
	}

	boolean matches(UUID uuid, String profileId) {
		return this.uuid != null && this.uuid.equals(uuid)
			&& this.profileId != null && this.profileId.equals(profileId);
	}

	/** Re-runs networth after museum data arrives, even when the queue had drained. */
	void requeueNetworth() {
		synchronized (this.lock) {
			if (this.cancelled) return;
			this.done.remove(Job.NETWORTH);
			this.started.remove(Job.NETWORTH);
		}
		enqueueLate(Job.NETWORTH);
	}

	private void deferUntil(Job job, CompletableFuture<?> future) {
		synchronized (this.lock) { waiting++; }
		future.whenComplete((ignored, error) -> enqueueLate(job, true));
	}

	/** Queues a job that became runnable later, restarting the loop if it already drained. */
	private void enqueueLate(Job job) {
		enqueueLate(job, false);
	}

	private void enqueueLate(Job job, boolean finishesWait) {
		boolean restart;
		synchronized (this.lock) {
			if (finishesWait) waiting--;
			if (this.cancelled) {
				return;
			}
			this.pending.remove(job);
			this.pending.addLast(job);
			restart = !this.running;
			this.running = true;
		}
		if (restart) {
			this.executor.execute(this::runLoop);
		}
	}

	boolean finishIfDrained(ProfileFetcher.LoadedProfile snapshot, Runnable finish) {
		synchronized (this.lock) {
			if (running || !pending.isEmpty() || cancelled || waiting != 0 || miningWaiting || incomplete || current != snapshot) return false;
			finish.run();
			return true;
		}
	}

	static Job jobForTab(PvTab tab) {
		if (tab == null) {
			return null;
		}
		return switch (tab) {
			case HOME -> Job.NETWORTH;
			case DUNGEONS -> Job.DUNGEONS;
			case INVENTORIES -> Job.INVENTORY;
			case PETS -> Job.PETS;
			case AUCTIONS -> Job.AUCTIONS;
			case COLLECTIONS -> Job.COLLECTIONS;
			case GARDEN -> Job.GARDEN;
			case MINING -> Job.MINING;
			case FORAGING -> Job.FORAGING;
			case FISHING -> Job.FISHING;
			case CRIMSON -> Job.CRIMSON;
			case RIFT -> Job.RIFT;
			case MUSEUM -> Job.MUSEUM;
			case BESTIARY -> Job.BESTIARY;
			case EVENTS -> Job.EVENTS;
		};
	}

	private void runLoop() {
		long sessionStartedNanos = System.nanoTime();
		boolean drained = false;
		try {
			while (!this.cancelled) {
				Job next;
				ProfileFetcher.LoadedProfile drainedSnapshot = null;
				synchronized (this.lock) {
					next = this.pending.pollFirst();
					if (next != null) {
						this.started.add(next);
					} else {
						this.running = false;
						if (waiting == 0) inventoryCategories = null;
						drainedSnapshot = current;
					}
				}
				if (next == null) {
					drained = true;
					ProfileFetcher.publishEnriched(this, this.cleanedNameKey, drainedSnapshot, true);
					break;
				}
				long jobStartedNanos = System.nanoTime();
				try {
					runJob(next);
					BetterPV.LOGGER.info(
						"[PV timing] {} job {} took {}ms (at {}ms)",
						this.name,
						next,
						(System.nanoTime() - jobStartedNanos) / 1_000_000L,
						(System.nanoTime() - sessionStartedNanos) / 1_000_000L
					);
				} catch (RuntimeException exception) {
					// Soft or hard: keep enriching other tabs. Core is already on screen;
					// aborting the session would strand the rest of the viewer empty.
					incomplete = true;
					BetterPV.LOGGER.warn("Enrichment job {} failed for {}", next, this.name, exception);
				}
				synchronized (this.lock) {
					this.done.add(next);
				}
			}
		} finally {
			// A drained loop already cleared running under the lock; clearing it again here
			// could hide a loop that enqueueLate restarted in between.
			if (!drained) {
				synchronized (this.lock) {
					this.running = false;
				}
			}
		}
	}

	private void runJob(Job job) {
		switch (job) {
			case INVENTORY -> runInventory();
			case DUNGEONS -> runDungeons();
			case PETS -> runPets();
			case COLLECTIONS -> runCollections();
			case MINING -> runMining();
			case GARDEN -> runGarden();
			case FORAGING -> runForaging();
			case FISHING -> runFishing();
			case CRIMSON -> runCrimson();
			case RIFT -> runRift();
			case BESTIARY -> runBestiary();
			case EVENTS -> runEvents();
			case AUCTIONS -> runAuctions();
			case AUCTION_HISTORY -> runAuctionHistory();
			case MUSEUM -> runMuseum();
			case NETWORTH -> runNetworth();
		}
	}

	private void publish(ProfileFetcher.LoadedProfile next) {
		if (this.cancelled || next == null || !next.ok()) {
			return;
		}
		this.current = next;
		if (ProfileFetcher.publishEnriched(this, this.cleanedNameKey, next, false) && this.onUpdate != null) {
			this.onUpdate.accept(next);
		}
	}

	private void runInventory() {
		boolean itemsReady = HypixelItemsCache.isReady();
		InventoryDecoder.withSharedDecode(() -> {
			ensureInventoryCategories();
			InventorySnapshot inventories;
			try {
				inventories = InventoryDecoder.parseUi(this.member);
				if (net.minecraft.client.Minecraft.getInstance() != null) {
					dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory.warmAsync(inventories);
				}
			} catch (RuntimeException exception) {
				if (!SoftDataFailure.isSoft(exception)) {
					throw exception;
				}
				incomplete = true;
				BetterPV.LOGGER.warn("Inventory decode failed for {}", this.name, exception);
				inventories = InventorySnapshot.empty();
			}
			PlayerStatsSnapshot baseStats = itemsReady ? PlayerStatsCalculator.fromMember(this.member) : this.current.playerStats();
			PlayerStatsSnapshot stats = FarmingFortuneEstimate.attach(baseStats, this.member, this.inventoryCategories);
			CrimsonSnapshot crimson = this.current.crimson() == null
				? CrimsonSnapshot.empty().withPlayerStats(stats)
				: this.current.crimson().withPlayerStats(stats);
			publish(merge(
				this.current,
				null, inventories, null, null, null, null, null, null, null, crimson,
				null, null, null, null, null,
				null, null, null, null,
				null,
				stats
			));
		});
		if (!itemsReady) refreshWhenItemsArrive(Job.INVENTORY);
	}

	private void refreshWhenItemsArrive(Job job) {
		if (net.minecraft.client.Minecraft.getInstance() == null) return;
		if (waitedForItems.add(job)) {
			deferUntil(job, HypixelItemsCache.whenReady(8_000L));
		} else {
			incomplete = true;
		}
	}

	private void runDungeons() {
		if (!this.electionFut.isDone()) {
			deferUntil(Job.DUNGEONS, this.electionFut);
			return;
		}
		JsonObject election = joinOptional(this.electionFut, "election").orElse(null);
		ensureInventoryCategories();
		DungeonSnapshot dungeons = ProfileFetcher.parseDungeonsPublic(
			this.member, null, election, this.inventoryCategories
		);
		publish(merge(
			this.current,
			dungeons, null, null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runPets() {
		PetSnapshot pets;
		try {
			pets = PetSnapshot.fromMember(this.member);
			dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory.warmPetsAsync(pets);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Pets decode failed for {}", this.name, exception);
			pets = PetSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, pets, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runCollections() {
		if (!waitedForCollections && !HypixelCollectionsCache.isReady()) {
			waitedForCollections = true;
			deferUntil(Job.COLLECTIONS, HypixelCollectionsCache.whenReady(8_000L));
			return;
		}
		if (!HypixelCollectionsCache.isReady()) incomplete = true;
		CollectionSnapshot collections;
		try {
			collections = CollectionSnapshot.fromAvailableCatalog(this.best, this.members, this.uuid, this.name);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Collections decode failed for {}", this.name, exception);
			collections = CollectionSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, collections, null, null, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
		collectionsPublished = true;
		if (miningWaiting) {
			miningWaiting = false;
			enqueueLate(Job.MINING);
		}
	}

	private void runMining() {
		// Collections may be waiting on its catalog. Keep the estimator's inputs consistent.
		if (!collectionsPublished) {
			this.miningWaiting = true;
			return;
		}
		MiningSnapshot mining;
		try {
			mining = MiningSnapshot.fromMember(this.member);
			mining = mining.withColeWeight(ColeWeight.calculate(mining, this.current.collections(), this.member));
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Mining member parse failed for {}", this.name, exception);
			mining = MiningSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, mining, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runGarden() {
		GardenSnapshot garden;
		try {
			garden = GardenSnapshot.fromMember(this.member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Garden member parse failed for {}", this.name, exception);
			garden = GardenSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, garden, null, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runForaging() {
		ForagingSnapshot foraging;
		try {
			foraging = ForagingSnapshot.fromMember(this.member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Foraging member parse failed for {}", this.name, exception);
			foraging = ForagingSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, foraging, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runFishing() {
		FishingSnapshot fishing;
		try {
			fishing = FishingSnapshot.fromMember(this.member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Fishing member parse failed for {}", this.name, exception);
			fishing = FishingSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, fishing, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runCrimson() {
		boolean itemsReady = HypixelItemsCache.isReady();
		CrimsonSnapshot crimson;
		try {
			crimson = CrimsonSnapshot.fromMember(this.member);
			crimson = crimson.withPlayerStats(
				this.current.playerStats() == null ? PlayerStatsSnapshot.empty() : this.current.playerStats()
			);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Crimson member parse failed for {}", this.name, exception);
			crimson = CrimsonSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, null, crimson,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
		if (!itemsReady) refreshWhenItemsArrive(Job.CRIMSON);
	}

	private void runRift() {
		RiftSnapshot rift;
		try {
			rift = RiftSnapshot.fromMember(this.member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Rift member parse failed for {}", this.name, exception);
			rift = RiftSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, null, null,
			rift, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runBestiary() {
		BestiarySnapshot bestiary;
		try {
			bestiary = BestiarySnapshot.fromMember(this.member);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Bestiary member parse failed for {}", this.name, exception);
			bestiary = BestiarySnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, null, null,
			null, bestiary, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runEvents() {
		EventsSnapshot events;
		try {
			events = EventsSnapshot.fromMember(this.member, this.root, this.uuid);
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) {
				throw exception;
			}
			incomplete = true;
			BetterPV.LOGGER.warn("Events member parse failed for {}", this.name, exception);
			events = EventsSnapshot.empty();
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, null, null,
			null, null, events, null, null,
			null, null, null, null, null, null
		));
	}

	// Active listings come from Vyriv in ~200ms; Coflnet history can take seconds, so it
	// joins later as its own job instead of holding the loop.
	private void runAuctions() {
		if (!this.auctionFut.isDone()) {
			deferUntil(Job.AUCTIONS, this.auctionFut);
			return;
		}
		boolean historyReady = this.soldFut.isDone() && this.bidsFut.isDone();
		publishAuctions(historyReady);
		if (!historyReady) {
			deferUntil(Job.AUCTION_HISTORY, CompletableFuture.allOf(this.soldFut, this.bidsFut));
		}
	}

	private void runAuctionHistory() {
		publishAuctions(true);
	}

	private void publishAuctions(boolean withHistory) {
		AuctionSnapshot auctions = AuctionSnapshot.build(
			this.uuid,
			joinOptional(this.auctionFut, "auctions").orElse(null),
			withHistory ? joinOptional(this.soldFut, "sold auctions").orElse(null) : null,
			withHistory ? joinOptional(this.bidsFut, "auction bids").orElse(null) : null
		);
		auctions = auctions.withStats(AuctionSnapshot.Stats.fromMember(this.member)).withHistoryLoading(!withHistory);
		publish(merge(
			this.current,
			null, null, null, auctions, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null, null, null, null, null
		));
	}

	private void runMuseum() {
		JsonObject museumMember = cachedMuseumMember();
		if (museumMember == null) {
			return;
		}
		publish(merge(
			this.current,
			null, null, null, null, null, null, null, null, null, null,
			null, null, null, museumMember, null,
			null, null, null, null, null, null
		));
	}

	private void runNetworth() {
		synchronized (this.lock) {
			if (this.cancelled) return;
			if (this.cancelPriceWatch == null) {
				this.cancelPriceWatch = ItemPricer.watchPrices(() -> enqueueLate(Job.NETWORTH));
				if (!HypixelItemsCache.isReady()) HypixelItemsCache.whenReady(30_000).thenRun(() -> {
					if (HypixelItemsCache.isReady()) enqueueLate(Job.NETWORTH);
				});
			}
		}
		if (!ItemPricer.isReady()) return;
		long startedNanos = System.nanoTime();
		ensureInventoryCategories();
		long decodedNanos = System.nanoTime();
		JsonObject museumMember = cachedMuseumMember();
		Map<String, List<InventoryDecoder.Stack>> categories = new LinkedHashMap<>(this.inventoryCategories);
		categories.put("museum", InventoryDecoder.parseMuseum(museumMember));
		long museumParsedNanos = System.nanoTime();

		var values = NetworthCalculator.calculateModes(this.member, this.best, museumMember, categories);
		long calcNanos = System.nanoTime();
		BetterPV.LOGGER.info(
			"[PV timing] {} networth split decode={}ms museum={} museumParse={}ms calc={}ms",
			this.name,
			(decodedNanos - startedNanos) / 1_000_000L,
			museumMember == null ? "none" : "cached",
			(museumParsedNanos - decodedNanos) / 1_000_000L,
			(calcNanos - museumParsedNanos) / 1_000_000L
		);

		String nwText = values.normal().total() > 0 ? FormatUtil.shortCoins(values.normal().total()) : "-";
		ProfileSnapshot snapshot = this.current.snapshot().withNetworthText(nwText);
		ProfileFetcher.LoadedProfile next = merge(
			this.current,
			null, null, null, null, null, null, null, null, null, null,
			null, null, null, museumMember, snapshot,
			values.normal(), values.nonCosmetic(), values.unsoulbound(), values.unsoulboundNonCosmetic(), null, null
		);
		publish(next);
	}

	// Museum is only ever fetched by the Museum tab; /pv and networth just reuse what it cached.
	private JsonObject cachedMuseumMember() {
		MuseumCache.Entry entry = MuseumCache.get(this.uuid, this.profileId);
		return entry != null ? entry.museumMember() : this.current.museumMember();
	}

	private void ensureInventoryCategories() {
		if (this.inventoryCategories == null) {
			this.inventoryCategories = InventoryDecoder.parseCategories(this.member, null);
		}
	}

	/** Null fields keep the previous {@code base} value. */
	private static ProfileFetcher.LoadedProfile merge(
		ProfileFetcher.LoadedProfile base,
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
		JsonObject museumMember,
		ProfileSnapshot snapshot,
		NetworthBreakdown nwNormal,
		NetworthBreakdown nwNonCosmetic,
		NetworthBreakdown nwUnsoulbound,
		NetworthBreakdown nwUnsoulboundNonCosmetic,
		net.minecraft.world.item.ItemStack[] armor,
		PlayerStatsSnapshot playerStats
	) {
		return new ProfileFetcher.LoadedProfile(
			snapshot != null ? snapshot : base.snapshot(),
			dungeons != null ? dungeons : base.dungeons(),
			inventories != null ? inventories : base.inventories(),
			pets != null ? pets : base.pets(),
			auctions != null ? auctions : base.auctions(),
			collections != null ? collections : base.collections(),
			garden != null ? garden : base.garden(),
			mining != null ? mining : base.mining(),
			foraging != null ? foraging : base.foraging(),
			fishing != null ? fishing : base.fishing(),
			crimson != null ? crimson : base.crimson(),
			rift != null ? rift : base.rift(),
			bestiary != null ? bestiary : base.bestiary(),
			events != null ? events : base.events(),
			base.misc(),
			museumMember != null ? museumMember : base.museumMember(),
			base.profileId(),
			base.profilesRoot(),
			base.profiles(),
			base.senither(),
			base.lily(),
			nwNormal != null ? nwNormal : base.networthNormal(),
			nwNonCosmetic != null ? nwNonCosmetic : base.networthNonCosmetic(),
			nwUnsoulbound != null ? nwUnsoulbound : base.networthUnsoulbound(),
			nwUnsoulboundNonCosmetic != null ? nwUnsoulboundNonCosmetic : base.networthUnsoulboundNonCosmetic(),
			armor != null ? armor : base.armor(),
			playerStats != null ? playerStats : base.playerStats(),
			null
		);
	}

	/** Join a network future without aborting enrichment on failure. */
	private <T> Optional<T> joinOptional(CompletableFuture<Optional<T>> future, String label) {
		try {
			Optional<T> value = future.join();
			if (value == null || value.isEmpty()) incomplete = true;
			return value == null ? Optional.empty() : value;
		} catch (RuntimeException exception) {
			incomplete = true;
			BetterPV.LOGGER.warn("Enrichment {} future failed for {}", label, this.name, exception);
			return Optional.empty();
		}
	}
}
