package keystrokesmod.module.impl.combat;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Random;

/**
 * An aura built to be indistinguishable from good aim rather than to win as fast as possible.
 *
 * <h3>Why this is not another {@link KillAura} or {@code AuraLB}</h3>
 *
 * <p>{@code AuraLB} already does silent rotations, W-tapping and strafe assists, so a third copy of
 * that would be a worse version of something that exists. The difference here is in <em>when</em> a
 * hit is allowed to leave. Both of those modules send an attack as soon as the target is in range
 * and the aim is roughly on them; this one sends nothing until a deliberately narrow ray — cast down
 * the angle that is actually being transmitted to the server — crosses the target's hitbox. That is
 * TriggerBot's rule, applied to an aim-assisted cursor rather than to the vanilla one.</p>
 *
 * <p>The consequence is the thing that makes it look human: the aim leads, the attack follows, and
 * the two are never perfectly simultaneous. A crosshair that lands and fires in the same tick, every
 * tick, on every target, is the single most obvious aura signature. Here the aim takes a moment to
 * converge, the trigger waits for the ray, and the reaction is delayed by a randomised amount.</p>
 *
 * <h3>What keeps the approach honest</h3>
 *
 * <ul>
 *     <li><b>GCD-quantised steps.</b> Every aim update is snapped to the granularity the player's own
 *     mouse sensitivity could physically produce, so the sent angles are always angles a hand could
 *     have made. A smooth fractional rotation is the classic measurable tell.</li>
 *     <li><b>Humanised flick.</b> Speed is not constant: the step accelerates into the target and
 *     eases out, stops short by a random error, and only corrects after a short human reaction
 *     delay. Constant-speed interpolation is the second classic tell.</li>
 *     <li><b>TriggerBot reach by default.</b> The ray is 3.0 blocks unless {@code Extra reach} is
 *     switched on, and the extension is capped at one block and defaults to 0.2. Vanilla's distance
 *     is free; everything past it is a measured value on every attack, so extending it should be a
 *     decision rather than a slider drag.</li>
 *     <li><b>Keys, not packets.</b> The W-tap is a key state, the sprint reset is the sprint flag, and
 *     the attack goes through {@link Utils#attackEntity} exactly like a click. Nothing is cancelled,
 *     queued or fabricated.</li>
 * </ul>
 *
 * <p>The click rate matters for a version-specific reason. 1.8 has no attack cooldown of its own,
 * but a target stops accepting damage while {@code hurtResistantTime} is above half of its maximum
 * — ten ticks, half a second. A hit sent inside that window is discarded by the server before it
 * ever becomes damage, so the module simply does not swing: {@code Wait hurt time} holds the trigger
 * until the target can take the hit again. That is both the damage-optimal and the human choice, and
 * it is why the CPS sliders are capped at 20 rather than being a competition.</p>
 */
public class LegitAura extends Module {
    /** Aim quietly at a target up to this far away; attacking is still bounded by the short ray. */
    private static final double AIM_SLACK = 3.0D;

    private static final int ROTATION_SILENT = 0;
    private static final int ROTATION_LOCK_VIEW = 1;

    private static final int TARGET_NEAREST = 0;
    private static final int TARGET_LOWEST_HEALTH = 1;
    private static final int TARGET_HURT = 2;
    private static final int TARGET_CROSSHAIR = 3;

    private static final int AIM_LINEAR = 0;
    private static final int AIM_FLICK = 1;

    private static final int RAY_CENTER = 0;
    private static final int RAY_NEAREST_POINT = 1;
    private static final int RAY_BOX = 2;

    private final ModeSetting rotationMode;
    private final ModeSetting targetMode;
    private final ModeSetting aimMode;
    private final ModeSetting rayMode;

    private final SliderSetting aimRange;
    private final SliderSetting triggerReach;
    private final ButtonSetting extraReach;
    private final SliderSetting extraReachAmount;
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting switchDelay;
    private final SliderSetting fov;

    private final ButtonSetting gcd;
    private final ButtonSetting humanize;
    private final SliderSetting reactionDelay;
    private final SliderSetting overshoot;
    private final ButtonSetting waitHurtTime;

    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting wallCheck;
    private final ButtonSetting ignoreFriends;
    private final ButtonSetting ignoreTeammates;
    private final ButtonSetting requireMouseDown;
    private final ButtonSetting requireSword;
    private final ButtonSetting disableInInventory;

