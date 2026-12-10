package dev.vy.betterpv.client.gui.foraging.page;

import static dev.vy.betterpv.client.gui.foraging.ForagingUi.COLOR_MAXED;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.GAP;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.ICON;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.ITEM_SLOT_BG;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.ITEM_SLOT_BORDER;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.ITEM_SLOT_LOCKED_BG;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.ITEM_SLOT_LOCKED_BORDER;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.PAD;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.SLOT;
import static dev.vy.betterpv.client.gui.foraging.ForagingUi.SLOT_GAP;

import com.google.gson.JsonObject;
import dev.vy.betterpv.client.data.AttributeShardsData;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.ForagingSnapshot;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.gui.foraging.ForagingUi;
import dev.vy.betterpv.client.gui.foraging.ForagingUi.HoverZone;
import dev.vy.betterpv.client.gui.inventories.SkyBlockIconRenderer;
import dev.vy.betterpv.client.gui.inventories.SkyBlockItemFactory;
import dev.vy.betterpv.client.neu.NeuRepoCache;
import dev.vy.betterpv.client.price.ItemPricer;
import dev.vy.betterpv.client.price.SkyHelperPriceCache;
import dev.vy.betterpv.client.price.VyrivPriceCache;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Attribute Shards subtab with dual-scroll grid + cost list. */
public final class AttributeShardsPage {
	private static final int SEARCH_H = 16;
	private static final int SEARCH_W = 110;
	private static final String SEARCH_HINT = "Search..";
	private static final Component SEARCH_HINT_TEXT = Component.literal(SEARCH_HINT);
	private static final List<PvTooltip.Line> SORT_TOOLTIP = List.of(
		PvTooltip.Line.of("Click to change sort", PvDraw.COLOR_TEXT),
		PvTooltip.Line.of("Default: unlocked first, then name", PvDraw.COLOR_MUTED),
		PvTooltip.Line.of("Rarity: highest first, then name", PvDraw.COLOR_MUTED)
	);

	private final List<HoverZone> zones = new ArrayList<>();
	private final Map<String, AttributeShardTooltip.Info> shardInfo = new HashMap<>();

	private int attrGridScroll;
	private int attrGridMaxScroll;
	private int attrGridX;
	private int attrGridY;
	private int attrGridW;
	private int attrGridH;
	private int attrListScroll;
	private int attrListMaxScroll;
	private int attrListX;
	private int attrListY;
	private int attrListW;
	private int attrListH;
	private boolean sortByRarity;
	private List<ForagingSnapshot.AttributeShardRow> sortedSource;
	private List<ForagingSnapshot.AttributeShardRow> raritySorted = List.of();
	private List<ForagingSnapshot.AttributeShardRow> filteredSource;
	private List<ForagingSnapshot.AttributeShardRow> filteredRows = List.of();
	private List<ForagingSnapshot.AttributeShardRow> costSource;
	private List<CostRow> costRows = List.of();
	private long vyrivRevision;
	private long skyHelperRevision;
	private String totalCostText = "-";
	private int sortX;
	private int sortY;
	private int sortW;
	private int sortH;
	private String searchQuery = "";

	public void reset() {
		this.zones.clear();
		this.shardInfo.clear();
		this.attrGridScroll = 0;
		this.attrListScroll = 0;
		this.sortedSource = null;
		this.raritySorted = List.of();
		this.filteredSource = null;
		this.filteredRows = List.of();
		this.costSource = null;
		this.costRows = List.of();
	}

	public void setSearchQuery(String query) {
		String next = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		if (next.equals(this.searchQuery)) {
			return;
		}
		this.searchQuery = next;
		this.attrGridScroll = 0;
		this.attrListScroll = 0;
		this.sortedSource = null;
		this.filteredSource = null;
		this.raritySorted = List.of();
		this.filteredRows = List.of();
		this.costSource = null;
		this.costRows = List.of();
	}

	public boolean mouseClicked(double mx, double my) {
		if (this.sortW > 0 && ForagingUi.hit(mx, my, this.sortX, this.sortY, this.sortW, this.sortH)) {
			this.sortByRarity = !this.sortByRarity;
			this.attrGridScroll = 0;
			return true;
		}
		return false;
	}

	private List<ForagingSnapshot.AttributeShardRow> gridOrder(List<ForagingSnapshot.AttributeShardRow> rows) {
		if (!this.sortByRarity) {
			return rows;
		}
		if (this.sortedSource != rows) {
			this.sortedSource = rows;
			this.raritySorted = ForagingSnapshot.AttributeShardRow.byRarity(rows);
		}
		return this.raritySorted;
	}

