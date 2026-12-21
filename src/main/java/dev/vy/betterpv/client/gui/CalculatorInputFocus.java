package dev.vy.betterpv.client.gui;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.events.GuiEventListener;

/** Gives the custom calculator fields a native focus path and text-input owner. */
final class CalculatorInputFocus implements GuiEventListener {
    private final BooleanSupplier fieldFocused;
    private final Runnable blurFields;
    private final Consumer<Boolean> platformFocus;
    private boolean focused;

    CalculatorInputFocus(BooleanSupplier fieldFocused, Runnable blurFields, Consumer<Boolean> platformFocus) {
        this.fieldFocused = fieldFocused;
        this.blurFields = blurFields;
        this.platformFocus = platformFocus;
    }

    @Override
    public boolean isFocused() { return focused; }

    @Override
    public void setFocused(boolean focused) {
        if (this.focused == focused) return;
        this.focused = focused;
        if (!focused) blurFields.run();
        platformFocus.accept(focused);
    }

    // GuiEventListener adds this contract in 26.3. An extra method is harmless on 26.2.
    public boolean capturesInput() { return focused && fieldFocused.getAsBoolean(); }
}
