package dev.vy.betterpv.client.gui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.BetterPVConfig;
import dev.vy.betterpv.client.api.HypixelApiClient;
import dev.vy.betterpv.client.api.ProfileFetcher;
import dev.vy.betterpv.client.compat.PvProfileImcPublisher;
import dev.vy.betterpv.client.data.EliteRankings;
import dev.vy.betterpv.client.data.MiscStatsSnapshot;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import dev.vy.betterpv.client.gui.auctions.AuctionPage;
import dev.vy.betterpv.client.gui.bestiary.BestiaryPage;
import dev.vy.betterpv.client.gui.cats.CatInvasion;
import dev.vy.betterpv.client.gui.cats.CatTrigger;
import dev.vy.betterpv.client.gui.collections.CollectionsPage;
import dev.vy.betterpv.client.gui.crimson.CrimsonPage;
import dev.vy.betterpv.client.gui.dungeons.DungeonChestsPage;
import dev.vy.betterpv.client.gui.dungeons.DungeonPage;
import dev.vy.betterpv.client.gui.events.EventsPage;
import dev.vy.betterpv.client.gui.fishing.FishingPage;
import dev.vy.betterpv.client.gui.fishing.FishingTrophyTrialPage;
import dev.vy.betterpv.client.gui.foraging.ForagingPage;
import dev.vy.betterpv.client.gui.garden.GardenPage;
import dev.vy.betterpv.client.gui.home.HomePage;
import dev.vy.betterpv.client.gui.home.page.EssencePage;
import dev.vy.betterpv.client.gui.home.page.MiscStatsPage;
import dev.vy.betterpv.client.gui.home.page.RecordsPage;
import dev.vy.betterpv.client.gui.inventories.InventoryPage;
import dev.vy.betterpv.client.gui.mining.MiningPage;
import dev.vy.betterpv.client.gui.museum.MuseumPage;
import dev.vy.betterpv.client.gui.nav.IconButtonBar;
import dev.vy.betterpv.client.gui.nav.MuseumSort;
import dev.vy.betterpv.client.gui.nav.PvSubTab;
import dev.vy.betterpv.client.gui.nav.PvTab;
import dev.vy.betterpv.client.gui.pets.PetsPage;
import dev.vy.betterpv.client.gui.rankings.RankingsPage;
import dev.vy.betterpv.client.gui.rift.RiftPage;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import dev.vy.betterpv.mixin.UpdaterTooltipAccessor;
import dev.vy.updater.UpdaterInput;
import dev.vy.updater.SharedUpdaterV2;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

public final class ProfileViewerScreen extends Screen {
	private final UpdaterInput updaterInput = new UpdaterInput();
	private static final int PAD = 8;
	private static final int TARGET_GUI_SCALE = 2;
	private static final int BOTTOM_FIT_ROOM = 39;
	private static final int TIP_SLIDER_GAP = 8;
	private static final long OPEN_ANIM_MS = 260L;
	private static final float OPEN_SCALE_START = 0.12F;

	private final String requestedName;
	private final boolean secretBan;
	private boolean secretBanScheduled;
	private final HomePage homePage;
	private final MiscStatsPage homeMiscPage = new MiscStatsPage();
	private final RecordsPage homeRecordsPage = new RecordsPage();
	private final EssencePage homeEssencePage = new EssencePage();
	private final DungeonPage dungeonPage = new DungeonPage();
	private final CalculatorInputFocus calculatorInput = new CalculatorInputFocus(
		this::calculatorFieldFocused, this::blurCalculatorFields, this::calculatorFocusChanged);
	private final DungeonChestsPage dungeonChestsPage = new DungeonChestsPage();
	private final InventoryPage inventoryPage = new InventoryPage();
	private final PetsPage petsPage = new PetsPage();
	private final AuctionPage auctionPage = new AuctionPage();
	private final CollectionsPage collectionsPage = new CollectionsPage();
	private final GardenPage gardenPage = new GardenPage();
	private final MiningPage miningPage = new MiningPage();
	private final ForagingPage foragingPage = new ForagingPage();
	private final FishingPage fishingPage = new FishingPage();
	private final FishingTrophyTrialPage fishingTrophyTrialPage = new FishingTrophyTrialPage();
	private final CrimsonPage crimsonPage = new CrimsonPage();
	private final RiftPage riftPage = new RiftPage();
	private final MuseumPage museumPage = new MuseumPage();
	private final BestiaryPage bestiaryPage = new BestiaryPage();
	private final EventsPage eventsPage = new EventsPage();
	private final RankingsPage rankingsPage = new RankingsPage();
	private final IconButtonBar topBar = new IconButtonBar();
	private final IconButtonBar sideBar = new IconButtonBar();
	private final IconButtonBar inventoryBar = new IconButtonBar();
	private final Map<PvTab, PvSubTab> subSelection = new EnumMap<>(PvTab.class);
	private final long openAnimStartMs = System.currentTimeMillis();
	private final ProfileSelectorController profileSelector = new ProfileSelectorController(this);
	private final ProfileScreenDataLoader dataLoader = new ProfileScreenDataLoader(this);
	private final InventorySplitLayout inventoryLayout = new InventorySplitLayout();
	private final BestiarySplitLayout bestiaryLayout = new BestiarySplitLayout();
	private float openPivotX;
	private float openPivotY;
	private final ProfileScaleSlider scaleSlider = new ProfileScaleSlider();
	private final CatTrigger catTrigger;
	private CatInvasion catInvasion;
	private final TipEasterEgg tipEasterEgg = new TipEasterEgg(report -> Minecraft.getInstance().delayCrash(report));
	private static final String DISCORD_FOOTER = "Join the Discord!";
	private int discordFooterX;
	private int discordFooterY;
	private int discordFooterWidth;
	private final SocialsMenu socialsMenu = new SocialsMenu(this::socialTarget, this::openExternalLink);
	private final SearchHistoryMenu searchHistory = new SearchHistoryMenu(BetterPVConfig::searchHistory, this::openSearchedPlayer);
	private boolean recordSearch;
	private ProfileViewerScale.Viewport scaleViewport;
	private ProfileViewerScale.Viewport sliderViewport;

	private PvTab tab = PvTab.HOME;
	private MuseumSort museumSort = MuseumSort.ALL;
	private boolean fetchStarted;
	private ProfileFetcher.ViewLoad profileLoad;
	private ProfileFetcher.LoadedProfile appliedProfile;
	private boolean dataReady;
	private String loadCorrelationId;
	private long loadStartedNanos;
	private boolean firstVisibleLogged;
	/** Set when fetch fails (e.g. unknown IGN). Shown instead of infinite loading. */
	private String loadError;
	/** Bumps on each fetch/switch so stale async results cannot overwrite newer state. */
	private int loadGeneration;
	private final Consumer<ProfileFetcher.LoadedProfile> networthListener = this::onDeferredNetworth;
	private boolean breakScheduled;
	private String profileId;
	private String preferredProfileId;
	private UUID playerUuid;
	private EditBox museumSearch;
	private EditBox inventorySearch;
	private String inventorySearchQuery = "";
	private List<IconButtonBar.Entry> topTabEntries;
	private PvTab cachedSideTab;
	private List<IconButtonBar.Entry> sideTabEntries = List.of();

	private JsonObject profilesRoot;
	private int panelXCache;
	private int panelYCache;
	private int panelWCache;
	private int panelHCache;
	private EditBox playerSearch;
	private String playerSearchError = "";
	private long playerSearchErrorUntilMs;

	public ProfileViewerScreen(String playerName) {
		this(playerName, PvTab.HOME);
	}

	public ProfileViewerScreen(String playerName, PvTab initialTab) {
		this(playerName, initialTab, null);
	}

	public ProfileViewerScreen(String playerName, PvTab initialTab, PvSubTab initialSub) {
		this(playerName, initialTab, initialSub, false);
	}

	public ProfileViewerScreen(String playerName, PvTab initialTab, PvSubTab initialSub, boolean catInvasion) {
		super(Component.translatable("betterpv.screen.title"));
		this.catTrigger = new CatTrigger(catInvasion);
		this.requestedName = playerName == null || playerName.isBlank() ? "?" : playerName.trim();
		this.secretBan = SecretBanTrigger.matches(this.requestedName);
		this.homePage = new HomePage(ProfileSnapshot.loading(this.requestedName));
		this.tab = initialTab == null ? PvTab.HOME : initialTab;
		for (PvTab t : PvTab.values()) {
			PvSubTab[] subs = t.subTabs();
			if (subs.length > 0) {
				this.subSelection.put(t, subs[0]);
			}
		}
		if (initialSub != null && new PvTab.Route(this.tab, initialSub).valid()) {
			this.subSelection.put(this.tab, initialSub);
		}
	}

