package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.JumpEvent;
import keystrokesmod.event.player.PrePlayerInputEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.FreeLook;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.eventbus.annotations.EventListener;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;

import javax.annotation.Nullable;

/**
 * Port of cxntered/Freelook. Look around without turning your body: mouse motion feeds the camera
 * angles, third person is forced while the key is held, and the FOV can be raised for a wider view.
 *
 * <p>Snaplook is the part that matters on strict servers. A freelook camera that never moves the
 * body is detectable, because the head the server tracks stops matching what the client renders.
 * {@link #SNAP_HYPIXEL} and {@link #SNAP_ALWAYS} push the camera angles back onto the player for
 * the duration, so the server sees an ordinary turn while the local view stays free.
 *
 * <p>Camera swapping rides on the existing {@code orientCamera} injection rather than adding a
 * second one - see {@link FreeLook#beginCamera()}, which forwards here while this module is
 * active. Only one module can drive the camera at a time.
 *
 * <p>Class lives in the legit package because {@code FreeLook.java} and {@code Freelook.java}
 * collide on a case-insensitive filesystem.</p>
 */
public class Freelook extends Module {

    private static final int SNAP_OFF = 0;
    private static final int SNAP_HYPIXEL = 1;
    private static final int SNAP_ALWAYS = 2;

    public static @Nullable ViewData viewData = null;

    private static float camYaw = 0.0F;
    private static float camPitch = 0.0F;

    private static float bodyYaw = 0.0F;
    private static float bodyPitch = 0.0F;
    private static float bodyPrevYaw = 0.0F;
    private static float bodyPrevPitch = 0.0F;
    private static float bodyHeadYaw = 0.0F;

    private final ButtonSetting onlyIfPressed;
    private final ModeSetting snaplook;
    private final ButtonSetting customFov;
    private final SliderSetting fov;
    private final SliderSetting sensitivity;
    private final ButtonSetting yawOnly;
    private final ButtonSetting invertPitch;
    private final ButtonSetting lockPitch;

    public Freelook() {
        super("Freelook", category.render,
                "Freely look around without moving your head, ported from cxntered/Freelook.");

        this.registerSetting(onlyIfPressed = new ButtonSetting("Only if pressed", true));
        this.registerSetting(snaplook = new ModeSetting("Snaplook", new String[]{"Off", "Hypixel", "Always"}, 1,
                "Syncs the body onto the camera so servers that check the head see an ordinary turn."));
        this.registerSetting(customFov = new ButtonSetting("Custom FOV", false));
        this.registerSetting(fov = new SliderSetting("FOV", 90.0, 30.0, 180.0, 1.0, "applied while looking"));
        this.registerSetting(sensitivity = new SliderSetting("Sensitivity", 1.0, 0.2, 3.0, 0.05, "multiplier on mouse motion"));
        this.registerSetting(yawOnly = new ButtonSetting("Yaw only", false, "Ignores vertical mouse movement."));
        this.registerSetting(invertPitch = new ButtonSetting("Invert pitch", false));
        this.registerSetting(lockPitch = new ButtonSetting("Lock pitch", true, "Clamps the camera to straight up and down."));
    }

    public static boolean isActive() {
        return ModuleManager.freelook != null
            && ModuleManager.freelook.isEnabled()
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
     * Feeds raw mouse motion into the freelook camera. Called from the Minecraft mouse pump, which
     * cancels those motion events so the body never turns.
     */
    public static void onMouse(int dx, int dy) {
        if (!isActive() || (dx == 0 && dy == 0)) {
            return;
        }

        Freelook module = ModuleManager.freelook;
        float factor = (0.15F * mc.gameSettings.mouseSensitivity + 0.2F) * (float) module.sensitivity.getInput();

        camYaw += (float) dx * factor;

        if (!module.yawOnly.isToggled() && dy != 0) {
            float pitch = (float) dy * factor;
            camPitch -= module.invertPitch.isToggled() ? -pitch : pitch;
        }

        if (module.lockPitch.isToggled()) {
            if (camPitch > 90.0F) {
                camPitch = 90.0F;
            } else if (camPitch < -90.0F) {
                camPitch = -90.0F;
            }
        }

        if (camYaw > 180.0F) {
            camYaw -= 360.0F;
        } else if (camYaw < -180.0F) {
            camYaw += 360.0F;
        }
    }

    /**
     * Swaps the render view entity onto the freelook camera angles for the duration of one camera
     * setup, then puts the body rotation back.
     */
    public static void beginCamera() {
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
            mc.gameSettings.fovSetting = viewData.fov;
            mc.thePlayer.rotationYaw = viewData.rotationYaw;
            mc.thePlayer.rotationPitch = viewData.rotationPitch;
        }

        viewData = null;
    }

    @Override
    public String getInfo() {
        return viewData != null && customFov.isToggled() ? (int) fov.getInput() + " fov" : null;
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

    private boolean snapping() {
        int mode = (int) snaplook.getInput();

        if (mode == SNAP_ALWAYS) {
            return true;
        }
        if (mode == SNAP_OFF) {
            return false;
        }

        try {
            return Utils.isHypixel();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @EventListener(priority = 2)
    public void onPreMotion(RotationEvent event) {
        if (viewData != null && mc.currentScreen != null) {
            disable();
            return;
        }

        if (onlyIfPressed.isToggled() && !keyDown()) {
            disable();
            return;
        }

        if (viewData == null) {
            viewData = new ViewData(
                mc.gameSettings.thirdPersonView,
                mc.gameSettings.fovSetting,
                event.getYaw(),
                event.getPitch()
            );

            camYaw = viewData.rotationYaw;
            camPitch = viewData.rotationPitch;
            mc.gameSettings.thirdPersonView = 1;

            if (customFov.isToggled()) {
                mc.gameSettings.fovSetting = (float) fov.getInput();
            }
        }

        call();

        if (snapping()) {
            // The body follows the camera, so the head the server tracks turns with it.
            mc.thePlayer.rotationYaw = camYaw;
            mc.thePlayer.rotationPitch = camPitch;
            viewData.rotationYaw = camYaw;
            viewData.rotationPitch = camPitch;

            if (!event.isSet()) {
                event.setYaw(camYaw);
                event.setPitch(camPitch);
            }
        } else {
            // Vanilla mouse input turns the body; pin it back so the camera leads
            // and movement stays relative to the real facing.
            mc.thePlayer.rotationYaw = viewData.rotationYaw;
            mc.thePlayer.rotationPitch = viewData.rotationPitch;

            if (!event.isSet()) {
                event.setYaw(viewData.rotationYaw);
                event.setPitch(viewData.rotationPitch);
            }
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
        public final float fov;
        public float rotationYaw;
        public float rotationPitch;

        public ViewData(int thirdPersonView, float fov, float rotationYaw, float rotationPitch) {
            this.thirdPersonView = thirdPersonView;
            this.fov = fov;
            this.rotationYaw = rotationYaw;
            this.rotationPitch = rotationPitch;
        }
    }
}