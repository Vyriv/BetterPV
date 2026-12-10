package dev.vy.betterpv.client.gui.bestiary;

import dev.vy.betterpv.client.data.BestiaryData;
import dev.vy.betterpv.client.data.BestiarySnapshot;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.MobNames;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/** Family grid and the detail view for an explicitly selected family. */
public final class BestiaryPage {
	private static final int PAD = 8;
	private static final int MAX_SLOT = 16;
	private static final int SPARSE_FAMILIES = 20;
	private static final int SLOT_GAP = 2;
	private static final int DETAIL_GAP = 9;
	private static final int MODEL_WIDTH = 84;
	private static final int MODEL_HEIGHT = 72;
	private static final int PORTRAIT_EDGE = 54;
	private static final int STAT_GAP = 14;
	private static final String NEXT_TIER = "Kills to next tier";
	private static final String BONUSES = "Bestiary Bonuses";
	private static final int MIN_DETAIL_HEIGHT = 62;
	private static final int TIER_BAR_HEIGHT = 5;
	private static final int LOW = 0xFF555555;
	private static final int MID = 0xFFFFAA00;
	private static final int HIGH = 0xFF55FF55;
	private static final int MAXED = 0xFF9278C5;
	private static final String CLOSEST = "Closest to next tier";

	private BestiarySnapshot snapshot = BestiarySnapshot.empty();
	private final Map<String, CategoryView> categories = new HashMap<>();
	private final Map<String, ItemStack> iconCache = new HashMap<>();
	private final Map<BestiaryData.Family, ItemStack> familyIcons = new IdentityHashMap<>();
	private final Map<BestiarySnapshot.FamilyProgress, List<Component>> tooltips = new IdentityHashMap<>();
	private final Set<String> matchingCategories = new HashSet<>();
	private final Set<BestiarySnapshot.FamilyProgress> matchingFamilies = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Function<String, String> selectPortrait;
	private String categoryId = "";
	private String searchQuery = "";
	private String overall = "";
	private String reward = "";
	private String lastKilled = "";
	private Grid grid;
	private BestiarySlots renderedSlots;
	private CategoryView visibleCategory;
	private Detail selected;
	private final Map<Integer, List<Component>> tierTooltips = new HashMap<>();
	private DetailWidths detailWidths;
	private boolean showCompactBonuses;
	private int bonusButtonX;
	private int bonusButtonY;
	private int bonusButtonWidth;
	private List<Component> hoverTip = List.of();

	private record CategoryView(BestiarySnapshot.CategoryProgress progress, String completion, String maxed, String remaining,
		List<Component> closest) {}

	private record Stat(String label, String value) {}
	private record Detail(BestiarySnapshot.FamilyProgress family, String portraitKey, List<Stat> stats,
		List<BonusRow> bonuses, String tierLabel, String nextKills, String maxKills) {}
	private record BonusRow(String label, String value, int color, List<Component> tooltip) {}
	private record DetailWidths(int stats, int bonuses) {}

	static boolean bonusesFitInline(int width, int stats, int bonuses) {
		return bonuses > 0 && stats + 18 + bonuses <= width;
	}

	static int progressionHeight(int lineHeight) {
		return lineHeight * 2 + TIER_BAR_HEIGHT + 13;
	}

	static int tierAt(int pixel, int width, int tiers) {
		return pixel < 0 || pixel >= width || tiers <= 0 ? 0 : ((pixel + 1) * tiers - 1) / width + 1;
	}