	/** Same SkyBlock profile and page, different co-op member. */
	ProfileViewerScreen forCoopMember(String playerName, String coopProfileId) {
		ProfileViewerScreen next = new ProfileViewerScreen(playerName, this.tab);
		next.subSelection.putAll(this.subSelection);
		next.homeEssencePage.select(this.homeEssencePage.selectedEntry().def().id());
		next.museumSort = this.museumSort;
		next.preferredProfileId = coopProfileId;
		return next;
	}

	@Override
	protected void init() {
		super.init();
		this.inventorySearch = new EditBox(
			this.font,
			0,
			0,
			100,
			InventorySplitLayout.SEARCH_H,
			Component.translatable("betterpv.inv.search")
		);
		this.inventorySearch.setMaxLength(64);
		this.inventorySearch.setBordered(false);
		// EditBox colours are ARGB - stripping alpha makes typed text invisible.
		this.inventorySearch.setTextColor(PvDraw.COLOR_TEXT);
		this.inventorySearch.setTextColorUneditable(PvDraw.COLOR_MUTED);
		this.inventorySearch.setValue(this.inventorySearchQuery);
		this.inventorySearch.setResponder(value -> {
			this.inventorySearchQuery = value;
			this.inventoryPage.setSearchQuery(value);
			this.bestiaryPage.setSearchQuery(value);
		});
		this.inventorySearch.setVisible(false);
		this.addWidget(this.inventorySearch);

		this.museumSearch = new EditBox(this.font, 0, 0, 90, 15, Component.literal("Search museum"));
		this.museumSearch.setMaxLength(64);
		this.museumSearch.setBordered(false);
		this.museumSearch.setTextColor(PvDraw.COLOR_TEXT);
		this.museumSearch.setTextColorUneditable(PvDraw.COLOR_MUTED);
		this.museumSearch.setResponder(this.museumPage::setSearchQuery);
		this.museumPage.setSearchQuery("");
		this.museumSearch.setVisible(false);
		this.addWidget(this.museumSearch);

		this.playerSearch = new EditBox(
			this.font,
			0,
			0,
			120,
			InventorySplitLayout.SEARCH_H,
			Component.translatable("betterpv.home.search_hint")
		);
		this.playerSearch.setMaxLength(16);
		this.playerSearch.setBordered(false);
		this.playerSearch.setTextColor(PvDraw.COLOR_TEXT);
		this.playerSearch.setTextColorUneditable(PvDraw.COLOR_MUTED);
		this.playerSearch.setHint(Component.translatable("betterpv.home.search_hint"));
		this.playerSearch.setVisible(false);
		this.addWidget(this.playerSearch);

		if (this.secretBan) {
			return;
		}
		if (this.fetchStarted) {
			// removed() drops this while a link confirm screen is up; late networth still needs to land.
			ProfileFetcher.addNetworthListener(this.networthListener);
			return;
		}
		this.fetchStarted = true;
		int generation = ++this.loadGeneration;
		ProfileFetcher.ViewLoad view = beginProfileLoad();
		ProfileFetcher.addNetworthListener(this.networthListener);
		ProfileFetcher.fetch(this.requestedName, this.dataReady ? this.profileId : this.preferredProfileId, view, updated -> {
			Minecraft client = Minecraft.getInstance();
			if (client == null) {
				return;
			}
			client.execute(() -> {
				if (client.gui.screen() != this || generation != this.loadGeneration || !view.isOpen()) {
					return;
				}
				if (updated == null || !updated.ok()) {
					return;
				}
				applyLoadedProfile(updated);
			});
		}, this.loadCorrelationId, this.loadStartedNanos).whenComplete((loaded, error) -> {
			Minecraft client = Minecraft.getInstance();
			if (client == null) {
				return;
			}
			client.execute(() -> {
				if (client.gui.screen() != this || generation != this.loadGeneration || !view.isOpen()) {
					return;
				}
				ProfileFetcher.LoadedProfile displayed = loaded;
				if (error != null || loaded == null) {
					BetterPV.LOGGER.warn(
						"Profile fetch failed for {}",
						this.requestedName,
						error
					);
					String message = error != null && error.getMessage() != null
						? error.getMessage()
						: "Couldn't load profile";
					displayed = ProfileFetcher.failed(this.requestedName, message);
				}
				if (!displayed.ok()) {
					BetterPV.LOGGER.warn("Profile fetch failed for {}: {}", this.requestedName, displayed.error());
					this.loadError = friendlyLoadError(displayed.error());
					return;
				}
				this.loadError = null;
				PvProfileImcPublisher.publish(displayed);
				applyLoadedProfile(displayed);
				this.dataReady = true;
				profileCoreApplied(view);
				if (this.recordSearch && displayed.snapshot() != null) {
					this.recordSearch = false;
					BetterPVConfig.recordSearch(displayed.snapshot().playerUuid(), displayed.snapshot().playerName());
				}
				BetterPV.LOGGER.info(
					"[PV timing] event=render_thread_applied correlation_id={} player={} elapsed_ms={}",
					this.loadCorrelationId,
					this.requestedName,
					(System.nanoTime() - this.loadStartedNanos) / 1_000_000L
				);
			});
		});
	}

	private void onDeferredNetworth(ProfileFetcher.LoadedProfile updated) {
		Minecraft client = Minecraft.getInstance();
		if (client == null || updated == null || !updated.ok()) {
			return;
		}
		client.execute(() -> {
			if (client.gui.screen() != this || !this.dataReady || this.profileLoad == null || !this.profileLoad.isOpen()
				|| this.profilesRoot != updated.profilesRoot()) {
				return;
			}
			if (this.playerUuid != null && updated.snapshot() != null
				&& this.playerUuid.equals(updated.snapshot().playerUuid())
				&& (this.profileId == null || this.profileId.equals(updated.profileId()))) {
				applyLoadedProfile(updated);
			}
		});
	}

	@Override
	public void removed() {
		if (this.getFocused() == this.calculatorInput) this.setFocused(null);
		cancelCatInvasion();
		if (this.profileLoad != null) this.profileLoad.close();
		this.bestiaryPage.clearSelection();
		this.fetchStarted = false;
		this.tipEasterEgg.reset();
		this.socialsMenu.close();
		this.searchHistory.close();
		ProfileFetcher.removeNetworthListener(this.networthListener);
		super.removed();
	}

	private void cancelCatInvasion() {
		this.catTrigger.cancel();
		if (this.catInvasion == null) return;
		this.catInvasion.cancel();
		this.catInvasion = null;
	}

	ProfileFetcher.ViewLoad beginProfileLoad() {
		this.profileLoad = ProfileFetcher.beginView(this.tab);
		this.loadCorrelationId = this.profileLoad.correlation();
		this.loadStartedNanos = this.profileLoad.startedNanos();
		this.firstVisibleLogged = true;
		return this.profileLoad;
	}

	void profileCoreApplied(ProfileFetcher.ViewLoad view) {
		this.firstVisibleLogged = false;
		view.showCore();
	}

	ProfileFetcher.LoadedProfile appliedProfile() { return this.appliedProfile; }

