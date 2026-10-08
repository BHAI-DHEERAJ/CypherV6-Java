package keystrokesmod.mixins.impl.client;

import keystrokesmod.Client;
import keystrokesmod.event.client.ClickEvent;
import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.event.client.RightClickEvent;
import keystrokesmod.module.impl.render.FreeLook;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static keystrokesmod.Client.mc;

@SuppressWarnings("UnresolvedMixinReference")
@Mixin(value = Minecraft.class, priority = 1001)
public abstract class MixinMinecraft {

    @Inject(method = "runTick", at = @At("HEAD"))
    private void runTickPre(CallbackInfo ci) {
        Client.EVENT_BUS.post(new PreTickEvent());
    }

    @SuppressWarnings("DiscouragedShift")
    @Inject(method = "runTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/PlayerControllerMP;onStoppedUsingItem(Lnet/minecraft/entity/player/EntityPlayer;)V",
            shift = At.Shift.BY, by = 2
    ))
    private void onRunTick$usingWhileDigging(CallbackInfo ci) {
    }

    @Inject(method = "clickMouse", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/EntityPlayerSP;swingItem()V"), cancellable = true)
    private void beforeSwingByClick(CallbackInfo ci) {
        ClickEvent event = new ClickEvent();
        Client.EVENT_BUS.post(event);
        if (event.isCancelled())
            ci.cancel();
    }

    /**
     * @author xia__mc
     * @reason to fix freelook do impossible action
     */
    @Inject(method = "rightClickMouse", at = @At("HEAD"), cancellable = true)
    private void onRightClickMouse(CallbackInfo ci) {
        RightClickEvent event = new RightClickEvent();
        Client.EVENT_BUS.post(event);
        if (event.isCancelled())
            ci.cancel();
    }

    @Inject(method = "createDisplay", at = @At(value = "RETURN"))
    private void onSetTitle(@NotNull CallbackInfo ci) {
        Display.setTitle(String.format("%s%s", Client.NAME, Client.VERSION));
    }

    /**
     * Feeds raw mouse motion into the freelook camera. This build inlines the
     * LWJGL mouse event loop into Minecraft.runTick, so hook the loop itself.
     * Events are not cancelled here; FreeLook pins the body rotation instead,
     * which keeps attacking and block interaction working.
     */
    @Inject(method = "runTick", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/input/Mouse;next()Z", shift = At.Shift.BEFORE), remap = false)
    private void onMouseEvent(CallbackInfo ci) {
        if (Mouse.getEventButton() >= 0) {
            return;
        }

        FreeLook.onMouse(Mouse.getEventDX(), Mouse.getEventDY());
    }
}
