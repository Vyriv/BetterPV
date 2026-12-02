package dev.vy.betterpv.client.gui.foraging;

import dev.vy.betterpv.client.data.ForagingHotfData;
import dev.vy.betterpv.client.data.ForagingSnapshot;
import dev.vy.betterpv.client.gui.foraging.page.AttributeShardsPage;
import dev.vy.betterpv.client.gui.foraging.page.ForagingOverviewPage;
import dev.vy.betterpv.client.gui.foraging.page.HotfPage;
import dev.vy.betterpv.client.gui.foraging.page.HuntingPage;
import dev.vy.betterpv.client.gui.nav.PvSubTab;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;

/** Foraging: Overview / HOTF / Hunting / Attribute Shards. */
public final class ForagingPage {
	private ForagingSnapshot snapshot = ForagingSnapshot.empty();
	private PvSubTab lastSub;

	private final ForagingOverviewPage overview = new ForagingOverviewPage();
	private final HotfPage hotf = new HotfPage();
	private final HuntingPage hunting = new HuntingPage();
	private final AttributeShardsPage attributeShards = new AttributeShardsPage();

	public void apply(ForagingSnapshot snapshot) {
		this.snapshot = snapshot == null ? ForagingSnapshot.empty() : snapshot;
		this.overview.reset();
		this.hotf.reset();
		this.hunting.reset();
		this.attributeShards.reset();
		ForagingHotfData.ensureLoaded();
	}

	public ForagingSnapshot snapshot() {
		return this.snapshot;
	}

	public boolean mouseClicked(double mx, double my) {
		return this.lastSub == PvSubTab.FORAGING_ATTRIBUTE_SHARDS && this.attributeShards.mouseClicked(mx, my);
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY, PvSubTab sub) {
		PvSubTab mode = sub == null ? PvSubTab.FORAGING_OVERVIEW : sub;
		return switch (mode) {
			case FORAGING_ATTRIBUTE_SHARDS -> this.attributeShards.mouseScrolled(mouseX, mouseY, scrollY);
			case FORAGING_HUNTING -> this.hunting.mouseScrolled(mouseX, mouseY, scrollY);
			default -> false;
		};
	}

	public void hideAttributeSearch(EditBox search) {
		this.attributeShards.hideSearch(search);
	}

	public void render(
		GuiGraphicsExtractor g, Font font, PvSubTab sub,
		int x, int y, int w, int h, int mouseX, int mouseY, int screenW, int screenH,
		EditBox attributeSearch
	) {
		PvSubTab mode = sub == null ? PvSubTab.FORAGING_OVERVIEW : sub;
		if (mode != this.lastSub) {
			PvSubTab previous = this.lastSub;
			this.lastSub = mode;
			this.attributeShards.resetScroll();
			this.hunting.resetScroll();
			if (mode != PvSubTab.FORAGING_ATTRIBUTE_SHARDS) {
				this.attributeShards.hideSearch(attributeSearch);
				if (previous == PvSubTab.FORAGING_ATTRIBUTE_SHARDS && attributeSearch != null) {
					attributeSearch.setValue("");
					this.attributeShards.setSearchQuery("");
				}
			} else if (attributeSearch != null) {
				attributeSearch.setValue("");
				this.attributeShards.setSearchQuery("");
			}
		}

		switch (mode) {
			case FORAGING_HOTF -> this.hotf.render(g, font, this.snapshot, x, y, w, h, mouseX, mouseY);
			case FORAGING_HUNTING -> this.hunting.render(g, font, this.snapshot, x, y, w, h, mouseX, mouseY);
			case FORAGING_ATTRIBUTE_SHARDS ->
				this.attributeShards.render(g, font, this.snapshot, x, y, w, h, mouseX, mouseY, attributeSearch);
			default -> this.overview.render(g, font, this.snapshot, x, y, w, h, mouseX, mouseY);
		}
	}

	public void renderTooltip(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY, int screenW, int screenH) {
		PvSubTab mode = this.lastSub == null ? PvSubTab.FORAGING_OVERVIEW : this.lastSub;
		switch (mode) {
			case FORAGING_HOTF -> this.hotf.drawHover(g, font, mouseX, mouseY, screenW, screenH);
			case FORAGING_HUNTING -> this.hunting.drawHover(g, font, mouseX, mouseY, screenW, screenH);
			case FORAGING_ATTRIBUTE_SHARDS ->
				this.attributeShards.drawHover(g, font, mouseX, mouseY, screenW, screenH);
			default -> this.overview.drawHover(g, font, mouseX, mouseY, screenW, screenH);
		}
	}
}
