package keystrokesmod.module.impl.render;

import keystrokesmod.event.player.JumpEvent;
import keystrokesmod.event.player.PrePlayerInputEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.legit.Freelook;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.eventbus.annotations.EventListener;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;

import javax.annotation.Nullable;

public class FreeLook extends Module {
    public static @Nullable ViewData viewData = null;

    private static float camYaw = 0.0F;
    private static float camPitch = 0.0F;

    private static float bodyYaw = 0.0F;
    private static float bodyPitch = 0.0F;
    private static float bodyPrevYaw = 0.0F;
    private static float bodyPrevPitch = 0.0F;
    private static float bodyHeadYaw = 0.0F;

    private final ButtonSetting onlyIfPressed = new ButtonSetting("Only if pressed", true);

    public FreeLook() {
        super("FreeLook", category.render,
            "Look around without turning your body. Clicks and packets keep the real body rotation.");

        this.registerSetting(onlyIfPressed);
    }

    public static boolean isActive() {
        return ModuleManager.freeLook != null
            && ModuleManager.freeLook.isEnabled()
            && viewData != null;
    }

    public static float getCamYaw() {
        return camYaw;
    }

    public static float getCamPitch() {
        return camPitch;
    }

    public static void call() {
        if (isActive()) {
            mc.objectMouseOver = RotationUtils.rayCast(
                mc.playerController.getBlockReachDistance(),
                camYaw,
                camPitch
            );
        }
    }

    /**
     * Feeds raw mouse motion into the freelook camera. Called from the Minecraft
     * mouse pump, which cancels those motion events so the body never turns.
     *
     * <p>Forwards to {@link Freelook} when that module is the active one, so both
     * freelook modules share the single mouse hook installed by the client.</p>
     */
    public static void onMouse(int dx, int dy) {
        if (Freelook.isActive()) {
            Freelook.onMouse(dx, dy);
            return;
        }

        if (!isActive() || (dx == 0 && dy == 0)) {
            return;
        }

        float factor = 0.15F * mc.gameSettings.mouseSensitivity + 0.2F;

        camYaw += (float) dx * factor;
        camPitch -= (float) dy * factor;

        if (camPitch > 90.0F) {
            camPitch = 90.0F;
        } else if (camPitch < -90.0F) {
            camPitch = -90.0F;
        }

        if (camYaw > 180.0F) {
            camYaw -= 360.0F;
        } else if (camYaw < -180.0F) {
            camYaw += 360.0F;
        }
    }

    /**
     * Swaps the render view entity onto the freelook camera angles for the
     * duration of one camera setup, then puts the body rotation back.
     *
     * <p>Forwards to {@link Freelook} when that module is the active one - the
     * {@code orientCamera} injection calls this, so there is only one hook.</p>
     */
    public static void beginCamera() {
        if (Freelook.isActive()) {
            Freelook.beginCamera();
            return;
        }

        if (!isActive() || mc.thePlayer == null) {
            return;
        }

        bodyYaw = mc.thePlayer.rotationYaw;
        bodyPitch = mc.thePlayer.rotationPitch;
        bodyPrevYaw = mc.thePlayer.prevRotationYaw;
        bodyPrevPitch = mc.thePlayer.prevRotationPitch;
        bodyHeadYaw = mc.thePlayer.rotationYawHead;

        mc.thePlayer.prevRotationYaw = camYaw;
        mc.thePlayer.prevRotationPitch = camPitch;
        mc.thePlayer.rotationYaw = camYaw;
        mc.thePlayer.rotationPitch = camPitch;
        mc.thePlayer.rotationYawHead = camYaw;
    }

    public static void endCamera() {
        if (Freelook.isActive()) {
            Freelook.endCamera();
            return;
        }

        if (viewData == null || mc.thePlayer == null) {
            return;
        }

        mc.thePlayer.rotationYaw = bodyYaw;
        mc.thePlayer.rotationPitch = bodyPitch;
        mc.thePlayer.prevRotationYaw = bodyPrevYaw;
        mc.thePlayer.prevRotationPitch = bodyPrevPitch;
        mc.thePlayer.rotationYawHead = bodyHeadYaw;
    }

    @Override
    public void onDisable() {
        if (viewData != null) {
            mc.gameSettings.thirdPersonView = viewData.thirdPersonView;
            mc.thePlayer.rotationYaw = viewData.rotationYaw;
            mc.thePlayer.rotationPitch = viewData.rotationPitch;
        }

        viewData = null;
    }

    private boolean keyDown() {
        int key;

        try {
            key = getKeycode();
        } catch (Throwable ignored) {
            return false;
        }

        if (key <= 0 || key >= Keyboard.KEYBOARD_SIZE) {
            return false;
        }

        try {
            return Keyboard.isKeyDown(key);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @EventListener(priority = 2)
    public void onPreMotion(RotationEvent event) {
        if (onlyIfPressed.isToggled() && !keyDown()) {
            disable();
            return;
        }

        if (viewData != null) {
            call();

            // Vanilla mouse input turns the body; pin it back so the camera
            // leads and movement stays relative to the real facing.
            mc.thePlayer.rotationYaw = viewData.rotationYaw;
            mc.thePlayer.rotationPitch = viewData.rotationPitch;

            if (!event.isSet()) {
                event.setYaw(viewData.rotationYaw);
                event.setPitch(viewData.rotationPitch);
            }
        } else {
            viewData = new ViewData(
                mc.gameSettings.thirdPersonView,
                event.getYaw(),
                event.getPitch()
            );

            camYaw = viewData.rotationYaw;
            camPitch = viewData.rotationPitch;
            mc.gameSettings.thirdPersonView = 1;
        }
    }

    @EventListener(priority = -2)
    public void onPreInput(@NotNull PrePlayerInputEvent event) {
        if (viewData != null) {
            event.setYaw(viewData.rotationYaw);
        }
    }

    @EventListener(priority = -2)
    public void onJump(JumpEvent event) {
        if (viewData != null) {
            event.setYaw(viewData.rotationYaw);
        }
    }

    public static class ViewData {
        public final int thirdPersonView;
        public float rotationYaw;
        public float rotationPitch;

        public ViewData(int thirdPersonView, float rotationYaw, float rotationPitch) {
            this.thirdPersonView = thirdPersonView;
            this.rotationYaw = rotationYaw;
            this.rotationPitch = rotationPitch;
        }
    }
}