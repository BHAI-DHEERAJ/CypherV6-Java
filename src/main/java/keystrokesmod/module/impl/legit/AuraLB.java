package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Aura aimed at looking like a person moving well, rather than at clicking fast.
 *
 * <h3>Why the last version could not move, and got flagged</h3>
 *
 * <p>It wrote the aim into {@link RotationHandler} from its own {@code PreMotion} listener. Two
 * things follow from that, and both are fatal.</p>
 *
 * <ol>
 *     <li><b>Movement.</b> The client computes your forward/strafe against your view yaw, but the
 *     server computes your position against the yaw in the packet — which was the aura's aim. The
 *     two disagreed every tick, so the server pulled you back toward the position it expected and
 *     you appeared stuck. Nothing was wrong with the keys; the movement fix was never engaged
 *     because {@code RotationHandler} had already finished its move-input pass for that tick.</li>
 *     <li><b>Ordering.</b> The attack packet goes out before the position packet in the same tick, so
 *     a rotation written in the same tick as the hit is a rotation the server has not seen yet. That
 *     is the exact "attacked without looking at the target" pattern Watchdog looks for.</li>
 * </ol>
 *
 * <p>Both are fixed by using the seam that already exists. The aim is now set on
 * {@link RotationEvent}, which {@code RotationHandler} posts while it is still deciding its own
 * state, and that event carries a {@code MoveFix}. Setting {@code Silent} there means the movement
 * packet is re-derived against the aim yaw, so the server's arithmetic and the client's agree. The
 * rotation is then stored for the whole tick and sent once, before the next tick's attack — the
 * settle counter below enforces that second part.</p>
 *
 * <h3>Aim</h3>
 *
 * <p>Rotation speed is bounded, quantised to the mouse's own step, and jittered per target rather
 * than per tick, so the aim drifts slowly instead of shaking. A target change resets the jitter and
 * the settle counter, which costs one tick of patience and buys an attack that travels with a
 * rotation the server has already accepted.</p>
 *
 * <h3>Movement helpers</h3>
 *
 * <ul>
 *     <li><b>W-tap</b> — releases forward for a tick on the hit and presses it again, which is what
 *     makes sprint knockback apply. It has to be a real key state, because the client computes
 *     sprint from the key itself.</li>
 *     <li><b>Keep sprint</b> — re-asserts sprint after the hit instead of toggling it off and on in
 *     the same tick. The off/on pair sends nothing the server can act on and only creates a
 *     stop-start pattern in the client's own state.</li>
 *     <li><b>Strafe hit</b> — nudges sideways on the hit so the return knockback pushes you along
 *     your strafe instead of straight back. Vanilla movement, only timed.</li>
 *     <li><b>Jump reset</b> — a jump on the tick knockback arrives converts the horizontal push into
 *     height. The one helper here that reacts to being hit rather than to hitting.</li>
 * </ul>
 *
 * <p>Everything the module does is either a key state, a sprint flag, a rotation the client already
 * sends, or an attack through {@link Utils#attackEntity}. No packets are cancelled or fabricated.</p>
 */
public class AuraLB extends Module {
    private static final int MODE_SILENT = 0;
    private static final int MODE_LOCK_VIEW = 1;

    private static final int TARGET_NEAREST = 0;
    private static final int TARGET_LOWEST_HEALTH = 1;
    private static final int TARGET_HURT = 2;

    private static final int PRESET_LEGIT = 0;
    private static final int PRESET_BALANCED = 1;
    private static final int PRESET_RAGE = 2;
    private static final int PRESET_CUSTOM = 3;

    private final ModeSetting preset;
    private final ButtonSetting advanced;

    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting reach;
    private final SliderSetting aimRange;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting fov;
    private final SliderSetting settleTicks;

    private final ModeSetting rotationMode;
    private final ModeSetting targetMode;

    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting wallCheck;
    private final ButtonSetting onlyWhenHolding;
    private final ButtonSetting requireSword;

    private final ButtonSetting doubleHit;
    private final SliderSetting doubleHitChance;
    private final ButtonSetting swingPerHit;

    private final ButtonSetting wTap;
    private final SliderSetting wTapChance;
    private final SliderSetting wTapTicks;

    private final ButtonSetting sprintReset;
    private final ButtonSetting strafeHit;
    private final SliderSetting strafeSpeed;
    private final ButtonSetting jumpReset;
    private final SliderSetting jumpResetChance;

    private final ButtonSetting showTarget;

    /** Current aim, kept between ticks so the head moves at a bounded rate instead of snapping. */
    private float aimYaw;
    private float aimPitch;
    private boolean aimReady;

    /**
     * Per-target aim error, rolled once per target.
     *
     * <p>Recomputed every tick it would make the head shake, which is a rotation no mouse produces.
     * Held for the life of the target, it reads as a player who simply is not pixel-perfect.</p>
     */
    private float aimOffsetYaw;
    private float aimOffsetPitch;

    /** Ticks the current aim has been settled on the current target, and therefore already sent. */
    private int rotationTicks;

    private long nextAttack;

    /**
     * Ticks still owed from a previous second of clicking.
     *
     * <p>At 50 CPS the interval is 20ms, shorter than a tick, so a millisecond timer alone can only
     * ever fire once per tick and the ceiling would silently be 20. Carrying the remainder lets more
     * than one queued hit go out in the same tick without inventing clicks on a tick where the
     * budget says zero.</p>
     */
    private double hitsOwed;

    /** Ticks left on the movement helpers, counted down each tick. */
    private int wTapTicksLeft;
    private int strafeTicksLeft;
    private int sprintResetCooldown;

    /** Physical state of forward before a W-tap released it, so it is restored and not invented. */
    private boolean wTapRestoreForward;

    private @Nullable EntityLivingBase lastTarget;

    public AuraLB() {
        super("AuraLB", category.legit,
                "Attacks whoever is in range with silent rotations, strafe hits, w-tap and sprint reset.");

        this.registerSetting(preset = new ModeSetting("Preset", new String[]{"Legit", "Balanced", "Rage", "Custom"}, 1,
                "One-knob setup. Legit is slow aim with a 1-tick settle; Balanced is the default;" +
                        " Rage aims faster and accepts a wider reach. Custom leaves every value alone."));
        this.registerSetting(advanced = new ButtonSetting("Advanced", false,
                "Reveal the fine-grained settings. Leave it off and the preset is all you need."));

        this.registerSetting(rotationMode = new ModeSetting("Rotation", new String[]{"Silent", "Lock view"}, MODE_SILENT,
                "Silent sends the aim without moving your camera, so movement and view stay yours." +
                        " Lock view turns the camera to the target as well."));

        this.registerSetting(targetMode = new ModeSetting("Target", new String[]{"Nearest", "Lowest health", "Hurt time"}, TARGET_NEAREST,
                "How to pick between several valid targets."));

        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 50, 1,
                "Lower bound of the click rate, rolled per hit."));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 50, 1,
                "Upper bound of the click rate. Above ~20 a millisecond timer cannot keep up, which" +
                        " is why the scheduler counts ticks and carries a remainder."));

        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 3.0, 0.1,
                "Vanilla maximum is 3.0, measured to the hitbox edge the way the server measures it." +
                        " Past that the server's own check is what stops the hit, not this module."));
        this.registerSetting(aimRange = new SliderSetting("Aim range", 4.5, 3.0, 9.0, 0.5,
                "How far the head will turn toward a target. Keep it close to Reach: turning to track" +
                        " someone you are not attacking is the signature this module exists to avoid."));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 55, 5, 180, 1,
                "Degrees per tick of head movement. Human flicks land in the 40..90 range."));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 4, 1, 30, 1,
                "Degrees of error tolerated before attacking, and the size of the per-target aim" +
                        " offset. Zero would mean pixel-perfect aim, which is its own kind of obvious."));
        this.registerSetting(fov = new SliderSetting("FOV", 180, 10, 360, 5,
                "Only targets within this angle of where you are facing are considered."));
        this.registerSetting(settleTicks = new SliderSetting("Settle ticks", 1, 0, 5, 1,
                "Ticks the aim must be on target before a hit is allowed. The packet that carries the" +
                        " rotation is sent before the next tick's attack, so 0 means the server may still" +
                        " be holding the previous angle when the hit lands."));

        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", true));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Ignores targets behind walls."));
        this.registerSetting(onlyWhenHolding = new ButtonSetting("Only when holding block", false));
        this.registerSetting(requireSword = new ButtonSetting("Require sword", false,
                "Only attack while a sword is held, the way a person would."));

        this.registerSetting(doubleHit = new ButtonSetting("Double hit", false,
                "Sends a second attack immediately after the first."));
        this.registerSetting(doubleHitChance = new SliderSetting("Double hit chance", 100, 0, 100, 5,
                "Percent chance of the second attack. Only matters when Double hit is on.",
                doubleHit::isToggled));
        this.registerSetting(swingPerHit = new ButtonSetting("Swing per hit", true,
                "Swings for every attack, including the second of a double hit. Off sends the damage" +
                        " without the animation, which looks like a hit with no swing."));

        this.registerSetting(wTap = new ButtonSetting("W-tap", true,
                "Releases forward for a tick on the hit and presses it again, which is what makes" +
                        " sprint knockback apply."));
        this.registerSetting(wTapChance = new SliderSetting("W-tap chance", 60, 0, 100, 1,
                "Percent chance per hit.", wTap::isToggled));
        this.registerSetting(wTapTicks = new SliderSetting("W-tap ticks", 1, 1, 3, 1,
                "How long forward stays released. One tick is what vanilla's own reset does.",
                wTap::isToggled));

        this.registerSetting(sprintReset = new ButtonSetting("Keep sprint", true,
                "Re-asserts sprint after the hit. The sprint bonus is kept without toggling the flag" +
                        " off and on inside one tick, which the server cannot see anyway."));

        this.registerSetting(strafeHit = new ButtonSetting("Strafe hit", false,
                "Nudges you sideways on the hit so the return knockback pushes you along your strafe" +
                        " instead of straight back."));
        this.registerSetting(strafeSpeed = new SliderSetting("Strafe speed", 0.28, 0.05, 0.6, 0.01,
                "Horizontal speed of the strafe nudge, in blocks per tick. Vanilla walking is about" +
                        " 0.22.", strafeHit::isToggled));

        this.registerSetting(jumpReset = new ButtonSetting("Jump reset", false,
                "Jumps on the tick knockback arrives, converting the horizontal push into height."));
        this.registerSetting(jumpResetChance = new SliderSetting("Jump reset chance", 100, 0, 100, 5,
                "Percent chance of taking the jump reset.", jumpReset::isToggled));

        this.registerSetting(showTarget = new ButtonSetting("Show target", true,
                "Puts the current target in the HUD entry."));

        gate(minCps, maxCps, reach, aimRange, aimSpeed, accuracy, fov, settleTicks,
                targetInvisible, wallCheck, onlyWhenHolding, requireSword,
                doubleHit, doubleHitChance, swingPerHit,
                wTap, wTapChance, wTapTicks, sprintReset,
                strafeHit, strafeSpeed, jumpReset, jumpResetChance);
    }

    /** Hides the tuning settings unless Advanced is on or the preset is Custom. */
    private void gate(Setting... settings) {
        for (Setting s : settings) {
            final Supplier<Boolean> original = s.visibleCheck;
            s.visibleCheck = () -> (advanced.isToggled() || (int) preset.getInput() == PRESET_CUSTOM)
                    && original.get();
        }
    }

    @Override
    public void guiUpdate() {
        final int selected = (int) preset.getInput();
        if (selected == PRESET_LEGIT) {
            applyPreset(PRESET_LEGIT);
        } else if (selected == PRESET_BALANCED) {
            applyPreset(PRESET_BALANCED);
        } else if (selected == PRESET_RAGE) {
            applyPreset(PRESET_RAGE);
        }

        Utils.correctValue(minCps, maxCps);
    }

    private void applyPreset(int selected) {
        if (selected == PRESET_LEGIT) {
            minCps.setValue(7);
            maxCps.setValue(9);
            reach.setValue(2.95);
            aimRange.setValue(4.0);
            aimSpeed.setValue(40);
            accuracy.setValue(5);
            settleTicks.setValue(2);
            wTap.setEnabled(true);
            wTapChance.setValue(45);
            sprintReset.setEnabled(true);
            doubleHit.setEnabled(false);
            strafeHit.setEnabled(false);
            jumpReset.setEnabled(false);
            wallCheck.setEnabled(true);
            requireSword.setEnabled(false);
        } else if (selected == PRESET_BALANCED) {
            minCps.setValue(8);
            maxCps.setValue(11);
            reach.setValue(3.0);
            aimRange.setValue(4.5);
            aimSpeed.setValue(55);
            accuracy.setValue(4);
            settleTicks.setValue(1);
            wTap.setEnabled(true);
            wTapChance.setValue(60);
            sprintReset.setEnabled(true);
            doubleHit.setEnabled(false);
            strafeHit.setEnabled(false);
            jumpReset.setEnabled(true);
            jumpResetChance.setValue(100);
            wallCheck.setEnabled(true);
            requireSword.setEnabled(false);
        } else if (selected == PRESET_RAGE) {
            minCps.setValue(11);
            maxCps.setValue(14);
            reach.setValue(3.0);
            aimRange.setValue(5.5);
            aimSpeed.setValue(90);
            accuracy.setValue(2);
            settleTicks.setValue(1);
            wTap.setEnabled(true);
            wTapChance.setValue(80);
            sprintReset.setEnabled(true);
            doubleHit.setEnabled(false);
            strafeHit.setEnabled(true);
            jumpReset.setEnabled(true);
            jumpResetChance.setValue(100);
            wallCheck.setEnabled(true);
            requireSword.setEnabled(false);
        }
    }

    @Override
    public void onEnable() {
        aimReady = false;
        hitsOwed = 0;
        nextAttack = 0L;
        rotationTicks = 0;
        clearHelpers();
        lastTarget = null;
    }

    @Override
    public void onDisable() {
        clearHelpers();
        clearSilentRotation();
        hitsOwed = 0;
        lastTarget = null;
        aimReady = false;
        rotationTicks = 0;
    }

    /**
     * Releases the rotation back to the player's own aim.
     *
     * <p>A rotation set through {@link RotationHandler} persists until something replaces it, and the
     * packet builder reads it every tick. Leaving it behind on disable — or on the tick the target
     * walks away — would keep sending the last aim angle forever while the camera sat somewhere
     * else, which is both visibly wrong and the most conspicuous thing this module could do.</p>
     */
    private void clearSilentRotation() {
        if (!Utils.nullCheck()) {
            return;
        }

        RotationHandler.setRotationYaw(mc.thePlayer.rotationYaw);
        RotationHandler.setRotationPitch(mc.thePlayer.rotationPitch);
    }

    private void clearHelpers() {
        if (wTapTicksLeft > 0) {
            setForward(wTapRestoreForward);
        }
        wTapTicksLeft = 0;
        strafeTicksLeft = 0;
        sprintResetCooldown = 0;
    }

    @Override
    public String getInfo() {
        final String cps = "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();

        if (!showTarget.isToggled() || lastTarget == null) {
            return cps;
        }
        return lastTarget.getName() + " | " + cps;
    }

    // ------------------------------------------------------------------ rotation

    /**
     * Sets the aim on the rotation seam, which is the only point where a move fix is still possible.
     *
     * <p>{@code RotationEvent} is posted by {@link RotationHandler} before it finishes its own state
     * for the tick. Setting yaw, pitch and the move fix here means the handler stores them, sends
     * them with the position packet, and re-derives forward and strafe against them. Doing the same
     * work in a {@code PreMotion} listener was too late on both counts: the move fix had already
     * been decided, and the attack could leave before the rotation did.</p>
     */
    @EventListener
    public void onRotation(@NotNull RotationEvent event) {
        if (!canRun()) {
            return;
        }

        final EntityLivingBase target = getTarget();
        if (target == null || !isTargetAlive(target)) {
            onTargetLost();
            return;
        }

        if (target != lastTarget) {
            // New target: new aim error, and the settle counter restarts so the first hit on them
            // carries a rotation the server has already received.
            lastTarget = target;
            rotationTicks = 0;
            aimOffsetYaw = (float) ((Math.random() * 2.0 - 1.0) * accuracy.getInput() * 0.5);
            aimOffsetPitch = (float) ((Math.random() * 2.0 - 1.0) * accuracy.getInput() * 0.35);
        }

        aimAt(target);

        if (!isAimedAt(target)) {
            // Still turning. The rotation still goes out — that is the point of a bounded aim speed —
            // but the hit waits.
            pushRotation(event);
            return;
        }

        pushRotation(event);
        rotationTicks++;
    }

    private void pushRotation(@NotNull RotationEvent event) {
        event.setYaw(aimYaw);
        event.setPitch(aimPitch);

        if ((int) rotationMode.getInput() == MODE_LOCK_VIEW) {
            mc.thePlayer.rotationYaw = aimYaw;
            mc.thePlayer.rotationPitch = aimPitch;
            event.setMoveFix(RotationHandler.MoveFix.None);
        } else {
            // The whole reason movement works: the server's copy of the yaw is the aim, so the
            // forward/strafe bits have to be re-expressed against that yaw or the two disagree.
            event.setMoveFix(RotationHandler.MoveFix.Silent);
        }
    }

    private void onTargetLost() {
        lastTarget = null;
        aimReady = false;
        rotationTicks = 0;
        hitsOwed = Math.min(hitsOwed, 2.0);
        clearSilentRotation();
    }

    /** Walks the aim toward the target at the configured speed, from wherever it currently is. */
    private void aimAt(@NotNull EntityLivingBase target) {
        final Vec3 aimPos = new Vec3(target.posX, target.posY + target.height / 2.0, target.posZ);
        final float wantedYaw = PlayerRotation.getYaw(aimPos) + aimOffsetYaw;
        final float wantedPitch = PlayerRotation.getPitch(aimPos) + aimOffsetPitch;

        if (!aimReady) {
            // Start from the player's current angle, so the first tick of aiming is a step from
            // where their head actually is rather than a jump from zero.
            aimYaw = mc.thePlayer.rotationYaw;
            aimPitch = mc.thePlayer.rotationPitch;
            aimReady = true;
        }

        // Per-tick variance around the configured speed. A perfectly constant degrees-per-tick value
        // is a rotation no hand produces, and it is trivially measurable across a fight.
        final float speed = (float) (aimSpeed.getInput() * (0.8 + Math.random() * 0.4));
        aimYaw = (float) AimSimulator.rotMove(wantedYaw, aimYaw, speed);
        aimPitch = (float) AimSimulator.rotMove(wantedPitch, aimPitch, speed);

        // Trim the granularity the server can actually receive, so the angle is one a mouse could
        // have produced. Without this the rotation is a real, measurable tell.
        final double gcd = AimSimulator.getGCD();
        if (gcd > 0.0) {
            aimYaw = (float) (Math.round(aimYaw / gcd) * gcd);
            aimPitch = (float) (Math.round(aimPitch / gcd) * gcd);
        }
    }

    private boolean isAimedAt(@NotNull EntityLivingBase target) {
        final Vec3 aimPos = new Vec3(target.posX, target.posY + target.height / 2.0, target.posZ);
        final float wantedYaw = PlayerRotation.getYaw(aimPos) + aimOffsetYaw;
        final float wantedPitch = PlayerRotation.getPitch(aimPos) + aimOffsetPitch;

        final double yawDiff = MathHelper.wrapAngleTo180_float(aimYaw - wantedYaw);
        final double pitchDiff = aimPitch - wantedPitch;
        final double tolerance = Math.max(1.0, accuracy.getInput());

        return Math.abs(yawDiff) <= tolerance && Math.abs(pitchDiff) <= tolerance;
    }

    // ------------------------------------------------------------------ attack

    /**
     * Fires the attack, and only once the aim has been sitting on the target long enough to have
     * been sent.
     *
     * <p>A hit is one packet and a rotation is another. The rotation for tick N is sent with tick
     * N's position packet, and the hit for tick N leaves before it. Attacking on the same tick the
     * aim arrives therefore always hands the server the previous angle, which is the difference
     * between a hit that looks aimed and a hit that looks generated. {@code Settle ticks} is how
     * many ticks of that lead time to insist on.</p>
     */
    @EventListener
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (!canRun()) {
            return;
        }

        final EntityLivingBase target = lastTarget;
        if (target == null || !isTargetAlive(target)) {
            return;
        }

        if (rotationTicks < (int) settleTicks.getInput()) {
            return;
        }

        if (!isAimedAt(target) || !inReach(target)) {
            return;
        }

        attack(target);
    }

    private boolean canRun() {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return false;
        }
        if (onlyWhenHolding.isToggled() && !holdingBlock()) {
            return false;
        }
        return !requireSword.isToggled() || holdingSword();
    }

    private void attack(@NotNull EntityLivingBase target) {
        final double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());

        hitsOwed += cps / 20.0;
        if (hitsOwed > 2.0) {
            hitsOwed = 2.0;
        }

        if (System.currentTimeMillis() < nextAttack) {
            return;
        }

        int hits = Math.min(2, (int) hitsOwed);
        if (hits <= 0) {
            return;
        }

        hitsOwed -= hits;

        for (int i = 0; i < hits; i++) {
            // The second hit of a pair only swings when asked to. Vanilla plays the swing sound and
            // animation client-side, so suppressing it makes a fast double read as one hit.
            Utils.attackEntity(target, swingPerHit.isToggled() || i == 0);
        }

        if (doubleHit.isToggled() && Math.random() * 100 < doubleHitChance.getInput()) {
            // Kept outside hitsOwed so the bonus attack never eats the next tick's budget.
            Utils.attackEntity(target, swingPerHit.isToggled());
        }

        applyMovementHelpers();

        nextAttack = System.currentTimeMillis() + (long) (1000.0 / cps);
    }

    /** Fires the movement helpers for this hit. All of them are key states or flags, never packets. */
    private void applyMovementHelpers() {
        if (wTap.isToggled()
                && wTapTicksLeft == 0
                && Math.random() * 100 < wTapChance.getInput()) {
            wTapRestoreForward = mc.gameSettings.keyBindForward.isKeyDown();
            setForward(false);
            wTapTicksLeft = (int) wTapTicks.getInput();
        }

        if (sprintReset.isToggled() && sprintResetCooldown == 0) {
            // One re-assert, not an off/on pair. The server never sees the difference inside a tick,
            // and the client-side pair is a sprint pattern with no purpose behind it.
            if (mc.thePlayer.moveForward > 0.0F && !mc.thePlayer.isSneaking()) {
                mc.thePlayer.setSprinting(true);
            }
            sprintResetCooldown = 1;
        }

        if (strafeHit.isToggled() && strafeTicksLeft == 0) {
            // Strafe relative to the yaw the player is moving with, not the aim yaw: the point is to
            // push along their own movement, so the silent rotation must not leak into it.
            MoveUtil.strafe(strafeSpeed.getInput(), RotationHandler.getMovementYaw(mc.thePlayer));
            strafeTicksLeft = 1;
        }
    }

    // ------------------------------------------------------------------ tick helpers

    /**
     * Runs the movement helpers.
     *
     * <p>{@code PreUpdate} because key state has to be set before the client's own input is read,
     * otherwise the W-tap release is applied a tick late and only cancels the sprint for half as
     * long.</p>
     */
    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }

        tickHelpers();

        if (jumpReset.isToggled()
                && (mc.thePlayer.hurtTime == mc.thePlayer.maxHurtTime)
                && mc.thePlayer.onGround
                && Math.random() * 100 < jumpResetChance.getInput()) {
            // Vanilla jump: set the motion directly and let the client's own onLivingUpdate see it.
            // Using the key binding would be one tick late, since the client reads it after this.
            if (mc.thePlayer.motionY < 0.42) {
                mc.thePlayer.motionY = 0.42;
            }
        }
    }

    /**
     * Counts down the movement helpers.
     *
     * <p>Deliberately not folded into the attack path: a helper that was started on the previous hit
     * has to finish even if the target walks out of range this tick, or the forward key would stay
     * released until the module is disabled.</p>
     */
    private void tickHelpers() {
        if (wTapTicksLeft > 0) {
            wTapTicksLeft--;
            if (wTapTicksLeft == 0) {
                // Restored to whatever the player was holding when the tap started, not forced down:
                // pressing forward after they had let go would move them without input.
                setForward(wTapRestoreForward);
            }
        }

        if (strafeTicksLeft > 0) {
            strafeTicksLeft--;
        }

        if (sprintResetCooldown > 0) {
            sprintResetCooldown--;
        }
    }

    /**
     * Sets forward as a real key state.
     *
     * <p>{@code setKeyBindState} only writes the array the client reads at {@code onTick}; the
     * {@code pressed} flag that {@code isKeyDown()} returns is copied there. Both calls are needed,
     * otherwise the tap either does nothing or lands a tick late — which was the other half of the
     * "movement feels broken" report.</p>
     */
    private void setForward(boolean down) {
        final KeyBinding forward = mc.gameSettings.keyBindForward;
        KeyBinding.setKeyBindState(forward.getKeyCode(), down);
        KeyBinding.onTick(forward.getKeyCode());
    }

    // ------------------------------------------------------------------ targeting

    /** Nearest valid target within aim range, FOV and the wall check. */
    private @Nullable EntityLivingBase getTarget() {
        EntityLivingBase best = null;
        double bestScore = Double.MAX_VALUE;

        final List<EntityLivingBase> candidates = new ArrayList<>(4);
        for (final Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase) || entity == mc.thePlayer) {
                continue;
            }
            candidates.add((EntityLivingBase) entity);
        }

        for (final EntityLivingBase candidate : candidates) {
            if (!isTargetValid(candidate)) {
                continue;
            }

            final double distance = mc.thePlayer.getDistanceToEntity(candidate);
            if (distance > aimRange.getInput()) {
                continue;
            }
            if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(candidate)) {
                continue;
            }
            if (!Utils.inFov((float) fov.getInput(), candidate)) {
                continue;
            }

            final double score = score(candidate, distance);
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }

        return best;
    }

    /** Lower is better. Only the ordering matters, so the scales are arbitrary. */
    private double score(@NotNull EntityLivingBase candidate, double distance) {
        switch ((int) targetMode.getInput()) {
            case TARGET_LOWEST_HEALTH:
                // Health dominates; distance breaks ties so two equally hurt targets still resolve
                // to the closer one rather than to list order.
                return candidate.getHealth() * 10.0 + distance;
            case TARGET_HURT:
                // Prefer a target still inside their hurt window: that is the one a hit will land
                // on cleanly rather than be eaten by invulnerability frames.
                return candidate.hurtTime > 0 ? distance : distance + 100.0;
            default:
                return distance;
        }
    }

    private boolean isTargetValid(@NotNull EntityLivingBase candidate) {
        if (candidate.deathTime != 0 || candidate.isDead || candidate.getHealth() <= 0) {
            return false;
        }
        if (!targetInvisible.isToggled() && candidate.isInvisible()) {
            return false;
        }

        if (candidate instanceof EntityPlayer) {
            if (!targetPlayers.isToggled()) {
                return false;
            }
            if (Utils.isFriended((EntityPlayer) candidate)) {
                return false;
            }
            return !AntiBot.isBot(candidate);
        }

        if (candidate instanceof EntityMob || candidate instanceof EntityAnimal) {
            return targetMobs.isToggled();
        }

        return targetMobs.isToggled();
    }

    private boolean isTargetAlive(@NotNull EntityLivingBase candidate) {
        return candidate.isEntityAlive() && mc.theWorld.loadedEntityList.contains(candidate);
    }

    /**
     * Reach measured hitbox to hitbox, which is how the server measures it.
     *
     * <p>The old version used centre-to-centre minus half the target's width, which understated the
     * distance on the X axis only and overstated it on a diagonal — so some hits were sent from
     * outside the box the server checks, and some in-range hits were refused.</p>
     */
    private boolean inReach(@NotNull EntityLivingBase target) {
        final AxisAlignedBB a = mc.thePlayer.getEntityBoundingBox();
        final AxisAlignedBB b = target.getEntityBoundingBox();

        final double dx = Math.max(0.0, Math.max(a.minX - b.maxX, b.minX - a.maxX));
        final double dy = Math.max(0.0, Math.max(a.minY - b.maxY, b.minY - a.maxY));
        final double dz = Math.max(0.0, Math.max(a.minZ - b.maxZ, b.minZ - a.maxZ));

        return Math.sqrt(dx * dx + dy * dy + dz * dz) <= reach.getInput();
    }

    private boolean holdingBlock() {
        return mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof net.minecraft.item.ItemBlock;
    }

    private boolean holdingSword() {
        return mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof net.minecraft.item.ItemSword;
    }
}