    private final ButtonSetting wTap;
    private final SliderSetting wTapChance;
    private final SliderSetting wTapTicks;
    private final ButtonSetting sprintReset;
    private final ButtonSetting jumpReset;

    private final ButtonSetting showTarget;

    private final Random random = new Random();

    // ------------------------------------------------------------------ state

    /** Current aim, kept between ticks so the head walks instead of snapping. */
    private float aimYaw;
    private float aimPitch;
    private boolean aimReady;
    /** Set once the aim has arrived on the hitbox, so the trigger has something to wait on. */
    private boolean aimSettled;
    /** When the aim first settled, in ms. The attack cannot leave before reactionDelay has passed. */
    private long settledAt;
    /** When the aim left the hitbox again, or 0 while it is on target. */
    private long lostAt;

    private @Nullable EntityLivingBase target;
    private long lastSwitch;

    private long nextAttack;
    /** Ticks of click budget still owed. */
    private double hitsOwed;

    /** Ticks left on the W-tap release, counted down on the tick. */
    private int wTapTicksLeft;

    public LegitAura() {
        super("LegitAura", category.combat,
                "Legit-looking aura: hands-off aim that a mouse could produce, attacks only when the " +
                        "trigger ray is on the hitbox, with W-tap and sprint reset.");

        // ---------------------------------------------------------------- aim
        this.registerSetting(rotationMode = new ModeSetting("Rotation", new String[]{"Silent", "Lock view"}, 0,
                "Silent sends the aim to the server without moving your camera. Lock view turns the" +
                        " camera too, which is what a person using a client-side aim assist sees."));

        this.registerSetting(targetMode = new ModeSetting("Target",
                new String[]{"Nearest", "Lowest health", "Hurt time", "Crosshair"}, TARGET_NEAREST,
                "How to choose between several valid targets. Crosshair keeps whichever target your" +
                        " view is closest to, which changes target far less often and so looks calmer."));

        this.registerSetting(aimMode = new ModeSetting("Aim behaviour", new String[]{"Linear", "Flick"}, AIM_FLICK,
                "Linear walks at a constant speed toward the target, which is the classic robotic" +
                        " tell. Flick accelerates in, eases out, stops short by a random error, then" +
                        " corrects after a reaction delay — the shape of a hand flick."));

        this.registerSetting(aimRange = new SliderSetting("Aim range", 5.0, 3.0, 8.0, 0.5,
                "How far away the aim will start turning toward a target. Attacking is bounded" +
                        " separately by Trigger reach, which is much shorter."));

        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 55, 5, 180, 1,
                "Degrees per tick at full speed. A hand flick lands somewhere around 40-90; above" +
                        " ~120 the snap is visible even to the player doing it."));

        this.registerSetting(accuracy = new SliderSetting("Accuracy", 3, 1, 30, 1,
                "Degrees of aim error tolerated before the trigger will fire. Zero would be a" +
                        " pixel-perfect crosshair, which is its own kind of obvious."));

        this.registerSetting(fov = new SliderSetting("FOV", 180, 10, 360, 5,
                "Only targets within this angle of your view are considered."));

        this.registerSetting(gcd = new ButtonSetting("GCD", true,
                "Quantises every aim step to what your mouse sensitivity could physically produce." +
                        " This is the difference between a plausible rotation and a measurable one."));

        this.registerSetting(humanize = new ButtonSetting("Humanise", true,
                "Applies the reaction delay, the stop-short error and the eased speed. Turning this" +
                        " off makes the aim constant-speed and instant, which is faster and obvious."));

        this.registerSetting(reactionDelay = new SliderSetting("Reaction delay", 90, 0, 400, 5,
                "ms between the aim arriving on the target and the first attack being allowed." +
                        " Human visual reaction sits around 150-250ms; below ~60 the hand is faster" +
                        " than the eye.", humanize::isToggled));

        this.registerSetting(overshoot = new SliderSetting("Stop short", 1.2, 0.0, 6.0, 0.1,
                "Degrees of error the flick stops short by before correcting. This is what stops" +
                        " every flick landing dead centre.", humanize::isToggled));

        // ---------------------------------------------------------------- attack
        this.registerSetting(rayMode = new ModeSetting("Trigger ray", new String[]{"Center", "Nearest point", "Hitbox"}, RAY_NEAREST_POINT,
                "Center fires when the ray crosses the target's aim point. Nearest point fires as" +
                        " soon as the ray touches anywhere on the hitbox, which is the most forgiving" +
                        " and the most aura-like. Hitbox requires the ray to actually intersect the" +
                        " bounding box, which is closest to what vanilla itself checks."));

        this.registerSetting(triggerReach = new SliderSetting("Trigger reach", 3.0, 1.0, 3.0, 0.05,
                "Length of the trigger ray, in blocks to the hitbox. Vanilla's own maximum is 3.0." +
                        " Everything up to here is free: it is the distance the server already" +
                        " accepts without question."));

        // Kept behind a separate toggle with its own small ceiling rather than folding the extra
        // into the slider above. A three-block reach is ordinary; a four-block one is the single
        // most common thing a reach check flags, and it should take two deliberate settings to get
        // there, not one drag of a slider.
        this.registerSetting(extraReach = new ButtonSetting("Extra reach", false,
                "Extends the trigger past vanilla's 3.0 blocks. Servers measure the eye-to-hitbox" +
                        " distance on every attack they receive, so this is the setting that can get" +
                        " an account flagged — keep it small."));
        this.registerSetting(extraReachAmount = new SliderSetting("Extra reach amount", 0.2, 0.05, 1.0, 0.05,
                "Blocks added on top of Trigger reach. Legit clients sit around 3.1-3.3; anything" +
                        " from about 3.5 upward is inside the tolerance band most anticheats use.",
                extraReach::isToggled));

        this.registerSetting(minCps = new SliderSetting("Min CPS", 7, 1, 20, 1,
                "Lower bound of the click rate, rolled per hit."));

        this.registerSetting(maxCps = new SliderSetting("Max CPS", 10, 1, 20, 1,
                "Upper bound of the click rate. Kept low on purpose: every hit inside vanilla's" +
                        " cooldown window lands for reduced damage anyway, so clicking faster mostly" +
                        " adds risk and noise without adding damage."));

        this.registerSetting(waitHurtTime = new ButtonSetting("Wait hurt time", true,
                "Skips swings while the target is still immune to damage. In 1.8 a hit sent inside" +
                        " the target's hurt window is discarded by the server, so holding the trigger" +
                        " costs no damage and saves the swing."));

        this.registerSetting(switchDelay = new SliderSetting("Switch delay", 250, 0, 2000, 10,
                "ms before the module will move to a different target. Aura that re-targets every" +
                        " tick is easy to spot by its camera alone."));

        // ---------------------------------------------------------------- filtering
        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", false,
                "Also attack hostile mobs. Animals are included unless Hostile only is on."));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", false,
                "Aim at invisible entities. Off is the safe default: a hand cannot see them."));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Requires line of sight to the aim point before the trigger ray is even tested."));
        this.registerSetting(ignoreFriends = new ButtonSetting("Ignore friends", true));
        this.registerSetting(ignoreTeammates = new ButtonSetting("Ignore teammates", true));
        this.registerSetting(requireMouseDown = new ButtonSetting("Require mouse down", false,
                "Only acts while the left mouse button is held, the way a person has to."));
        this.registerSetting(requireSword = new ButtonSetting("Require sword", false));
        this.registerSetting(disableInInventory = new ButtonSetting("Disable in inventory", true));

        // ---------------------------------------------------------------- movement helpers
        this.registerSetting(wTap = new ButtonSetting("W-tap", true,
                "Releases forward on the hit and presses it again, which is what makes the sprint" +
                        " knockback bonus apply."));
        this.registerSetting(wTapChance = new SliderSetting("W-tap chance", 70, 0, 100, 1, "%",
                wTap::isToggled));
        this.registerSetting(wTapTicks = new SliderSetting("W-tap ticks", 1, 1, 3, 1,
                "Ticks forward stays released. One tick is the shortest hold that still drops the" +
                        " sprint flag.", wTap::isToggled));
        this.registerSetting(sprintReset = new ButtonSetting("Sprint reset", true,
                "Restores the sprint flag the tick after a tap, so the sprint speed bonus is not" +
                        " lost for the rest of the fight."));
        this.registerSetting(jumpReset = new ButtonSetting("Jump reset", false,
                "Jumps on the tick knockback arrives, turning the horizontal push into height."));

        this.registerSetting(showTarget = new ButtonSetting("Show target", true,
                "Puts the current target and its distance in the HUD entry."));
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        reset();
        lastTargetGone();
    }

    @Override
    public void onDisable() {
        reset();
        releaseForward();
        clearSilentRotation();
        target = null;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        if (!showTarget.isToggled() || target == null) {
            return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
        }

        return target.getName() + " " + Math.round(mc.thePlayer.getDistanceToEntity(target)) + "m";
    }

    private void reset() {
        aimReady = false;
        aimSettled = false;
        settledAt = 0L;
        hitsOwed = 0.0D;
        nextAttack = 0L;
        wTapTicksLeft = 0;
        lostAt = 0L;
    }

    // ------------------------------------------------------------------ tick: movement helpers

    /**
     * Runs the movement helpers.
     *
     * <p>{@code PreUpdate} because the W-tap is a key state: it has to be set before the client reads
     * its own input, or the release is applied a tick late and the sprint flag never actually drops.
     * The helper is counted down here rather than inside the attack path so it still finishes if the
     * target walks away mid-tap.</p>
     */
    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        if (wTapTicksLeft > 0) {
            wTapTicksLeft--;

            if (wTapTicksLeft == 0) {
                // Restored to what the player is actually holding, not forced down: pressing forward
                // when they had let go would move them without input.
                final KeyBinding forward = mc.gameSettings.keyBindForward;
                KeyBinding.setKeyBindState(forward.getKeyCode(), forward.isKeyDown());
            }
        }

        if (jumpReset.isToggled()
                && mc.thePlayer.hurtTime == mc.thePlayer.maxHurtTime
                && mc.thePlayer.onGround
                && mc.thePlayer.motionY < 0.42D) {
            mc.thePlayer.motionY = 0.42D;
        }
    }

    // ------------------------------------------------------------------ tick: aim and attack

    /**
     * Aims, then attacks if the trigger allows it.
     *
     * <p>On {@code PreMotion} because this is the last point before the movement packet is built: a
     * rotation set here is the rotation the server receives, and an attack sent here carries the
     * angle the server will check it against. Doing either from the ordinary tick would be one
     * packet out of step, which is exactly the kind of mismatch a server-side check catches.</p>
     */
    @EventListener
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (noAction()) {
            // Always hand the rotation back before bailing out. Returning early with a silent
            // rotation still set would keep sending the last aim angle while the camera sat
            // somewhere else — the most conspicuous state this module can be in.
            lastTargetGone();
            return;
        }

        acquireTarget();

        if (target == null) {
            lastTargetGone();
            return;
        }

        stepAim(target, event);

        final boolean onTarget = isAimedAt(target);

        if (!onTarget) {
            // Off the hitbox: the trigger closes, but settledAt survives, so drift back onto the
            // same target does not restart the reaction delay. Restarting it on every wobble would
            // mean a moving target is never hittable at all.
            lostAt = System.currentTimeMillis();
            return;
        }

        if (settledAt == 0L) {
            settledAt = System.currentTimeMillis();
        }

        // A brief drift is not a new reaction; only a real break (the target was out of view for
        // longer than the delay itself) starts the clock again.
        if (lostAt != 0L && lostAt - settledAt > reactionDelay.getInput()) {
            settledAt = lostAt;
        }
        lostAt = 0L;
        aimSettled = true;

        if (!triggerOpen(target)) {
            return;
        }

        attack(target);
    }

    /** Drops the aim state and hands the rotation back when there is nothing to aim at. */
    private void lastTargetGone() {
        target = null;
        aimSettled = false;
        settledAt = 0L;
        aimReady = false;

        // The budget decays rather than banks: the first hit after walking up to someone should not
        // arrive as a burst of everything saved while nobody was there.
        hitsOwed = Math.min(hitsOwed, 1.0D);

        clearSilentRotation();
    }

    private boolean noAction() {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0 || mc.thePlayer.isSpectator()) {
            return true;
        }
        if (disableInInventory.isToggled() && mc.currentScreen != null) {
            return true;
        }
        if (requireMouseDown.isToggled() && !mc.gameSettings.keyBindAttack.isKeyDown()) {
            return true;
        }

        return requireSword.isToggled() && !Utils.holdingSword();
    }

    // ------------------------------------------------------------------ target selection

    /**
     * Picks a target, and holds it.
     *
     * <p>The current target is kept until it dies, leaves range, or the switch delay expires. Aura
     * that re-selects every tick produces a camera that flickers between two equidistant enemies,
     * which no hand does.</p>
     */
    private void acquireTarget() {
        final long now = System.currentTimeMillis();

        if (target != null && isValid(target) && now - lastSwitch < switchDelay.getInput()) {
            return;
        }

        EntityLivingBase best = null;
        double bestScore = Double.MAX_VALUE;

        for (Entity candidate : mc.theWorld.loadedEntityList) {
            if (!(candidate instanceof EntityLivingBase)) {
                continue;
            }

            final EntityLivingBase living = (EntityLivingBase) candidate;
            if (!isValid(living)) {
                continue;
            }

            final double score = score(living);
            if (score < bestScore) {
                bestScore = score;
                best = living;
            }
        }

        if (best != target) {
            // The aim restarts from wherever the head is, so the step to a new target is a step and
            // not a snap: keeping the old angle would make the first packet a discontinuity.
            aimReady = false;
            aimSettled = false;
            settledAt = 0L;
            lastSwitch = now;
        }

        target = best;
    }

    private double score(EntityLivingBase entity) {
        final double distance = mc.thePlayer.getDistanceToEntity(entity);

        switch ((int) targetMode.getInput()) {
            case TARGET_LOWEST_HEALTH:
                return Utils.getCompleteHealth(entity);
            case TARGET_HURT:
                // Inverted hurt time: a target already in their hurt animation is the one a person
                // would follow up on, so the largest remaining hurt time wins.
                return -entity.hurtTime;
            case TARGET_CROSSHAIR:
                return Math.abs(RotationUtils.distanceFromYaw(entity, false)) + distance * 0.05D;
            default:
                return distance;
        }
    }

    private boolean isValid(EntityLivingBase entity) {
        if (entity == mc.thePlayer || entity.isDead || !entity.isEntityAlive()) {
            return false;
        }
        if (entity instanceof EntityArmorStand || entity.deathTime != 0) {
            return false;
        }

        // Aim range governs how far the head turns, and an extended reach past it would never get a
        // chance to apply, so the larger of the two is what the candidate list is built from.
        final double distance = mc.thePlayer.getDistanceToEntity(entity);
        if (distance > Math.max(aimRange.getInput(), effectiveReach() + 1.0D)) {
            return false;
        }

        if (entity.isInvisible() && !targetInvisible.isToggled()) {
            return false;
        }
        if (fov.getInput() < 360.0F && !Utils.inFov((float) fov.getInput(), entity)) {
            return false;
        }

        if (entity instanceof EntityPlayer) {
            final EntityPlayer player = (EntityPlayer) entity;

            if (!targetPlayers.isToggled()) {
                return false;
            }
            if (AntiBot.isBot(player)) {
                return false;
            }
            if (ignoreFriends.isToggled() && Utils.isFriended(player)) {
                return false;
            }
            if (ignoreTeammates.isToggled() && Utils.isTeamMate(player)) {
                return false;
            }
        } else {
            if (!targetMobs.isToggled()) {
                return false;
            }
            // Only the two kinds the module claims to handle: a generic living entity covers armour
            // stands (excluded above) and anything a plugin invents, which is not something to swing
            // at by default.
            if (!(entity instanceof EntityMob) && !(entity instanceof EntityAnimal)) {
                return false;
            }
        }

        // Line of sight last, because it is the only condition that runs a ray trace.
        return !wallCheck.isToggled() || mc.thePlayer.canEntityBeSeen(entity);
    }

    // ------------------------------------------------------------------ aiming

    /**
     * Walks the aim toward the target, in a shape a hand could produce.
     *
     * <p>Three things are happening here, in order:</p>
     * <ol>
     *     <li>The wanted angle is computed to an aim point inside the hitbox, with a per-target
     *     random offset, so consecutive hits are not on the same pixel.</li>
     *     <li>If humanising is on, the step stops short by a random amount and does not close that
     *     last gap until the reaction delay has passed. That is what produces the "lands near, then
     *     corrects" pattern instead of a perfect arrival.</li>
     *     <li>Every step is quantised to the mouse's own granularity when {@code GCD} is on.</li>
     * </ol>
     */
    private void stepAim(@NotNull EntityLivingBase entity, @NotNull PreMotionEvent event) {
        final Vec3 aimPos = aimPoint(entity);
        final float wantedYaw = playerYaw(aimPos);
        final float wantedPitch = playerPitch(aimPos);

        if (!aimReady) {
            // Start from the head's real angle, so the first step leaves no discontinuity.
            aimYaw = mc.thePlayer.rotationYaw;
            aimPitch = mc.thePlayer.rotationPitch;
            aimReady = true;
        }

        float speed = (float) aimSpeed.getInput();

        if (humanize.isToggled() && aimMode.getInput() == AIM_FLICK) {
            speed = flickSpeed(entity, speed);
        }

        aimYaw = AimSimulator.rotMove(wantedYaw, aimYaw, speed);
        aimPitch = AimSimulator.rotMove(wantedPitch, aimPitch, speed);

        // The stop-short error: hold the angle back by a small random amount until the reaction
        // delay has run, so the correction is a second movement rather than part of the first.
        // Only while still closing in, and never by more than a fraction of the accuracy tolerance:
        // a shortfall bigger than the tolerance would keep the aim from ever counting as on target,
        // and the trigger would never open at all.
        if (humanize.isToggled() && aimMode.getInput() == AIM_FLICK && !aimSettled) {
            final double yawGap = MathHelper.wrapAngleTo180_float(wantedYaw - aimYaw);
            final double pitchGap = wantedPitch - aimPitch;
            final double gap = Math.hypot(yawGap, pitchGap);
            final double shortBy = Math.min(overshoot.getInput(), accuracy.getInput() * 0.6D);

            if (gap > 0.0D && shortBy > 0.0D) {
                aimYaw -= (float) (yawGap / gap * shortBy);
                aimPitch -= (float) (pitchGap / gap * shortBy);
            }
        }

        if (gcd.isToggled()) {
            final double granularity = AimSimulator.getGCD();
            if (granularity > 0.0D) {
                aimYaw = (float) (Math.round(aimYaw / granularity) * granularity);
                aimPitch = (float) (Math.round(aimPitch / granularity) * granularity);
            }
        }

        aimPitch = MathHelper.clamp_float(aimPitch, -90.0F, 90.0F);

        if (rotationMode.getInput() == ROTATION_LOCK_VIEW) {
            mc.thePlayer.rotationYaw = aimYaw;
            mc.thePlayer.rotationPitch = aimPitch;
            event.setYaw(aimYaw);
            event.setPitch(aimPitch);
        } else {
            // Silent: the packet carries the aim, the camera stays wherever the player put it.
            RotationHandler.setRotationYaw(aimYaw);
            RotationHandler.setRotationPitch(aimPitch);
        }
    }

    /**
     * Eased speed for the flick.
     *
     * <p>Fast while the gap is wide, slow as it closes, with a little noise — the acceleration shape
     * of a wrist flick. A constant speed is the giveaway that separates an aimbot from an arm.</p>
     */
    private float flickSpeed(EntityLivingBase entity, float base) {
        final double gap = Math.abs(RotationUtils.normalize(aimYaw)
                - RotationUtils.normalize(playerYaw(aimPoint(entity))));
        final double normalised = Math.min(1.0D, gap / 45.0D);

        // Two-thirds speed at the target, full speed at a wide gap.
        final double eased = 0.45D + 0.55D * normalised;

        // A few percent of jitter, so even the eased curve is never exactly the same twice.
        final double noise = 0.92D + random.nextDouble() * 0.16D;

        return (float) Math.max(1.0D, base * eased * noise);
    }

    private boolean isAimedAt(@NotNull EntityLivingBase entity) {
        return isAimedAtPoint(aimPoint(entity));
    }

    /** Reads an angle without letting the aim helper's own accessors drift, so it stays symmetric. */
    private float playerYaw(Vec3 pos) {
        final double dx = pos.x() - mc.thePlayer.posX;
        final double dz = pos.z() - mc.thePlayer.posZ;

        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
    }

    private float playerPitch(Vec3 pos) {
        final double dx = pos.x() - mc.thePlayer.posX;
        final double dz = pos.z() - mc.thePlayer.posZ;
        final double dy = pos.y() - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        final double horizontal = Math.sqrt(dx * dx + dz * dz);

        return (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    /**
     * Where to aim on the target: the centre of the body with a small random offset per target.
     *
     * <p>The offset is derived from the entity id rather than rolled per tick, so it stays put for
     * the whole engagement. A fresh random point every tick reads as a twitching crosshair; a fixed
     * point off centre reads as a player who happens to aim slightly left.</p>
     */
    private Vec3 aimPoint(@NotNull EntityLivingBase entity) {
        final AxisAlignedBB box = entity.getEntityBoundingBox();
        final double width = box.maxX - box.minX;
        final double depth = box.maxZ - box.minZ;

        final double jitterYaw = ((entity.getEntityId() * 37) % 100) / 100.0D - 0.5D;
        final double jitterPitch = ((entity.getEntityId() * 61) % 100) / 100.0D - 0.5D;

        return new Vec3(
                entity.posX + jitterYaw * width * 0.35D,
                entity.posY + entity.height * 0.62D + jitterPitch * entity.height * 0.12D,
                entity.posZ + jitterYaw * depth * 0.35D
        );
    }

    // ------------------------------------------------------------------ trigger

    /**
     * Whether the trigger ray actually lands on the target.
     *
     * <p>This is the whole difference between this module and a plain aura. The ray is cast down the
     * angle that is being sent to the server — not the camera's, which in silent mode is somewhere
     * else entirely — so a hit is only ever sent for an angle that genuinely intersects the target.
     * The three modes trade forgiveness for strictness, and {@code Trigger reach} is the short
     * vanilla-length budget the ray is allowed.</p>
     */
    private boolean triggerOpen(@NotNull EntityLivingBase entity) {
        // The reaction delay: the eye sees the crosshair arrive before the hand clicks. Measured
        // from the moment the aim first settled on this target.
        if (humanize.isToggled() && System.currentTimeMillis() - settledAt < reactionDelay.getInput()) {
            return false;
        }

        // 1.8 drops damage while hurtResistantTime is above half of its maximum, so a swing here is
        // wasted. Gating it on the trigger rather than inside attack() is deliberate: attack() also
        // enforces the click budget, and bailing out there would let the budget bank up while the
        // target was immune and then spend it in a burst.
        if (waitHurtTime.isToggled() && entity.hurtResistantTime > entity.maxHurtResistantTime / 2) {
            return false;
        }

        final Vec3 eye = Utils.getEyePos();

        switch ((int) rayMode.getInput()) {
            case RAY_BOX:
                return rayHitsBox(entity);
            case RAY_CENTER: {
                // Reach measured to the body, and the angle separately required to be on the aim
                // point — which isAimedAt already proved by the time this runs. That is the vanilla
                // pair of checks: a pick ray that lands on the entity, inside the reach.
                final Vec3 body = nearestPointOnBox(entity, eye);
                return rayTo(eye, body) <= effectiveReach()
                        && isAimedAtPoint(aimPoint(entity));
            }
            default:
                // Nearest point: the most forgiving. The angle only has to be inside the accuracy
                // tolerance, and the reach is measured to the closest part of the hitbox, so a body
                // edge is enough. This is the mode that behaves like a triggerbot on a wide crosshair.
                return rayTo(eye, nearestPointOnBox(entity, eye)) <= effectiveReach();
        }
    }

    /**
     * The reach actually used this tick.
     *
     * <p>One accessor rather than adding the two sliders at each of the four call sites: the ray, the
     * distance and the terrain check all have to agree on one number, or a hit could be allowed by
     * one measurement and rejected by another.</p>
     */
    private double effectiveReach() {
        return triggerReach.getInput() + (extraReach.isToggled() ? extraReachAmount.getInput() : 0.0D);
    }

    /** Accuracy check against a point, shared by the aim step and the trigger so they cannot disagree. */
    private boolean isAimedAtPoint(Vec3 point) {
        final double yawDiff = Math.abs(MathHelper.wrapAngleTo180_float(aimYaw - playerYaw(point)));
        final double pitchDiff = Math.abs(aimPitch - playerPitch(point));

        return yawDiff <= accuracy.getInput() && pitchDiff <= accuracy.getInput();
    }

    /** Distance from the eye to a point on the target. */
    private double rayTo(Vec3 eye, Vec3 point) {
        final double dx = point.x() - eye.x();
        final double dy = point.y() - eye.y();
        final double dz = point.z() - eye.z();

        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Nearest point of the target's box to the eye, which is where a triggerbot ray would land. */
    private Vec3 nearestPointOnBox(EntityLivingBase entity, Vec3 from) {
        final AxisAlignedBB box = entity.getEntityBoundingBox();

        return new Vec3(
                MathHelper.clamp_double(from.x(), box.minX, box.maxX),
                MathHelper.clamp_double(from.y(), box.minY, box.maxY),
                MathHelper.clamp_double(from.z(), box.minZ, box.maxZ)
        );
    }

    /**
     * Whether the sent angle, intersected with the hitbox, lands inside the trigger reach.
     *
     * <p>This is the strictest mode and the one that is not an approximation: every other mode
     * compares a distance and trusts {@code isAimedAt} to have proved the angle. Here the ray is
     * actually cast from the eye down the transmitted angle, the hitbox is measured along it, and
     * the hit is allowed only if the intersection is inside the reach. It is also the only mode that
     * checks terrain along the same ray, so it cannot fire through a wall even with Wall check off.</p>
     */
    private boolean rayHitsBox(EntityLivingBase entity) {
        // A block in the way means the server rejects the hit as soon as it checks line of sight, so
        // there is nothing to gain by sending it.
        if (RotationUtils.rayCast(effectiveReach(), aimYaw, aimPitch) != null) {
            return false;
        }

        final net.minecraft.util.Vec3 start = mc.thePlayer.getPositionEyes(1.0F);
        final net.minecraft.util.Vec3 direction = RotationUtils.getVectorForRotation(aimPitch, aimYaw);
        final double reach = effectiveReach();
        final net.minecraft.util.Vec3 end = start.addVector(
                direction.xCoord * reach,
                direction.yCoord * reach,
                direction.zCoord * reach
        );

        return entity.getEntityBoundingBox().expand(0.1D, 0.1D, 0.1D).calculateIntercept(start, end) != null;
    }

    // ------------------------------------------------------------------ attacking

    /**
     * Sends a hit, if the click budget and the target's own immunity allow it.
     *
     * <p>The budget accrues per tick rather than being a millisecond timer. At 20 CPS the interval is
     * exactly one tick, so a timer could never fire more than once a tick anyway and the setting
     * would silently cap at the tick rate.</p>
     *
     * <p>At most one attack leaves per tick, and never through the target's hurt window. A second
     * swing in the same tick is discarded by the server — the first one already opened the window —
     * so sending it would add a click to the stream for no damage, which is the opposite of the
     * point of this module.</p>
     */
    private void attack(@NotNull EntityLivingBase entity) {
        final long now = System.currentTimeMillis();
        final double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());

        hitsOwed += cps / 20.0D;
        hitsOwed = Math.min(hitsOwed, 1.0D);

        if (now < nextAttack || hitsOwed < 1.0D) {
            return;
        }

        hitsOwed -= 1.0D;

        Utils.attackEntity(entity, true);
        applyHelpers();

        nextAttack = now + (long) (1000.0D / cps);
    }

    /** Fires the movement helpers for this hit. All of them are key states or flags, never packets. */
    private void applyHelpers() {
        if (wTap.isToggled()
                && wTapTicksLeft == 0
                && random.nextDouble() * 100.0D < wTapChance.getInput()) {
            final KeyBinding forward = mc.gameSettings.keyBindForward;
            KeyBinding.setKeyBindState(forward.getKeyCode(), false);
            wTapTicksLeft = (int) wTapTicks.getInput();
        }

        if (sprintReset.isToggled()
                && wTapTicksLeft == 0
                && Math.random() * 100.0D < wTapChance.getInput()
                && mc.thePlayer.movementInput.moveForward > 0.0F) {
            // Sprint cannot be forced while standing still or moving backwards — the client clears
            // the flag again in the same tick — so this only restores it when the player is actually
            // walking forward, which is the case a W-tap applies to.
            mc.thePlayer.setSprinting(true);
        }
    }

    // ------------------------------------------------------------------ teardown helpers

    private void releaseForward() {
        if (!Utils.nullCheck()) {
            return;
        }

        final KeyBinding forward = mc.gameSettings.keyBindForward;
        KeyBinding.setKeyBindState(forward.getKeyCode(), forward.isKeyDown());
    }

    /**
     * Hands the silent rotation back to the player's own aim.
     *
     * <p>A rotation set through {@link RotationHandler} persists until something replaces it, and the
     * packet builder reads it every tick. Left behind — on disable, or on the tick the target walks
     * away — it would keep sending the last aim angle forever while the camera sat somewhere else.
     * That is both visibly wrong and the most conspicuous thing this module could do.</p>
     */
    private void clearSilentRotation() {
        if (!Utils.nullCheck() || rotationMode.getInput() == ROTATION_LOCK_VIEW) {
            return;
        }

        RotationHandler.setRotationYaw(mc.thePlayer.rotationYaw);
        RotationHandler.setRotationPitch(mc.thePlayer.rotationPitch);
    }
}
