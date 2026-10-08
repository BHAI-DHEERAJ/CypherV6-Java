package keystrokesmod.mixins.impl.gui;

import keystrokesmod.utility.render.MainMenu;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.fml.client.GuiModList;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;


@SuppressWarnings("UnresolvedMixinReference")
@Mixin(value = GuiMainMenu.class, priority = 1983)
public abstract class MixinGuiMainMenu extends GuiScreen {
    @Unique
    private final MainMenu cypher_XD$mainMenu = new MainMenu((GuiMainMenu) (Object) this);

    @Inject(method = "drawScreen", at = @At("HEAD"), cancellable = true)
    public void onDrawScreen(int p_drawScreen_1_, int p_drawScreen_2_, float p_drawScreen_3_, @NotNull CallbackInfo ci) {
        cypher_XD$mainMenu.render();
        super.drawScreen(p_drawScreen_1_, p_drawScreen_2_, p_drawScreen_3_);
        ci.cancel();
    }

    @Inject(method = "initGui", at = @At("HEAD"), cancellable = true)
    public void onInitGui(@NotNull CallbackInfo ci) {
        cypher_XD$mainMenu.init();
        ci.cancel();
    }

    @Inject(method = "actionPerformed", at = @At("HEAD"), cancellable = true)
    public void onActionPerformed(GuiButton button, @NotNull CallbackInfo ci) {
        if (button.id == 6) {
            mc.displayGuiScreen(new GuiModList((GuiMainMenu) (Object) this));
            ci.cancel();
        }
    }
}