	private List<ForagingSnapshot.AttributeShardRow> filtered(
		List<ForagingSnapshot.AttributeShardRow> rows
	) {
		if (this.searchQuery.isBlank()) {
			return rows;
		}
		if (this.filteredSource == rows) return this.filteredRows;
		List<ForagingSnapshot.AttributeShardRow> out = new ArrayList<>();
		for (ForagingSnapshot.AttributeShardRow row : rows) {
			String name = row.name() == null ? "" : row.name().toLowerCase(Locale.ROOT);
			String id = row.stackId() == null ? "" : row.stackId().toLowerCase(Locale.ROOT);
			if (name.contains(this.searchQuery) || id.contains(this.searchQuery)) {
				out.add(row);
			}
		}
		this.filteredSource = rows;
		this.filteredRows = out;
		return out;
	}

	public void resetScroll() {
		this.attrGridScroll = 0;
		this.attrListScroll = 0;
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
		int delta = scrollY > 0 ? -14 : 14;
		boolean overGrid = ForagingUi.hit(mouseX, mouseY, this.attrGridX, this.attrGridY, this.attrGridW, this.attrGridH);
		boolean overList = ForagingUi.hit(mouseX, mouseY, this.attrListX, this.attrListY, this.attrListW, this.attrListH);
		if (overGrid && this.attrGridMaxScroll > 0) {
			int next = Math.max(0, Math.min(this.attrGridMaxScroll, this.attrGridScroll + delta));
			if (next != this.attrGridScroll) {
				this.attrGridScroll = next;
			}
			return true;
		}
		if (overList && this.attrListMaxScroll > 0) {
			int next = Math.max(0, Math.min(this.attrListMaxScroll, this.attrListScroll + delta));
			if (next != this.attrListScroll) {
				this.attrListScroll = next;
			}
			return true;
		}
		return false;
	}

	public void render(
		GuiGraphicsExtractor g, Font font, ForagingSnapshot snapshot,
		int x, int y, int w, int h, int mx, int my, EditBox search
	) {
		this.zones.clear();
		int rightW = Math.max(210, w * 42 / 100);
		int leftW = w - rightW - GAP;
		PvDraw.innerPanel(g, x, y, leftW, h);
		PvDraw.innerPanel(g, x + leftW + GAP, y, rightW, h);

		boolean catalogMissing = snapshot.attributeCatalogUnavailable();
		List<ForagingSnapshot.AttributeShardRow> allRows = snapshot.attributeShards();
		List<ForagingSnapshot.AttributeShardRow> rows = filtered(allRows);
		drawAttributeGrid(g, font, x, y, leftW, h, mx, my, rows, catalogMissing, search);
		drawAttributeCostList(g, font, x + leftW + GAP, y, rightW, h, mx, my, rows, catalogMissing, allRows.isEmpty());
	}

	public void drawHover(GuiGraphicsExtractor g, Font font, int mx, int my, int screenW, int screenH) {
		ForagingUi.drawHover(g, font, this.zones, mx, my, screenW, screenH);
	}

	public void hideSearch(EditBox search) {
		if (search == null) {
			return;
		}
		search.setFocused(false);
		search.setVisible(false);
	}

