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
 * Hides vanilla's sidebar while {@link HudLB} draws its own.
 *
 * <p>Targets only {@code GuiIngame}. On a Forge client the method is inherited by
 * {@code GuiIngameForge} rather than redefined there, so injecting into the declaring class covers
 * both — and mixin refuses to combine the two in one annotation, because the Forge class has no
 * obfuscation mapping and the vanilla one does.</p>
 *
 * <p>{@code require = 0}: if the target ever disappears, the worst result should be a duplicate
 * sidebar, not a client that will not start. The state is read at draw time rather than cached when
 * the module is enabled, so disabling the module restores the vanilla sidebar immediately.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(GuiIngame.class)
public abstract class MixinGuiIngame {

    @Inject(method = "renderScoreboard(Lnet/minecraft/scoreboard/ScoreObjective;Lnet/minecraft/client/gui/ScaledResolution;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    public void onRenderScoreboard(@NotNull CallbackInfo ci) {
        final HudLB module = ModuleManager.hudLB;
        if (module != null && module.isEnabled() && module.isScoreboardToggled()) {
            ci.cancel();
        }
    }
}
