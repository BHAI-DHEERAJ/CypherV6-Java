package keystrokesmod.mixins.impl.gui;

import net.minecraft.client.gui.inventory.GuiContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the container's top-left corner.
 *
 * <p>{@code guiLeft} and {@code guiTop} are protected in 1.8.9, so code outside the class cannot
 * read them even though they are the only reliable way to place anything relative to a container —
 * every container computes them from its own size, and the numbers differ between a chest, a
 * furnace and a modded screen.</p>
 */
@Mixin(GuiContainer.class)
public interface GuiContainerAccessor {

    @Accessor("guiLeft")
    int getGuiLeft();

    @Accessor("guiTop")
    int getGuiTop();
}
