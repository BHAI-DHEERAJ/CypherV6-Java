package keystrokesmod.mixins.impl.render;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.HudLB;
import net.minecraft.client.gui.GuiIngame;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides vanilla's sidebar while {@link HudLB} is drawing its own.
 *
 * <p>The check is on the module's enabled state rather than on a static flag set at enable time, so
 * turning the module off restores the vanilla scoreboard immediately. Cancelling unconditionally
 * would leave a server with no sidebar at all once the module was disabled.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(GuiIngame.class)
public abstract class MixinGuiIngame {

    @Inject(method = "renderScoreboard", at = @At("HEAD"), cancellable = true)
    public void onRenderScoreboard(@NotNull CallbackInfo ci) {
        final HudLB module = ModuleManager.hudLB;
        if (module != null && module.isEnabled() && module.isScoreboardToggled()) {
            ci.cancel();
        }
    }
}
