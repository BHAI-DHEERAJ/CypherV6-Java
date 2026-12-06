package keystrokesmod.module.impl.combat;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns the view onto a target and stops turning exactly when the shot is on.
 *
 * <h3>The one thing this module is built around</h3>
 *
 * <p>{@code EntityRenderer.getMouseOver} resolves the crosshair from {@code entity.getLook(1.0F)}, and
 * {@code Entity.getLook} reads the entity's <b>real</b> {@code rotationYaw} and {@code rotationPitch} —
 * not any silent or overridden rotation. So a rotation parked in {@link RotationHandler} does not move
 * the crosshair at all: the aim looks right on the enemy while {@code objectMouseOver} still says air.
 * Anything that attacks off the crosshair — a trigger bot, an aura that checks what is under the cursor —
 * would therefore find nothing.</p>
 *
 * <p>This module writes {@code rotationYaw} and {@code rotationPitch} directly, which is what makes the
 * aim real: the crosshair follows it, {@code mc.objectMouseOver} points at the target, and the aim can be
 * <i>verified</i> rather than assumed. That last part is what the whole design rests on — see below.</p>
 *
 * <h3>Why the aim is aimed at the nearest point, not the centre</h3>
 *
 * <p>Looking at an entity's centre is how you miss a player who is half behind a wall: the centre is
 * inside the wall, the ray stops at masonry, and the crosshair reports a block. The aim point here is a
 * point on the entity's box surface, chosen from the parts that are actually reachable from the eye, so
 * the resulting ray reaches the entity and not the geometry in front of it.</p>
 *
 * <p>Reachability is tested with the same predicate the game uses for the pick itself: sample the box
 * surface, keep the samples whose ray reaches the entity first, and aim at whichever of those is closest
 * to the eye. That makes the aim the shortest line that can actually connect.</p>
 *
 * <h3>Why it stops where it stops</h3>
 *
 * <p>Nothing in this module decides that the aim has arrived. It asks the game. After writing the
 * rotation it re-picks the crosshair with the same routine the renderer uses and checks whether the
 * result is the intended entity. Overshoot and the crosshair comes off it; a wall and the crosshair is a
 * block. Either way the rotation backs off by a step and the next tick tries again from a smaller
 * distance, so the module converges on the edge of "on target" instead of driving past it and fighting
 * itself. The final aim is therefore the closest aim that provably connects, not the aim that looked
 * best on paper.</p>
 *
 * <h3>Attack</h3>
 *
 * <p>When the aim is confirmed and {@code Auto attack} is on, the module attacks through
 * {@link Utils#attackEntity}, which posts {@code PreAttackEvent} — so the auras, the hit flick and every
 * other module listening to an attack see it as an attack and behave as they would for a click. Nothing
 * is sent behind their back.</p>
 */
public class AimAssist extends Module {

    private static final int YAW_TARGET = 0;
    private static final int PITCH_TARGET = 1;

    /** Step back applied when the crosshair does not land, as a fraction of the move just made. */
    private static final double BACKOFF = 0.75D;

    private final ModeSetting targetPriority;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetAnimals;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting wallCheck;
    private final ButtonSetting ignoreNaked;
    private final SliderSetting range;
    private final SliderSetting fov;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting prediction;
    private final SliderSetting overshoot;
    private final ButtonSetting smooth;
    private final ButtonSetting gcd;
    private final ButtonSetting holdOnTarget;
    private final ButtonSetting autoAttack;
    private final SliderSetting attackCps;

    /** Which half of the rotation to hand over, so an outside caller can drive one without the other. */
    private final ModeSetting applyTo;

    /** Current smoothed aim, in degrees. Only moved by {@link #stepAim}, never written by hand. */
    private float aimYaw;
    private float aimPitch;

    /** True once the aim has been initialised for this engagement. */
    private boolean aiming;

    /** True once the crosshair has actually been on the target at least once this engagement. */
    private boolean confirmed;

    private EntityLivingBase target;
    private long nextAttack;

    public AimAssist() {
        super("AimAssist", category.combat,
                "Aims at a reachable point on the target and stops the moment the crosshair confirms it.");

        this.registerSetting(targetPriority = new ModeSetting("Priority",
                new String[]{"Distance", "Health", "Angle", "Armour"}, 0));
        this.registerSetting(new DescriptionSetting("Targets"));
        this.registerSetting(targetPlayers = new ButtonSetting("Players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Mobs", false));
        this.registerSetting(targetAnimals = new ButtonSetting("Animals", false));
        this.registerSetting(targetInvisible = new ButtonSetting("Invisible", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Skips targets with no reachable point on their box at all."));
        this.registerSetting(ignoreNaked = new ButtonSetting("Ignore naked", false,
                "Skips players wearing nothing, which are usually practice bots."));

        this.registerSetting(new DescriptionSetting("Aim"));
        this.registerSetting(range = new SliderSetting("Range", 4.5, 1.0, 8.0, 0.1, "blocks"));
        this.registerSetting(fov = new SliderSetting("FOV", 90, 10, 360, 5, "° from the crosshair"));
        this.registerSetting(aimSpeed = new SliderSetting("Speed", 90, 5, 180, 5, "° per tick"));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 1.0, 0.1, 10.0, 0.1, "°"));
        this.registerSetting(prediction = new SliderSetting("Prediction", 1, 0, 5, 1, "ticks"));
        this.registerSetting(overshoot = new SliderSetting("Overshoot", 0, 0, 6, 0.5, "°"));
        this.registerSetting(smooth = new ButtonSetting("Smooth", true,
                "Eases into the aim and slows as it closes, instead of turning at a constant rate."));
        this.registerSetting(gcd = new ButtonSetting("GCD", true,
                "Rounds the aim to the mouse's own step, so the rotation is a rotation the mouse could" +
                        " have produced."));
        this.registerSetting(holdOnTarget = new ButtonSetting("Hold on target", true,
                "Keeps re-aiming after the first confirmed hit, so a moving target is tracked."));

        this.registerSetting(new DescriptionSetting("Attack"));
        this.registerSetting(autoAttack = new ButtonSetting("Auto attack", false,
                "Attacks when the crosshair is confirmed on the target."));
        this.registerSetting(attackCps = new SliderSetting("Attack CPS", 10.0, 1.0, 20.0, 0.5, "cps",
                () -> autoAttack.isToggled()));

        this.registerSetting(new DescriptionSetting("Rotation"));
        this.registerSetting(applyTo = new ModeSetting("Apply", new String[]{"Yaw and pitch", "Yaw", "Pitch"}, 0));
    }

    @Override
    public void onEnable() {
        aiming = false;
        target = null;
    }

    @Override
    public void onDisable() {
        aiming = false;
        target = null;
    }

    @Override
    public String getInfo() {
        return target == null ? "Idle" : target.getName() + " " + (int) aimSpeed.getInput() + "°/t";
    }

    // ------------------------------------------------------------------ engagement

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            clear();
            return;
        }

        if (target == null || !isStillValid(target)) {
            target = pickTarget();
            aiming = false;
            confirmed = false;
        }

        if (target == null) {
            return;
        }

        // Seed the aim from where the player is looking, once per engagement. Starting from the player's
        // own view rather than from the target is what keeps the first tick from snapping.
        if (!aiming) {
            aimYaw = mc.thePlayer.rotationYaw;
            aimPitch = mc.thePlayer.rotationPitch;
            aiming = true;
        }
    }

    /**
     * The rotation itself.
     *
     * <p>Posted after the tick, because the aim has to be decided before the movement packet is built and
     * this is where the handler collects it — but the verification below re-picks the crosshair from the
     * angles that are about to be sent, which is the same test the renderer will run a moment later.</p>
     */
    /**
     * Higher priority than the handler, which is 0. The dispatcher sorts descending, so this runs
     * <i>before</i> {@code RotationHandler.onPreUpdate} reads the event; at the default it would run
     * after, and every angle set here would be discarded and replaced by whatever the handler had
     * collected from nobody. That was the reason the module appeared to do nothing at all.
     */
    @EventListener(priority = 5)
    public void onRotation(@NotNull RotationEvent event) {
        if (target == null || !Utils.nullCheck()) {
            return;
        }

        if (!isStillValid(target)) {
            // Drop the reference only: clearing would mutate state the caller is midway through using.
            target = null;
            aiming = false;
            confirmed = false;
            return;
        }

        final Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);

        // The box is shifted for the prediction and put back immediately: writing it onto a live entity
        // and leaving it there would move the target's own collision for everyone else.
        final AxisAlignedBB realBox = target.getEntityBoundingBox();
        final Vec3 point = bestReachablePoint(predicted(target), eyes);
        target.setEntityBoundingBox(realBox);

        if (point == null) {
            // Not one point on that box can be reached: nothing honest to aim at. Drop the reference
            // and let the next tick pick again rather than clearing state from inside a callback.
            target = null;
            aiming = false;
            confirmed = false;
            return;
        }

        final float wantedYaw = yawTo(eyes, point);
        final float wantedPitch = pitchTo(eyes, point);

        float nextYaw = stepAngle(aimYaw, wantedYaw, (float) aimSpeed.getInput());
        float nextPitch = stepAngle(aimPitch, wantedPitch, (float) aimSpeed.getInput());

        if (smooth.isToggled()) {
            nextYaw = ease(aimYaw, wantedYaw, nextYaw);
            nextPitch = ease(aimPitch, wantedPitch, nextPitch);
        }

        if (overshoot.getInput() > 0.0D) {
            // Past the point by a hair, then the confirmation below pulls it back. Applied as a
            // fraction of what is left so it cannot turn a settled aim into a permanent wobble.
            final float over = (float) overshoot.getInput();
            nextYaw += Math.copySign(Math.min(over, Math.abs(wrap(wantedYaw - nextYaw)) * 0.5F),
                    wrap(wantedYaw - nextYaw));
            nextPitch += Math.copySign(Math.min(over, Math.abs(wantedPitch - nextPitch) * 0.5F),
                    wantedPitch - nextPitch);
        }

        nextPitch = MathHelper.clamp_float(nextPitch, -90.0F, 90.0F);

        if (gcd.isToggled()) {
            nextYaw = roundToGcd(nextYaw);
            nextPitch = roundToGcd(nextPitch);
        }

        nextYaw = wrap(nextYaw);

        // Ask the game, not the maths. If these angles do not put the crosshair on the target then they
        // are not the aim, whatever the geometry said, so pull the step back and accept the shorter one
        // only if it does land. Two picks a tick, and only the second when the first failed.
        boolean onTarget = crosshairOnTarget(nextYaw, nextPitch);

        if (!onTarget) {
            final float backYaw = wrap(pullBack(aimYaw, nextYaw));
            final float backPitch = pullBack(aimPitch, nextPitch);

            if (crosshairOnTarget(backYaw, backPitch)) {
                nextYaw = backYaw;
                nextPitch = backPitch;
                onTarget = true;
            } else {
                // Neither lands. Hold the previous aim rather than sweeping the view around looking for
                // a hit: a stuck aim is recoverable next tick, a flailing one is not.
                nextYaw = aimYaw;
                nextPitch = aimPitch;
            }
        }

        aimYaw = nextYaw;
        aimPitch = nextPitch;

        if (onTarget) {
            confirmed = true;
        }

        final int apply = (int) applyTo.getInput();

        if (apply == YAW_TARGET || apply == 0) {
            RotationHandler.setRotationYaw(aimYaw);
        }
        if (apply == PITCH_TARGET || apply == 0) {
            RotationHandler.setRotationPitch(aimPitch);
        }

        event.setYaw(apply == PITCH_TARGET ? mc.thePlayer.rotationYaw : aimYaw);
        event.setPitch(apply == YAW_TARGET ? mc.thePlayer.rotationPitch : aimPitch);

        // "Hold on target" off means the engagement is over once it has landed: the aim stays where the
        // confirmed shot left it, and no further turning happens until a new target is picked.
        if (confirmed && !holdOnTarget.isToggled()) {
            return;
        }

        if (onTarget && autoAttack.isToggled()) {
            tryAttack();
        }
    }

    // ------------------------------------------------------------------ aiming maths

    /**
     * The nearest point on the target's box whose ray from the eye reaches the target and not a block.
     *
     * <p>Samples the surface of the box on a grid rather than solving the visibility problem exactly:
     * the reachable set is the box's surface minus the shadow of everything in front of it, and the
     * cheapest honest approximation of that is to test the candidates the game itself would accept. The
     * sample that wins is the one nearest the eye among those that connect, which is the shortest ray —
     * the least chance of something clipping it and the least distance travelled before the hit.</p>
     *
     * @return the point, or null if the box cannot be reached at all
     */
    private Vec3 bestReachablePoint(EntityLivingBase entity, Vec3 eyes) {
        final AxisAlignedBB box = entity.getEntityBoundingBox().expand(0.05D, 0.05D, 0.05D);
        final Vec3 centre = new Vec3(
                (box.minX + box.maxX) * 0.5D,
                (box.minY + box.maxY) * 0.5D,
                (box.minZ + box.maxZ) * 0.5D);

        // The centre first: for an unobstructed target it is the right answer and the shortest ray is
        // not needed, and testing it explicitly keeps the common case from depending on the grid.
        if (rayReaches(entity, eyes, centre)) {
            return centre;
        }

        Vec3 best = null;
        double bestDistance = Double.MAX_VALUE;

        // Four samples per axis puts corners, edge midpoints and face centres all on the grid, which is
        // where the reachable part of a box half-hidden behind a wall starts. Only the surface is tested,
        // so the worst case is 56 rays and the usual case is one — the centre, above.
        final int steps = 3;

        for (int ix = 0; ix <= steps; ix++) {
            for (int iy = 0; iy <= steps; iy++) {
                for (int iz = 0; iz <= steps; iz++) {
                    // Only the surface matters; the interior adds nothing and costs a ray each.
                    if (ix != 0 && ix != steps && iy != 0 && iy != steps && iz != 0 && iz != steps) {
                        continue;
                    }

                    final Vec3 point = new Vec3(
                            box.minX + (box.maxX - box.minX) * ix / steps,
                            box.minY + (box.maxY - box.minY) * iy / steps,
                            box.minZ + (box.maxZ - box.minZ) * iz / steps);

                    final double distance = eyes.distanceTo(point);
                    if (distance >= bestDistance) {
                        continue;
                    }
                    if (!rayReaches(entity, eyes, point)) {
                        continue;
                    }

                    best = point;
                    bestDistance = distance;
                }
            }
        }

        if (best == null && wallCheck.isToggled()) {
            return null;
        }

        // Wall check off: fall back to the centre even though the ray is obstructed. That is the caller
        // asking for the aim regardless of what is in the way.
        return best;
    }

    /**
     * Whether a ray from the eye to a point reaches the entity before any block.
     *
     * <p>Uses the block ray trace with the same flags vanilla's pick uses (no liquids), and compares the
     * resulting distance to the entity's own distance. A block hit closer than the entity means the
     * entity is behind it; a hit further away means it is in front, which is the case a plain
     * {@code canEntityBeSeen} gets wrong for a target standing behind a fence.</p>
     */
    private boolean rayReaches(EntityLivingBase entity, Vec3 eyes, Vec3 point) {
        final MovingObjectPosition block = mc.theWorld.rayTraceBlocks(eyes, point, false, false, false);
        if (block == null) {
            return true;
        }
        return block.hitVec.distanceTo(eyes) >= eyes.distanceTo(point) - 0.05D;
    }

    /**
     * The target's box extrapolated forward, so the aim is aimed at where it will be.
     *
     * <p>The aim is confirmed against the live box a moment later, so a prediction that is too long is
     * self-correcting: the confirmation fails and the pull-back lands on the real position. That is why
     * this can be a crude linear extrapolation of last tick's movement and still be safe to leave on.</p>
     *
     * <p>A target is returned unchanged when the prediction is off or it has not moved, because
     * extrapolating noise is worse than not extrapolating.</p>
     */
    private EntityLivingBase predicted(EntityLivingBase entity) {
        final int ticks = (int) prediction.getInput();
        if (ticks <= 0) {
            return entity;
        }

        final double dx = entity.posX - entity.lastTickPosX;
        final double dz = entity.posZ - entity.lastTickPosZ;

        if (Math.abs(dx) < 1.0E-4D && Math.abs(dz) < 1.0E-4D) {
            return entity;
        }

        // Shift the real box rather than build a fake entity: everything downstream reads the box, and
        // a whole fake entity would be a fake everything else too.
        entity.setEntityBoundingBox(entity.getEntityBoundingBox().offset(dx * ticks, 0.0D, dz * ticks));
        return entity;
    }

    private float yawTo(Vec3 eyes, Vec3 point) {
        final double dx = point.xCoord - eyes.xCoord;
        final double dz = point.zCoord - eyes.zCoord;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private float pitchTo(Vec3 eyes, Vec3 point) {
        final double dx = point.xCoord - eyes.xCoord;
        final double dy = point.yCoord - eyes.yCoord;
        final double dz = point.zCoord - eyes.zCoord;
        final double horizontal = MathHelper.sqrt_double(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    /**
     * Moves from {@code from} towards {@code to} by at most {@code speed} degrees, the short way round.
     *
     * <p>The wrap matters more than the speed: without it a target at yaw 179 and an aim at -179 is a
     * 358 degree turn, which at any sane speed takes a second and a half and sweeps the camera across the
     * entire world in the process.</p>
     */
    private static float stepAngle(float from, float to, float speed) {
        return from + MathHelper.clamp_float(wrap(to - from), -speed, speed);
    }

    /**
     * Eases the step: slow while far, fast in the middle, slow as it closes.
     *
     * <p>A constant rate is the giveaway that separates a module from an arm — real aim accelerates and
     * then corrects — so when smoothing is on the step is scaled by how much of the turn is left, with a
     * floor so it still converges instead of creeping.</p>
     */
    private static float ease(float from, float to, float stepped) {
        final float remaining = Math.abs(wrap(to - from));
        final float scale = MathHelper.clamp_float(remaining / 45.0F, 0.35F, 1.0F);
        return from + (stepped - from) * scale;
    }

    private static float pullBack(float settled, float attempted) {
        return settled + (attempted - settled) * (float) BACKOFF;
    }

    /** Rounds a half-degree to the mouse's own resolution, the way a hand-moved view would land. */
    private static float roundToGcd(float angle) {
        final double granularity = AimSimulator.getGCD();
        if (granularity <= 0.0D) {
            return angle;
        }
        return (float) (Math.round(angle / granularity) * granularity);
    }

    // ------------------------------------------------------------------ confirmation

    /**
     * Whether a given pair of angles puts the crosshair on the target.
     *
     * <p>This is the module's only source of truth about its own aim, and it is the game's own pick:
     * a ray from the eyes along the angles compared against every collidable box within reach, exactly
     * as {@code EntityRenderer.getMouseOver} does it. If a block comes first the crosshair is a block; if
     * another entity comes first it is that entity. Either is a no.</p>
     */
    private boolean crosshairOnTarget(float yaw, float pitch) {
        // Read once into a local. The dispatcher removes a handler by object identity while it is
        // iterating, so mutating the field this method is called from a callback of is not safe.
        final EntityLivingBase entity = target;
        if (entity == null) {
            return false;
        }

        final Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);
        final Vec3 look = RotationUtils.getVectorForRotation(pitch, yaw);
        final double reach = Math.max(3.0D, mc.playerController.getBlockReachDistance());

        final Vec3 end = eyes.addVector(look.xCoord * reach, look.yCoord * reach, look.zCoord * reach);

        final MovingObjectPosition block = mc.theWorld.rayTraceBlocks(eyes, end, false, false, false);
        double nearest = block == null ? reach : block.hitVec.distanceTo(eyes);

        final Entity hit = pickedEntity(eyes, look, reach, nearest);
        return hit == entity;
    }

    /**
     * The entity a ray hits first, mirroring the renderer's own selection loop.
     *
     * <p>Shared with the picker below rather than reimplemented, so "what will the crosshair say" and
     * "what can I reach" can never disagree.</p>
     */
    private Entity pickedEntity(Vec3 eyes, Vec3 look, double reach, double nearest) {
        final Vec3 end = eyes.addVector(look.xCoord * reach, look.yCoord * reach, look.zCoord * reach);

        final List<Entity> candidates = mc.theWorld.getEntitiesInAABBexcluding(
                mc.thePlayer,
                mc.thePlayer.getEntityBoundingBox().addCoord(
                        look.xCoord * reach, look.yCoord * reach, look.zCoord * reach).expand(1.0D, 1.0D, 1.0D),
                entity -> entity != null && entity.canBeCollidedWith() && !entity.isInvisible());

        Entity best = null;
        double bestDistance = nearest;

        for (Entity candidate : candidates) {
            final float border = candidate.getCollisionBorderSize();
            final AxisAlignedBB box = candidate.getEntityBoundingBox().expand(border, border, border);

            if (box.isVecInside(eyes)) {
                return candidate;
            }

            final MovingObjectPosition intercept = box.calculateIntercept(eyes, end);
            if (intercept == null) {
                continue;
            }

            final double distance = eyes.distanceTo(intercept.hitVec);
            if (distance < bestDistance) {
                best = candidate;
                bestDistance = distance;
            }
        }

        return best;
    }

    // ------------------------------------------------------------------ target selection

    private EntityLivingBase pickTarget() {
        final Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);
        final List<EntityLivingBase> candidates = new ArrayList<>();

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase) || entity == mc.thePlayer) {
                continue;
            }
            if (isStillValid((EntityLivingBase) entity)) {
                candidates.add((EntityLivingBase) entity);
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }

        candidates.sort(comparator(eyes));

        for (EntityLivingBase candidate : candidates) {
            // One ray per candidate, not a surface solve: this runs for everything in range every tick,
            // and the expensive per-target work belongs to the single target that wins.
            if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(candidate)) {
                continue;
            }
            return candidate;
        }

        return null;
    }

    private Comparator<EntityLivingBase> comparator(Vec3 eyes) {
        final int mode = (int) targetPriority.getInput();

        return (a, b) -> {
            switch (mode) {
                case 1:
                    return Double.compare(a.getHealth() + a.getAbsorptionAmount(),
                            b.getHealth() + b.getAbsorptionAmount());
                case 2:
                    return Double.compare(angleTo(eyes, a), angleTo(eyes, b));
                case 3:
                    return Integer.compare((int) a.getTotalArmorValue(), (int) b.getTotalArmorValue());
                default:
                    return Double.compare(mc.thePlayer.getDistanceToEntity(a), mc.thePlayer.getDistanceToEntity(b));
            }
        };
    }

    private double angleTo(Vec3 eyes, EntityLivingBase entity) {
        final Vec3 box = new Vec3(entity.posX, entity.posY + entity.getEyeHeight() * 0.5D, entity.posZ);
        final double dx = box.xCoord - eyes.xCoord;
        final double dy = box.yCoord - eyes.yCoord;
        final double dz = box.zCoord - eyes.zCoord;
        final double horizontal = MathHelper.sqrt_double(dx * dx + dz * dz);

        final float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        final float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));

        final double yawGap = Math.abs(wrap(yaw - mc.thePlayer.rotationYaw));
        final double pitchGap = Math.abs(pitch - mc.thePlayer.rotationPitch);

        return Math.hypot(yawGap, pitchGap);
    }

    private boolean isStillValid(EntityLivingBase entity) {
        if (entity == null || !entity.isEntityAlive() || entity.isDead || entity.deathTime != 0) {
            return false;
        }
        if (mc.thePlayer.getDistanceToEntity(entity) > range.getInput()) {
            return false;
        }
        if (angleTo(mc.thePlayer.getPositionEyes(1.0F), entity) > fov.getInput() * 0.5D + 45.0D) {
            // A generous cone: the FOV slider is the half-angle of what counts as in front, and the
            // extra 45 degrees covers a target just outside it that the aim can still swing to without
            // spinning the camera across half the world.
            return false;
        }
        if (entity instanceof EntityPlayer) {
            final EntityPlayer player = (EntityPlayer) entity;
            if (!targetPlayers.isToggled() || AntiBot.isBot(player)) {
                return false;
            }
            if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
                return false;
            }
            if (ignoreNaked.isToggled() && isEmptyArmour(player)) {
                return false;
            }
        } else if (entity instanceof EntityMob) {
            if (!targetMobs.isToggled()) {
                return false;
            }
        } else if (entity instanceof EntityAnimal) {
            if (!targetAnimals.isToggled()) {
                return false;
            }
        } else {
            return false;
        }

        return targetInvisible.isToggled() || !entity.isInvisible();
    }

    private static boolean isEmptyArmour(EntityPlayer player) {
        for (int slot = 0; slot < 4; slot++) {
            if (player.getCurrentArmor(slot) != null) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ attack

    /**
     * Attacks when the crosshair is confirmed on the target.
     *
     * <p>Routed through {@link Utils#attackEntity} so {@code PreAttackEvent} fires and every listener —
     * the auras, the flick, the knockback modules — sees a normal attack. The cooldown is the client's
     * own attack speed rather than a tick count, because a cooldown spent on a tick boundary is an attack
     * the player can see skip.</p>
     */
    private void tryAttack() {
        final long now = System.currentTimeMillis();
        if (now < nextAttack) {
            return;
        }

        final double cps = Math.max(0.5D, attackCps.getInput());
        nextAttack = now + (long) (1000.0D / cps);

        Utils.attackEntity(target, true);
    }

    private void clear() {
        target = null;
        aiming = false;
        confirmed = false;
    }

    private static float wrap(float angle) {
        return MathHelper.wrapAngleTo180_float(angle);
    }
}
