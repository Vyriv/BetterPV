package dev.vy.betterpv.client.gui;

/** Row indices for a scissored list, including rows that touch a clip edge. */
public final class VisibleRows {
	private VisibleRows() {}

	public static int first(int scroll, int pitch, int extent) {
		return Math.max(0, Math.ceilDiv(scroll - extent, pitch));
	}

	public static int end(int scroll, int viewport, int pitch, int rows) {
		return (int) Math.min(rows, ((long) scroll + viewport) / pitch + 1);
	}
}
