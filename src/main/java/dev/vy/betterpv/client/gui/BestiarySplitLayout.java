package dev.vy.betterpv.client.gui;

import dev.vy.betterpv.client.data.BestiaryData;
import dev.vy.betterpv.client.gui.bestiary.BestiaryPage;
import dev.vy.betterpv.client.gui.bestiary.BestiarySlots;
import dev.vy.betterpv.client.gui.nav.IconButtonBar;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** Compact sidebar and overall Bestiary progress above the family view. */
final class BestiarySplitLayout {
	private Component bestiaryCategoryTip;
	private int bestiaryCategoryTipX;
	private int bestiaryCategoryTipY;

	Component categoryTip() {
		return this.bestiaryCategoryTip;
	}

	int categoryTipX() {
		return this.bestiaryCategoryTipX;
	}

	int categoryTipY() {
		return this.bestiaryCategoryTipY;
	}

	void render(
		GuiGraphicsExtractor g,
		Font font,
		BestiaryPage bestiaryPage,
		IconButtonBar inventoryBar,
		EditBox inventorySearch,
		int x,
		int y,
		int w,
		int h,
		int mouseX,
		int mouseY,
		float delta
	) {
		int searchH = InventorySplitLayout.SEARCH_H;
		int headerY = y + 3;
		PvDraw.text(g, font, bestiaryPage.overall(), x + 6, headerY, PvDraw.COLOR_TEXT);
		String reward = bestiaryPage.reward();
		PvDraw.text(g, font, reward, x + w - 6 - font.width(reward), headerY, PvDraw.COLOR_GOLD);
		int bodyY = y + font.lineHeight + 8;
		int bodyH = h - (bodyY - y);
		PvDraw.fill(g, x, bodyY - 2, w, 1, PvDraw.COLOR_BORDER);

		BestiaryData.ensureLoaded();
		List<BestiaryData.Category> cats = BestiaryData.categories();
		int cols = 5;
		int slot = 16;
		int pitch = 19;
		int pad = 6;
		int rightW = 104;
		int leftW = w - rightW - 6;
		int rightX = x + leftW + 6;

		bestiaryPage.render(g, font, x, bodyY, leftW, bodyH, mouseX, mouseY);
		PvDraw.fill(g, rightX - 2, bodyY + pad, 1, bodyH - 2 * pad, PvDraw.COLOR_BORDER);

		int startY = bodyY + pad;
		int startX = rightX + (rightW - (cols - 1) * pitch - slot) / 2;
		this.bestiaryCategoryTip = null;
		var slots = BestiarySlots.begin(g);
		for (int i = 0; i < cats.size(); i++) {
			var category = cats.get(i);
			String id = category.id();
			int bx = startX + i % cols * pitch;
			int by = startY + i / cols * pitch;
			boolean selected = id.equals(bestiaryPage.categoryId());
			boolean hovered = mouseX >= bx && mouseX < bx + slot && mouseY >= by && mouseY < by + slot;
			slots.draw(g, bx, by, slot, bestiaryPage.categoryIcon(id),
				selected ? 0xFF29374C : hovered ? 0xFF242432 : 0xFF14141D,
				selected ? PvDraw.COLOR_TEXT : bestiaryPage.categoryColor(id), bestiaryPage.searchHighlightsCategory(id),
				selected ? PvDraw.COLOR_ACCENT : hovered ? PvDraw.COLOR_TEXT : 0);
			inventoryBar.addHit(bx, by, slot, slot, () -> bestiaryPage.setCategory(id));
			if (hovered) {
				this.bestiaryCategoryTip = Component.literal(category.name() + "  \u2022  " + bestiaryPage.categoryCompletion(id));
				this.bestiaryCategoryTipX = bx - 4;
				this.bestiaryCategoryTipY = by + slot / 2;
			}
		}

		g.pose().popMatrix();

		int searchBoxY = bodyY + bodyH - pad - searchH;
		int searchBoxX = rightX + pad;
		int searchBoxW = rightW - pad * 2;
		String last = bestiaryPage.lastKilledMob();
		String lastMob = last.isBlank() ? "Unknown" : last;
		int lastY = searchBoxY - font.lineHeight - 5;
		int categoryBottom = startY + ((cats.size() + cols - 1) / cols) * pitch - (pitch - slot);
		int legendWidth = 47 + 6 + Math.max(font.width("25%+"), font.width("Max"));
		int legendHeight = 2 * font.lineHeight + 1;
		int legendRoom = lastY - font.lineHeight - 6 - legendHeight - categoryBottom;
		drawLegend(g, font, rightX + (rightW - legendWidth) / 2,
			categoryBottom + Math.clamp(legendRoom, 5, 10));
		PvDraw.text(g, font, "Last killed", searchBoxX, lastY - font.lineHeight - 2, PvDraw.COLOR_MUTED);
		String visibleMob = font.width(lastMob) <= searchBoxW ? lastMob
			: font.plainSubstrByWidth(lastMob, searchBoxW - font.width("\u2026")) + "\u2026";
		PvDraw.text(g, font, visibleMob, searchBoxX, lastY, PvDraw.COLOR_TEXT);
		if (!visibleMob.equals(lastMob) && mouseX >= searchBoxX && mouseX < searchBoxX + searchBoxW
			&& mouseY >= lastY && mouseY < searchBoxY) {
			this.bestiaryCategoryTip = Component.literal(lastMob);
			this.bestiaryCategoryTipX = mouseX;
			this.bestiaryCategoryTipY = mouseY;
		}
		PvDraw.fill(g, searchBoxX, searchBoxY, searchBoxW, searchH, 0xFF101018);
		g.outline(
			searchBoxX,
			searchBoxY,
			searchBoxW,
			searchH,
			inventorySearch != null && inventorySearch.isFocused() ? PvDraw.COLOR_ACCENT : PvDraw.COLOR_BORDER
		);
		InventorySplitLayout.layoutInventorySearch(font, inventorySearch, searchBoxX, searchBoxY, searchBoxW);
		if (inventorySearch != null) {
			inventorySearch.extractWidgetRenderState(g, mouseX, mouseY, delta);
			if (inventorySearch.getValue().isEmpty()) {
				String hint = Component.translatable("betterpv.bestiary.search_hint").getString();
				PvDraw.text(
					g,
					font,
					hint,
					inventorySearch.getX(),
					inventorySearch.getY(),
					PvDraw.COLOR_MUTED
				);
			}
		}
	}

	private static void drawLegend(GuiGraphicsExtractor g, Font font, int x, int y) {
		legendEntry(g, font, x, y, "<25%", 0);
		legendEntry(g, font, x + 47, y, "25%+", 25);
		legendEntry(g, font, x, y + font.lineHeight + 1, "75%+", 75);
		legendEntry(g, font, x + 47, y + font.lineHeight + 1, "Max", 100);
	}

	private static void legendEntry(GuiGraphicsExtractor g, Font font, int x, int y, String label, int tier) {
		PvDraw.fill(g, x, y + 2, 4, 4, BestiaryPage.completionColor(tier, 100));
		PvDraw.text(g, font, label, x + 6, y, PvDraw.COLOR_MUTED);
	}
}
