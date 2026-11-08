package keystrokesmod.mixins.impl.gui;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.HudChat;
import net.minecraft.client.gui.GuiNewChat;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops vanilla painting its own chat log while {@link HudChat} is drawing one.
 *
 * <p>HudChat only ever painted a panel over the vanilla strip, so the old text stayed underneath it:
 * a taller custom box hid it by luck, a shorter one let the vanilla lines show through, and any
 * message the custom panel clipped was still visible behind the glass. Suppressing the vanilla draw
 * is the difference between replacing the chat and stacking a second one on top of it.</p>
 *
 * <p>{@code drawChat} is the single entry point {@code GuiIngame} uses for the log, so cancelling it
 * leaves the input box and the open chat screen working normally — only the scrolling log in the
 * corner goes away.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(GuiNewChat.class)
public abstract class MixinGuiNewChat {

    @Inject(method = "drawChat", at = @At("HEAD"), cancellable = true, require = 0)
    public void onDrawChat(int updateCounter, @NotNull CallbackInfo ci) {
        final HudChat module = ModuleManager.hudChat;
        if (module != null && module.isEnabled() && module.isRendering()) {
            ci.cancel();
        }
    }
}
