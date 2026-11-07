package keystrokesmod.mixins.impl.render;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.HudLB;
import net.minecraft.client.gui.GuiIngame;
import net.minecraftforge.client.GuiIngameForge;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides vanilla's sidebar while {@link HudLB} is drawing its own.
 *
 * <p>Both classes are targeted because which one paints the sidebar depends on the environment.
 * {@code GuiIngame.renderScoreboard} is private in 1.8.9, so a Forge client cannot be reaching it
 * through inheritance — {@code GuiIngameForge} carries its own copy, and that is the one that
 * actually runs in a Forge client. The vanilla class is included for the un-obfuscated case and
 * costs nothing when skipped.</p>
 *
 * <p>The injections are {@code require = 0} on purpose: a mixin that fails to find its target makes
 * the game refuse to start, and the worst outcome here should be a duplicate sidebar, not a crash.
 * The state is read at draw time rather than cached at enable, so disabling the module brings the
 * vanilla sidebar straight back instead of leaving a gap.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(value = {GuiIngame.class, GuiIngameForge.class})
public abstract class MixinGuiIngame {

    // The full descriptor, because the name alone is ambiguous with two target classes: the
    // annotation processor refuses to pick one and the build fails outright. Both classes declare
    // this same signature, so one descriptor covers both.
    @Inject(method = "renderScoreboard(Lnet/minecraft/scoreboard/ScoreObjective;Lnet/minecraft/client/gui/ScaledResolution;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    public void onRenderScoreboard(@NotNull CallbackInfo ci) {
        final HudLB module = ModuleManager.hudLB;
        if (module != null && module.isEnabled() && module.isScoreboardToggled()) {
            ci.cancel();
        }
    }
}
