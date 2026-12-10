package dev.vy.betterpv.client.gui.dungeons;

import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.gui.PvDraw;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Compact results popup for dungeon XP calculators. */
public final class DungeonCalcOverlay {
	public record FloorLine(String label, long runsNeeded, long xpPerRun, boolean master) {
	}

	public record ClassBlock(String classId, String name, int currentLevel, long selectedRuns) {
	}

	public record View(
		String titleKey,
		Object titleArg,
		float xpNeeded,
		String modsLabel,
		List<FloorLine> floors,
		List<ClassBlock> classBlocks,
		long totalRuns,
		String floorLabel,
		boolean timedOut,
		String accentClassId
	) {
		public static View single(
			String titleKey,
			Object titleArg,
			float xpNeeded,
			String modsLabel,
			List<FloorLine> floors,
			String accentClassId
		) {
			return new View(titleKey, titleArg, xpNeeded, modsLabel, floors, List.of(), 0L, "", false, accentClassId);
		}

		public static View average(
			String titleKey,
			Object titleArg,
			String modsLabel,
			List<ClassBlock> blocks,
			long totalRuns,
			String floorLabel,
			boolean timedOut
		) {
			return new View(titleKey, titleArg, 0F, modsLabel, List.of(), blocks, totalRuns, floorLabel, timedOut, null);
		}

		public static View error(String titleKey, String message) {
			return new View(titleKey, "", -1F, message, List.of(), List.of(), 0L, "", false, null);
		}

		public boolean isAverage() {
			return !this.floorLabel.isEmpty();
		}
	}

	private static final int PAD = 10;
	private static final int VIEW_MARGIN = 4;
	private static final int CLOSE_SIZE = 12;
	private static final int ARROW_W = 14;
	private static final int GAP = 14;
	private static final int SECTION_GAP = 4;
	private static final int DIVIDER_SPACE = 2 * SECTION_GAP + 1;

	private enum ButtonIcon { LEFT, RIGHT, CLOSE }
	private static final int COLOR_RUNS = PvDraw.COLOR_ACCENT;
	private static final int COLOR_WARN = 0xFFFFB86C;
	private static final int COLOR_FLOOR_NORMAL = 0xFF7CB87C;
	private static final int COLOR_FLOOR_MASTER = 0xFFB85A5A;
	private static final int COLOR_EVENT = 0xFF55FFFF;

	enum EventPreset {
		NONE(0, "None"), FIVE(5, "+5% XP"), TEN(10, "+10% XP"), FIFTEEN(15, "+15% XP"),
		TWENTY(20, "+20% XP"), THIRTY(30, "+30% XP"), FIFTY(50, "+50% XP"), DOUBLE(100, "2x XP");

		final int percent;
		final String label;

		EventPreset(int percent, String label) {
			this.percent = percent;
			this.label = label;
		}
	}

	private static final EventPreset[] EVENT_PRESETS = EventPreset.values();

	record Row(Component name, Component middle, Component last) {}

	record Columns(int name, int middle, int last) {
		int width() {
			return name + middle + last + 2 * GAP;
		}

		int middleRight(int width) {
			return name + middle + GAP + (width - width()) / 2;
		}
	}

	record Layout(int width, int lineHeight, int headerHeight, int eventLabelWidth, int presetWidth,
		List<FormattedCharSequence> summary, List<FormattedCharSequence> message,
		List<Row> rows, Columns columns) {

		int eventWidth() {
			return eventLabelWidth + presetWidth + 2 * ARROW_W;
		}
	}

	private View view;
	private IntFunction<View> calculate;
	private EventPreset eventPreset = EventPreset.NONE;
	private Component title;
	private Layout layout;
	private Font layoutFont;
	private int layoutWidth;
	private int eventX;
	private int eventY;
	private int eventArrowWidth;
	private int eventWidth;
	private int eventHeight;
	private int panelX;
	private int panelY;
	private int panelW;
	private int panelH;
	private int closeX;
	private int closeY;
	private int scroll;
	private int maxScroll;

