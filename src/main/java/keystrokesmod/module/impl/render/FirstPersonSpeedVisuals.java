package keystrokesmod.module.impl.render;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.render.FOVUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;

/**
 * Makes first person <em>feel</em> like a fast bhop / long-jump movement, using nothing but the
 * camera.
 *
 * <h3>What it touches, and what it deliberately does not</h3>
 *
 * <p>Every effect here is written after vanilla has finished placing the camera, and only for the
 * duration of the render call that placed it. Nothing is written back into the player: no
 * {@code motionX/motionY/motionZ}, no position, no sprint flag, no rotation, no packets. The values
 * this module reads — horizontal motion, vertical motion, {@code onGround}, {@code moveStrafing},
 * the yaw of the previous tick — are read and thrown away once the frame is done.</p>
 *
 * <p>The consequence is that the server sees completely stock movement. It cannot see a camera
 * transform, because a camera transform never leaves the client: there is no packet for it. Jump
 * height, air control, knockback, and speed are untouched, so this cannot desync you, cannot change
 * fall distance, and cannot be caught by a movement check — there is nothing to catch.</p>
 *
 * <h3>Where the transform is applied</h3>
 *
 * <p>The hook is the return of {@code EntityRenderer.orientCamera}. That point is chosen rather than
 * "the end of {@code setupCameraTransform}" for one specific reason: the first-person hand is
 * rendered through a second call into {@code orientCamera} with its own matrix, so applying the
 * offset there means the hand rides the same bob and roll as the world instead of sitting still
 * while the world sways. Applying it in the world pass only would look like the arm belonged to a
 * different player.</p>
 *
 * <p>Applied post-return the matrix is already at the eye, looking down the camera's own -Z, so the
 * translations below are view-space: X is left/right on screen, Y is up/down on screen. That is
 * exactly the space bob and roll want.</p>
 *
 * <h3>Frame-rate independence</h3>
 *
 * <p>All smoothing is time-based ({@code 1 - exp(-rate * dt)}) rather than a fixed per-frame
 * fraction, and the bob phase advances with real elapsed time scaled by how fast you are actually
 * moving. At 60 fps and at 300 fps the same movement produces the same camera, and the bob stops
 * dead when you stop, because the phase is driven by speed and not by a free-running timer.</p>
 */
public class FirstPersonSpeedVisuals extends Module {
    /** Horizontal blocks per tick at a walk, used as the bottom of the speed curve. */
    private static final double SPEED_FLOOR = 0.10;
    /** Width of the speed curve above the floor. Sprint sits at the top of it. */
    private static final double SPEED_RANGE = 0.18;
    /** Largest camera roll this module will ever apply, in degrees, whatever the inputs sum to. */
    private static final float MAX_ROLL = 7.0F;
    /** Largest pitch nudge, in degrees. Kept tiny: looking up on a jump is the whole effect. */
    private static final float MAX_PITCH = 3.5F;
    /** Lateral bob is always a fraction of the vertical bob, so the two stay in proportion. */
    private static final float LATERAL_RATIO = 0.45F;

    private final ButtonSetting speedBob;
    private final SliderSetting bobAmount;
    private final SliderSetting bobSpeed;

    private final ButtonSetting bhopBob;
    private final SliderSetting bhopAmount;

    private final ButtonSetting jumpFloat;
    private final SliderSetting jumpAmount;
    private final SliderSetting jumpPitch;

    private final ButtonSetting landDip;
    private final SliderSetting landAmount;

    private final ButtonSetting directionTilt;
    private final SliderSetting tiltAmount;

    private final ButtonSetting strafeRoll;
    private final SliderSetting rollAmount;

    private final ButtonSetting speedFov;
    private final SliderSetting fovAmount;
    private final SliderSetting fovSmooth;

    private final ButtonSetting onlySprinting;

    // ---------------------------------------------------------------- render state
    // Static because the hook is a rendering path with no reference to the module instance.

    /** Speed on the 0..1 curve, smoothed. Everything else is scaled by this. */
    private static float smoothedSpeed;