	record Grid(int x, int y, int width, int height, int columns, int slot, int pitch, int detailHeight) {
		static Grid layOut(int x, int y, int width, int availableHeight, int count, int lineHeight) {
			int budget = Math.max(MAX_SLOT, availableHeight - DETAIL_GAP - Math.max(MIN_DETAIL_HEIGHT, 6 * (lineHeight + 1)));
			boolean sparse = count <= SPARSE_FAMILIES;
			if (sparse && count > 0) {
				int slot = Math.min(20, (width + SLOT_GAP) / count - SLOT_GAP);
				if (slot >= 14 && slot <= budget) {
					return new Grid(x, y, width, slot, count, slot, slot + SLOT_GAP,
						availableHeight - slot - DETAIL_GAP);
				}
			}
			int gap = sparse ? 4 : SLOT_GAP;
			for (int slot = sparse ? 20 : MAX_SLOT; slot >= 1; slot--) {
				int pitch = slot + gap;
				int columns = Math.max(1, (width + gap) / pitch);
				int rows = (count + columns - 1) / columns;
				int height = Math.max(0, rows * pitch - gap);
				if (height <= budget || slot == 1) {
					if (sparse && rows > 0) columns = (count + rows - 1) / rows;
					return new Grid(x, y, width, height, columns, slot, pitch, availableHeight - height - DETAIL_GAP);
				}
			}
			throw new IllegalStateException("No Bestiary grid size");
		}

		int detailY() { return y + height + DETAIL_GAP; }
		int cellX(int index) { return x + index % columns * pitch(); }
		int cellY(int index) { return y + index / columns * pitch(); }

		int hit(double mouseX, double mouseY, int count) {
			if (mouseX < x || mouseX >= x + width || mouseY < y || mouseY >= y + height) return -1;
			int dx = (int) (mouseX - x);
			int dy = (int) (mouseY - y);
			int pitch = pitch();
			int column = dx / pitch;
			int index = dy / pitch * columns + column;
			return column < columns && dx % pitch < slot && dy % pitch < slot && index < count ? index : -1;
		}
	}

	public BestiaryPage() {
		this(BestiaryMobRenders::select);
	}

	BestiaryPage(Function<String, String> selectPortrait) {
		this.selectPortrait = selectPortrait;
		updateHeader();
	}

	public void apply(BestiarySnapshot snapshot) {
		clearSelection();
		this.snapshot = snapshot == null ? BestiarySnapshot.empty() : snapshot;
		this.categories.clear();
		this.iconCache.clear();
		this.familyIcons.clear();
		this.tooltips.clear();
		this.grid = null;
		this.visibleCategory = null;
		if (this.categoryId.isBlank() && !BestiaryData.categories().isEmpty()) {
			this.categoryId = BestiaryData.categories().getFirst().id();
		}
		updateHeader();
		updateSearch();
	}

	private void updateHeader() {
		int unlocked = this.snapshot.totalUnlockedTiers();
		int maximum = this.snapshot.totalMaxTiers();
		this.overall = "Bestiary   " + FormatUtil.commas(unlocked) + "/" + FormatUtil.commas(maximum)
			+ " tiers  \u2022  " + tierPercent(unlocked, maximum);
		this.reward = "Milestone " + FormatUtil.commas(this.snapshot.milestone())
			+ "  \u2022  +" + FormatUtil.commas(this.snapshot.claimedMilestone()) + " HP";
		this.lastKilled = prettyMobId(this.snapshot.lastKilledMob());
	}

	public String overall() { return this.overall; }
	public String reward() { return this.reward; }
	public String lastKilledMob() { return this.lastKilled; }
	public String categoryId() { return this.categoryId; }

	public void setCategory(String categoryId) {
		if (categoryId == null || categoryId.equals(this.categoryId)) return;
		clearSelection();
		this.categoryId = categoryId;
		this.grid = null;
		this.visibleCategory = null;
		this.hoverTip = List.of();
	}

	public void clearSelection() {
		if (this.selected != null) this.selectPortrait.apply(null);
		this.selected = null;
		this.tierTooltips.clear();
		this.bonusButtonWidth = 0;
		this.showCompactBonuses = false;
	}