	public boolean isOpen() {
		return this.view != null;
	}

	public void open(View view) {
		close();
		if (view != null) update(view);
	}

	public void open(IntFunction<View> calculate) {
		close();
		this.calculate = calculate;
		refresh();
	}

	void refresh() {
		if (this.calculate != null) update(this.calculate.apply(this.eventPreset.percent));
	}

	private void update(View view) {
		this.view = view;
		this.title = Component.translatable(view.titleKey(), view.titleArg()).withStyle(
			style -> style.withBold(true).withColor(titleColor(view) & 0xFFFFFF));
		this.layout = null;
	}

	void cycleEvent(int direction) {
		if (this.calculate == null) return;
		int index = Math.floorMod(this.eventPreset.ordinal() + direction, EVENT_PRESETS.length);
		this.eventPreset = EVENT_PRESETS[index];
		refresh();
	}

	public void close() {
		this.view = null;
		this.calculate = null;
		this.eventPreset = EventPreset.NONE;
		this.layout = null;
		this.eventWidth = 0;
		this.maxScroll = 0;
		this.scroll = 0;
	}

	public boolean mouseScrolled(double delta) {
		if (!isOpen()) return false;
		this.scroll = Math.clamp(this.scroll - (int) Math.round(delta * 12), 0, this.maxScroll);
		return true;
	}

	// At larger BetterPV scales only the central part of the virtual viewport is visible.
	static int visibleExtent(int extent, float scale) {
		return Math.min(extent, (int) (extent / Math.max(1, scale)));
	}

	public void render(GuiGraphicsExtractor g, Font font, int screenW, int screenH, float scale, int mouseX, int mouseY) {
		this.eventWidth = 0;
		if (!isOpen()) return;
		int visibleW = visibleExtent(screenW, scale);
		int visibleH = visibleExtent(screenH, scale);
		if (visibleW <= 2 * (VIEW_MARGIN + PAD) + CLOSE_SIZE || visibleH <= 2 * (VIEW_MARGIN + PAD) + CLOSE_SIZE) return;
		int maxContentW = visibleW - 2 * (VIEW_MARGIN + PAD);
		if (this.layout == null || this.layoutFont != font || this.layoutWidth != maxContentW) {
			this.layout = measure(font, maxContentW);
			this.layoutFont = font;
			this.layoutWidth = maxContentW;
		}
		Layout measured = this.layout;
		int lineH = measured.lineHeight();
		boolean hasEvent = this.calculate != null;
		int summaryGap = hasEvent && !measured.summary().isEmpty() ? SECTION_GAP : 0;
		int contentH = (measured.summary().size() + measured.message().size() + measured.rows().size()) * lineH;
		if (hasEvent) contentH += summaryGap + lineH + DIVIDER_SPACE;
		int frameH = 2 * PAD + measured.headerHeight();
		this.panelW = measured.width() + 2 * PAD;
		this.panelH = Math.min(frameH + contentH, visibleH - 2 * VIEW_MARGIN);
		this.panelX = (screenW - this.panelW) / 2;
		this.panelY = (screenH - this.panelH) / 2;
		int left = this.panelX + PAD;
		int top = this.panelY + PAD;
		int right = left + measured.width();
		int bodyTop = top + measured.headerHeight();
		int bodyBottom = this.panelY + this.panelH - PAD;

		PvDraw.fill(g, (screenW - visibleW) / 2, (screenH - visibleH) / 2, visibleW, visibleH, 0x88000000);
		PvDraw.fill(g, this.panelX, this.panelY, this.panelW, this.panelH, 0xFF101018);
		g.outline(this.panelX, this.panelY, this.panelW, this.panelH, PvDraw.COLOR_BORDER);
		this.closeX = right - CLOSE_SIZE;
		this.closeY = top;
		g.enableScissor(left, top, this.closeX - PAD, top + measured.headerHeight());
		PvDraw.text(g, font, this.title, left, top + (CLOSE_SIZE - font.lineHeight) / 2);
		g.disableScissor();
		drawButton(g, ButtonIcon.CLOSE, this.closeX, this.closeY, CLOSE_SIZE, CLOSE_SIZE, mouseX, mouseY);

		if (bodyBottom <= bodyTop) return;
		this.maxScroll = Math.max(0, contentH - (bodyBottom - bodyTop));
		this.scroll = Math.min(this.scroll, this.maxScroll);
		g.enableScissor(left, bodyTop, right, bodyBottom);
		int y = drawLines(g, font, measured.summary(), left, bodyTop - this.scroll, lineH);
		if (hasEvent) {
			y += summaryGap;
			drawEvent(g, font, measured, left, y, bodyTop, bodyBottom, mouseX, mouseY);
			y += lineH;
			PvDraw.fill(g, left, y + SECTION_GAP, measured.width(), 1, PvDraw.COLOR_DIVIDER);
			y += DIVIDER_SPACE;
		}
		y = drawLines(g, font, measured.message(), left, y, lineH);
		drawRows(g, font, measured, left, y);
		g.disableScissor();
	}

