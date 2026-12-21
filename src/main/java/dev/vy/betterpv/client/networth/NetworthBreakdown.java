package dev.vy.betterpv.client.networth;

import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.gui.PvDraw;
import dev.vy.betterpv.client.gui.PvTooltip;
import dev.vy.betterpv.client.price.ItemPricer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class NetworthBreakdown {
	/** SkyBlock gem shop: gems per booster cookie. */
	private static final double GEMS_PER_COOKIE = 325.0;
	/** Hypixel store pack: gems for $4.99. */
	private static final double GEMS_PER_PACK = 675.0;
	private static final double USD_PER_PACK = 4.99;

	public record ItemLine(String id, String label, long count, double value) {
	}

	public record Line(String name, double value, List<ItemLine> items) {
		public Line(String name, double value) {
			this(name, value, List.of());
		}

		public Line {
			items = items == null ? List.of() : List.copyOf(items);
		}
	}

	private final double total;
	private final List<Line> categories;
	private final String note;
	private final long calculatedAt;

	public NetworthBreakdown(double total, List<Line> categories, String note) {
		this.total = total;
		this.categories = List.copyOf(categories);
		this.note = note == null ? "" : note;
		this.calculatedAt = System.currentTimeMillis();
	}

	public static NetworthBreakdown empty(String note) {
		return new NetworthBreakdown(0, List.of(), note);
	}

	public double total() {
		return this.total;
	}

	public List<Line> categories() {
		return this.categories;
	}

	public String note() {
		return this.note;
	}

	public boolean stale() { return total > 0 && System.currentTimeMillis() - calculatedAt > 420_000L; }
	public boolean approximate() { return stale() || note.contains("networth is partial"); }

	public List<String> tooltipLines() {
		return tooltipStyledLines().stream()
			.map(line -> line.spans().stream().map(PvTooltip.Span::text).reduce("", String::concat))
			.toList();
	}

	public List<PvTooltip.Line> tooltipStyledLines() {
		return tooltipStyledLines(null);
	}

	public List<PvTooltip.Line> tooltipStyledLines(NetworthMode mode) {
		List<PvTooltip.Line> lines = new ArrayList<>();
		lines.add(new PvTooltip.Line(List.of(
			PvTooltip.Span.of("Networth: ", PvDraw.COLOR_WHITE),
			PvTooltip.Span.bold(FormatUtil.commas(Math.round(this.total)), PvDraw.COLOR_GOLD)
		)));
		if (mode != null) {
			lines.add(PvTooltip.Line.of(modeLine(mode), PvDraw.COLOR_MUTED));
		}
		lines.add(PvTooltip.Line.of("", PvDraw.COLOR_MUTED));
		for (Line line : this.categories) {
			if (line.value() <= 0) {
				continue;
			}
			String prefix = title(line.name()) + ": ";
			String value = FormatUtil.commas(Math.round(line.value()));
			lines.add(new PvTooltip.Line(List.of(
				PvTooltip.Span.of(prefix, PvDraw.COLOR_WHITE),
				PvTooltip.Span.of(value, PvDraw.COLOR_GOLD),
				PvTooltip.Span.of(" (" + share(line.value()) + ")", PvDraw.COLOR_MUTED)
			)));
		}
		String displayNote = this.note.replaceAll("\\d+ item stacks and \\d+ pets have unresolved base prices; \\d+ item stacks have missing optional components; networth is partial\\.", "")
			.replaceAll("\\d+ item stacks use estimated prices\\.", "").trim();
		if (!displayNote.isBlank()) {
			lines.add(PvTooltip.Line.of(displayNote, PvDraw.COLOR_MUTED));
		}
		if (stale()) lines.add(PvTooltip.Line.of("Market valuation is stale. Refresh the profile for current prices.", PvDraw.COLOR_MUTED));
		lines.add(PvTooltip.Line.of("", PvDraw.COLOR_MUTED));
		lines.add(profileValueLine());
		lines.add(PvTooltip.Line.of("(Price estimated with cookies)", PvDraw.COLOR_MUTED));
		lines.add(PvTooltip.Line.of("I do not condone IRL Trading", PvDraw.COLOR_MUTED));
		if (mode != null) {
			lines.add(PvTooltip.Line.of("", PvDraw.COLOR_MUTED));
			boolean cosmetic = mode.includeCosmetics();
			boolean unsoulbound = mode.soulboundFilter() == NetworthMode.SoulboundFilter.ONLY_UNSOULBOUND;
			lines.add(PvTooltip.Line.of(
				"Left click: " + (cosmetic ? "non-cosmetic" : "cosmetic"),
				PvDraw.COLOR_MUTED
			));
			lines.add(PvTooltip.Line.of(
				"Right click: " + (unsoulbound ? "all items" : "unsoulbound only"),
				PvDraw.COLOR_MUTED
			));
		}
		return lines;
	}

	/**
	 * NEU-style IRL estimate: networth → booster cookies (bazaar) → gems (325/cookie) → USD
	 * via the 675-gem / $4.99 pack.
	 */
	private PvTooltip.Line profileValueLine() {
		Double usd = profileValueUsd(this.total);
		if (usd == null) {
			return new PvTooltip.Line(List.of(
				PvTooltip.Span.of("Profile Value: ", PvDraw.COLOR_MUTED),
				PvTooltip.Span.of("-", 0xFFFF5555)
			));
		}
		return new PvTooltip.Line(List.of(
			PvTooltip.Span.of("Profile Value: ", PvDraw.COLOR_WHITE),
			PvTooltip.Span.bold("$" + FormatUtil.commas(Math.round(usd)), 0xFF55FF55)
		));
	}

	private String share(double value) {
		return this.total <= 0 ? "0%" : FormatUtil.percent(value / this.total);
	}

	static String modeLine(NetworthMode mode) {
		String cosmetics = mode.includeCosmetics() ? "cosmetics included" : "cosmetics excluded";
		String soulbound = mode.soulboundFilter() == NetworthMode.SoulboundFilter.ONLY_UNSOULBOUND
			? "soulbound excluded"
			: "soulbound included";
		return "Mode: " + mode.display() + " (" + cosmetics + ", " + soulbound + ")";
	}

	public static Double profileValueUsd(double networthCoins) {
		if (networthCoins <= 0) {
			return 0.0;
		}
		double cookiePrice = ItemPricer.price("BOOSTER_COOKIE");
		if (cookiePrice <= 0) {
			return null;
		}
		double cookies = networthCoins / cookiePrice;
		return (cookies * GEMS_PER_COOKIE / GEMS_PER_PACK) * USD_PER_PACK;
	}

	private static String title(String id) {
		if ("storage".equalsIgnoreCase(id)) {
			return "Backpacks";
		}
		if ("sacks_bag".equalsIgnoreCase(id)) {
			return "Sacks Bag";
		}
		String[] parts = id.split("_");
		StringBuilder out = new StringBuilder();
		for (String part : parts) {
			if (part.isBlank()) {
				continue;
			}
			if (!out.isEmpty()) {
				out.append(' ');
			}
			out.append(Character.toUpperCase(part.charAt(0)));
			if (part.length() > 1) {
				out.append(part.substring(1).toLowerCase(Locale.ROOT));
			}
		}
		return out.toString();
	}
}
