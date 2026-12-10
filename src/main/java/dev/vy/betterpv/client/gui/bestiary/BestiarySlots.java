package dev.vy.betterpv.client.gui.bestiary;

import dev.vy.betterpv.client.gui.PvDraw;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;

/** Draws the Bestiary's item slots on the framebuffer pixel grid. */
public record BestiarySlots(float screenToPixelX, float screenToPixelY, float scaleX, float scaleY,
	float offsetX, float offsetY) {
	public static BestiarySlots begin(GuiGraphicsExtractor g) {
		var window = Minecraft.getInstance().getWindow();
		var pose = g.pose();
		var slots = new BestiarySlots(window.getWidth() / (float) window.getGuiScaledWidth(),
			window.getHeight() / (float) window.getGuiScaledHeight(), pose.m00(), pose.m11(), pose.m20(), pose.m21());
		pose.pushMatrix();
		pose.identity().scale(1 / slots.screenToPixelX(), 1 / slots.screenToPixelY());
		return slots;
	}

	int x(int x) { return Math.round((offsetX + x * scaleX) * screenToPixelX); }
	int y(int y) { return Math.round((offsetY + y * scaleY) * screenToPixelY); }

	int hit(BestiaryPage.Grid grid, double screenX, double screenY, int count) {
		double pixelX = screenX * screenToPixelX;
		double pixelY = screenY * screenToPixelY;
		// Find the candidate cell using the same rounding as the framebuffer slot edges.
		int column = (int) Math.floor(((Math.floor(pixelX) + 0.5) / screenToPixelX - offsetX
			- grid.x() * scaleX) / (grid.pitch() * scaleX));
		int row = (int) Math.floor(((Math.floor(pixelY) + 0.5) / screenToPixelY - offsetY
			- grid.y() * scaleY) / (grid.pitch() * scaleY));
		if (column < 0 || column >= grid.columns() || row < 0) return -1;
		int index = row * grid.columns() + column;
		if (index >= count) return -1;
		int left = grid.cellX(index);
		int top = grid.cellY(index);
		int x = x(left);
		int y = y(top);
		return pixelX >= x && pixelX < Math.max(x + 1, x(left + grid.slot()))
			&& pixelY >= y && pixelY < Math.max(y + 1, y(top + grid.slot())) ? index : -1;
	}

	int itemEdge(int slot) {
		int pixels = Math.max(1, Math.round(slot * Math.min(scaleX * screenToPixelX, scaleY * screenToPixelY)));
		return pixels < 16 ? pixels : pixels / 16 * 16;
	}

	public void draw(GuiGraphicsExtractor g, int left, int top, int size, ItemStack icon,
		int background, int border, boolean searchHit, int underline) {
		int x = x(left);
		int y = y(top);
		int width = Math.max(1, x(left + size) - x);
		int height = Math.max(1, y(top + size) - y);
		PvDraw.fill(g, x, y, width, height, background);
		if (!icon.isEmpty()) {
			int edge = itemEdge(size);
			var pose = g.pose();
			pose.pushMatrix();
			pose.translate(x + (width - edge) / 2, y + (height - edge) / 2);
			pose.scale(edge / 16.0F, edge / 16.0F);
			g.item(icon, 0, 0);
			pose.popMatrix();
		}
		g.outline(x, y, width, height, border);
		if (width > 2 && height > 2) {
			if (searchHit) PvDraw.fill(g, x + 1, y + 1, width - 2, 1, 0xFF71D893);
			if (underline != 0) PvDraw.fill(g, x + 1, y + height - 2, width - 2, 1, underline);
		}
	}
}