	Layout measure(Font font, int limit) {
		int header = Math.max(CLOSE_SIZE, font.lineHeight) + 8;
		int line = Math.max(CLOSE_SIZE, font.lineHeight + 2) + 3;
		int presetW = 0;
		int eventLabelW = 0;
		if (this.calculate != null) {
			for (EventPreset preset : EVENT_PRESETS) presetW = Math.max(presetW, font.width(preset.label));
			presetW += 10;
			eventLabelW = font.width("Event bonus") + 6;
		}

		Component summary = Component.empty();
		Component message = Component.empty();
		List<Row> rows = new ArrayList<>();
		if (this.view.xpNeeded() < 0F) {
			message = PvDraw.styled(this.view.modsLabel(), COLOR_WARN, false);
		} else if (this.view.isAverage()) {
			if ("-".equals(this.view.floorLabel())) {
				message = PvDraw.styled("No floors available", COLOR_WARN, false);
			} else {
				summary = summary("Total runs", FormatUtil.commas(this.view.totalRuns()), COLOR_RUNS);
				rows.add(headers("Class", "Level", "Runs"));
				for (ClassBlock block : this.view.classBlocks()) {
					rows.add(new Row(PvDraw.styled(block.name(), classColor(block.classId()), true),
						PvDraw.styled(Integer.toString(block.currentLevel()), PvDraw.COLOR_TEXT, false),
						PvDraw.styled(FormatUtil.commas(block.selectedRuns()), COLOR_RUNS, true)));
				}
				if (this.view.timedOut()) message = PvDraw.styled("Hit the run cap", COLOR_WARN, false);
			}
		} else {
			summary = summary("XP needed", FormatUtil.commas(Math.round(this.view.xpNeeded())), PvDraw.COLOR_GOLD);
			if (this.view.floors().isEmpty()) {
				boolean reached = this.view.xpNeeded() <= 0F;
				message = PvDraw.styled(reached ? "Already at target" : "No floors available",
					reached ? 0xFF6DFF8A : COLOR_WARN, false);
			} else {
				message = PvDraw.styled("S+ estimates", PvDraw.COLOR_MUTED, false);
				rows.add(headers("Floor", "Runs", "XP/run"));
				for (FloorLine floor : this.view.floors()) {
					rows.add(new Row(PvDraw.styled(floor.label(), floor.master() ? COLOR_FLOOR_MASTER : COLOR_FLOOR_NORMAL, true),
						PvDraw.styled(FormatUtil.commas(floor.runsNeeded()), COLOR_RUNS, true),
						PvDraw.styled(FormatUtil.shortXp(floor.xpPerRun()), PvDraw.COLOR_TEXT, false)));
				}
			}
		}

		Columns columns = measureColumns(font, rows);
		int width = Math.max(font.width(this.title) + CLOSE_SIZE + PAD,
			Math.max(font.width(summary), font.width(message)));
		if (!rows.isEmpty()) width = Math.max(width, columns.width());
		if (this.calculate != null) width = Math.max(width, eventLabelW + presetW + 2 * ARROW_W);
		width = Math.min(width, limit);
		return new Layout(width, line, header, eventLabelW, presetW, wrap(font, summary, width), wrap(font, message, width),
			List.copyOf(rows), columns);
	}