	private CategoryView categoryView(String id) {
		return this.categories.computeIfAbsent(id, key -> {
			var progress = this.snapshot.category(key);
			if (progress == null) return null;
			long remaining = 0;
			boolean unknown = false;
			for (var family : progress.families()) {
				long kills = family.killsToMax();
				if (kills < 0 && !family.maxed()) unknown = true;
				remaining += Math.max(0, kills);
			}
			var closest = progress.families().stream()
				.filter(family -> family.killsToNextTier() > 0)
				.sorted(Comparator.comparingLong(BestiarySnapshot.FamilyProgress::killsToNextTier)
					.thenComparing(family -> family.family().name()))
				.limit(3)
				.<Component>map(family -> Component.literal(family.family().name() + ": "
					+ FormatUtil.commas(family.killsToNextTier()) + " kills"))
				.toList();
			if (closest.isEmpty()) closest = List.of(Component.literal(progress.familiesMaxed() == progress.families().size()
				? "All families maxed" : "No next tier available"));
			return new CategoryView(progress, tierPercent(progress.unlockedTiers(), progress.maxTiers()),
				"Maxed families: " + progress.familiesMaxed() + "/" + progress.families().size(),
				"Kills to max: " + (unknown ? "Unknown" : FormatUtil.commas(remaining)), closest);
		});
	}

	public void setSearchQuery(String query) {
		// Called by the shared edit box responder. Avoid rebuilding when the layout redraws.
		String next = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		if (this.searchQuery.equals(next)) return;
		this.searchQuery = next;
		updateSearch();
	}

	private void updateSearch() {
		this.matchingCategories.clear();
		this.matchingFamilies.clear();
		if (this.searchQuery.isBlank()) return;
		for (var category : BestiaryData.categories()) {
			var progress = this.snapshot.category(category.id());
			if (progress == null) continue;
			if (category.name().toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				this.matchingCategories.add(category.id());
			}
			for (var family : progress.families()) {
				if (matchesSearch(family)) {
					this.matchingFamilies.add(family);
					this.matchingCategories.add(category.id());
				}
			}
		}
	}

	public boolean searchHighlightsCategory(String id) { return this.matchingCategories.contains(id); }

	public int categoryColor(String id) {
		var progress = this.snapshot.category(id);
		return progress == null ? LOW : completionColor(progress.unlockedTiers(), progress.maxTiers());
	}

	public String categoryCompletion(String id) {
		var view = categoryView(id);
		return view == null ? "Unknown" : view.completion();
	}

	public void render(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, int mouseX, int mouseY) {
		this.hoverTip = List.of();
		this.bonusButtonWidth = 0;
		if (this.categoryId.isBlank() && !BestiaryData.categories().isEmpty()) {
			this.categoryId = BestiaryData.categories().getFirst().id();
		}
		var view = categoryView(this.categoryId);
		if (view == null) {
			this.grid = null;
			this.visibleCategory = null;
			PvDraw.text(g, font, "No bestiary data", x + PAD, y + PAD, PvDraw.COLOR_MUTED);
			return;
		}

		int lx = x + PAD;
		int ly = y + PAD;
		int width = w - PAD * 2;
		int line = font.lineHeight + 3;
		var progress = view.progress();
		String title = progress.category().name();
		PvDraw.text(g, font, title, lx, ly, PvDraw.COLOR_TEXT);
		int completionX = lx + width - font.width(view.completion());
		PvDraw.text(g, font, view.completion(), completionX, ly, categoryColor(this.categoryId));
		ly += line;
		PvDraw.text(g, font, view.maxed(), lx, ly, PvDraw.COLOR_MUTED);
		String remaining = view.remaining();
		PvDraw.text(g, font, remaining, lx + width - font.width(remaining), ly, PvDraw.COLOR_MUTED);
		ly += line;
		boolean maxed = !progress.families().isEmpty() && progress.familiesMaxed() == progress.families().size();
		String tierLabel = maxed ? "Category complete" : CLOSEST;
		PvDraw.text(g, font, tierLabel, lx, ly, maxed ? MAXED : PvDraw.COLOR_ACCENT);
		if (!maxed && hit(mouseX, mouseY, lx, ly, font.width(CLOSEST), font.lineHeight)) this.hoverTip = view.closest();
		ly += line + 2;

		var families = progress.families();
		Grid active = layoutGrid(lx, ly, width, y + h - PAD - ly, font.lineHeight);
		if (families.isEmpty()) {
			PvDraw.text(g, font, "No families", lx, ly, PvDraw.COLOR_MUTED);
			return;
		}
		renderGrid(g, active, families, mouseX, mouseY);
		renderDetails(g, font, active, mouseX, mouseY);
	}

