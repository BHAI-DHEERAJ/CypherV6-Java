package keystrokesmod.mixins.impl.gui;

import net.minecraft.client.gui.ChatLine;
import net.minecraft.client.gui.GuiNewChat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * Exposes the vanilla chat backing list.
 *
 * <p>1.8.9 has no getter for it, and the list is what the HUD transcript has to read: scraping the
 * rendered screen would lose lines the moment the vanilla log scrolls past its own limit.</p>
 */
@Mixin(GuiNewChat.class)
public interface GuiNewChatAccessor {

    @Accessor("chatLines")
    List<ChatLine> getAllChatLines();
}