	private void drawAttributeGrid(
		GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, int mx, int my,
		List<ForagingSnapshot.AttributeShardRow> rows, boolean catalogMissing, EditBox search
	) {
		int lx = x + PAD;
		int ly = y + PAD;
		int lw = w - PAD * 2;
		int bottom = y + h - PAD;

		PvDraw.text(g, font, "Attribute Shards", lx, ly, PvDraw.COLOR_MUTED);
		if (catalogMissing) {
			hideSearch(search);
			this.sortW = 0;
			PvDraw.textCentered(g, font, "Attribute data unavailable",
				x + w / 2, y + h / 2 - font.lineHeight / 2, PvDraw.COLOR_MUTED);
			this.attrGridMaxScroll = 0;
			this.attrGridScroll = 0;
			this.attrGridW = 0;
			this.attrGridH = 0;
			return;
		}
		layoutSearch(g, font, search, lx, ly, lw, mx, my);
		ly += Math.max(font.lineHeight, SEARCH_H) + 4;

		if (rows.isEmpty()) {
			String empty = this.searchQuery.isBlank() ? "No attributes" : "No matching attributes";
			PvDraw.textCentered(g, font, empty,
				x + w / 2, y + h / 2 - font.lineHeight / 2, PvDraw.COLOR_MUTED);
			this.attrGridMaxScroll = 0;
			this.attrGridScroll = 0;
			this.attrGridW = 0;
			this.attrGridH = 0;
			this.sortW = 0;
			return;
		}
		String sortLabel = this.sortByRarity ? "Sort: Rarity" : "Sort: Default";
		this.sortW = font.width(sortLabel);
		this.sortH = font.lineHeight;
		this.sortX = lx + lw - this.sortW;
		this.sortY = ly;
		boolean sortHovered = ForagingUi.hit(mx, my, this.sortX, this.sortY, this.sortW, this.sortH);
		PvDraw.text(g, font, sortLabel, this.sortX, this.sortY,
			sortHovered || this.sortByRarity ? PvDraw.COLOR_ACCENT : PvDraw.COLOR_MUTED);
		if (sortHovered) this.zones.add(new HoverZone(this.sortX, this.sortY, this.sortW, this.sortH, SORT_TOOLTIP));
		ly += font.lineHeight + 4;
		rows = gridOrder(rows);

		int cols = Math.max(6, Math.min(12, (lw + SLOT_GAP) / (SLOT + SLOT_GAP)));
		int gridRows = (rows.size() + cols - 1) / cols;
		int contentH = gridRows * (SLOT + SLOT_GAP);
		this.attrGridX = x;
		this.attrGridY = ly;
		this.attrGridW = w;
		this.attrGridH = Math.max(0, bottom - ly);
		this.attrGridMaxScroll = Math.max(0, contentH - this.attrGridH);
		this.attrGridScroll = Math.min(this.attrGridScroll, this.attrGridMaxScroll);

		g.enableScissor(lx, this.attrGridY, lx + lw, this.attrGridY + this.attrGridH);
		for (int i = 0; i < rows.size(); i++) {
			ForagingSnapshot.AttributeShardRow row = rows.get(i);
			int col = i % cols;
			int r = i / cols;
			int bx = lx + col * (SLOT + SLOT_GAP);
			int by = ly + r * (SLOT + SLOT_GAP) - this.attrGridScroll;
			boolean hovered = mx >= bx && mx < bx + SLOT && my >= by && my < by + SLOT
				&& ForagingUi.hit(mx, my, lx, this.attrGridY, lw, this.attrGridH);
			if (by + SLOT >= this.attrGridY && by <= this.attrGridY + this.attrGridH) {
				boolean locked = !row.unlocked();
				PvDraw.fill(g, bx, by, SLOT, SLOT, locked ? ITEM_SLOT_LOCKED_BG : raritySlotBackground(rarityColor(row.rarity())));
				int border = locked ? ITEM_SLOT_LOCKED_BORDER : hovered ? PvDraw.COLOR_ACCENT : ITEM_SLOT_BORDER;
				g.outline(bx, by, SLOT, SLOT, border);
			}
			// Item models can extend beyond their nominal GUI slot and still intersect the clip.
			ItemStack stack = attributeIcon(row);
			SkyBlockIconRenderer.draw(g, stack, row.iconId(), bx + 1, by + 1, 16);
			if (hovered) {
				ForagingUi.addClippedHover(this.zones, bx, by, SLOT, SLOT, lx, this.attrGridY, lw, this.attrGridH,
					attributeTooltip(row));
			}
		}
		g.disableScissor();
	}

	private void layoutSearch(
		GuiGraphicsExtractor g, Font font, EditBox search, int lx, int ly, int lw, int mx, int my
	) {
		if (search == null) {
			return;
		}
		int titleW = font.width("Attribute Shards");
		int boxW = Math.min(SEARCH_W, Math.max(72, lw / 3));
		int boxX = Math.max(lx + titleW + 8, lx + lw - boxW);
		int boxY = ly - 1;
		boolean focused = search.isFocused();
		PvDraw.fill(g, boxX, boxY, boxW, SEARCH_H, 0xAA101018);
		g.outline(boxX, boxY, boxW, SEARCH_H, focused ? PvDraw.COLOR_ACCENT : PvDraw.COLOR_BORDER);

		int inset = 4;
		int textH = Math.max(8, font.lineHeight);
		search.setHint(SEARCH_HINT_TEXT);
		search.setMaxLength(48);
		search.setWidth(Math.max(20, boxW - inset * 2));
		search.setHeight(textH);
		search.setX(boxX + inset);
		search.setY(PvDraw.centeredTextY(font, boxY, SEARCH_H));
		search.setVisible(true);
		search.extractWidgetRenderState(g, mx, my, 0f);
		if (search.getValue().isEmpty()) {
			PvDraw.text(g, font, SEARCH_HINT, search.getX(), search.getY(), PvDraw.COLOR_MUTED);
		}
		setSearchQuery(search.getValue());
	}