	void applyLoadedProfile(ProfileFetcher.LoadedProfile loaded) {
		if (loaded == null) {
			return;
		}
		UUID prevUuid = this.playerUuid;
		String prevProfileId = this.profileId;
		UUID nextUuid = loaded.snapshot() == null ? null : loaded.snapshot().playerUuid();
		String nextProfileId = loaded.profileId();
		boolean sameIdentity = prevUuid != null
			&& prevUuid.equals(nextUuid)
			&& prevProfileId != null
			&& prevProfileId.equals(nextProfileId);
		var previous = sameIdentity ? this.appliedProfile : null;
		this.appliedProfile = loaded;
		if (!sameIdentity) {
			this.dungeonPage.resetCalculator();
		}

		if (previous == null || previous.profiles() != loaded.profiles()) this.profileSelector.clearFooterNameCache();
		if (previous == null || previous.snapshot() != loaded.snapshot() || previous.armor() != loaded.armor()
			|| previous.playerStats() != loaded.playerStats() || previous.networthNormal() != loaded.networthNormal()) {
			this.homePage.applyLoaded(
			loaded.snapshot(),
			loaded.senither(),
			loaded.lily(),
			loaded.networthNormal(),
			loaded.networthNonCosmetic(),
			loaded.networthUnsoulbound(),
			loaded.networthUnsoulboundNonCosmetic(),
			loaded.armor(),
			loaded.playerStats(),
			loaded.error()
			);
		}
		if (prevUuid == null || !prevUuid.equals(nextUuid)) {
			this.homeMiscPage.resetGuild();
			this.homeMiscPage.resetSocialMedia();
		}
		if (previous == null || previous.misc() != loaded.misc()) {
			this.homeMiscPage.reset();
			this.homeMiscPage.apply(loaded.misc() == null ? MiscStatsSnapshot.empty() : loaded.misc());
			this.homeMiscPage.setGuildClickHandler(this.dataLoader::ensureGuild);
			this.homeMiscPage.setSocialClickHandler(this.dataLoader::ensureSocialMedia);
			this.homeRecordsPage.apply(loaded.misc());
		}
		if (previous == null || previous.dungeons() != loaded.dungeons() || previous.mining() != loaded.mining()
			|| previous.foraging() != loaded.foraging() || previous.crimson() != loaded.crimson()) {
			this.homeEssencePage.apply(loaded.dungeons(), loaded.mining(), loaded.foraging(), loaded.crimson());
		}
		if (previous == null || previous.dungeons() != loaded.dungeons()) {
			this.dungeonPage.apply(loaded.dungeons());
			this.dungeonChestsPage.apply(loaded.dungeons());
		}
		if (previous == null || previous.inventories() != loaded.inventories()) this.inventoryPage.apply(loaded.inventories());
		if (previous == null || previous.pets() != loaded.pets()) this.petsPage.apply(loaded.pets());
		if (previous == null || previous.auctions() != loaded.auctions()) this.auctionPage.apply(loaded.auctions(), loaded.profileId());
		if (previous == null || previous.collections() != loaded.collections()) this.collectionsPage.apply(loaded.collections());
		if (previous == null || previous.garden() != loaded.garden()) this.gardenPage.apply(loaded.garden());
		if (previous == null || previous.mining() != loaded.mining()) this.miningPage.apply(loaded.mining());
		if (previous == null || previous.playerStats() != loaded.playerStats()) {
			this.gardenPage.setPlayerStats(loaded.playerStats());
			this.miningPage.setPlayerStats(loaded.playerStats());
		}
		if (previous == null || previous.foraging() != loaded.foraging()) this.foragingPage.apply(loaded.foraging());
		if (previous == null || previous.fishing() != loaded.fishing() || previous.bestiary() != loaded.bestiary()) {
			this.fishingPage.apply(loaded.fishing(), loaded.bestiary());
		}
		if (previous == null || previous.crimson() != loaded.crimson()) this.crimsonPage.apply(loaded.crimson());
		if (previous == null || previous.rift() != loaded.rift()) this.riftPage.apply(loaded.rift());
		if (previous == null || previous.bestiary() != loaded.bestiary()) this.bestiaryPage.apply(loaded.bestiary());
		if (previous == null || previous.events() != loaded.events()) this.eventsPage.apply(loaded.events());
		if (loaded.museumMember() != null && (previous == null || previous.museumMember() != loaded.museumMember())) {
			this.museumPage.applyMuseum(loaded.museumMember());
		} else if (!sameIdentity) {
			this.museumPage.reset();
		}
		this.profileId = loaded.profileId();
		this.playerUuid = nextUuid;
		if (loaded.profilesRoot() != null) {
			this.profilesRoot = loaded.profilesRoot();
		}
		if (previous == null || previous.profiles() != loaded.profiles()) {
			String viewed = this.playerUuid == null ? "" : HypixelApiClient.undashed(this.playerUuid);
			this.profileSelector.applyChoices(loaded.profiles(), viewed, this.homePage.playerName());
		}
		if (!sameIdentity) {
			this.dataLoader.resetForNewLoad();
			if (loaded.museumMember() != null) {
				this.dataLoader.markMuseumLoaded();
			}
			this.eventsPage.resetBingoFetch();
			this.rankingsPage.reset();
			this.dataLoader.ensurePlayerRank();
		} else if (loaded.museumMember() != null) {
			this.dataLoader.markMuseumLoaded();
		}
	}

	@Override
	protected void extractBlurredBackground(GuiGraphicsExtractor graphics) {
		// Minecraft allows only one blur per frame. Reserve it for the modal.
		if (!SharedUpdaterV2.active()) super.extractBlurredBackground(graphics);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		boolean modal = SharedUpdaterV2.active();
		if (modal) {
			setDragging(false);
			this.scaleSlider.mouseReleased(InputConstants.MOUSE_BUTTON_LEFT);
		}
		if (this.catTrigger.firstDisplay()) this.catInvasion = new CatInvasion(Minecraft.getInstance(), this.catTrigger);
		long catFrameStart = this.catInvasion == null ? 0 : System.nanoTime();
		int screenWidth = this.width;
		int screenHeight = this.height;
		Minecraft client = Minecraft.getInstance();
		int framebufferWidth = client != null && client.getWindow() != null
			? client.getWindow().getWidth()
			: screenWidth * TARGET_GUI_SCALE;
		int framebufferHeight = client != null && client.getWindow() != null
			? client.getWindow().getHeight()
			: screenHeight * TARGET_GUI_SCALE;
		int guiScale = client != null && client.getWindow() != null
			? client.getWindow().getGuiScale()
			: TARGET_GUI_SCALE;
		this.sliderViewport = ProfileViewerScale.viewport(
			screenWidth, screenHeight, framebufferWidth, framebufferHeight, guiScale, 100, null
		);
		int virtualWidth = this.sliderViewport.virtualWidth();
		int virtualHeight = this.sliderViewport.virtualHeight();
		this.scaleSlider.layoutViewport(virtualWidth, virtualHeight);

		int topRoom = IconButtonBar.TAB + 4;
		int leftRoom = IconButtonBar.TAB + 4;
		int tabsW = 8 + PvTab.values().length * (IconButtonBar.TAB + IconButtonBar.GAP);
		int panelW = Math.min(Math.max(520, tabsW), Math.max(Math.max(420, tabsW), virtualWidth - 80 - leftRoom));
		int contentH = Math.max(220, this.homePage.preferredHeight(this.font, panelW - PAD * 2));
		int maxPanelH = Math.max(200, virtualHeight - topRoom - 24);
		int panelH = Math.min(maxPanelH, Math.max(200, contentH + PAD * 2));
		int panelX = (virtualWidth - panelW) / 2 + leftRoom / 2;
		int panelY = (virtualHeight - panelH - topRoom) / 2 + topRoom;

		ProfileViewerScale.Bounds bounds = new ProfileViewerScale.Bounds(
			panelX - leftRoom - 2,
			panelY - topRoom - 2,
			panelX + panelW + 2,
			panelY + panelH + BOTTOM_FIT_ROOM
		);
		int selectedPercent = BetterPVConfig.profileViewerScalePercent();
		this.scaleViewport = ProfileViewerScale.viewport(
			screenWidth, screenHeight, framebufferWidth, framebufferHeight, guiScale, selectedPercent, bounds
		);
		int virtualMouseX = UpdaterInput.parentCoordinate(modal, (int) Math.round(this.scaleViewport.toVirtualX(mouseX)));
		int virtualMouseY = UpdaterInput.parentCoordinate(modal, (int) Math.round(this.scaleViewport.toVirtualY(mouseY)));

		graphics.pose().pushMatrix();
		graphics.pose().translate(this.scaleViewport.offsetX(), this.scaleViewport.offsetY());
		graphics.pose().scale(this.scaleViewport.renderScale(), this.scaleViewport.renderScale());
		int previousWidth = this.width;
		int previousHeight = this.height;
		this.width = virtualWidth;
		this.height = virtualHeight;
		try {
			super.extractRenderState(graphics, virtualMouseX, virtualMouseY, delta);
			int dimLeft = (int) Math.floor(this.scaleViewport.toVirtualX(0));
			int dimTop = (int) Math.floor(this.scaleViewport.toVirtualY(0));
			int dimRight = (int) Math.ceil(this.scaleViewport.toVirtualX(screenWidth));
			int dimBottom = (int) Math.ceil(this.scaleViewport.toVirtualY(screenHeight));
			PvDraw.fill(graphics, dimLeft, dimTop, dimRight - dimLeft, dimBottom - dimTop, 0x99000000);
			this.socialsMenu.setViewport(dimLeft, dimTop, dimRight, dimBottom);
			this.searchHistory.setViewport(dimLeft, dimTop, dimRight, dimBottom);
			extractProfileRenderState(
				graphics, virtualMouseX, virtualMouseY, delta,
				panelX, panelY, panelW, panelH
			);
		} finally {
			this.width = previousWidth;
			this.height = previousHeight;
			graphics.pose().popMatrix();
			if (!modal) syncCalculatorFocus();
		}

		int sliderMouseX = UpdaterInput.parentCoordinate(modal, (int) Math.round(this.sliderViewport.toVirtualX(mouseX)));
		int sliderMouseY = UpdaterInput.parentCoordinate(modal, (int) Math.round(this.sliderViewport.toVirtualY(mouseY)));
		graphics.nextStratum();
		graphics.pose().pushMatrix();
		graphics.pose().translate(this.sliderViewport.offsetX(), this.sliderViewport.offsetY());
		graphics.pose().scale(this.sliderViewport.renderScale(), this.sliderViewport.renderScale());
		try {
			String tip = this.tipEasterEgg.text(Component.translatable("betterpv.screen.flip_tip").getString());
			TipEasterEgg.Layout tipLayout = TipEasterEgg.layout(
				tip,
				this.font::width,
				this.font.lineHeight,
				virtualWidth,
				virtualHeight,
				ProfileScaleSlider.SCREEN_MARGIN,
				ProfileScaleSlider.position(virtualWidth, virtualHeight).x() - TIP_SLIDER_GAP
			);
			this.tipEasterEgg.setLayout(tipLayout);
			PvDraw.textScaled(graphics, this.font, tipLayout.text(), tipLayout.x(), tipLayout.y(), this.tipEasterEgg.color(),
				tipLayout.scale());
			this.scaleSlider.render(graphics, this.font, sliderMouseX, sliderMouseY);
		} finally {
			graphics.pose().popMatrix();
		}

		if (this.dataReady && (this.socialsMenu.isOpen() || this.searchHistory.isVisible())) {
			// Last stratum so the tip and scale slider can't draw over the popup.
			graphics.nextStratum();
			graphics.pose().pushMatrix();
			graphics.pose().translate(this.scaleViewport.offsetX(), this.scaleViewport.offsetY());
			graphics.pose().scale(this.scaleViewport.renderScale(), this.scaleViewport.renderScale());
			try {
				this.socialsMenu.renderPopup(graphics, this.font, virtualMouseX, virtualMouseY);
				this.searchHistory.render(graphics, this.font, virtualMouseX, virtualMouseY);
			} finally {
				graphics.pose().popMatrix();
			}
		}
		if (this.catInvasion != null && !this.catInvasion.render(graphics, catFrameStart, screenWidth, screenHeight,
			this.scaleViewport.toScreenX(panelX), this.scaleViewport.toScreenY(panelY),
			this.scaleViewport.toScreenX(panelX + panelW), this.scaleViewport.toScreenY(panelY + panelH))) {
			this.catInvasion = null;
		}
		if (modal) {
			// Minecraft extracts widget tooltips and text hover effects after the screen.
			var deferred = (UpdaterTooltipAccessor) (Object) graphics;
			deferred.betterpv$setUpdaterTooltip(null);
			deferred.betterpv$setUpdaterHover(null);
		}
		SharedUpdaterV2.drawPopup(this, graphics, this.font, this.width, this.height, mouseX, mouseY);
	}