	Grid layoutGrid(int x, int y, int width, int available, int lineHeight) {
		var view = categoryView(this.categoryId);
		if (view == null) return null;
		Grid active = this.grid;
		if (active == null || view != this.visibleCategory || active.x() != x || active.y() != y
			|| active.width() != width || active.height() + DETAIL_GAP + active.detailHeight() != available) {
			active = Grid.layOut(x, y, width, available, view.progress().families().size(), lineHeight);
			this.grid = active;
			this.visibleCategory = view;
		}
		return active;
	}

	private void renderGrid(GuiGraphicsExtractor g, Grid layout, List<BestiarySnapshot.FamilyProgress> families,
		int mouseX, int mouseY) {
		int hovered = layout.hit(mouseX, mouseY, families.size());
		var slots = BestiarySlots.begin(g);
		this.renderedSlots = slots;
		for (int i = 0; i < families.size(); i++) {
			var family = families.get(i);
			boolean selected = this.selected != null && this.selected.family() == family;
			int color = familyColor(family);
			slots.draw(g, layout.cellX(i), layout.cellY(i), layout.slot(), familyIcon(family),
				selected ? 0xFF344962 : i == hovered ? 0xFF242432 : 0xFF14141D,
				selected ? PvDraw.COLOR_TEXT : color, this.matchingFamilies.contains(family), selected ? color : 0);
		}
		g.pose().popMatrix();
		if (hovered >= 0) this.hoverTip = this.tooltips.computeIfAbsent(families.get(hovered), this::tooltipFor);
	}

	private static int familyColor(BestiarySnapshot.FamilyProgress family) {
		return family.maxed() ? MAXED : completionColor(family.tier(), family.tiersMax());
	}