	private void drawAttributeCostList(
		GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, int mx, int my,
		List<ForagingSnapshot.AttributeShardRow> rows, boolean catalogMissing, boolean allRowsEmpty
	) {
		int rx = x + PAD;
		int ry = y + PAD;
		int rw = w - PAD * 2;
		int bottom = y + h - PAD;

		PvDraw.text(g, font, "Not maxed", rx, ry, PvDraw.COLOR_MUTED);

		if (catalogMissing || allRowsEmpty) {
			PvDraw.textRight(g, font, "-", rx + rw, ry, PvDraw.COLOR_MUTED);
			ry += font.lineHeight + 2;
			PvDraw.text(g, font, "Cheapest to max", rx, ry, PvDraw.COLOR_MUTED);
			ry += font.lineHeight + 2;
			ry = ForagingUi.sectionSeparator(g, font, x, ry, w);
			PvDraw.text(g, font, catalogMissing ? "Attribute data unavailable" : "No attributes",
				rx, ry, PvDraw.COLOR_MUTED);
			this.attrListMaxScroll = 0;
			this.attrListScroll = 0;
			this.attrListW = 0;
			this.attrListH = 0;
			return;
		}

		refreshCosts(rows);
		PvDraw.textRight(g, font, this.totalCostText, rx + rw, ry, PvDraw.COLOR_GOLD);
		ry += font.lineHeight + 2;
		PvDraw.text(g, font, "Cheapest to max", rx, ry, PvDraw.COLOR_MUTED);
		ry += font.lineHeight + 2;
		ry = ForagingUi.sectionSeparator(g, font, x, ry, w);

		if (this.costRows.isEmpty()) {
			String empty = this.searchQuery.isBlank() ? "All maxed" : "No matching attributes";
			PvDraw.text(g, font, empty, rx, ry, this.searchQuery.isBlank() ? COLOR_MAXED : PvDraw.COLOR_MUTED);
			this.attrListMaxScroll = 0;
			this.attrListScroll = 0;
			this.attrListW = 0;
			this.attrListH = 0;
			return;
		}

		int rowH = Math.max(ICON + 2, font.lineHeight * 2 + 4);
		this.attrListX = x;
		this.attrListY = ry;
		this.attrListW = w;
		this.attrListH = Math.max(0, bottom - ry);
		int contentH = this.costRows.size() * rowH;
		this.attrListMaxScroll = Math.max(0, contentH - this.attrListH);
		this.attrListScroll = Math.min(this.attrListScroll, this.attrListMaxScroll);
		PvDraw.IconTextAlign rowOffsets = PvDraw.IconTextAlign.of(0, rowH, ICON, font.lineHeight);
		boolean mouseInClip = ForagingUi.hit(mx, my, rx, this.attrListY, rw, this.attrListH);

		g.enableScissor(rx, this.attrListY, rx + rw, this.attrListY + this.attrListH);
		for (int i = 0; i < this.costRows.size(); i++) {
			int yy = this.attrListY - this.attrListScroll + i * rowH;
			CostRow priced = this.costRows.get(i);
			ForagingSnapshot.AttributeShardRow row = priced.row();
			ItemStack stack = attributeIcon(row);
			int textY = yy + rowOffsets.textY();
			SkyBlockIconRenderer.draw(g, stack, row.iconId(), rx, yy + rowOffsets.iconY(), ICON);
			String qty = priced.quantityText();
			int qtyW = font.width(qty);
			int nameColor = rarityColor(row.rarity());
			PvDraw.text(g, font, ForagingUi.trim(font, row.name(), Math.max(8, rw - ICON - 8 - qtyW)),
				rx + ICON + 4, textY, nameColor);
			PvDraw.text(g, font, qty, rx + rw - qtyW, textY, PvDraw.COLOR_ACCENT);
			PvDraw.text(g, font, priced.costText(), rx + ICON + 4, textY + font.lineHeight + 1, PvDraw.COLOR_GOLD);
			if (mouseInClip && my >= yy && my < yy + rowH) {
				ForagingUi.addClippedHover(this.zones, rx, yy, rw, rowH, rx, this.attrListY, rw, this.attrListH,
					attributeTooltip(row));
			}
		}
		g.disableScissor();
	}

