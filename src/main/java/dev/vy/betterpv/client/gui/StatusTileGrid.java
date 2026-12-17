package dev.vy.betterpv.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;

/** Layout shared by the Garden mutations and accessory powers. */
public record StatusTileGrid(int columns, int tileWidth, int offsetX, int height, int tileHeight,
	int iconSize, int gap, int iconInset) {
	public static final int ICON_SIZE = 16;
	public static final int TILE_HEIGHT = 42;
	public static final int ROW_STEP = TILE_HEIGHT + 4;
	private static final int MIN_TILE_WIDTH = 24;
	private static final int GAP = 4;
	private static final int BORDER = 0xFF3A3A48;

	public static StatusTileGrid fit(int width, int count, int minColumns) {
		int columns = Math.max(minColumns, Math.min(13, (width + GAP) / (MIN_TILE_WIDTH + GAP)));
		int tileWidth = Math.max(MIN_TILE_WIDTH, (width - (columns - 1) * GAP) / columns);
		int gridWidth = columns * tileWidth + (columns - 1) * GAP;
		int rows = (count + columns - 1) / columns;
		return new StatusTileGrid(columns, tileWidth, Math.max(0, (width - gridWidth) / 2),
			Math.max(0, rows * ROW_STEP - GAP), TILE_HEIGHT, ICON_SIZE, GAP, 2);
	}

	public static StatusTileGrid fitCompact(int width, int height, int count, int columns) {
		int rows = (count + columns - 1) / columns;
		int gap = width >= 260 ? 4 : 2;
		int tileWidth = (width - (columns - 1) * gap) / columns;
		int maxTileHeight = (height - (rows - 1) * gap) / rows;
		int inset = maxTileHeight >= 28 && tileWidth >= 16 ? 2 : 1;
		int iconSize = Math.max(1, Math.min(ICON_SIZE, Math.min(tileWidth - 2 * inset, (maxTileHeight - 3 * inset) / 2)));
		int tileHeight = 2 * iconSize + 3 * inset;
		int gridWidth = columns * tileWidth + (columns - 1) * gap;
		return new StatusTileGrid(columns, tileWidth, (width - gridWidth) / 2,
			rows * tileHeight + (rows - 1) * gap, tileHeight, iconSize, gap, inset);
	}

	public int tileX(int x, int index) {
		return x + offsetX + index % columns * (tileWidth + gap);
	}

	public int tileY(int y, int index) {
		return y + index / columns * (tileHeight + gap);
	}

	public int iconX(int x) {
		return x + (tileWidth - iconSize) / 2;
	}

	public int iconY(int y) {
		return y + iconInset;
	}

	public void drawStatus(GuiGraphicsExtractor g, int x, int y, ItemStack status) {
		g.outline(x, y, tileWidth, tileHeight, BORDER);
		drawItem(g, status, iconX(x), iconY(y) + iconSize + iconInset);
	}

	public void drawItem(GuiGraphicsExtractor g, ItemStack item, int x, int y) {
		if (iconSize == ICON_SIZE) {
			g.item(item, x, y);
			return;
		}
		float scale = iconSize / (float) ICON_SIZE;
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(scale, scale);
		g.item(item, 0, 0);
		g.pose().popMatrix();
	}
}