	private void renderDetails(GuiGraphicsExtractor g, Font font, Grid layout, int mouseX, int mouseY) {
		int y = layout.detailY();
		PvDraw.fill(g, layout.x(), y - (DETAIL_GAP + 1) / 2, layout.width(), 1, PvDraw.COLOR_BORDER);
		if (this.selected == null) {
			PvDraw.text(g, font, "Select a family", layout.x(), y + 3, PvDraw.COLOR_MUTED);
			return;
		}
		var detail = this.selected;
		int sectionHeight = progressionHeight(font.lineHeight);
		boolean showProgression = detail.family().tiersMax() > 0
			&& layout.detailHeight() >= Math.max(MIN_DETAIL_HEIGHT, 6 * (font.lineHeight + 1)) + sectionHeight;
		int modelHeight = Math.min(MODEL_HEIGHT, layout.detailHeight() - (showProgression ? sectionHeight : 0));
		int size = Math.min(PORTRAIT_EDGE, modelHeight - 6);
		int portraitX = layout.x() + (MODEL_WIDTH - size) / 2;
		int portraitY = y + (modelHeight - size) / 2;
		PvDraw.modelPanel(g, layout.x(), y, MODEL_WIDTH, modelHeight);
		if (!BestiaryMobRenders.draw(g, detail.portraitKey(), portraitX, portraitY, size)) {
			int iconSize = Math.min(34, size);
			g.enableScissor(portraitX, portraitY, portraitX + size, portraitY + size);
			g.pose().pushMatrix();
			g.pose().translate(portraitX + (size - iconSize) / 2, portraitY + (size - iconSize) / 2);
			g.pose().scale(iconSize / 16.0F, iconSize / 16.0F);
			g.item(familyIcon(detail.family()), 0, 0);
			g.pose().popMatrix();
			g.disableScissor();
		}
		int line = font.lineHeight + 1;
		int x = layout.x() + MODEL_WIDTH + 18;
		int right = layout.x() + layout.width();
		if (this.detailWidths == null) {
			int widestValue = detail.stats().stream().mapToInt(stat -> font.width(stat.value())).max().orElse(0);
			int width = detail.bonuses().stream().mapToInt(row -> font.width(row.label()) + 14 + font.width(row.value()))
				.max().orElse(0);
			this.detailWidths = new DetailWidths(Math.max(font.width(detail.family().family().name()),
				font.width(NEXT_TIER) + STAT_GAP + widestValue), width == 0 ? 0 : Math.max(font.width(BONUSES), width));
		}

		boolean inline = bonusesFitInline(right - x, this.detailWidths.stats(), this.detailWidths.bonuses());
		boolean compact = !inline && !detail.bonuses().isEmpty();
		boolean showBonuses = compact && this.showCompactBonuses;
		if (compact) {
			String button = showBonuses ? "Stats" : "Bonuses";
			this.bonusButtonWidth = font.width(button) + 6;
			this.bonusButtonX = right - this.bonusButtonWidth;
			this.bonusButtonY = y;
			PvDraw.text(g, font, button, this.bonusButtonX + 3, y, PvDraw.COLOR_ACCENT);
		}

		if (!showBonuses) {
			int valueX = x + font.width(NEXT_TIER) + STAT_GAP;
			int textY = y + Math.max(0, (modelHeight - (detail.stats().size() + 1) * line - 3) / 2);
			g.enableScissor(x, y, inline ? x + this.detailWidths.stats() : right, y + modelHeight);
			int color = familyColor(detail.family());
			String name = detail.family().family().name();
			if (compact && font.width(name) > this.bonusButtonX - x - 4) {
				name = font.plainSubstrByWidth(name, Math.max(0, this.bonusButtonX - x - 7)) + "\u2026";
			}
			PvDraw.text(g, font, name, x, textY, color == LOW ? PvDraw.COLOR_MUTED : color);
			textY += line + 3;
			for (Stat stat : detail.stats()) {
				PvDraw.text(g, font, stat.label(), x, textY, PvDraw.COLOR_MUTED);
				PvDraw.text(g, font, stat.value(), valueX, textY, PvDraw.COLOR_TEXT);
				textY += line;
			}
			g.disableScissor();
		}

		if (hit(mouseX, mouseY, layout.x(), y, layout.width(), modelHeight)) {
			this.hoverTip = this.tooltips.computeIfAbsent(detail.family(), this::tooltipFor);
		}
		if (inline || showBonuses) {
			int bonusX = inline ? x + this.detailWidths.stats() + 18 : x;
			int bonusY = y + Math.max(0, (modelHeight - (detail.bonuses().size() + 1) * line - 3) / 2);
			PvDraw.text(g, font, BONUSES, bonusX, bonusY, PvDraw.COLOR_TEXT);
			bonusY += line + 3;
			for (var row : detail.bonuses()) {
				PvDraw.text(g, font, row.label(), bonusX, bonusY, PvDraw.COLOR_MUTED);
				PvDraw.text(g, font, row.value(), right - font.width(row.value()), bonusY, row.color());
				if (hit(mouseX, mouseY, bonusX, bonusY, right - bonusX, line)) this.hoverTip = row.tooltip();
				bonusY += line;
			}
		}
		if (showProgression) {
			int progressionY = y + modelHeight + (layout.detailHeight() - modelHeight - sectionHeight) / 2;
			renderProgression(g, font, layout.x(), progressionY, layout.width(), mouseX, mouseY);
		}
	}