	private void extractProfileRenderState(
		GuiGraphicsExtractor graphics,
		int mouseX,
		int mouseY,
		float delta,
		int panelX,
		int panelY,
		int panelW,
		int panelH
	) {
		this.topBar.clearHits();
		this.sideBar.clearHits();
		this.inventoryBar.clearHits();
		this.panelXCache = panelX;
		this.panelYCache = panelY;
		this.panelWCache = panelW;
		this.panelHCache = panelH;
		float scale = openScale();
		this.openPivotX = panelX + panelW / 2.0F;
		this.openPivotY = panelY + panelH / 2.0F;
		boolean scaled = scale < 0.999F;
		if (scaled) {
			graphics.pose().pushMatrix();
			graphics.pose().translate(this.openPivotX, this.openPivotY);
			graphics.pose().scale(scale, scale);
			graphics.pose().translate(-this.openPivotX, -this.openPivotY);
		}

		PvDraw.panel(graphics, panelX, panelY, panelW, panelH);
		if (!this.dataReady || this.tab != PvTab.MUSEUM) {
			InventorySplitLayout.hideInventorySearch(this.museumSearch);
		}
		if (!this.dataReady) {
			InventorySplitLayout.hideInventorySearch(this.inventorySearch);
			hidePlayerSearch();
			drawLoadingFace(graphics, panelX, panelY, panelW, panelH);
		} else {
			this.topBar.drawTopFrameTabs(
				graphics, this.font, panelX, panelY, mouseX, mouseY, topTabEntries(), this.tab
			);
			Object[] left = this.tab.leftTabs();
			if (left.length > 0) {
				List<IconButtonBar.Entry> side = sideTabEntries();
				Object selectedLeft = selectedLeftKey();
				this.sideBar.drawLeftFrameTabs(
					graphics, this.font, panelX, panelY, panelH, mouseX, mouseY, side, selectedLeft
				);
			}

			positionPlayerSearch(graphics, panelX, panelY, panelW, panelH);
			boolean popupOwnsMouse = this.socialsMenu.blocksMouse(mouseX, mouseY)
				|| this.searchHistory.blocksMouse(mouseX, mouseY);
			int bodyMouseX = popupOwnsMouse ? -10_000 : mouseX;
			int bodyMouseY = popupOwnsMouse ? -10_000 : mouseY;
			this.homePage.setModelLook(SharedUpdaterV2.active() ? panelX + panelW / 2 : mouseX,
				SharedUpdaterV2.active() ? panelY + panelH / 2 : mouseY);
			renderBody(
				graphics, panelX + PAD, panelY + PAD, panelW - PAD * 2, panelH - PAD * 2, bodyMouseX, bodyMouseY, delta
			);
			this.profileSelector.renderFooter(graphics, this.font, panelX, panelY, panelW, panelH, mouseX, mouseY);
			this.socialsMenu.renderLabel(
				graphics, this.font,
				this.profileSelector.footerX() + this.profileSelector.footerW() + SocialsMenu.LABEL_GAP,
				this.profileSelector.footerY(),
				mouseX, mouseY
			);
			renderDiscordFooter(graphics, mouseX, mouseY);
			if (this.playerSearchErrorUntilMs > System.currentTimeMillis() && !this.playerSearchError.isBlank()) {
				PvDraw.text(
					graphics, this.font, this.playerSearchError,
					panelX + panelW - 2 - this.font.width(this.playerSearchError),
					panelY + panelH + 3 + InventorySplitLayout.SEARCH_H + 2,
					0xFFFF5555
				);
			}

			graphics.nextStratum();
			if (!SharedUpdaterV2.active()) {
				DeferredTooltipLayer.render(
					graphics,
					this.font,
					this.width,
					this.height,
					panelX,
					panelY,
					panelW,
					panelH,
					bodyMouseX,
					bodyMouseY,
					this.tab,
					activeSub(PvSubTab.HOME_OVERVIEW),
					this.profileSelector,
					this.inventoryLayout,
					this.bestiaryLayout,
					this.inventoryBar,
					this.homePage,
					this.homeMiscPage,
					this.homeRecordsPage,
					this.homeEssencePage,
					this.dungeonPage,
					this.dungeonChestsPage,
					this.petsPage,
					this.auctionPage,
					this.collectionsPage,
					this.gardenPage,
					this.miningPage,
					this.foragingPage,
					this.fishingPage,
					this.fishingTrophyTrialPage,
					this.crimsonPage,
					this.riftPage,
					this.museumPage,
					this.eventsPage,
					this.inventoryPage,
					this.bestiaryPage,
					this.rankingsPage
				);
			}

			if (dungeonOverview()) {
				this.dungeonPage.renderOverlay(graphics, this.font, this.width, this.height,
					this.scaleViewport.effectiveScale(), bodyMouseX, bodyMouseY);
			} else if (this.tab == PvTab.HOME && activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW) {
				this.homePage.renderSlayerOverlay(graphics, this.font, this.width, this.height, bodyMouseX, bodyMouseY);
			} else if (this.tab.isInventorySplit()) {
				this.inventoryPage.renderOverlay(graphics, this.font, this.width, this.height, bodyMouseX, bodyMouseY);
			} else if (this.tab == PvTab.COLLECTIONS) {
				this.collectionsPage.renderOverlay(graphics, this.font, this.width, this.height, bodyMouseX, bodyMouseY);
			}
		}

		if (scaled) {
			graphics.pose().popMatrix();
		}
		if (this.dataReady && !this.firstVisibleLogged && this.loadStartedNanos > 0L) {
			this.firstVisibleLogged = true;
			BetterPV.LOGGER.info(
				"[PV timing] event=first_visible_frame correlation_id={} player={} elapsed_ms={}",
				this.loadCorrelationId,
				this.requestedName,
				(System.nanoTime() - this.loadStartedNanos) / 1_000_000L
			);
		}
	}

