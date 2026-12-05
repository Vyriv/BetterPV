package dev.vy.betterpv.client;

import dev.vy.betterpv.client.gui.PvTooltip;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Command block "open BetterPV" button in the filler slot above the player's skull in Hypixel's
 * "{@code <name>'s Profile}" menu. Hypixel fills unused slots with glass panes, so those count as
 * empty for overlay purposes.
 */
public final class HypixelProfileSpyButton {
	private static final Pattern TITLE_PROFILE = Pattern.compile("^([A-Za-z0-9_]{3,16})(?:'s|(?<=[sS])') Profile$");
	private static final int SLOT = 16;
	private static final int SLOT_STEP = 18;
	private static final int TOOLTIP_COLOR = 0xFFFFFF55;
	// Built on first draw: item components are not bound yet when the client entrypoint loads this class.
	private static ItemStack icon;
	private static Field leftPosField;
	private static Field topPosField;

	private HypixelProfileSpyButton() {
	}

	public static void register() {
		ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
			// Hypixel fills the menu after the screen opens, so only the title is known here.
			if (!(screen instanceof AbstractContainerScreen<?>) || playerName(screen) == null) {
				return;
			}
			ScreenMouseEvents.allowMouseClick(screen).register((scr, click) -> {
				Target target = resolveTarget(scr);
				if (target == null || click == null || !target.contains(click.x(), click.y())) {
					return true;
				}
				ProfileViewerOpener.open(target.player);
				return false;
			});
			// Icon with slots (under deferred tooltips). Own tip after extract so it stays on top.
			ScreenEvents.afterForeground(screen).register((scr, graphics, mouseX, mouseY, delta) -> {
				Target target = resolveTarget(scr);
				if (target != null) {
					drawIcon(graphics, target);
				}
			});
			ScreenEvents.afterExtract(screen).register((scr, graphics, mouseX, mouseY, delta) -> {
				Target target = resolveTarget(scr);
				if (target != null && target.contains(mouseX, mouseY)) {
					drawHoverTip(graphics, scr.getFont(), target, mouseX, mouseY, scr.width, scr.height);
				}
			});
		});
	}

	private static Target resolveTarget(Screen screen) {
		if (!(screen instanceof AbstractContainerScreen<?> container)) {
			return null;
		}
		String player = playerName(screen);
		if (player == null) {
			return null;
		}
		AbstractContainerMenu menu = container.getMenu();
		List<Slot> slots = menu == null ? null : menu.slots;
		if (slots == null || slots.isEmpty()) {
			return null;
		}
		Slot head = playerHead(slots, player);
		Slot above = head == null ? null : menuSlotAt(slots, head.x, head.y - SLOT_STEP);
		// Only draw on a free/filler slot. Never cover a real Hypixel button.
		if (above == null || !isFiller(above.getItem())) {
			return null;
		}
		Integer left = intField(container, true);
		Integer top = intField(container, false);
		if (left == null || top == null) {
			return null;
		}
		return new Target(player, left + above.x, top + above.y);
	}

	// The skull's name must carry the title's username, so a stray head in another menu never qualifies.
	private static Slot playerHead(List<Slot> slots, String player) {
		Pattern name = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(player) + "(?![A-Za-z0-9_])", Pattern.CASE_INSENSITIVE);
		for (Slot slot : slots) {
			if (!isMenuSlot(slot)) {
				continue;
			}
			ItemStack stack = slot.getItem();
			if (stack.is(Items.PLAYER_HEAD) && name.matcher(stack.getHoverName().getString()).find()) {
				return slot;
			}
		}
		return null;
	}

	private static Slot menuSlotAt(List<Slot> slots, int x, int y) {
		for (Slot slot : slots) {
			if (isMenuSlot(slot) && slot.x == x && slot.y == y) {
				return slot;
			}
		}
		return null;
	}

	private static boolean isMenuSlot(Slot slot) {
		return slot != null && slot.isActive() && !(slot.container instanceof Inventory);
	}

	/** True empty, or Hypixel's glass-pane placeholders. */
	private static boolean isFiller(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return true;
		}
		String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
		return "glass_pane".equals(path) || path.endsWith("_stained_glass_pane");
	}

	private static String playerName(Screen screen) {
		Component title = screen.getTitle();
		if (title == null) {
			return null;
		}
		return playerNameFromTitle(title.getString());
	}

	// Hypixel may omit the possessive s when the username already ends in s.
	static String playerNameFromTitle(String title) {
		if (title == null) {
			return null;
		}
		Matcher m = TITLE_PROFILE.matcher(title.trim());
		if (!m.matches()) {
			return null;
		}
		String name = m.group(1);
		if ("npc".equalsIgnoreCase(name) || name.toLowerCase(Locale.ROOT).startsWith("cit-")) {
			return null;
		}
		return name;
	}

	private static Integer intField(AbstractContainerScreen<?> screen, boolean left) {
		Field field = left ? leftPosField : topPosField;
		if (field == null) {
			field = findField(left ? new String[] {"leftPos", "field_2776"} : new String[] {"topPos", "field_2800"});
			if (field == null) {
				return null;
			}
			if (left) {
				leftPosField = field;
			} else {
				topPosField = field;
			}
		}
		try {
			return field.getInt(screen);
		} catch (ReflectiveOperationException | IllegalArgumentException e) {
			return null;
		}
	}

	private static Field findField(String... names) {
		for (String name : names) {
			try {
				Field field = AbstractContainerScreen.class.getDeclaredField(name);
				field.setAccessible(true);
				return field;
			} catch (ReflectiveOperationException | RuntimeException ignored) {
			}
		}
		return null;
	}

	private static void drawIcon(GuiGraphicsExtractor g, Target target) {
		if (icon == null) {
			icon = new ItemStack(Items.COMMAND_BLOCK);
		}
		g.item(icon, target.x, target.y);
	}

	private static void drawHoverTip(
		GuiGraphicsExtractor g, Font font, Target target, int mouseX, int mouseY, int screenW, int screenH
	) {
		// afterExtract is after deferred vanilla tooltips; keep our tip above the icon / other tips.
		g.nextStratum();
		PvTooltip.drawStyled(
			g, font, List.of(PvTooltip.Line.of("Click to open " + target.player + "'s PV!", TOOLTIP_COLOR)),
			mouseX, mouseY, screenW, screenH
		);
	}

	private record Target(String player, int x, int y) {
		boolean contains(double mx, double my) {
			return mx >= this.x && mx < this.x + SLOT && my >= this.y && my < this.y + SLOT;
		}
	}
}