    /** Bob phase in radians. Advances with distance covered, so it stops when you do. */
    private static float bobPhase;

    /** Smoothed view-space vertical offset from vertical motion, in blocks. */
    private static float jumpOffset;

    /** Smoothed pitch nudge from vertical motion, in degrees. */
    private static float jumpPitchOffset;

    /** 1 on the tick after a landing, decaying to 0. Drives the landing dip. */
    private static float landImpact;

    /** Smoothed camera roll in degrees. Positive rolls right. */
    private static float roll;

    private static long lastFrameNanos;

    // ---------------------------------------------------------------- per-tick state

    private static float prevYaw;
    private static boolean prevOnGround = true;
    private static float yawRate;
    private static boolean ticked;

    public FirstPersonSpeedVisuals() {
        super("FirstPersonSpeedVisuals", category.render,
                "Camera-only bhop and long-jump feel: speed bob, jump float, landing dip, direction"
                        + " tilt, strafe roll and a smooth speed FOV. Never touches movement.");

        this.registerSetting(speedBob = new ButtonSetting("Speed bob", true,
                "A walking bob that grows with how fast you are actually moving."));
        this.registerSetting(bobAmount = new SliderSetting("Bob amount", 0.045, 0.0, 0.15, 0.005,
                "Vertical bob in blocks at full speed. Vanilla bobbing peaks around 0.05, so this is"
                        + " already a stronger read of the ground going past.",
                speedBob::isToggled));
        this.registerSetting(bobSpeed = new SliderSetting("Bob rate", 1.7, 0.5, 4.0, 0.1,
                "Bob cycles per second at full speed. 1.7 is roughly two footfalls per stride.",
                speedBob::isToggled));

        this.registerSetting(bhopBob = new ButtonSetting("Bhop bob", true,
                "Keeps a reduced bob running through jumps, so a chain of hops has a rhythm instead"
                        + " of going silent in the air."));
        this.registerSetting(bhopAmount = new SliderSetting("Bhop amount", 0.035, 0.0, 0.15, 0.005,
                "Bob amplitude while airborne, in blocks.",
                bhopBob::isToggled));

        this.registerSetting(jumpFloat = new ButtonSetting("Jump float", true,
                "Carries the camera up on the way up and down on the way down, so a jump reads as"
                        + " momentum instead of a fixed eye height."));
        this.registerSetting(jumpAmount = new SliderSetting("Float amount", 0.06, 0.0, 0.20, 0.005,
                "Vertical camera travel per 0.42 blocks/tick of vertical motion, in blocks. This is"
                        + " the strongest effect here; past about 0.10 it stops reading as momentum.",
                jumpFloat::isToggled));
        this.registerSetting(jumpPitch = new SliderSetting("Float pitch", 1.2, 0.0, 4.0, 0.1,
                "Degrees of pitch the camera takes from vertical motion. Small values sell the"
                        + " acceleration; larger ones read as the camera falling behind.",
                jumpFloat::isToggled));

        this.registerSetting(landDip = new ButtonSetting("Landing dip", true,
                "A short downward dip on landing that springs back. This is what makes a long jump"
                        + " feel like it lands rather than teleports to the ground."));
        this.registerSetting(landAmount = new SliderSetting("Landing amount", 0.05, 0.0, 0.15, 0.005,
                "Depth of the landing dip, in blocks.", landDip::isToggled));

        this.registerSetting(directionTilt = new ButtonSetting("Direction tilt", true,
                "Rolls the camera into a turn, in proportion to how fast you are swinging the view."));
        this.registerSetting(tiltAmount = new SliderSetting("Tilt amount", 2.5, 0.0, 7.0, 0.1,
                "Degrees of roll at a fast turn.", directionTilt::isToggled));

        this.registerSetting(strafeRoll = new ButtonSetting("Strafe roll", true,
                "Rolls the camera slightly while strafing, so lateral movement has weight."));
        this.registerSetting(rollAmount = new SliderSetting("Roll amount", 1.8, 0.0, 7.0, 0.1,
                "Degrees of roll at full strafe.", strafeRoll::isToggled));

        this.registerSetting(speedFov = new ButtonSetting("Speed FOV", true,
                "Widens the field of view with movement speed. Vanilla already widens on sprint;"
                        + " this adds on top of that number."));
        this.registerSetting(fovAmount = new SliderSetting("FOV amount", 9.0, 0.0, 30.0, 0.5,
                "Degrees added at full speed. Above ~15 the edges of the screen start to stretch.",
                speedFov::isToggled));
        this.registerSetting(fovSmooth = new SliderSetting("FOV smooth", 7.0, 1.0, 20.0, 0.5,
                "How fast the FOV chases the current speed. Low values lag behind a sprint start;"
                        + " high values pulse on every key tap. The limiter below keeps both in check.",
                speedFov::isToggled));

        this.registerSetting(onlySprinting = new ButtonSetting("Only sprinting", false,
                "Fade the whole effect out unless you are actually sprinting."));
    }