	private void renderProgression(GuiGraphicsExtractor g, Font font, int x, int y, int width, int mouseX, int mouseY) {
		var family = this.selected.family();
		int max = family.tiersMax();
		PvDraw.fill(g, x, y + 4, width, 1, PvDraw.COLOR_BORDER);
		PvDraw.text(g, font, this.selected.tierLabel(), x, y + 8, PvDraw.COLOR_TEXT);
		if (family.maxed()) {
			PvDraw.text(g, font, "MAXED", x + width - font.width("MAXED"), y + 8, MAXED);
		}
		int barY = y + 10 + font.lineHeight;
		for (int i = 0; i < max; i++) {
			int start = i * width / max;
			int end = (i + 1) * width / max;
			PvDraw.fill(g, x + start, barY, Math.max(1, end - start - 1), TIER_BAR_HEIGHT,
				tierSegmentColor(family.tier(), max, family.maxed(), i));
		}
		if (mouseY >= barY && mouseY < barY + TIER_BAR_HEIGHT) {
			int tier = tierAt(mouseX - x, width, max);
			if (tier > 0) this.hoverTip = this.tierTooltips.computeIfAbsent(tier, i -> tierTooltip(family, i));
		}
		if (!family.maxed()) {
			int textY = barY + TIER_BAR_HEIGHT + 2;
			String last = this.selected.maxKills();
			PvDraw.text(g, font, this.selected.nextKills(), x, textY, PvDraw.COLOR_MUTED);
			PvDraw.text(g, font, last, x + width - font.width(last), textY, PvDraw.COLOR_MUTED);
		}
	}

	private static List<Component> tierTooltip(BestiarySnapshot.FamilyProgress family, int tier) {
		var def = family.family();
		var thresholds = BestiaryData.bracket(def.bracketType(), def.bracket());
		String kills = tier <= thresholds.size() ? FormatUtil.commas(thresholds.get(tier - 1)) : "Unknown";
		var lines = new ArrayList<Component>();
		lines.add(Component.literal("Tier " + tier));
		lines.add(Component.literal("Total kills required: " + kills));
		for (var reward : BestiaryBonuses.atTier(family, tier)) {
			var stat = reward.stat();
			lines.add(Component.literal(bonusLabel(family, stat) + " ").withColor(PvDraw.COLOR_MUTED)
				.append(PvDraw.styled(stat.value(reward.current()), stat.color, false)));
		}
		return List.copyOf(lines);
	}

	public boolean mouseClicked(double x, double y) {
		return mouseClicked(x, y, Double.NaN, Double.NaN);
	}

	public boolean mouseClicked(double x, double y, double screenX, double screenY) {
		if (this.bonusButtonWidth > 0 && x >= this.bonusButtonX && x < this.bonusButtonX + this.bonusButtonWidth
			&& y >= this.bonusButtonY && y < this.bonusButtonY + 10) {
			this.showCompactBonuses = !this.showCompactBonuses;
			return true;
		}
		if (this.grid == null || this.visibleCategory == null) return false;
		var families = this.visibleCategory.progress().families();
		int index = this.renderedSlots != null && Double.isFinite(screenX) && Double.isFinite(screenY)
			? this.renderedSlots.hit(this.grid, screenX, screenY, families.size())
			: this.grid.hit(x, y, families.size());
		if (index < 0) return false;
		var family = families.get(index);
		List<Stat> stats = new ArrayList<>(5);
		stats.add(new Stat("Tier", family.tier() + " / " + family.tiersMax()));
		stats.add(new Stat("Total kills", FormatUtil.commas(family.kills())));
		stats.add(new Stat("Deaths", FormatUtil.commas(family.deaths())));
		if (family.maxed()) {
			stats.add(new Stat("Completion", "Maxed"));
		} else {
			stats.add(new Stat(NEXT_TIER, killsRemaining(family.killsToNextTier())));
			stats.add(new Stat("Kills to max", killsRemaining(family.killsToMax())));
		}
		this.showCompactBonuses = false;
		this.detailWidths = null;
		this.tierTooltips.clear();
		this.selected = new Detail(family, this.selectPortrait.apply(BestiaryMobRenders.familyKey(family.family())),
			stats, bonusRows(family), "Tier " + family.tier() + " / " + family.tiersMax(),
			NEXT_TIER + ": " + killsRemaining(family.killsToNextTier()),
			"Kills to max: " + killsRemaining(family.killsToMax()));
		return true;
	}