	private float openScale() {
		long elapsed = System.currentTimeMillis() - this.openAnimStartMs;
		if (elapsed >= OPEN_ANIM_MS) {
			return 1.0F;
		}
		float t = Math.max(0.0F, Math.min(1.0F, elapsed / (float) OPEN_ANIM_MS));
		// Cubic ease-out: snappy expand from center.
		float eased = 1.0F - (1.0F - t) * (1.0F - t) * (1.0F - t);
		return OPEN_SCALE_START + (1.0F - OPEN_SCALE_START) * eased;
	}

	private boolean uiInteractive() {
		return this.dataReady && openScale() >= 0.98F;
	}

	private static String friendlyLoadError(String raw) {
		if (raw == null || raw.isBlank()) {
			return "Player not found";
		}
		String lower = raw.toLowerCase(java.util.Locale.ROOT);
		if (lower.contains("not found") || lower.contains("unknown") || lower.contains("no player")) {
			return "Player not found";
		}
		return raw;
	}

	private void drawLoadingFace(GuiGraphicsExtractor g, int panelX, int panelY, int panelW, int panelH) {
		if (this.loadError != null && !this.loadError.isBlank()) {
			int cx = panelX + panelW / 2;
			int lineHeight = this.font.lineHeight;
			List<FormattedCharSequence> lines = this.font.split(Component.literal(this.loadError), panelW - PAD * 2);
			int y = panelY + panelH / 2 - (lines.size() + 1) * lineHeight / 2;
			for (FormattedCharSequence line : lines) {
				g.text(this.font, line, cx - this.font.width(line) / 2, y, 0xFFFF5555, true);
				y += lineHeight;
			}
			PvDraw.textCentered(
				g,
				this.font,
				"Press Esc to close",
				cx,
				y + 6,
				PvDraw.COLOR_MUTED
			);
			return;
		}
		long elapsedMs = System.currentTimeMillis() - this.openAnimStartMs;
		if (this.secretBan && SecretBanTrigger.readyToStart(elapsedMs, this.secretBanScheduled, LoadingEggFinale.isActive())) {
			this.secretBanScheduled = true;
			LoadingEggFinale.start();
		}
		List<LoadingEgg.Stage> stages = this.secretBan ? List.of() : LoadingEgg.stagesUnlocked(elapsedMs);
		int cx = panelX + panelW / 2;
		int maxW = panelW - 24;
		int lineH = this.font.lineHeight + 3;

		long phase = (System.currentTimeMillis() / 400L) % 4L;
		String dots = switch ((int) phase) {
			case 1 -> ".";
			case 2 -> "..";
			case 3 -> "...";
			default -> "";
		};
		String loading = "Loading data" + dots;

		if (!this.secretBan && elapsedMs >= LoadingEgg.BREAK_AT_MS) {
			scheduleBreakFinale();
			PvDraw.fill(g, panelX + 2, panelY + 2, panelW - 4, panelH - 4, 0xCC330000);
		} else if (!stages.isEmpty() && stages.get(stages.size() - 1).shout()) {
			PvDraw.fill(g, panelX + 4, panelY + 4, panelW - 8, panelH - 8, 0x33AA0000);
		}

		// Loading Data + every unlocked threat, stacked oldest → newest.
		int rows = 1 + stages.size();
		int blockH = rows * lineH - 3;
		int topY = panelY + Math.max(10, (panelH - blockH) / 2);
		PvDraw.textCentered(g, this.font, loading, cx, topY, PvDraw.COLOR_MUTED);
		int ty = topY + lineH;
		for (LoadingEgg.Stage stage : stages) {
			drawEggLine(g, stage.line(), cx, ty, maxW);
			ty += lineH;
		}
	}

	private void drawEggLine(GuiGraphicsExtractor g, Component line, int cx, int y, int maxW) {
		int tw = this.font.width(line);
		if (tw <= maxW || tw <= 0) {
			PvDraw.textCentered(g, this.font, line, cx, y);
			return;
		}
		float scale = maxW / (float) tw;
		g.pose().pushMatrix();
		g.pose().translate(cx, y);
		g.pose().scale(scale, scale);
		PvDraw.text(g, this.font, line, -tw / 2, 0);
		g.pose().popMatrix();
	}

	private void scheduleBreakFinale() {
		if (this.breakScheduled) {
			return;
		}
		this.breakScheduled = true;
		BetterPV.LOGGER.warn("Loading egg hit finale for {} - starting limbo + fake ban", this.requestedName);
		LoadingEggFinale.start();
	}

	private Object selectedLeftKey() {
		if (this.tab == PvTab.MUSEUM) {
			return this.museumSort;
		}
		return this.subSelection.get(this.tab);
	}

	private List<IconButtonBar.Entry> topTabEntries() {
		if (this.topTabEntries == null) {
			List<IconButtonBar.Entry> entries = new ArrayList<>();
			for (PvTab t : PvTab.values()) {
				entries.add(new IconButtonBar.Entry(t, t.icon(), t.label(), () -> {
					if (t != PvTab.DUNGEONS) {
						this.dungeonPage.blurField();
					}
					this.homePage.forceCloseSbLevelOverlay();
					if (this.tab == PvTab.BESTIARY && t != PvTab.BESTIARY) this.bestiaryPage.clearSelection();
					this.tab = t;
					ProfileFetcher.prioritizeTab(t);
				}));
			}
			this.topTabEntries = List.copyOf(entries);
		}
		return this.topTabEntries;
	}

	private List<IconButtonBar.Entry> sideTabEntries() {
		if (this.cachedSideTab == this.tab && !this.sideTabEntries.isEmpty()) {
			return this.sideTabEntries;
		}
		Object[] left = this.tab.leftTabs();
		List<IconButtonBar.Entry> side = new ArrayList<>(left.length);
		for (Object entry : left) {
			if (entry instanceof PvSubTab sub) {
				side.add(new IconButtonBar.Entry(
					entry, sub.icon(), sub.label(),
					() -> {
						this.homePage.forceCloseSbLevelOverlay();
						this.subSelection.put(this.tab, sub);
					},
					sub.textureIcon(), sub.textureSize()
				));
			} else if (entry instanceof MuseumSort sort) {
				side.add(new IconButtonBar.Entry(entry, sort.icon(), sort.label(), () -> {
					this.museumSort = sort;
					this.museumPage.setSort(sort);
				}));
			}
		}
		this.cachedSideTab = this.tab;
		this.sideTabEntries = List.copyOf(side);
		return this.sideTabEntries;
	}

	private void prepareStandardBody() {
		InventorySplitLayout.hideInventorySearch(this.inventorySearch);
		this.dungeonPage.blurField();
	}

	private PvSubTab activeSub(PvSubTab fallback) {
		return this.subSelection.getOrDefault(this.tab, fallback);
	}

	private boolean dungeonOverview() {
		return this.tab == PvTab.DUNGEONS && activeSub(PvSubTab.DUNGEON_OVERVIEW) == PvSubTab.DUNGEON_OVERVIEW;
	}

