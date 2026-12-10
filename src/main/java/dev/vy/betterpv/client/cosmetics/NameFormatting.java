package dev.vy.betterpv.client.cosmetics;

import net.minecraft.network.chat.Style;

public record NameFormatting(boolean bold, boolean italic, boolean underline, boolean strikethrough) {
	static final NameFormatting NONE = new NameFormatting(false, false, false, false);

	boolean any() {
		return bold || hasAdditionalFormatting();
	}

	public boolean hasAdditionalFormatting() {
		return italic || underline || strikethrough;
	}

	Style applyTo(Style style) {
		if (bold && !style.isBold()) style = style.withBold(true);
		if (italic && !style.isItalic()) style = style.withItalic(true);
		if (underline && !style.isUnderlined()) style = style.withUnderlined(true);
		if (strikethrough && !style.isStrikethrough()) style = style.withStrikethrough(true);
		return style;
	}

	void appendLegacyCodes(StringBuilder output) {
		if (bold) output.append("§l");
		if (italic) output.append("§o");
		if (underline) output.append("§n");
		if (strikethrough) output.append("§m");
	}
}
