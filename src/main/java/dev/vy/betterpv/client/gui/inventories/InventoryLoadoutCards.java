package dev.vy.betterpv.client.gui.inventories;

import static dev.vy.betterpv.client.gui.inventories.InventoryPage.COL_GAP;
import static dev.vy.betterpv.client.gui.inventories.InventoryPage.GRID_PAD;
import static dev.vy.betterpv.client.gui.inventories.InventoryPage.SLOT;
import static dev.vy.betterpv.client.gui.inventories.InventoryPage.SLOT_GAP;
import static dev.vy.betterpv.client.gui.inventories.InventoryPage.trimComponent;
import static dev.vy.betterpv.client.gui.inventories.InventoryPage.trimToWidth;

import dev.vy.betterpv.client.data.InventorySnapshot;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.SkyBlockStats;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class InventoryLoadoutCards {
	private static final int META_GAP = 6;
	private static final int CARD_GAP = 14;
	private static final int MIN_CARD_WIDTH = 170;
	private static final int ROW_GAP = 8;

	@FunctionalInterface
	interface SlotRenderer {
		void draw(GuiGraphicsExtractor graphics, Font font, int x, int y, InventorySnapshot.Slot slot, int mouseX, int mouseY);
	}

	private final SlotRenderer slots;
	private List<Component> hoverTip;

	InventoryLoadoutCards(SlotRenderer slots) {
		this.slots = slots;
	}

	void clearHover() { this.hoverTip = null; }

	List<Component> hoverTip() { return this.hoverTip; }

	void render(
		GuiGraphicsExtractor g,
		Font font,
		int x,
		int y,
		int w,
		int h,
		List<InventorySnapshot.Loadout> all,
		int page,
		int perPage,
		int mouseX,
		int mouseY
	) {
		if (all.isEmpty()) {
			PvDraw.textCentered(g, font, "Empty", x + w / 2, y + h / 2, PvDraw.COLOR_MUTED);
			return;
		}
		Grid grid = layout(w, h, font.lineHeight);
		int cols = grid.columns();
		boolean compact = grid.compact();
		int start = page * perPage;
		int end = Math.min(all.size(), start + perPage);
		int cardW = (w - CARD_GAP * (cols - 1)) / cols;
		int cardH = compact ? compactCardHeight(font.lineHeight) : fullCardHeight(font.lineHeight);
		for (int i = start; i < end; i++) {
			int col = (i - start) % cols;
			int row = (i - start) / cols;
			int cx = x + col * (cardW + CARD_GAP);
			int cy = y + row * (cardH + ROW_GAP);
			if (row > 0 && col == 0) {
				PvDraw.fill(g, x, cy - ROW_GAP / 2, w, 1, PvDraw.COLOR_DIVIDER);
			}
			if (compact) {
				drawLoadoutCompactCard(g, font, cx, cy, cardW, all.get(i), mouseX, mouseY);
			} else {
				drawLoadoutCard(g, font, cx, cy, cardW, all.get(i), mouseX, mouseY);
			}
		}
	}

	record Grid(int columns, int rows, boolean compact) {
		int cardsPerPage() { return columns * rows; }
	}

	static Grid layout(int w, int h, int lineHeight) {
		int cols = Math.max(2, Math.min(3, (w + CARD_GAP) / (MIN_CARD_WIDTH + CARD_GAP)));
		int rows = Math.max(1, (h + ROW_GAP) / (fullCardHeight(lineHeight) + ROW_GAP));
		if (rows < 2) {
			int compactRows = Math.max(1, (h + ROW_GAP) / (compactCardHeight(lineHeight) + ROW_GAP));
			if (compactRows > rows) return new Grid(cols, compactRows, true);
		}
		return new Grid(cols, rows, false);
	}

	private static int fullCardHeight(int lineHeight) {
		return GRID_PAD + lineHeight + 4 + 4 * SLOT + 3 * SLOT_GAP + GRID_PAD;
	}

	private static int compactCardHeight(int lineHeight) {
		return GRID_PAD + lineHeight + 4 + 2 * SLOT + SLOT_GAP + GRID_PAD;
	}

	private static String loadoutTreesLabel(InventorySnapshot.Loadout loadout) {
		List<String> parts = new ArrayList<>(2);
		if (loadout.hotmPreset() != null) {
			parts.add("HOTM " + loadout.hotmPreset());
		}
		if (loadout.hotfPreset() != null) {
			parts.add("HOTF " + loadout.hotfPreset());
		}
		return String.join("  ", parts);
	}

	private static List<Component> loadoutTreesTooltip(InventorySnapshot.Loadout loadout) {
		List<Component> lines = new ArrayList<>();
		lines.add(PvDraw.styled("Skill Tree Presets", PvDraw.COLOR_TEXT, true));
		if (loadout.hotmPreset() != null) {
			lines.add(treePresetLine("HOTM ", loadout.hotmPreset()));
		}
		if (loadout.hotfPreset() != null) {
			lines.add(treePresetLine("HOTF ", loadout.hotfPreset()));
		}
		lines.add(Component.empty());
		lines.add(PvDraw.styled("HOTM/HOTF tabs show the active preset", PvDraw.COLOR_MUTED, false));
		return lines;
	}

	private static List<Component> loadoutSummaryTooltip(InventorySnapshot.Loadout loadout) {
		List<Component> lines = new ArrayList<>();
		lines.add(SkyBlockStats.loadoutName(loadout.name()));
		lines.add(labelledLine("Power ", SkyBlockStats.powerName(loadout.powerStone())));
		lines.add(labelledLine("Tuning ", SkyBlockStats.tuningStats(loadout.tuning())));
		lines.add(labelledLine("Pet ", PvDraw.styled(loadout.petLabel().isBlank() ? "-" : loadout.petLabel(), loadoutPetColor(loadout), false)));
		if (loadout.hotmPreset() != null) {
			lines.add(treePresetLine("HOTM ", loadout.hotmPreset()));
		}
		if (loadout.hotfPreset() != null) {
			lines.add(treePresetLine("HOTF ", loadout.hotfPreset()));
		}
		if (loadout.hotmPreset() == null && loadout.hotfPreset() == null) {
			lines.add(PvDraw.styled("No HOTM/HOTF preset", PvDraw.COLOR_MUTED, false));
		}
		return lines;
	}

	private static Component labelledLine(String label, Component value) {
		MutableComponent line = Component.empty();
		line.append(PvDraw.styled(label, PvDraw.COLOR_MUTED, false));
		line.append(value);
		return line;
	}

	private static int loadoutPetColor(InventorySnapshot.Loadout loadout) {
		if (loadout.pet() != null && !loadout.pet().isEmpty()) {
			String tier = SkyBlockItemFactory.resolveTier(loadout.pet().id());
			if (!tier.isBlank()) {
				return SkyBlockItemFactory.tierArgb(tier);
			}
		}
		return PvDraw.COLOR_TEXT;
	}

	/** Two slot rows (equipment, armor) with pet and power beside; details move to the header hover. */
	private void drawLoadoutCompactCard(
		GuiGraphicsExtractor g,
		Font font,
		int x,
		int y,
		int w,
		InventorySnapshot.Loadout loadout,
		int mouseX,
		int mouseY
	) {
		int startY = y + GRID_PAD;
		int left = x + GRID_PAD;
		drawHeader(g, font, x, startY, w, loadout, mouseX, mouseY, true);

		int eqY = startY + font.lineHeight + 4;
		int armorY = eqY + SLOT + SLOT_GAP;
		for (int i = 0; i < 4; i++) {
			int sx = left + i * (SLOT + SLOT_GAP);
			this.slots.draw(g, font, sx, eqY, i < loadout.equipment().size() ? loadout.equipment().get(i) : null, mouseX, mouseY);
			this.slots.draw(g, font, sx, armorY, i < loadout.armor().size() ? loadout.armor().get(i) : null, mouseX, mouseY);
		}

		int sideX = left + 4 * SLOT + 3 * SLOT_GAP + META_GAP;
		int sideW = Math.max(0, x + w - GRID_PAD - sideX);
		this.slots.draw(g, font, sideX, eqY, loadout.pet(), mouseX, mouseY);
		if (loadout.pet() == null || loadout.pet().isEmpty()) {
			g.item(new ItemStack(Items.BONE), sideX + 1, eqY + 1);
		}
		if (sideW > 8) {
			PvDraw.text(g, font, trimComponent(font, SkyBlockStats.powerName(loadout.powerStone()), sideW),
				sideX, PvDraw.centeredTextY(font, armorY, SLOT));
		}
	}

	private static Component treePresetLine(String label, int preset) {
		MutableComponent line = Component.empty();
		line.append(PvDraw.styled(label, PvDraw.COLOR_MUTED, false));
		line.append(PvDraw.styled("Preset " + preset, PvDraw.COLOR_TEXT, false));
		return line;
	}

	/** Equipment column left of armor (both top→bottom), metadata under/ beside. */
	private void drawLoadoutCard(
		GuiGraphicsExtractor g,
		Font font,
		int x,
		int y,
		int w,
		InventorySnapshot.Loadout loadout,
		int mouseX,
		int mouseY
	) {
		int gearW = SLOT + COL_GAP + SLOT;
		int startY = y + GRID_PAD;
		drawHeader(g, font, x, startY, w, loadout, mouseX, mouseY, false);
		int gearTop = startY + font.lineHeight + 4;
		int eqX = x + GRID_PAD;
		int armorX = eqX + SLOT + COL_GAP;
		for (int i = 0; i < 4; i++) {
			int sy = gearTop + i * (SLOT + SLOT_GAP);
			this.slots.draw(g, font, eqX, sy, i < loadout.equipment().size() ? loadout.equipment().get(i) : null, mouseX, mouseY);
			this.slots.draw(g, font, armorX, sy, i < loadout.armor().size() ? loadout.armor().get(i) : null, mouseX, mouseY);
		}

		int metaX = eqX + gearW + META_GAP;
		int metaW = Math.max(40, w - (metaX - x) - GRID_PAD);
		int my = gearTop;
		PvDraw.text(g, font, "Power", metaX, my, PvDraw.COLOR_MUTED);
		my += font.lineHeight + 1;
		PvDraw.text(g, font, trimComponent(font, SkyBlockStats.powerName(loadout.powerStone()), metaW), metaX, my);
		my += font.lineHeight + 4;

		PvDraw.text(g, font, "Tuning", metaX, my, PvDraw.COLOR_MUTED);
		my += font.lineHeight + 1;
		Component tune = SkyBlockStats.tuningStats(loadout.tuning());
		if (font.width(tune) <= metaW) {
			PvDraw.text(g, font, tune, metaX, my);
		} else {
			g.enableScissor(metaX, my, metaX + metaW, my + font.lineHeight + 1);
			PvDraw.text(g, font, tune, metaX, my);
			g.disableScissor();
		}
		my += font.lineHeight + 4;

		PvDraw.text(g, font, "Pet", metaX, my, PvDraw.COLOR_MUTED);
		my += font.lineHeight + 2;
		this.slots.draw(g, font, metaX, my, loadout.pet(), mouseX, mouseY);
		if (loadout.pet() == null || loadout.pet().isEmpty()) {
			g.item(new ItemStack(Items.BONE), metaX + 1, my + 1);
		}
		String petText = loadout.petLabel().isBlank() ? "-" : loadout.petLabel();
		PvDraw.text(
			g,
			font,
			trimToWidth(font, petText, Math.max(20, metaW - SLOT - 4)),
			metaX + SLOT + 4,
			PvDraw.centeredTextY(font, my, SLOT),
			loadoutPetColor(loadout)
		);
	}

	private void drawHeader(GuiGraphicsExtractor g, Font font, int x, int y, int w, InventorySnapshot.Loadout loadout,
		int mouseX, int mouseY, boolean compact) {
		String trees = loadoutTreesLabel(loadout);
		int treesW = trees.isEmpty() ? 0 : font.width(trees);
		int nameW = Math.max(20, w - GRID_PAD * 2 - (treesW > 0 ? treesW + 6 : 0));
		Component name = SkyBlockStats.loadoutName(loadout.name());
		if (font.width(name) > nameW) {
			name = SkyBlockStats.loadoutName(trimToWidth(font, loadout.name(), nameW - font.width("..")));
		}
		PvDraw.text(g, font, name, x + GRID_PAD, y);
		int treesX = x + w - GRID_PAD - treesW;
		if (treesW > 0) PvDraw.text(g, font, trees, treesX, y, PvDraw.COLOR_MUTED);
		if (mouseY < y - 1 || mouseY >= y + font.lineHeight) return;
		if (compact && mouseX >= x && mouseX < x + w) {
			this.hoverTip = loadoutSummaryTooltip(loadout);
		} else if (!compact && mouseX >= treesX && mouseX < treesX + treesW) {
			this.hoverTip = loadoutTreesTooltip(loadout);
		}
	}
}