	private void refreshCosts(List<ForagingSnapshot.AttributeShardRow> rows) {
		var vyriv = VyrivPriceCache.snapshot();
		var skyHelper = SkyHelperPriceCache.snapshot();
		if (this.costSource == rows && this.vyrivRevision == vyriv.revision() && this.skyHelperRevision == skyHelper.revision()) return;
		this.costSource = rows;
		this.vyrivRevision = vyriv.revision();
		this.skyHelperRevision = skyHelper.revision();
		List<CostRow> next = new ArrayList<>();
		double total = 0;
		for (var row : rows) {
			if (row.level() >= row.maxLevel()) continue;
			int needed = Math.max(0, row.shardsForMax() - row.shardsOwned());
			double unit = needed > 0 ? unitPrice(row, vyriv, skyHelper) : 0;
			double cost = unit > 0 ? unit * needed : 0;
			total += cost;
			next.add(new CostRow(row, needed, cost, "x" + FormatUtil.commas(needed), cost > 0 ? FormatUtil.compactCoins(cost) : "-"));
		}
		next.sort(Comparator.comparingDouble(CostRow::cost).thenComparingInt(CostRow::needed));
		this.costRows = next;
		this.totalCostText = total > 0 ? FormatUtil.compactCoins(total) : "-";
	}

	private record CostRow(ForagingSnapshot.AttributeShardRow row, int needed, double cost, String quantityText, String costText) {}

	private static ItemStack attributeIcon(ForagingSnapshot.AttributeShardRow row) {
		ItemStack stack = SkyBlockItemFactory.iconStack(row.iconId());
		if (stack == null || stack.isEmpty() || stack.is(Items.BARRIER)) {
			stack = new ItemStack(Items.PRISMARINE_SHARD);
		}
		return stack;
	}

	private List<PvTooltip.Line> attributeTooltip(ForagingSnapshot.AttributeShardRow row) {
		return AttributeShardTooltip.lines(row, shardInfo(row), unitPrice(row), rarityColor(row.rarity()));
	}

	private AttributeShardTooltip.Info shardInfo(ForagingSnapshot.AttributeShardRow row) {
		AttributeShardTooltip.Info cached = this.shardInfo.get(row.iconId());
		if (cached != null) {
			return cached;
		}
		JsonObject neuItem = NeuRepoCache.get(row.iconId());
		AttributeShardTooltip.Info info = AttributeShardTooltip.info(AttributeShardsData.def(row.stackId()), neuItem, row.name());
		// Only cache once NEU has the item, so the description fills in after the repo finishes loading.
		if (neuItem != null) {
			this.shardInfo.put(row.iconId(), info);
		}
		return info;
	}

	private static double unitPrice(ForagingSnapshot.AttributeShardRow row) {
		return unitPrice(row, VyrivPriceCache.snapshot(), SkyHelperPriceCache.snapshot());
	}
	private static double unitPrice(ForagingSnapshot.AttributeShardRow row, VyrivPriceCache.Snapshot primary, SkyHelperPriceCache.Snapshot fallback) {
		double unit = ItemPricer.price(row.priceId(), primary, fallback);
		if (unit <= 0) {
			unit = ItemPricer.price(row.iconId(), primary, fallback);
		}
		if (unit <= 0) {
			String icon = row.iconId();
			int semi = icon == null ? -1 : icon.indexOf(';');
			if (semi > 0) {
				unit = ItemPricer.price(icon.substring(0, semi), primary, fallback);
			}
		}
		return unit;
	}

	/** Dark rarity-tinted slot fill (keeps icons readable); white common keeps the neutral slot. */
	private static int raritySlotBackground(int rarityArgb) {
		int r = (rarityArgb >>> 16) & 0xFF;
		int green = (rarityArgb >>> 8) & 0xFF;
		int b = rarityArgb & 0xFF;
		if (r >= 240 && green >= 240 && b >= 240) {
			return ITEM_SLOT_BG;
		}
		return 0xFF000000
			| (Math.min(255, Math.round(16 + r * 0.28f)) << 16)
			| (Math.min(255, Math.round(16 + green * 0.28f)) << 8)
			| Math.min(255, Math.round(16 + b * 0.28f));
	}

	private static int rarityColor(String rarity) {
		if (rarity == null) {
			return PvDraw.COLOR_TEXT;
		}
		return switch (rarity.toUpperCase(Locale.ROOT)) {
			case "COMMON" -> 0xFFFFFFFF;
			case "UNCOMMON" -> 0xFF55FF55;
			case "RARE" -> 0xFF5555FF;
			case "EPIC" -> 0xFFAA00AA;
			case "LEGENDARY" -> 0xFFFFAA00;
			case "MYTHIC" -> 0xFFFF55FF;
			case "DIVINE" -> 0xFF55FFFF;
			default -> PvDraw.COLOR_TEXT;
		};
	}
}