	// Screens don't keep options.keyShift updated; poll the platform input state instead.
	private static boolean shiftDown() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getWindow() == null) {
			return false;
		}
		return InputConstants.isKeyDown(mc.getWindow(), InputConstants.KEY_LSHIFT)
			|| InputConstants.isKeyDown(mc.getWindow(), InputConstants.KEY_RSHIFT);
	}

	private void renderBody(GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY, float delta) {
		switch (this.tab) {
			case HOME -> {
				prepareStandardBody();
				PvSubTab homeSub = activeSub(PvSubTab.HOME_OVERVIEW);
				if (homeSub == PvSubTab.HOME_MISC) {
					this.homeMiscPage.render(
						g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height
					);
				} else if (homeSub == PvSubTab.HOME_RECORDS) {
					this.homeRecordsPage.render(g, this.font, x, y, w, h);
				} else if (homeSub == PvSubTab.HOME_ESSENCE) {
					this.homeEssencePage.render(g, this.font, x, y, w, h, mouseX, mouseY);
				} else if (homeSub == PvSubTab.HOME_RANKINGS) {
					this.dataLoader.ensureRankings(false);
					this.rankingsPage.render(g, this.font, x, y, w, h, mouseX, mouseY);
				} else {
					this.homePage.render(
						g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height,
						openScale(), this.openPivotX, this.openPivotY,
						this.scaleViewport.renderScale(), this.scaleViewport.offsetX(), this.scaleViewport.offsetY()
					);
				}
			}
			case DUNGEONS -> {
				InventorySplitLayout.hideInventorySearch(this.inventorySearch);
				if (dungeonOverview()) {
					this.dungeonPage.render(g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height);
				} else {
					this.dungeonPage.blurField();
					this.dungeonChestsPage.render(g, this.font, x, y, w, h, mouseX, mouseY);
				}
			}
			case INVENTORIES -> {
				this.dungeonPage.blurField();
				this.inventoryLayout.render(
					g, this.font, this.inventoryPage, this.inventoryBar, this.inventorySearch,
					this.inventorySearchQuery, this.width, this.height,
					x, y, w, h, mouseX, mouseY, delta
				);
			}
			case BESTIARY -> {
				this.dungeonPage.blurField();
				this.bestiaryLayout.render(
					g, this.font, this.bestiaryPage, this.inventoryBar, this.inventorySearch,
					x, y, w, h, mouseX, mouseY, delta
				);
			}
			case PETS -> {
				prepareStandardBody();
				this.petsPage.render(g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height);
			}
			case AUCTIONS -> {
				prepareStandardBody();
				this.auctionPage.render(
					g, this.font, activeSub(PvSubTab.AUCTION_STATS),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
			case COLLECTIONS -> {
				prepareStandardBody();
				this.collectionsPage.render(
					g, this.font, activeSub(PvSubTab.COLLECTIONS_LIST),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
			case GARDEN -> {
				prepareStandardBody();
				this.dataLoader.ensureGardenIsland();
				this.dataLoader.ensureGardenWeight();
				PvSubTab sub = activeSub(PvSubTab.GARDEN_OVERVIEW);
				this.gardenPage.render(g, this.font, sub, x, y, w, h, mouseX, mouseY, this.width, this.height);
			}
			case MINING -> {
				prepareStandardBody();
				this.miningPage.render(
					g, this.font, activeSub(PvSubTab.MINING_OVERVIEW),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
			case FORAGING -> {
				this.dungeonPage.blurField();
				PvSubTab foragingSub = activeSub(PvSubTab.FORAGING_OVERVIEW);
				if (foragingSub != PvSubTab.FORAGING_ATTRIBUTE_SHARDS) {
					InventorySplitLayout.hideInventorySearch(this.inventorySearch);
				}
				this.foragingPage.render(
					g, this.font, foragingSub,
					x, y, w, h, mouseX, mouseY, this.width, this.height,
					this.inventorySearch
				);
			}
			case FISHING -> {
				prepareStandardBody();
				if (activeSub(PvSubTab.FISHING_MAIN) == PvSubTab.FISHING_TROPHIES) {
					this.fishingTrophyTrialPage.render(g, this.font, this.fishingPage.snapshot(), x, y, w, h);
				} else {
					this.fishingPage.render(g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height);
				}
			}
			case CRIMSON -> {
				prepareStandardBody();
				this.crimsonPage.render(
					g, this.font, activeSub(PvSubTab.CRIMSON_OVERVIEW),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
			case RIFT -> {
				prepareStandardBody();
				this.riftPage.render(
					g, this.font, activeSub(PvSubTab.RIFT_OVERVIEW),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
			case MUSEUM -> {
				prepareStandardBody();
				this.museumPage.setSort(this.museumSort);
				this.dataLoader.ensureMuseum(false);
				this.museumPage.render(g, this.font, x, y, w, h, mouseX, mouseY, this.width, this.height, this.museumSearch);
			}
			case EVENTS -> {
				prepareStandardBody();
				this.dataLoader.ensureBingo(false);
				this.eventsPage.render(
					g, this.font, activeSub(PvSubTab.EVENTS_BINGO),
					x, y, w, h, mouseX, mouseY, this.width, this.height
				);
			}
		}
	}

	static boolean isDirectionalKey(int key) {
		return key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_LEFT
			|| key == InputConstants.KEY_DOWN || key == InputConstants.KEY_UP;
	}

	private void renderDiscordFooter(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int left = this.socialsMenu.labelRight() + PAD;
		int right = this.playerSearch == null ? left : this.playerSearch.getX() - PAD;
		int width = this.font.width(DISCORD_FOOTER);
		this.discordFooterWidth = right - left >= width ? width : 0;
		if (this.discordFooterWidth == 0) return;
		this.discordFooterX = left + (right - left - width) / 2;
		this.discordFooterY = this.profileSelector.footerY();
		var label = Component.literal(DISCORD_FOOTER).withColor(PvDraw.COLOR_ACCENT & 0xFFFFFF);
		if (discordFooterHit(mouseX, mouseY)) label.withStyle(style -> style.withUnderlined(true));
		PvDraw.text(graphics, this.font, label, this.discordFooterX, this.discordFooterY);
	}

	private boolean discordFooterHit(double x, double y) {
		return this.discordFooterWidth > 0 && x >= this.discordFooterX && x < this.discordFooterX + this.discordFooterWidth
			&& y >= this.discordFooterY && y < this.discordFooterY + this.font.lineHeight;
	}

	private void positionPlayerSearch(GuiGraphicsExtractor g, int panelX, int panelY, int panelW, int panelH) {
		if (this.playerSearch == null) {
			return;
		}
		int boxW = 110;
		int inset = 4;
		int textH = Math.max(8, this.font.lineHeight);
		int boxX = panelX + panelW - boxW;
		int boxY = panelY + panelH + 2;
		boolean focused = this.playerSearch.isFocused();
		PvDraw.fill(g, boxX, boxY, boxW, InventorySplitLayout.SEARCH_H, 0xAA101018);
		g.outline(boxX, boxY, boxW, InventorySplitLayout.SEARCH_H, focused ? PvDraw.COLOR_ACCENT : PvDraw.COLOR_BORDER);
		this.playerSearch.setWidth(Math.max(20, boxW - inset * 2));
		this.playerSearch.setHeight(textH);
		this.playerSearch.setX(boxX + inset);
		this.playerSearch.setY(PvDraw.centeredTextY(this.font, boxY, InventorySplitLayout.SEARCH_H));
		this.playerSearch.setVisible(true);
		this.playerSearch.extractWidgetRenderState(g, 0, 0, 0f);
		if (this.playerSearch.getValue().isEmpty() && !focused) {
			String hint = Component.translatable("betterpv.home.search_hint").getString();
			PvDraw.text(
				g, this.font, hint,
				this.playerSearch.getX(),
				this.playerSearch.getY(),
				PvDraw.COLOR_MUTED
			);
		}
		this.searchHistory.setAnchor(boxX, boxY, boxW, InventorySplitLayout.SEARCH_H);
		if (this.searchHistory.syncSearch(focused, this.playerSearch.getValue())) {
			this.socialsMenu.close();
			this.profileSelector.closeMenu();
		}
		this.searchHistory.layoutDropdown(this.font.lineHeight);
	}

	private void hidePlayerSearch() {
		if (this.playerSearch == null) {
			return;
		}
		this.playerSearch.setFocused(false);
		this.playerSearch.setVisible(false);
		this.searchHistory.close();
	}

	private boolean playerSearchHit(double mx, double my) {
		return this.playerSearch != null && this.playerSearch.isVisible() && this.searchHistory.anchorContains(mx, my);
	}

	private void openSearchedPlayer(String name) {
		if (LoadingEggFinale.isActive()) {
			return;
		}
		ProfileViewerScreen next = new ProfileViewerScreen(name);
		next.recordSearch = !SecretBanTrigger.matches(name);
		Minecraft.getInstance().gui.setScreen(next);
	}

	private void submitPlayerSearch() {
		if (this.playerSearch == null) {
			return;
		}
		String trimmed = this.playerSearch.getValue() == null ? "" : this.playerSearch.getValue().trim();
		if (trimmed.isEmpty()) {
			this.playerSearchError = Component.translatable("betterpv.home.search_empty").getString();
			this.playerSearchErrorUntilMs = System.currentTimeMillis() + 2_500L;
			return;
		}
		this.playerSearchError = "";
		openSearchedPlayer(trimmed);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent click, boolean doubled) {
		updaterInput.pressButton(click.button(), SharedUpdaterV2.active());
		if (SharedUpdaterV2.click(this, click.x(), click.y(), click.button() == InputConstants.MOUSE_BUTTON_LEFT)) return true;
		try {
			return handleMouseClicked(click, doubled);
		} finally {
			syncCalculatorFocus();
		}
	}

	private boolean handleMouseClicked(MouseButtonEvent click, boolean doubled) {
		if (click == null) {
			return super.mouseClicked(click, doubled);
		}
		double mx = virtualMouseX(click.x());
		double my = virtualMouseY(click.y());
		if (this.searchHistory.mouseClicked(mx, my, click.button())) {
			return true;
		}
		if (uiInteractive() && playerSearchHit(mx, my)) {
			this.socialsMenu.close();
			this.profileSelector.closeMenu();
			this.searchHistory.open();
			super.mouseClicked(virtualClick(click), doubled);
			if (!this.playerSearch.isFocused()) {
				this.setFocused(this.playerSearch);
			}
			return true;
		}
		if (uiInteractive() && this.tab == PvTab.MUSEUM && this.museumPage.clickSearch(mx, my)) {
			this.socialsMenu.close();
			this.searchHistory.close();
			this.profileSelector.closeMenu();
			super.mouseClicked(virtualClick(click), doubled);
			this.setFocused(this.museumSearch);
			return true;
		}
		if (this.socialsMenu.isOpen() && this.socialsMenu.mouseClicked(mx, my, click.button())) {
			return true;
		}
		if (this.scaleSlider.mouseClicked(sliderMouseX(click.x()), sliderMouseY(click.y()), click.button())) {
			return true;
		}
		if (this.tipEasterEgg.mouseClicked(sliderMouseX(click.x()), sliderMouseY(click.y()), click.button())) {
			return true;
		}
		if (!uiInteractive()) {
			return true;
		}
		if (this.socialsMenu.mouseClicked(mx, my, click.button())) {
			if (this.socialsMenu.isOpen()) {
				this.profileSelector.closeMenu();
			}
			return true;
		}
		if (this.profileSelector.mouseClicked(mx, my)) {
			return true;
		}
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT && discordFooterHit(mx, my)) {
			openExternalLink(dev.vy.betterpv.client.VyaddonsUpdateChecker.DISCORD_URL);
			return true;
		}
		if (this.tab == PvTab.BESTIARY && click.button() == InputConstants.MOUSE_BUTTON_LEFT && this.bestiaryPage.mouseClicked(mx, my, click.x(), click.y())) {
			return true;
		}
		if (routePageClick(mx, my)) {
			return true;
		}
		if (this.topBar.click(mx, my) || this.sideBar.click(mx, my) || this.inventoryBar.click(mx, my)) {
			return true;
		}
		if (this.tab == PvTab.HOME && activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW) {
			if (this.homePage.slayerMouseClicked(mx, my)) {
				return true;
			}
			if (this.homePage.clickSbLevelPanel(mx, my)) {
				return true;
			}
			if (this.homePage.isSbLevelOverlayActive()) {
				return true;
			}
			if (this.homePage.hitName(mx, my)) {
				this.dataLoader.ensureUsernameHistory();
				return true;
			}
			if (this.homePage.hitStatus(mx, my)) {
				this.dataLoader.ensurePlayerStatus();
				return true;
			}
			if (this.homePage.clickWeight(mx, my)) {
				return true;
			}
			if (this.homePage.clickNetworth(mx, my, click.button())) {
				return true;
			}
			if (this.homePage.clickLeftPanel(mx, my)) {
				return true;
			}
		}
		return super.mouseClicked(virtualClick(click), doubled);
	}

	@Override
	public void mouseMoved(double mouseX, double mouseY) {
		if (SharedUpdaterV2.active()) return;
		super.mouseMoved(virtualMouseX(mouseX), virtualMouseY(mouseY));
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent click, double dragX, double dragY) {
		if (click != null && updaterInput.drag(click.button(), SharedUpdaterV2.active())) return true;
		if (click == null) {
			return super.mouseDragged(click, dragX, dragY);
		}
		if (this.scaleSlider.mouseDragged(sliderMouseX(click.x()))) {
			return true;
		}
		float scale = this.scaleViewport == null ? 1.0F : this.scaleViewport.renderScale();
		return super.mouseDragged(virtualClick(click), dragX / scale, dragY / scale);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent click) {
		if (click != null && updaterInput.releaseButton(click.button(), SharedUpdaterV2.active())) return true;
		if (click == null) {
			return super.mouseReleased(click);
		}
		if (this.scaleSlider.mouseReleased(click.button())) {
			return true;
		}
		return super.mouseReleased(virtualClick(click));
	}

	private boolean routePageClick(double mx, double my) {
		return switch (this.tab) {
			case HOME -> switch (activeSub(PvSubTab.HOME_OVERVIEW)) {
				case HOME_MISC -> this.homeMiscPage.mouseClicked(mx, my);
				case HOME_ESSENCE -> this.homeEssencePage.mouseClicked(mx, my);
				case HOME_RANKINGS -> {
					if (this.rankingsPage.clickRetry(mx, my)) {
						this.dataLoader.ensureRankings(true);
						yield true;
					}
					if (this.rankingsPage.clickCredit(mx, my)) {
						openExternalLink(EliteRankings.CREDIT_URL);
						yield true;
					}
					yield false;
				}
				default -> false;
			};
			case DUNGEONS -> dungeonOverview() && this.dungeonPage.mouseClicked(mx, my);
			case MINING -> this.miningPage.mouseClicked(mx, my);
			case FORAGING -> this.foragingPage.mouseClicked(mx, my);
			case CRIMSON -> this.crimsonPage.mouseClicked(mx, my);
			case RIFT -> this.riftPage.mouseClicked(mx, my, activeSub(PvSubTab.RIFT_OVERVIEW));
			case MUSEUM -> {
				if (this.museumPage.clickRefresh(mx, my)) {
					this.dataLoader.ensureMuseum(true);
					yield true;
				}
				yield false;
			}
			case GARDEN -> this.gardenPage.mouseClicked(mx, my);
			case PETS -> this.petsPage.mouseClicked(mx, my);
			case AUCTIONS -> this.auctionPage.mouseClicked(mx, my, activeSub(PvSubTab.AUCTION_STATS));
			case COLLECTIONS -> this.collectionsPage.mouseClicked(mx, my, activeSub(PvSubTab.COLLECTIONS_LIST));
			case INVENTORIES -> this.inventoryPage.mouseClicked(mx, my);
			case EVENTS -> this.eventsPage.mouseClicked(mx, my, activeSub(PvSubTab.EVENTS_BINGO));
			default -> false;
		};
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (SharedUpdaterV2.scroll(mouseX, mouseY, scrollY)) return true;
		if (!uiInteractive()) {
			return true;
		}
		double virtualX = virtualMouseX(mouseX);
		double virtualY = virtualMouseY(mouseY);
		if (this.socialsMenu.mouseScrolled(virtualX, virtualY) || this.searchHistory.mouseScrolled(virtualX, virtualY)) {
			return true;
		}
		boolean horizontal = scrollX != 0D || shiftDown();
		if (PvTooltip.panOverflow(scrollX != 0D ? scrollX : scrollY, horizontal)) {
			return true;
		}
		if (this.profileSelector.mouseScrolled(virtualX, virtualY, scrollY)) {
			return true;
		}
		if (routePageScroll(virtualX, virtualY, scrollY)) {
			return true;
		}
		return super.mouseScrolled(virtualX, virtualY, scrollX, scrollY);
	}

	@Override
	public boolean isMouseOver(double mouseX, double mouseY) {
		return super.isMouseOver(virtualMouseX(mouseX), virtualMouseY(mouseY));
	}

	private MouseButtonEvent virtualClick(MouseButtonEvent click) {
		return new MouseButtonEvent(virtualMouseX(click.x()), virtualMouseY(click.y()), click.buttonInfo());
	}

	private double virtualMouseX(double mouseX) {
		return this.scaleViewport == null ? mouseX : this.scaleViewport.toVirtualX(mouseX);
	}

	private double virtualMouseY(double mouseY) {
		return this.scaleViewport == null ? mouseY : this.scaleViewport.toVirtualY(mouseY);
	}

	private double sliderMouseX(double mouseX) {
		return this.sliderViewport == null ? mouseX : this.sliderViewport.toVirtualX(mouseX);
	}

	private double sliderMouseY(double mouseY) {
		return this.sliderViewport == null ? mouseY : this.sliderViewport.toVirtualY(mouseY);
	}

	private boolean routePageScroll(double mouseX, double mouseY, double scrollY) {
		return switch (this.tab) {
			case HOME -> {
				if (activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_MISC) {
					yield this.homeMiscPage.mouseScrolled(mouseX, mouseY, scrollY);
				}
				if (activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_RECORDS) {
					yield false;
				}
				if (activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_ESSENCE) {
					yield this.homeEssencePage.mouseScrolled(mouseX, mouseY, scrollY);
				}
				if (activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_RANKINGS) {
					yield this.rankingsPage.mouseScrolled(mouseX, mouseY, scrollY);
				}
				yield this.homePage.mouseScrolled(mouseX, mouseY, scrollY);
			}
			case MUSEUM -> this.museumPage.mouseScrolled(mouseX, mouseY, scrollY);
			case DUNGEONS -> dungeonOverview()
				? this.dungeonPage.mouseScrolled(scrollY)
				: this.dungeonChestsPage.mouseScrolled(mouseX, mouseY, scrollY);
			case PETS -> this.petsPage.mouseScrolled(scrollY);
			case AUCTIONS -> this.auctionPage.mouseScrolled(mouseX, mouseY, scrollY);
			case COLLECTIONS -> this.collectionsPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.COLLECTIONS_LIST));
			case GARDEN -> this.gardenPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.GARDEN_OVERVIEW));
			case MINING -> this.miningPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.MINING_OVERVIEW));
			case FORAGING -> this.foragingPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.FORAGING_OVERVIEW));
			case CRIMSON -> this.crimsonPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.CRIMSON_OVERVIEW));
			case RIFT -> this.riftPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.RIFT_OVERVIEW));
			case FISHING -> activeSub(PvSubTab.FISHING_MAIN) != PvSubTab.FISHING_TROPHIES
				&& this.fishingPage.mouseScrolled(mouseX, mouseY, scrollY);
			case EVENTS -> this.eventsPage.mouseScrolled(
				mouseX, mouseY, scrollY, activeSub(PvSubTab.EVENTS_BINGO));
			case INVENTORIES -> {
				if (this.inventoryLayout.mouseScrolled(mouseX, mouseY, scrollY)) {
					yield true;
				}
				yield this.inventoryPage.mouseScrolled(mouseX, mouseY, scrollY);
			}
			default -> false;
		};
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		if (updaterInput.releaseKey(event.key(), SharedUpdaterV2.active())) return true;
		return super.keyReleased(event);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (updaterInput.repeatedKey(event.key(), SharedUpdaterV2.active())) return true;
		if (SharedUpdaterV2.key(event.key())) return true;
		try {
			return handleKeyPressed(event);
		} finally {
			syncCalculatorFocus();
		}
	}

	private boolean handleKeyPressed(KeyEvent event) {
		if (event != null) {
			if (event.key() == InputConstants.KEY_ESCAPE) cancelCatInvasion();
			if (this.searchHistory.keyPressed(event.key()) || this.socialsMenu.keyPressed(event.key())) {
				return true;
			}
			if (calculatorFieldFocused()) {
				if (dungeonOverview()) this.dungeonPage.keyPressed(event.key());
				else this.homePage.slayerKeyPressed(event.key());
				// Focused text owns keys, including arrows and Tab, before screen shortcuts.
				return true;
			}
			boolean typingInvSearch = this.inventorySearch != null
				&& this.inventorySearch.isVisible()
				&& this.inventorySearch.isFocused() || museumSearchFocused();
			boolean typingPlayerSearch = this.playerSearch != null
				&& this.playerSearch.isVisible()
				&& this.playerSearch.isFocused();
			if (typingPlayerSearch && (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER)) {
				submitPlayerSearch();
				return true;
			}
			boolean directional = isDirectionalKey(event.key());
			if (directional && !typingInvSearch && !typingPlayerSearch) {
				MoulberryMode.keyPressed(event.key());
				if (uiInteractive() && dungeonOverview() && this.dungeonPage.keyPressed(event.key())) {
					return true;
				}
				if (uiInteractive()
					&& this.tab == PvTab.HOME
					&& activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_ESSENCE
					&& this.homeEssencePage.keyPressed(event.key())) {
					return true;
				}
				// Screen arrow-key focus navigation would otherwise steal these
				// into the inventory/player search boxes.
				return true;
			}
			// Always feed B/A/Enter into Konami unless typing in search.
			if (!typingInvSearch && !typingPlayerSearch && MoulberryMode.keyPressed(event.key())) {
				return true;
			}
			if (uiInteractive()
				&& this.tab == PvTab.HOME
				&& activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW
				&& this.homePage.slayerKeyPressed(event.key())) {
				return true;
			}
			if (uiInteractive()
				&& this.tab == PvTab.HOME
				&& activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW
				&& (event.key() == InputConstants.KEY_ESCAPE || event.key() == InputConstants.KEY_BACKSPACE)
				&& this.homePage.requestSbLevelBack()) {
				// ESC / Backspace collapses SB Level overlay without closing PV.
				return true;
			}
			if (uiInteractive() && dungeonOverview() && this.dungeonPage.keyPressed(event.key())) {
				return true;
			}
			if (uiInteractive()
				&& this.tab == PvTab.COLLECTIONS
				&& this.collectionsPage.keyPressed(event.key(), activeSub(PvSubTab.COLLECTIONS_LIST))) {
				return true;
			}
			if (uiInteractive() && this.profileSelector.menuOpen() && event.key() == InputConstants.KEY_ESCAPE) {
				this.profileSelector.closeMenu();
				return true;
			}
		}
		return super.keyPressed(event);
	}

	private boolean calculatorFieldFocused() {
		return uiInteractive() && (dungeonOverview() && this.dungeonPage.hasTextInputFocus()
			|| this.tab == PvTab.HOME && activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW
				&& this.homePage.slayerTextInputFocused());
	}

	private void blurCalculatorFields() {
		this.dungeonPage.blurField();
		this.homePage.blurSlayerField();
	}

	private void syncCalculatorFocus() {
		if (calculatorFieldFocused()) {
			if (this.getFocused() != this.calculatorInput) {
				this.searchHistory.close();
				this.socialsMenu.close();
				this.setFocused(this.calculatorInput);
			}
		} else if (this.getFocused() == this.calculatorInput) {
			this.setFocused(null);
		}
	}

	private void calculatorFocusChanged(boolean focused) {
		// SDL delivers characters only while a text-input owner is active in 26.3.
		//? if >=26.3 {
		/*Minecraft.getInstance().onTextInputFocusChange(this.calculatorInput, focused);
		*///?}
	}

	private boolean museumSearchFocused() {
		return this.tab == PvTab.MUSEUM && this.museumSearch != null
			&& this.museumSearch.isVisible() && this.museumSearch.isFocused();
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (SharedUpdaterV2.active()) return true;
		if (event != null) {
			if (calculatorFieldFocused()) {
				int codepoint = event.codepoint();
				if (Character.isBmpCodePoint(codepoint)) {
					if (dungeonOverview()) this.dungeonPage.charTyped((char) codepoint);
					else this.homePage.slayerCharTyped((char) codepoint);
				}
				return true;
			}
			boolean typingSearch = museumSearchFocused() || (this.inventorySearch != null
				&& this.inventorySearch.isVisible()
				&& this.inventorySearch.isFocused())
				|| (this.playerSearch != null
				&& this.playerSearch.isVisible()
				&& this.playerSearch.isFocused());
			if (!typingSearch) {
				String text = event.codepointAsString();
				if (text != null && !text.isEmpty() && MoulberryMode.charTyped(text.charAt(0))) {
					return true;
				}
			}
			if (uiInteractive() && dungeonOverview()) {
				String text = event.codepointAsString();
				if (text != null && !text.isEmpty() && this.dungeonPage.charTyped(text.charAt(0))) {
					return true;
				}
			}
			if (uiInteractive()
				&& this.tab == PvTab.HOME
				&& activeSub(PvSubTab.HOME_OVERVIEW) == PvSubTab.HOME_OVERVIEW) {
				String text = event.codepointAsString();
				if (text != null && !text.isEmpty() && this.homePage.slayerCharTyped(text.charAt(0))) {
					return true;
				}
			}
		}
		return super.charTyped(event);
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}

	Font font() {
		return this.font;
	}

	int loadGeneration() {
		return this.loadGeneration;
	}

	int bumpLoadGeneration() {
		return ++this.loadGeneration;
	}

	boolean isLoadGeneration(int generation) {
		return generation == this.loadGeneration && this.profileLoad != null && this.profileLoad.isOpen();
	}

	void setDataReady(boolean ready) {
		this.dataReady = ready;
	}

	ProfileScreenDataLoader dataLoader() {
		return this.dataLoader;
	}

	String profileId() {
		return this.profileId;
	}

	UUID playerUuid() {
		return this.playerUuid;
	}

	private SocialLinks.Target socialTarget() {
		return new SocialLinks.Target(
			this.playerUuid, this.homePage.playerName(), this.profileId, this.homePage.profileName()
		);
	}

	private void openExternalLink(String url) {
		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			BetterPV.LOGGER.warn("Bad social link {}", url, e);
			return;
		}
		// Same path as chat links (honours the confirm prompt); still confirm if chat links are off.
		if (!clickUrlAction(Minecraft.getInstance(), this, uri)) {
			ConfirmLinkScreen.confirmLinkNow(this, uri);
		}
	}

	JsonObject profilesRoot() {
		return this.profilesRoot;
	}

	HomePage homePage() {
		return this.homePage;
	}

	MiscStatsPage homeMiscPage() {
		return this.homeMiscPage;
	}

	GardenPage gardenPage() {
		return this.gardenPage;
	}

	MuseumPage museumPage() {
		return this.museumPage;
	}

	EventsPage eventsPage() {
		return this.eventsPage;
	}

	RankingsPage rankingsPage() {
		return this.rankingsPage;
	}
}
