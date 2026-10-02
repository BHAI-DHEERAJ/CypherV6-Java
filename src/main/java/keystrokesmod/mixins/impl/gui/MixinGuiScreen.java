package keystrokesmod.mixins.impl.gui;

import keystrokesmod.utility.render.BackgroundUtils;
import net.minecraft.client.gui.GuiScreen;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@SuppressWarnings("UnresolvedMixinReference")
@Mixin(GuiScreen.class)
public abstract class MixinGuiScreen {

    @Inject(method = "drawBackground", at = @At("HEAD"), cancellable = true)
    public void onDrawBackground(int p_drawWorldBackground_1_, @NotNull CallbackInfo ci) {
        BackgroundUtils.renderBackground((GuiScreen) (Object) this);
        ci.cancel();
    }
}
