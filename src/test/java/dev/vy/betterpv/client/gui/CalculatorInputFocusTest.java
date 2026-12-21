package dev.vy.betterpv.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vy.betterpv.client.data.DungeonSnapshot;
import dev.vy.betterpv.client.data.ProfileSnapshot;
import dev.vy.betterpv.client.gui.dungeons.DungeonPage;
import dev.vy.betterpv.client.slayer.SlayerCalcOverlay;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.junit.Test;
import static org.junit.Assert.*;

public class CalculatorInputFocusTest {
    private static final class Container extends AbstractContainerEventHandler {
        public List<? extends GuiEventListener> children() { return List.of(); }
    }

    @Test public void nativeFocusPathCapturesTextAndStartsOnlyOnce() {
        var field = new AtomicBoolean(true);
        var transitions = new ArrayList<Boolean>();
        var focus = new CalculatorInputFocus(field::get, () -> field.set(false), transitions::add);
        var screen = new Container();
        screen.setFocused(focus);
        for (int i = 0; i < 30; i++) screen.setFocused(focus);
        assertTrue(focus.capturesInput());
        assertSame(focus, screen.getCurrentFocusPath().leafComponent());
        assertEquals(List.of(true), transitions);
        screen.setFocused(null);
        assertFalse(field.get());
        assertFalse(focus.capturesInput());
        assertNull(screen.getCurrentFocusPath());
        assertEquals(List.of(true, false), transitions);
    }

    @Test public void transferringFocusStopsThePreviousOwnerBeforeStartingAnother() {
        var transitions = new ArrayList<String>();
        var first = new CalculatorInputFocus(() -> true, () -> {}, value -> transitions.add("calculator:" + value));
        var second = new CalculatorInputFocus(() -> true, () -> {}, value -> transitions.add("search:" + value));
        var screen = new Container();
        screen.setFocused(first);
        screen.setFocused(second);
        assertFalse(first.capturesInput());
        assertTrue(second.capturesInput());
        assertEquals(List.of("calculator:true", "calculator:false", "search:true"), transitions);
    }

    @Test public void cataClickTypingAndRefreshRetainTheSameNativeFocus() throws Exception {
        var page = pageWithRows();
        var transitions = new ArrayList<Boolean>();
        var focus = new CalculatorInputFocus(page::hasTextInputFocus, page::blurField, transitions::add);
        var screen = new Container();
        assertTrue(page.mouseClicked(11, 21));
        screen.setFocused(focus);
        assertTrue(page.charTyped('5'));
        page.apply(DungeonSnapshot.empty());
        assertTrue(page.hasTextInputFocus());
        assertTrue(page.charTyped('0'));
        assertEquals("50", field(page, "cataLevelText"));
        assertEquals(List.of(true), transitions);
        assertTrue(page.keyPressed(InputConstants.KEY_BACKSPACE));
        assertEquals("5", field(page, "cataLevelText"));
        assertTrue(page.keyPressed(InputConstants.KEY_ESCAPE));
        assertFalse(page.hasTextInputFocus());
        screen.setFocused(null);
        assertEquals(List.of(true, false), transitions);
    }

    @Test public void classFieldAndClickAwayRespectFocusAndReplaceOnType() throws Exception {
        var page = pageWithRows();
        assertTrue(page.mouseClicked(11, 61));
        for (char c : "berserk 45".toCharArray()) assertTrue(page.charTyped(c));
        assertEquals("berserk 45", field(page, "classLevelText"));
        page.mouseClicked(11, 61);
        assertTrue(page.charTyped('a'));
        assertEquals("a", field(page, "classLevelText"));
        page.mouseClicked(200, 200);
        assertFalse(page.hasTextInputFocus());
        assertFalse(page.charTyped('1'));
        assertEquals("a", field(page, "classLevelText"));
    }

    @Test public void scaledGuiClicksReachTheCustomFieldWithoutPixelDoubleScaling() throws Exception {
        for (int guiScale : new int[]{1, 2, 3, 4}) {
            for (int percent : new int[]{75, 100, 150}) {
                var page = pageWithRows();
                var viewport = ProfileViewerScale.viewport(1920 / guiScale, 1080 / guiScale,
                    1920, 1080, guiScale, percent, null);
                assertTrue(page.mouseClicked(viewport.toVirtualX(viewport.toScreenX(11)),
                    viewport.toVirtualY(viewport.toScreenY(21))));
                assertTrue(page.hasTextInputFocus());
            }
        }
    }

    @Test public void slayerFieldReportsNativeTextOwnershipAndClearsOnClose() throws Exception {
        var overlay = new SlayerCalcOverlay();
        overlay.open(new ProfileSnapshot.SlayerEntry("zombie", "Revenant Horror", 5, 0, false, 0, "", List.of(), List.of()), null, 0);
        assertTrue(overlay.hasTextInputFocus());
        assertTrue(overlay.charTyped('7'));
        assertEquals("7", field(overlay, "levelText"));
        overlay.blurField();
        assertFalse(overlay.hasTextInputFocus());
        assertFalse(overlay.charTyped('1'));
        overlay.close();
        assertFalse(overlay.hasTextInputFocus());
    }

    @Test public void profileResetReleasesCalculatorInput() throws Exception {
        var page = pageWithRows();
        page.mouseClicked(11, 21);
        page.charTyped('5');
        page.resetCalculator();
        assertFalse(page.hasTextInputFocus());
        assertEquals("", field(page, "cataLevelText"));
    }

    private static DungeonPage pageWithRows() throws Exception {
        var page = new DungeonPage();
        for (String name : new String[]{"cataRow", "classRow"}) {
            Object row = field(page, name);
            set(row, "fieldX", 10); set(row, "fieldY", name.equals("cataRow") ? 20 : 60);
            set(row, "fieldW", 100); set(row, "fieldH", 14);
        }
        return page;
    }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, int value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.setInt(owner, value);
    }
}
