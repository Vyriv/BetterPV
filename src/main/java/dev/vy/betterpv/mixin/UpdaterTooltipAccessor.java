package dev.vy.betterpv.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GuiGraphicsExtractor.class)
public interface UpdaterTooltipAccessor {
    @Accessor("deferredTooltip")
    void betterpv$setUpdaterTooltip(Runnable tooltip);

    @Accessor("hoveredTextStyle")
    void betterpv$setUpdaterHover(Style style);
}
