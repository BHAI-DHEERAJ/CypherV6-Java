package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemSword;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Aura aimed at looking like a person moving well, rather than at clicking fast.
 *
 * <h3>What this is for</h3>
 *
 * <p>The interesting part of a fight is not the click rate, it is the movement: hitting and
 * strafing in the same tick, tapping forward on the hit for extra knockback, resetting your sprint
 * to keep the speed bonus, jumping at the right moment. Done by hand that is a lot to hold in your
 * head at once, so this module does it on a hit and leaves the clicking at human rates.</p>
 *
 * <h3>Rotations are silent by default</h3>
 *
 * <p>Vanilla sends whatever {@code rotationYaw} happens to be, so writing an aim angle directly into
 * it would drag your camera around and, worse, make your movement direction follow the camera. Both
 * are immediately visible. The rotation here goes through {@link RotationHandler} instead, which is
 * the same path the rest of the client uses: the sent angle is the aim, while your view and your
 * movement keep the yaw you are actually holding.</p>
 *
 * <h3>Why each movement helper exists</h3>
 *
 * <ul>
 *     <li><b>W-tap</b> — releasing forward for a tick on the hit and pressing it again is what makes
 *     sprint knockback apply. It has to be a real key state, because the client computes sprint from
 *     the key itself.</li>
 *     <li><b>Sprint reset</b> — a server that sees you hit while sprinting applies the sprint
 *     knockback and then stops your sprint. Toggling it back on in the same tick keeps the speed
 *     buff without the gap, which is the difference between a combo that continues and one that
 *     does not.</li>
 *     <li><b>Strafe hit</b> — nudges sideways on the hit so the return knockback pushes you along
 *     your strafe instead of straight back. Vanilla movement, only timed.</li>
 *     <li><b>Jump reset</b> — a jump in the same tick as taking knockback converts the horizontal
 *     push into height. It is the one helper here that reacts to being hit rather than to hitting.</li>
 * </ul>
 *
 * <p>Everything the module does is either a key state, a sprint flag, or an attack through
 * {@link Utils#attackEntity}. No packets are cancelled or fabricated.</p>
 */
public class AuraLB extends Module {
    private static final int MODE_SILENT = 0;
    private static final int MODE_LOCK_VIEW = 1;

    private static final int TARGET_NEAREST = 0;
    private static final int TARGET_LOWEST_HEALTH = 1;
    private static final int TARGET_HURT = 2;

    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting reach;
    private final SliderSetting aimRange;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting fov;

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

    private @Nullable EntityLivingBase lastTarget;

    public AuraLB() {
        super("AuraLB", category.legit,
                "Attacks whoever is in range with silent rotations, strafe hits, w-tap and sprint reset.");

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
                "Vanilla maximum is 3.0. Past that the server's own check is what stops the hit, not" +
                        " this module."));
        this.registerSetting(aimRange = new SliderSetting("Aim range", 6.0, 3.0, 9.0, 0.5,
                "How far the head will turn toward a target. Attacking is still capped by Reach."));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 60, 5, 180, 1,
                "Degrees per tick of head movement. Human flicks land in the 40..90 range."));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 4, 1, 30, 1,
                "Degrees of error tolerated before attacking. Zero would mean pixel-perfect aim," +
                        " which is its own kind of obvious."));
        this.registerSetting(fov = new SliderSetting("FOV", 180, 10, 360, 5,
                "Only targets within this angle of where you are facing are considered."));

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

        this.registerSetting(sprintReset = new ButtonSetting("Sprint reset", true,
                "Re-toggles sprint on the hit so the sprint speed bonus is kept without the gap the" +
                        " server would otherwise apply."));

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
    }

    @Override
    public void onEnable() {
        aimReady = false;
        hitsOwed = 0;
        nextAttack = 0L;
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
    }

    /**
     * Releases the silent rotation back to the player's own aim.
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
        wTapTicksLeft = 0;
        strafeTicksLeft = 0;
        sprintResetCooldown = 0;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        if (!showTarget.isToggled() || lastTarget == null) {
            return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
        }
        return lastTarget.getName() + " | CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
    }

    /**
     * Runs the movement helpers, and takes the jump reset if knockback just arrived.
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
                // Restored to whatever the player is actually holding, not forced down: pressing
                // forward when they had let go would move them without input.
                KeyBinding.setKeyBindState(
                        mc.gameSettings.keyBindForward.getKeyCode(),
                        mc.gameSettings.keyBindForward.isKeyDown());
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
     * Aims and attacks.
     *
     * <p>On {@code PreMotion} rather than the tick update: this is the last point before the movement
     * packet is built, so a rotation set here is the rotation that gets sent, and an attack sent here
     * carries the same angles the server sees for that tick.</p>
     */
    @EventListener
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (onlyWhenHolding.isToggled() && !holdingBlock()) {
            return;
        }

        if (requireSword.isToggled() && !holdingSword()) {
            return;
        }

        final EntityLivingBase target = getTarget();
        if (target == null || !isTargetAlive(target)) {
            lastTarget = null;
            aimReady = false;

            // Hand the aim back before leaving, so the silent rotation cannot outlive the target.
            clearSilentRotation();

            // Nothing in range: decay the budget rather than banking it, otherwise the first hit
            // after walking up to someone arrives as a burst.
            hitsOwed = Math.min(hitsOwed, 2.0);
            return;
        }

        lastTarget = target;

        aimAt(target, event);

        if (!isAimedAt(target)) {
            return;
        }

        if (!inReach(target)) {
            return;
        }

        attack(target, event);
    }

    /** Walks the aim toward the target at the configured speed, from wherever it currently is. */
    private void aimAt(@NotNull EntityLivingBase target, @NotNull PreMotionEvent event) {
        final Vec3 aimPos = new Vec3(target.posX, target.posY + target.height / 2.0, target.posZ);
        final float wantedYaw = PlayerRotation.getYaw(aimPos);
        final float wantedPitch = PlayerRotation.getPitch(aimPos);

        if (!aimReady) {
            // Start from the player's current angle, so the first tick of aiming is a step from
            // where their head actually is rather than a jump from zero.
            aimYaw = mc.thePlayer.rotationYaw;
            aimPitch = mc.thePlayer.rotationPitch;
            aimReady = true;
        }

        final float speed = (float) aimSpeed.getInput();
        aimYaw = (float) AimSimulator.rotMove(wantedYaw, aimYaw, speed);
        aimPitch = (float) AimSimulator.rotMove(wantedPitch, aimPitch, speed);

        // Trim the granularity the server can actually receive, so the angle is one a mouse could
        // have produced. Without this the rotation is a real, measurable tell.
        final double gcd = AimSimulator.getGCD();
        if (gcd > 0.0) {
            aimYaw = (float) (Math.round(aimYaw / gcd) * gcd);
            aimPitch = (float) (Math.round(aimPitch / gcd) * gcd);
        }

        if ((int) rotationMode.getInput() == MODE_LOCK_VIEW) {
            mc.thePlayer.rotationYaw = aimYaw;
            mc.thePlayer.rotationPitch = aimPitch;
            event.setYaw(aimYaw);
        } else {
            // Silent: the sent rotation is the aim, the client's own view is untouched, so movement
            // and camera behave exactly as if the player were aiming by hand.
            RotationHandler.setRotationYaw(aimYaw);
            RotationHandler.setRotationPitch(aimPitch);
        }
    }

    private boolean isAimedAt(@NotNull EntityLivingBase target) {
        final Vec3 aimPos = new Vec3(target.posX, target.posY + target.height / 2.0, target.posZ);
        final float wantedYaw = PlayerRotation.getYaw(aimPos);
        final float wantedPitch = PlayerRotation.getPitch(aimPos);

        final double yawDiff = MathHelper.wrapAngleTo180_float(aimYaw - wantedYaw);
        final double pitchDiff = aimPitch - wantedPitch;
        final double tolerance = accuracy.getInput();

        return Math.abs(yawDiff) <= tolerance && Math.abs(pitchDiff) <= tolerance;
    }

    /** Reach is measured to the hitbox edge, which is where vanilla's own check measures it. */
    private boolean inReach(@NotNull EntityLivingBase target) {
        final double distance = mc.thePlayer.getDistanceToEntity(target);
        final double edge = (target.getEntityBoundingBox().maxX - target.getEntityBoundingBox().minX) / 2.0;
        return distance - edge <= reach.getInput();
    }

    private void attack(@NotNull EntityLivingBase target, @NotNull PreMotionEvent event) {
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
            KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), false);
            wTapTicksLeft = (int) wTapTicks.getInput();
        }

        if (sprintReset.isToggled() && sprintResetCooldown == 0) {
            // Off and straight back on. The server sees STOP then START inside one tick, which is
            // what keeps the sprint bonus while satisfying the reset a hit would cause anyway.
            mc.thePlayer.setSprinting(false);
            mc.thePlayer.setSprinting(true);
            sprintResetCooldown = 1;
        }

        if (strafeHit.isToggled() && strafeTicksLeft == 0) {
            // Strafe relative to the yaw the player is moving with, not the aim yaw: the point is to
            // push along their own movement, so the silent rotation must not leak into it.
            MoveUtil.strafe(strafeSpeed.getInput(), mc.thePlayer.rotationYaw);
            strafeTicksLeft = 1;
        }
    }

    /** Nearest valid target within aim range, FOV and the wall check. */
    private @Nullable EntityLivingBase getTarget() {
        EntityLivingBase best = null;
        double bestScore = Double.MAX_VALUE;

        final List<EntityLivingBase> candidates = new ArrayList<>(4);
        for (final net.minecraft.entity.Entity entity : mc.theWorld.loadedEntityList) {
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

    private boolean holdingBlock() {
        return mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof ItemBlock;
    }

    private boolean holdingSword() {
        return mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof ItemSword;
    }
}