	private static List<BonusRow> bonusRows(BestiarySnapshot.FamilyProgress family) {
		return BestiaryBonuses.forFamily(family).stream().map(reward -> {
			var stat = reward.stat();
			String label = bonusLabel(family, stat);
			var title = PvDraw.styled(label, PvDraw.COLOR_MUTED, true);
			var maximum = Component.literal("Maximum: " + stat.value(reward.maximum()));
			var next = Component.literal(reward.nextGain() < 0 ? "Next tier: Maxed"
				: "Next tier: " + stat.value(reward.nextGain()));
			return new BonusRow(label, stat.value(reward.current()), reward.current() == 0 ? PvDraw.COLOR_MUTED : stat.color,
				List.of(title, maximum, next));
		}).toList();
	}

	private static String bonusLabel(BestiarySnapshot.FamilyProgress family, BestiaryBonuses.Stat stat) {
		return stat == BestiaryBonuses.Stat.COINS && family.family().mobIds().contains("shiny_pig_1")
			? "Shiny Orb coins" : stat.label;
	}

	private static String killsRemaining(long kills) {
		return kills < 0 ? "Unknown" : FormatUtil.commas(kills);
	}

	private static boolean hit(int mouseX, int mouseY, int x, int y, int width, int height) {
		return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	static int tierSegmentColor(int tiers, int max, boolean maxed, int index) {
		if (maxed) return MAXED;
		if (index >= tiers) return LOW;
		int color = completionColor(tiers, max);
		return color == LOW ? PvDraw.COLOR_MUTED : color;
	}

	public static int completionColor(int tiers, int max) {
		if (max <= 0 || tiers * 4L < max) return LOW;
		if (tiers >= max) return MAXED;
		return tiers * 4L < max * 3L ? MID : HIGH;
	}

	private static String tierPercent(int unlocked, int maximum) {
		return maximum > 0 ? FormatUtil.percent((double) unlocked / maximum) : "Unknown";
	}

	private List<Component> tooltipFor(BestiarySnapshot.FamilyProgress fam) {
		List<Component> tip = new ArrayList<>();
		tip.add(SkyBlockItemFactory.legacyLine("§a" + fam.family().name()));
		tip.add(SkyBlockItemFactory.legacyLine(
			"§7Tier: §e" + fam.tier() + "§7/§e" + fam.tiersMax() + (fam.maxed() ? " §a(MAX)" : "")));
		if (fam.maxed() || fam.nextNeed() <= 0L) {
			tip.add(SkyBlockItemFactory.legacyLine("§7Kills: §aMAX"));
		} else {
			tip.add(SkyBlockItemFactory.legacyLine(
				"§7Kills: §f" + FormatUtil.commas(fam.intoTier())
					+ "§7/§f" + FormatUtil.commas(fam.nextNeed())));
		}
		tip.add(SkyBlockItemFactory.legacyLine("§7Total kills: §f" + FormatUtil.commas(fam.kills())));
		long cap = fam.family().cap();
		if (fam.maxed() && cap > 0 && fam.kills() > cap) {
			tip.add(SkyBlockItemFactory.legacyLine("§8+" + FormatUtil.commas(fam.kills() - cap) + " past final milestone"));
		}
		if (fam.deaths() > 0) {
			tip.add(SkyBlockItemFactory.legacyLine("§7Deaths to family: §c" + FormatUtil.commas(fam.deaths())));
		}
		if (!fam.family().mobIds().isEmpty()) {
			tip.add(Component.empty());
			tip.add(SkyBlockItemFactory.legacyLine("§7Mobs:"));
			int shown = 0;
			for (String mob : fam.family().mobIds()) {
				if (shown >= 8) {
					tip.add(SkyBlockItemFactory.legacyLine("§8…" + (fam.family().mobIds().size() - shown) + " more"));
					break;
				}
				tip.add(SkyBlockItemFactory.legacyLine("§8• §7" + prettyMobId(mob)));
				shown++;
			}
		}
		return tip;
	}

	private boolean matchesSearch(BestiarySnapshot.FamilyProgress fam) {
		if (this.searchQuery.isBlank() || fam == null || fam.family() == null) {
			return false;
		}
		String name = fam.family().name().toLowerCase(Locale.ROOT);
		if (name.contains(this.searchQuery)) {
			return true;
		}
		String prettyName = prettyMobId(fam.family().name()).toLowerCase(Locale.ROOT);
		if (prettyName.contains(this.searchQuery)) {
			return true;
		}
		for (String mob : fam.family().mobIds()) {
			if (mob == null) {
				continue;
			}
			if (mob.toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
			if (prettyMobId(mob).toLowerCase(Locale.ROOT).contains(this.searchQuery)) {
				return true;
			}
		}
		return false;
	}

	public ItemStack categoryIcon(String categoryId) {
		String key = "cat:" + (categoryId == null ? "" : categoryId);
		ItemStack cached = this.iconCache.get(key);
		if (cached != null) {
			return cached;
		}
		BestiaryData.Category cat = BestiaryData.category(categoryId);
		ItemStack icon = ItemStack.EMPTY;
		if (cat != null) {
			if (cat.textureValue() != null && !cat.textureValue().isBlank()) {
				icon = SkyBlockItemFactory.texturedHead(cat.textureValue());
			}
			if (icon.isEmpty() && cat.itemIcon() != null && !cat.itemIcon().isBlank()) {
				String itemId = cat.itemIcon().toLowerCase(Locale.ROOT).replace(' ', '_');
				icon = BuiltInRegistries.ITEM.getOptional(Identifier.withDefaultNamespace(itemId))
					.map(ItemStack::new)
					.orElse(ItemStack.EMPTY);
			}
		}
		if (icon.isEmpty()) {
			icon = new ItemStack(Items.MAP);
		}
		this.iconCache.put(key, icon);
		return icon;
	}

	private ItemStack familyIcon(BestiarySnapshot.FamilyProgress fam) {
		return this.familyIcons.computeIfAbsent(fam.family(), family -> {
			ItemStack icon = resolveFamilyIcon(family);
			return icon.isEmpty() ? new ItemStack(Items.SPAWNER) : icon;
		});
	}

	public static ItemStack resolveFamilyIcon(BestiaryData.Family family) {
		ItemStack icon = ItemStack.EMPTY;
		String texture = family.textureValue();
		if (texture != null && !texture.isBlank()) {
			icon = SkyBlockItemFactory.texturedHead(texture);
		}
		if (icon.isEmpty() && family.itemIcon() != null && !family.itemIcon().isBlank()) {
			String itemId = family.itemIcon().toLowerCase(Locale.ROOT).replace(' ', '_');
			icon = BuiltInRegistries.ITEM.getOptional(Identifier.withDefaultNamespace(itemId))
				.map(ItemStack::new)
				.orElse(ItemStack.EMPTY);
		}
		return icon;
	}

	/** Draw after island buttons / frame tabs so tips paint on top. */
	public void renderTooltip(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY, int screenW, int screenH) {
		if (!this.hoverTip.isEmpty()) {
			PvTooltip.drawComponents(g, font, this.hoverTip, mouseX, mouseY, screenW, screenH);
		}
	}

	/** {@code bogged_10} / {@code magma_cube_rider_90} → readable title case, level suffix dropped. */
	static String prettyMobId(String id) {
		if (id == null || id.isBlank()) {
			return "";
		}
		String cleaned = id.trim().replaceAll("§[0-9a-fk-or]", "");
		cleaned = cleaned.replaceAll("(?i)_\\d+$", "");
		return MobNames.pretty(cleaned);
	}
}
