package dev.vy.betterpv.client.gui.inventories;

import dev.vy.betterpv.client.data.AccessoryPower;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.gui.SkyBlockStats;
import dev.vy.betterpv.client.gui.StatusTileGrid;
import dev.vy.betterpv.client.price.ItemPricer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class AccessoryPowersPanel {
	private static final String COUNTER_LABEL = "Unlocked powers";
	private static final int HEADER_GAP = 4;
	private static final int GREEN = 0xFF55FF55;
	private static final int COLUMNS = 11;

	private InventorySnapshot.AccessoryInfo info;
	private List<Tile> tiles = List.of();
	private String count = "0";
	private int magicalPower;
	private List<PvTooltip.Line> hoverTip;
	private ItemStack lime;
	private ItemStack gray;
	private ItemStack equipped;
	private Map<String, ItemStack> nativeIcons;

	private record Tile(AccessoryPower power, boolean unlocked, boolean active) {}

	void apply(InventorySnapshot.AccessoryInfo info) {
		if (this.info == info && !this.tiles.isEmpty()) return;
		this.info = info;
		InventorySnapshot.AccessoryInfo profile = info == null ? InventorySnapshot.AccessoryInfo.empty() : info;
		this.magicalPower = profile.magicalPower();
		Set<String> learned = profile.unlockedPowers().stream()
			.map(id -> id.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
		String selected = profile.selectedPower().toLowerCase(Locale.ROOT);
		this.tiles = AccessoryPower.ALL.stream().map(power -> new Tile(power,
			power.unlocked(learned, selected, profile.combatLevel()), power.id().equals(selected))).toList();
		this.count = FormatUtil.commas(this.tiles.stream().filter(Tile::unlocked).count());
	}

	static StatusTileGrid layout(int width, int height) {
		return StatusTileGrid.fitCompact(width, height, AccessoryPower.ALL.size(), COLUMNS);
	}

	int headerHeight(Font font, int width, int buttonWidth) {
		boolean stacked = font.width(COUNTER_LABEL) + HEADER_GAP + font.width(this.count) > width - buttonWidth - 6;
		return stacked ? 2 * (font.lineHeight + HEADER_GAP) : font.lineHeight + HEADER_GAP;
	}

	void render(GuiGraphicsExtractor g, Font font, int x, int y, int header,
		StatusTileGrid grid, int mouseX, int mouseY, boolean interactive) {
		int counterY = header == font.lineHeight + HEADER_GAP ? y : y + font.lineHeight + HEADER_GAP;
		PvDraw.text(g, font, COUNTER_LABEL, x, counterY, PvDraw.COLOR_MUTED);
		PvDraw.text(g, font, this.count, x + font.width(COUNTER_LABEL) + HEADER_GAP, counterY, PvDraw.COLOR_ACCENT);

		int top = y + header;
		if (this.lime == null) {
			this.lime = new ItemStack(Items.DYE.lime());
			this.gray = new ItemStack(Items.DYE.gray());
			this.equipped = nativeStack("green_wool");
			this.nativeIcons = AccessoryPower.ALL.stream().filter(power -> power.nativeIcon() != null)
				.collect(Collectors.toUnmodifiableMap(AccessoryPower::id, power -> nativeStack(power.nativeIcon())));
		}

		for (int i = 0; i < this.tiles.size(); i++) {
			int tx = grid.tileX(x, i);
			int ty = grid.tileY(top, i);

			Tile tile = this.tiles.get(i);
			AccessoryPower power = tile.power();
			grid.drawStatus(g, tx, ty, tile.active() ? this.equipped : tile.unlocked() ? this.lime : this.gray);
			int iconX = grid.iconX(tx);
			int iconY = grid.iconY(ty);
			AccessoryPower.Stone stone = power.stone();
			if (stone != null) {
				SkyBlockIconRenderer.draw(g, stone.id(), stone.itemModel(), iconX, iconY, grid.iconSize());
			} else {
				grid.drawItem(g, this.nativeIcons.get(power.id()), iconX, iconY);
			}
			if (interactive && mouseX >= tx && mouseX < tx + grid.tileWidth()
				&& mouseY >= ty && mouseY < ty + grid.tileHeight()) {
				this.hoverTip = tooltip(power, this.magicalPower, tile.unlocked(), tile.active(),
					stone == null ? null : ItemPricer.quote(stone.id()));
			}
		}
	}

	private static ItemStack nativeStack(String path) {
		return new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(path)));
	}

	static List<PvTooltip.Line> tooltip(AccessoryPower power, int magicalPower, boolean unlocked, boolean active,
		ItemPricer.PriceQuote quote) {
		AccessoryPower.Stone stone = power.stone();
		double price = quote != null && quote.available() ? quote.price() : 0;
		List<PvTooltip.Line> lines = new ArrayList<>();
		lines.add(PvTooltip.Line.bold(power.name(), 0xFF000000 | power.nameColor()));
		lines.add(PvTooltip.Line.of(stone == null ? "No power stone required" : stone.name(), PvDraw.COLOR_MUTED));
		lines.add(PvTooltip.Line.of("Stats at " + FormatUtil.commas(magicalPower) + " Magical Power", PvDraw.COLOR_MUTED));
		addStats(lines, power.stats().scaled(), AccessoryPower.statMultiplier(magicalPower), stone == null);
		if (!power.stats().unique().isEmpty()) {
			lines.add(PvTooltip.Line.of("Unique Power Bonus", PvDraw.COLOR_MUTED));
			addStats(lines, power.stats().unique(), 1, false);
		}
		String requirement = power.combatLevel() == 0 ? "Unlocked by default" : "Requires Combat " + power.combatLevel();
		if (stone != null) requirement += " and 9 stones at Maxwell";
		lines.add(PvTooltip.Line.of(requirement, PvDraw.COLOR_MUTED));
		lines.add(PvTooltip.Line.of(active ? "Equipped" : unlocked ? "Unlocked" : "Missing",
			unlocked ? GREEN : PvDraw.COLOR_MUTED));
		lines.add(PvTooltip.Line.of("Unlock cost: " + power.unlockCost(price), price > 0 ? PvDraw.COLOR_GOLD : PvDraw.COLOR_MUTED));
		return lines;
	}

	private static void addStats(List<PvTooltip.Line> lines, Map<String, Double> stats, double multiplier, boolean whole) {
		stats.forEach((id, coefficient) -> {
			SkyBlockStats.StatStyle style = SkyBlockStats.stat(id);
			double value = whole ? Math.round(coefficient * multiplier) : Math.round(coefficient * multiplier * 100) / 100D;
			String amount = value == Math.rint(value) ? FormatUtil.commas((long) value) : FormatUtil.twoDecimals(value);
			lines.add(PvTooltip.Line.of((value > 0 ? "+" : "") + amount + " " + style.symbol() + " " + style.fullName(), style.color()));
		});
	}

	void clearHover() {
		this.hoverTip = null;
	}

	List<PvTooltip.Line> hoverTip() {
		return this.hoverTip;
	}

}
