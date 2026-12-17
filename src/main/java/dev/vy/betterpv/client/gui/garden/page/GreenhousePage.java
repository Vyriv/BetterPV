package dev.vy.betterpv.client.gui.garden.page;

import dev.vy.betterpv.client.data.GardenData;
import dev.vy.betterpv.client.data.GardenSnapshot;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.gui.StatusTileGrid;
import dev.vy.betterpv.client.gui.garden.GardenUi;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static dev.vy.betterpv.client.gui.garden.GardenUi.*;

/** Garden greenhouse subpage. */
public final class GreenhousePage {
	private int scroll;
	private List<GardenSnapshot.GreenhouseRow> countedRows;
	private int analyzed;
	private int discovered;
	private ItemStack lime;
	private ItemStack yellow;
	private ItemStack grey;
	private int maxScroll;
	private int scrollTop;
	private int scrollH;

	public void render(GardenSnapshot snap, GardenUi ui, GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, int mx, int my) {
		int leftW = Math.max(150, w * 32 / 100);
		int rightW = w - leftW - GAP;
		PvDraw.innerPanel(g, x, y, leftW, h);
		PvDraw.innerPanel(g, x + leftW + GAP, y, rightW, h);

		GardenSnapshot.GreenhouseMeta meta = snap.greenhouseMeta();
		List<GardenSnapshot.GreenhouseRow> rows = snap.greenhouse();
		if (this.countedRows != rows) {
			this.countedRows = rows;
			this.analyzed = 0;
			this.discovered = 0;
			for (var row : rows) {
				if (row.analyzed()) this.analyzed++;
				if (row.discovered()) this.discovered++;
			}
		}

		int lx = x + PAD;
		int ly = y + PAD;
		int lw = leftW - PAD * 2;
		PvDraw.text(g, font, "Greenhouse", lx, ly, PvDraw.COLOR_MUTED);
		ly += font.lineHeight + 3;
		ly = GardenUi.statLine(g, font, "Analyzed", String.valueOf(analyzed), lx, ly, lw, COMPLETED_C) + 1;
		ly = GardenUi.statLine(g, font, "Discovered", String.valueOf(discovered), lx, ly, lw, GOLD) + 1;
		ly = GardenUi.statLine(g, font, "Not Analyzed", String.valueOf(discovered - analyzed), lx, ly, lw, GOLD) + 1;
		ly = GardenUi.statLine(g, font, "Tracked", String.valueOf(rows.size()), lx, ly, lw, PvDraw.COLOR_TEXT) + 4;

		boolean island = snap.islandLoaded();
		PvDraw.text(g, font, "Desk upgrades", lx, ly, PvDraw.COLOR_MUTED);
		ly += font.lineHeight + 2;
		ly = GardenUi.statLine(g, font, "Slots unlocked",
			island ? String.valueOf(meta.slotsUnlocked()) : "...", lx, ly, lw, PvDraw.COLOR_TEXT) + 1;
		ly = GardenUi.statLine(g, font, "Yield",
			island ? String.valueOf(meta.yieldLevel()) : "...", lx, ly, lw, BAR_COMPOST) + 1;
		ly = GardenUi.statLine(g, font, "Plot limit",
			island ? String.valueOf(meta.plotLimitLevel()) : "...", lx, ly, lw, PvDraw.COLOR_ACCENT) + 1;
		ly = GardenUi.statLine(g, font, "Growth speed",
			island ? String.valueOf(meta.growthSpeedLevel()) : "...", lx, ly, lw, BAR_FARM) + 3;
		if (island && meta.lastGrowthStageMs() > 0L) {
			long raw = meta.lastGrowthStageMs();
			long ms = raw > 1_000_000_000_000L ? raw : raw * 1000L;
			long agoSec = Math.max(0L, (System.currentTimeMillis() - ms) / 1000L);
			GardenUi.statLine(g, font, "Last growth", agoSec < 60 ? agoSec + "s ago"
				: agoSec < 3600 ? (agoSec / 60) + "m ago"
				: (agoSec / 3600) + "h ago", lx, ly, lw, PvDraw.COLOR_MUTED);
		}

		int rx = x + leftW + GAP + PAD;
		int ry = y + PAD;
		int rw = rightW - PAD * 2;
		PvDraw.text(g, font, "Mutations", rx, ry, PvDraw.COLOR_MUTED);
		ry += font.lineHeight + 8;

		StatusTileGrid grid = StatusTileGrid.fit(rw, rows.size(), 8);
		int cellW = grid.tileWidth();
		int cellH = StatusTileGrid.TILE_HEIGHT;
		int gridTop = ry;
		int gridH = y + h - PAD - gridTop;
		this.scrollTop = gridTop;
		this.scrollH = gridH;
		this.maxScroll = Math.max(0, grid.height() - gridH);
		this.scroll = Math.min(this.scroll, this.maxScroll);

		if (this.lime == null) {
			this.lime = new ItemStack(Items.DYE.lime());
			this.yellow = new ItemStack(Items.DYE.yellow());
			this.grey = new ItemStack(Items.DYE.gray());
		}

		if (rows.isEmpty()) {
			PvDraw.textCentered(g, font, "No greenhouse crops", x + leftW + GAP + rightW / 2, y + h / 2, PvDraw.COLOR_MUTED);
			return;
		}

		g.enableScissor(rx, gridTop, rx + rw, gridTop + gridH);
		int baseY = gridTop - this.scroll;
		for (int i = 0; i < rows.size(); i++) {
			int bx = grid.tileX(rx, i);
			int by = grid.tileY(baseY, i);
			if (by + cellH < gridTop || by > gridTop + gridH) {
				continue;
			}
			GardenSnapshot.GreenhouseRow gh = rows.get(i);
			grid.drawStatus(g, bx, by, gh.analyzed() ? lime : gh.discovered() ? yellow : grey);
			GardenUi.drawIcon(g, gh.iconId(), grid.iconX(bx), grid.iconY(by), grid.iconSize(),
				GardenData.greenhousePackModel(gh.id()));
			String status = gh.analyzed() ? "Analyzed" : gh.discovered() ? "Discovered, not analyzed" : "Undiscovered";
			int statusColor = gh.analyzed() ? COMPLETED_C : gh.discovered() ? GOLD : PvDraw.COLOR_MUTED;
			ui.zones.add(new GardenUi.HoverZone(bx, by, cellW, cellH, List.of(
				PvTooltip.Line.of(gh.name(), PvDraw.COLOR_TEXT),
				PvTooltip.Line.of(status, statusColor)
			)));
		}
		g.disableScissor();
	}


	public void resetScroll() {
		this.scroll = 0;
	}

	public void clearScrollExtents() {
		this.maxScroll = 0;
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
		if (this.maxScroll <= 0) {
			return false;
		}
		if (mouseY < this.scrollTop || mouseY >= this.scrollTop + this.scrollH) {
			return false;
		}
		int next = Math.max(0, Math.min(this.maxScroll, this.scroll + (scrollY > 0 ? -14 : 14)));
		if (next == this.scroll) {
			return false;
		}
		this.scroll = next;
		return true;
	}

}