	private static Component summary(String label, String number, int color) {
		return PvDraw.styled(label + ": ", PvDraw.COLOR_MUTED, false).copy()
			.append(PvDraw.styled(number, color, true));
	}

	private static Row headers(String name, String middle, String last) {
		return new Row(PvDraw.styled(name, PvDraw.COLOR_MUTED, false),
			PvDraw.styled(middle, PvDraw.COLOR_MUTED, false), PvDraw.styled(last, PvDraw.COLOR_MUTED, false));
	}

	private static Columns measureColumns(Font font, List<Row> rows) {
		int name = 0;
		int middle = 0;
		int last = 0;
		for (Row row : rows) {
			name = Math.max(name, font.width(row.name()));
			middle = Math.max(middle, font.width(row.middle()));
			last = Math.max(last, font.width(row.last()));
		}
		return new Columns(name, middle, last);
	}

	private static List<FormattedCharSequence> wrap(Font font, Component text, int width) {
		return text.getString().isEmpty() ? List.of() : font.split(text, width);
	}

	private static int drawLines(GuiGraphicsExtractor g, Font font, List<FormattedCharSequence> lines,
		int x, int y, int lineHeight) {
		for (FormattedCharSequence line : lines) {
			g.text(font, line, x, y + (lineHeight - font.lineHeight) / 2, PvDraw.COLOR_WHITE, true);
			y += lineHeight;
		}
		return y;
	}

	private static void drawRows(GuiGraphicsExtractor g, Font font, Layout layout, int x, int y) {
		if (layout.rows().isEmpty()) return;
		int width = Math.max(layout.columns().width(), layout.width());
		float scale = layout.width() / (float) width;
		int middleRight = layout.columns().middleRight(width);
		y += (layout.lineHeight() - font.lineHeight) / 2;
		for (Row row : layout.rows()) {
			g.pose().pushMatrix();
			g.pose().translate(x, y);
			g.pose().scale(scale, scale);
			PvDraw.text(g, font, row.name(), 0, 0);
			PvDraw.text(g, font, row.middle(), middleRight - font.width(row.middle()), 0);
			PvDraw.text(g, font, row.last(), width - font.width(row.last()), 0);
			g.pose().popMatrix();
			y += layout.lineHeight();
		}
	}

	private void drawEvent(GuiGraphicsExtractor g, Font font, Layout layout, int x, int y,
		int top, int bottom, int mouseX, int mouseY) {
		float scale = Math.min(1F, layout.width() / (float) layout.eventWidth());
		int controlLeft = layout.eventLabelWidth();
		int selectorW = layout.presetWidth() + 2 * ARROW_W;
		int buttonY = y + (layout.lineHeight() - Math.round(CLOSE_SIZE * scale)) / 2;
		int visibleY = Math.max(buttonY, top);
		int visibleHeight = Math.min(buttonY + Math.round(CLOSE_SIZE * scale), bottom) - visibleY;
		if (visibleHeight <= 0) return;
		this.eventX = x + Math.round(controlLeft * scale);
		this.eventY = visibleY;
		this.eventArrowWidth = Math.round(ARROW_W * scale);
		this.eventWidth = Math.round((controlLeft + selectorW) * scale) - (this.eventX - x);
		this.eventHeight = visibleHeight;
		g.pose().pushMatrix();
		g.pose().translate(x, buttonY);
		g.pose().scale(scale, scale);
		int textY = (CLOSE_SIZE - font.lineHeight) / 2;
		double localMouseX = (mouseX - x) / scale;
		double localMouseY = mouseY >= top && mouseY < bottom ? (mouseY - buttonY) / scale : -1;
		PvDraw.text(g, font, "Event bonus", 0, textY, PvDraw.COLOR_MUTED);
		drawButton(g, ButtonIcon.LEFT, controlLeft, 0, ARROW_W, CLOSE_SIZE, localMouseX, localMouseY);
		drawButton(g, ButtonIcon.RIGHT, controlLeft + selectorW - ARROW_W, 0, ARROW_W, CLOSE_SIZE, localMouseX, localMouseY);
		PvDraw.textCentered(g, font, this.eventPreset.label, controlLeft + selectorW / 2, textY,
			this.eventPreset == EventPreset.NONE ? PvDraw.COLOR_MUTED : COLOR_EVENT);
		g.pose().popMatrix();
	}