    @Override
    public void onEnable() {
        resetState();
    }

    @Override
    public void onDisable() {
        resetState();
    }

    private static void resetState() {
        smoothedSpeed = 0.0F;
        bobPhase = 0.0F;
        jumpOffset = 0.0F;
        jumpPitchOffset = 0.0F;
        landImpact = 0.0F;
        roll = 0.0F;
        lastFrameNanos = 0L;
        yawRate = 0.0F;
        ticked = false;
        prevOnGround = true;
    }

    @Override
    public String getInfo() {
        return (int) Math.round(smoothedSpeed * 100.0F) + "%";
    }

    /**
     * Samples the two things the render hook cannot work out on its own: how fast the view is
     * turning, and whether this tick was the tick we hit the ground.
     *
     * <p>Both are tick-rate quantities. Reading them in the render hook would sample a value that
     * only changes twenty times a second at whatever the frame rate happens to be, which aliases
     * into a stutter on high-refresh displays.</p>
     */
    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            resetState();
            return;
        }

        final float yaw = mc.thePlayer.rotationYaw;

        if (!ticked) {
            prevYaw = yaw;
            prevOnGround = mc.thePlayer.onGround;
            ticked = true;
            return;
        }

        // Degrees of yaw per tick, kept signed. A flick and a slow pan both land here; the render
        // hook decides how much of that becomes roll.
        yawRate = MathHelper.wrapAngleTo180_float(yaw - prevYaw);
        prevYaw = yaw;

        if (!prevOnGround && mc.thePlayer.onGround) {
            landImpact = 1.0F;
        }
        prevOnGround = mc.thePlayer.onGround;
    }

    /**
     * Adds the speed FOV on top of whatever vanilla and every other module have already decided.
     *
     * <p>Additive rather than a multiplier on purpose: {@code CustomFOV} writes an absolute setting
     * and {@code Sprint} style modules write multipliers, so a multiplier here would silently scale
     * their value. Adding a number that trends to zero when standing still composes with anything.</p>
     */
    @EventListener
    public void onFov(@NotNull FOVUpdateEvent event) {
        if (!ModuleManager.firstPersonSpeedVisuals.isEnabled() || !speedFov.isToggled()) {
            return;
        }
        if (!Utils.nullCheck() || !isFirstPerson()) {
            return;
        }

        event.setNewFov(event.getNewFov() + (float) (fovAmount.getInput() * smoothedSpeed));
    }

    /**
     * Applies the camera transform for this frame.
     *
     * <p>Called from {@code EntityRenderer.orientCamera}, once for the world and once for the
     * first-person hand, after the camera has been placed at the eye and rotated to the player's
     * view. The matrix is therefore in view space: translating Y moves the camera up the screen,
     * translating X moves it sideways, and rotating Z rolls the horizon.</p>
     *
     * <p>Everything is guarded because this runs inside the render loop where an exception is a
     * crash rather than an error message.</p>
     */
    public static void applyCameraTransform(float partialTicks) {
        final FirstPersonSpeedVisuals module = ModuleManager.firstPersonSpeedVisuals;
        if (module == null || !module.isEnabled()) {
            return;
        }
        if (!Utils.nullCheck() || !isFirstPerson()) {
            return;
        }

        final long now = System.nanoTime();
        // First frame after an enable (or after a long pause) has no usable delta. Treat it as a
        // nominal frame instead of letting one 40ns or 4s delta wreck every smoothed value.
        float dt = lastFrameNanos == 0L ? 0.016F : (now - lastFrameNanos) / 1_000_000_000.0F;
        lastFrameNanos = now;
        if (dt < 0.0F) {
            dt = 0.0F;
        } else if (dt > 0.1F) {
            dt = 0.1F;
        }

        updateSpeed(module, dt);
        updateOffsets(module, dt);

        final float vertical = -(module.landDip.isToggled() ? landImpact * (float) module.landAmount.getInput() : 0.0F);

        GlStateManager.rotate(roll, 0.0F, 0.0F, 1.0F);
        GlStateManager.rotate(jumpPitchOffset, 1.0F, 0.0F, 0.0F);
        GlStateManager.translate(0.0F, vertical + jumpOffset + bobVertical(module), bobLateral(module));

        // The phase is advanced after the offsets are read so a frame's bob is drawn at the phase
        // that produced it, not one step ahead of the speed that drove it.
        advanceBob(module, dt);
    }

    /** Advances the smoothed speed and rolls the FOV residual toward it. */
    private static void updateSpeed(@NotNull FirstPersonSpeedVisuals module, float dt) {
        double velocity = Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ);

        // A frozen player still reports the last motion value for a tick or two after releasing
        // the keys; checking the input as well stops the bob from running on a stationary player.
        if (mc.thePlayer.moveForward == 0.0F && mc.thePlayer.moveStrafing == 0.0F) {
            velocity = 0.0;
        }

        float target = (float) ((velocity - SPEED_FLOOR) / SPEED_RANGE);
        target = MathHelper.clamp_float(target, 0.0F, 1.0F);

        if (module.onlySprinting.isToggled() && !mc.thePlayer.isSprinting()) {
            target = 0.0F;
        }

        // Same smoothing for the camera and for the FOV, so a sprint start widens the view at the
        // same tempo the bob ramps up.
        final float rate = (float) module.fovSmooth.getInput();
        smoothedSpeed += (target - smoothedSpeed) * smoothing(rate, dt);
        smoothedSpeed = MathHelper.clamp_float(smoothedSpeed, 0.0F, 1.0F);
    }

    /** Advances the jump float, the jump pitch, the landing decay and the roll. */
    private static void updateOffsets(@NotNull FirstPersonSpeedVisuals module, float dt) {
        final float motionY = (float) mc.thePlayer.motionY;

        // Vertical camera travel follows vertical motion. Clamped to the range a jump can actually
        // produce, so a shulker or a knockback spike cannot throw the camera out of the head.
        final float floatTarget = module.jumpFloat.isToggled()
                ? MathHelper.clamp_float(motionY, -0.45F, 0.45F) * (float) module.jumpAmount.getInput()
                : 0.0F;
        jumpOffset += (floatTarget - jumpOffset) * smoothing(9.0F, dt);

        final float pitchTarget = module.jumpFloat.isToggled()
                ? -MathHelper.clamp_float(motionY, -0.45F, 0.45F) * (float) module.jumpPitch.getInput()
                : 0.0F;
        jumpPitchOffset += (pitchTarget - jumpPitchOffset) * smoothing(9.0F, dt);

        // Decay landImpact toward zero. The instant of impact is a step, not a curve, so the dip is
        // driven by this decay rather than by the landing itself.
        landImpact *= (float) Math.exp(-10.0F * dt);
        if (landImpact < 0.001F) {
            landImpact = 0.0F;
        }

        float rollTarget = 0.0F;
        if (module.directionTilt.isToggled()) {
            // yawRate is degrees per tick; 10 deg/tick is a fast flick, so normalising by it keeps
            // a slow pan from rolling the camera at all.
            rollTarget -= MathHelper.clamp_float(yawRate / 10.0F, -1.0F, 1.0F)
                    * (float) module.tiltAmount.getInput();
        }
        if (module.strafeRoll.isToggled()) {
            // moveStrafing is -1 (left) .. 1 (right); rolling the other way makes the camera bank
            // into the strafe the way a body leans through a corner.
            rollTarget -= MathHelper.clamp_float(mc.thePlayer.moveStrafing, -1.0F, 1.0F)
                    * (float) module.rollAmount.getInput();
        }

        rollTarget = MathHelper.clamp_float(rollTarget, -MAX_ROLL, MAX_ROLL);
        roll += (rollTarget - roll) * smoothing(12.0F, dt);
        roll = MathHelper.clamp_float(roll, -MAX_ROLL, MAX_ROLL);
        jumpPitchOffset = MathHelper.clamp_float(jumpPitchOffset, -MAX_PITCH, MAX_PITCH);

        // The yaw rate is a per-tick value. Clearing it here means a single flick rolls the camera
        // for a few frames and then stops, instead of holding the roll until the next flick.
        yawRate *= (float) Math.exp(-14.0F * dt);
    }

    private static void advanceBob(@NotNull FirstPersonSpeedVisuals module, float dt) {
        if (!module.speedBob.isToggled() || smoothedSpeed <= 0.01F) {
            return;
        }

        final double rate = module.bobSpeed.getInput();
        final float airborne = mc.thePlayer.onGround ? 1.0F : (module.bhopBob.isToggled() ? 0.55F : 0.0F);

        // Phase is driven by speed, not by time, so the bob naturally stops when the player stops
        // instead of continuing against a stationary world for a few frames.
        bobPhase += (float) (Math.PI * 2.0 * rate) * dt * (0.35F + 0.65F * smoothedSpeed) * airborne;

        if (bobPhase > Math.PI * 2.0F) {
            bobPhase -= (float) (Math.PI * 2.0);
        }
    }

    private static float bobVertical(@NotNull FirstPersonSpeedVisuals module) {
        if (!module.speedBob.isToggled() || smoothedSpeed <= 0.01F) {
            return 0.0F;
        }

        final float amount = mc.thePlayer.onGround
                ? (float) module.bobAmount.getInput()
                : (module.bhopBob.isToggled() ? (float) module.bhopAmount.getInput() : 0.0F);

        // -|sin| puts the low point on each footfall, which is what a walking camera does; a plain
        // sine would float up on both feet and read as swaying rather than stepping.
        return -Math.abs(MathHelper.sin(bobPhase)) * amount * smoothedSpeed;
    }

    private static float bobLateral(@NotNull FirstPersonSpeedVisuals module) {
        if (!module.speedBob.isToggled() || smoothedSpeed <= 0.01F) {
            return 0.0F;
        }

        final float amount = mc.thePlayer.onGround
                ? (float) module.bobAmount.getInput()
                : (module.bhopBob.isToggled() ? (float) module.bhopAmount.getInput() : 0.0F);

        return MathHelper.cos(bobPhase) * amount * LATERAL_RATIO * smoothedSpeed;
    }

    /**
     * Frame-rate independent easing: the fraction of the remaining distance to travel this frame.
     */
    private static float smoothing(float rate, float dt) {
        return 1.0F - (float) Math.exp(-rate * dt);
    }

    /**
     * True when the camera is the player's own head.
     *
     * <p>Third person and any free camera (Freecam, FreeLook, spectator) render a different view
     * entity, and swaying that camera would be swaying the thing the player is watching from, not
     * the thing they are watching. One check covers both.</p>
     */
    private static boolean isFirstPerson() {
        final Entity view = mc.getRenderViewEntity();
        return view == mc.thePlayer && mc.gameSettings.thirdPersonView == 0;
    }
}