	private static void drawButton(GuiGraphicsExtractor g, ButtonIcon icon, int x, int y, int w, int h,
		double mouseX, double mouseY) {
		boolean hover = hit(mouseX, mouseY, x, y, w, h);
		PvDraw.fill(g, x, y, w, h, hover ? PvDraw.COLOR_BORDER : 0xFF222230);
		g.outline(x, y, w, h, PvDraw.COLOR_BORDER);
		int color = hover ? PvDraw.COLOR_TEXT : PvDraw.COLOR_MUTED;
		int iconY = y + (h - 6) / 2;
		if (icon == ButtonIcon.CLOSE) {
			int iconX = x + (w - 6) / 2;
			for (int row = 0; row < 6; row++) {
				PvDraw.fill(g, iconX + row, iconY + row, 1, 1, color);
				PvDraw.fill(g, iconX + 5 - row, iconY + row, 1, 1, color);
			}
		} else {
			int iconX = x + (w - 4) / 2;
			int tip = icon == ButtonIcon.LEFT ? iconX : iconX + 2;
			int shoulder = icon == ButtonIcon.LEFT ? iconX + 2 : iconX + 1;
			int edge = icon == ButtonIcon.LEFT ? iconX + 3 : iconX;
			PvDraw.fill(g, tip, iconY + 2, 2, 2, color);
			PvDraw.fill(g, shoulder, iconY + 1, 1, 1, color);
			PvDraw.fill(g, shoulder, iconY + 4, 1, 1, color);
			PvDraw.fill(g, edge, iconY, 1, 1, color);
			PvDraw.fill(g, edge, iconY + 5, 1, 1, color);
		}
	}

	private static boolean hit(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	public boolean mouseClicked(double mx, double my) {
		if (!isOpen()) return false;
		if (this.eventWidth > 0 && hit(mx, my, this.eventX, this.eventY, this.eventWidth, this.eventHeight)) {
			if (mx < this.eventX + this.eventArrowWidth) cycleEvent(-1);
			else if (mx >= this.eventX + this.eventWidth - this.eventArrowWidth) cycleEvent(1);
		} else if (hit(mx, my, this.closeX, this.closeY, CLOSE_SIZE, CLOSE_SIZE)
			|| !hit(mx, my, this.panelX, this.panelY, this.panelW, this.panelH)) {
			close();
		}
		return true;
	}

	private static int titleColor(View view) {
		if (view.accentClassId() != null && !view.accentClassId().isBlank()) return classColor(view.accentClassId());
		return view.xpNeeded() < 0F ? PvDraw.COLOR_TEXT : PvDraw.COLOR_GOLD;
	}

	private static int classColor(String classId) {
		if (classId == null || classId.isBlank()) return PvDraw.COLOR_TEXT;
		return switch (classId.toLowerCase(java.util.Locale.ROOT)) {
			case "mage" -> 0xFF6EB5FF;
			case "berserk" -> 0xFFFF6B6B;
			case "archer" -> 0xFF7CFF9A;
			case "healer" -> 0xFFFF8EC8;
			case "tank" -> 0xFFC0C0D0;
			default -> PvDraw.COLOR_TEXT;
		};
	}
}
