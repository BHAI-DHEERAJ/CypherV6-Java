package keystrokesmod.module.impl.combat;

import keystrokesmod.event.player.MoveInputEvent;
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
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Turns your aim just before the hit lands, so the opponent is knocked to the side instead of straight back.
 *
 * <h3>Why the aim decides the knockback</h3>
 *
 * <p>Knockback is not a property of the hit, it is a property of the attacker's facing. The server applies it
 * in {@code EntityPlayer.attackTargetEntityWithCurrentItem}, and the only thing deciding direction is this
 * line:</p>
 *
 * <pre>
 * targetEntity.addVelocity(-sin(attacker.rotationYaw) * i * 0.5, 0.1, cos(attacker.rotationYaw) * i * 0.5)
 * </pre>
 *
 * <p>Two consequences follow, and the module is built entirely on them. The direction is the attacker's yaw
 * when the attack is processed — not the target's position, and not the angle the damage came from. And the
 * {@code rotationYaw} read there is the yaw of the last movement packet the server received, because that is
 * the only copy the server has.</p>
 *
 * <p>So a rotation sent before the attack decides where the victim travels. Face the target so the hit lands,
 * then displace the yaw by a fixed angle, and the knockback leaves at that angle. It is purely positional:
 * the velocity magnitude is untouched and the reach is unchanged. It does not hit harder, further, or more
 * often, and the module does not touch the target's own velocity — the server derives that from your yaw.</p>
 *
 * <h3>The order the client actually ticks in</h3>
 *
 * <p>This is the part that makes or breaks the module, and it is not the order one would expect:</p>
 *
 * <ol>
 *     <li>{@code Minecraft.runTick} processes the queued attack first: {@code clickMouse} runs
 *     {@code attackEntity}, which sends the {@code C02PacketUseEntity}.</li>
 *     <li>{@code World.updateEntities} runs afterwards in the same tick, which is where the player's
 *     {@code onUpdate} fires, and therefore where {@link PreUpdateEvent} and {@link PreMotionEvent} happen.</li>
 *     <li>The crosshair raycast runs later still, in the render pass.</li>
 * </ol>
 *
 * <p>The rotation published at step 2 is what the server holds when it processes the attack sent at step 1 of
 * the <i>next</i> tick. A rotation written on one tick therefore shapes the knockback of the next click,
 * which is why holding the mouse displaces every hit rather than every other one.</p>
 *
 * <h3>Why the rotation is relative to your aim, not to the target</h3>
 *
 * <p>The obvious implementation aims at the opponent and then adds the angle. That is wrong for this module,
 * for two reasons. It hides your aim — the player can no longer aim high, low, or ahead, and the result is an
 * aura wearing the name of a displacement. And it makes the displacement depend on a target lock, so it is
 * active whenever anyone is near rather than when you are actually swinging at them.</p>
 *
 * <p>Instead the yaw is your own yaw plus the offset, and your pitch is left completely alone. The module only
 * ever nudges the direction you were already hitting in, which is what the technique is. If your aim is not on
 * the opponent's box there is no window to displace inside, and nothing happens.</p>
 *
 * <h3>The limit that shapes the whole design</h3>
 *
 * <p>An offset only helps if the click still lands, and the click is resolved by a raycast from the rotation
 * this module writes. The angular width of an opponent's hit box is small and shrinks with range: about
 * twenty-two degrees at one block, eleven at two, and seven and a half at three. So a ninety degree request
 * cannot be applied at fight range without missing entirely.</p>
 *
 * <p>Every offset is therefore fitted to the box rather than applied blindly. The corners of the victim's
 * bounding box, grown by vanilla's 0.1 collision border, are turned into the range of yaw offsets that still
 * land, relative to your current aim, and the largest offset inside that range is used. A partially displaced
 * hit beats a missed one, and the angle actually applied is what the module reports — reporting the request
 * would show a number that is never true.</p>
 *
 * <h3>Real rotation, the way GigaLB does it</h3>
 *
 * <p>The rotation is applied exactly as {@code GigaLB} applies its placement rotation: the yaw goes to
 * {@code RotationHandler}, is published on the movement packet, and with <i>Visible</i> on it is also written
 * to the player's own {@code rotationYaw} so the camera turns with the server. {@code prevRotationYaw} is
 * written alongside it, so the renderer does not interpolate the camera in from the old angle and lag the hit
 * by a frame.</p>
 *
 * <p>Because the offset is added to whatever the player is already looking at, the camera stays under their
 * control: they can keep aiming through it, and when the displacement stops the last added angle is subtracted
 * back out. That subtraction happens at the top of every tick, before the aim is read — without it, each tick
 * would add a fresh offset on top of the one already in the camera and the view would walk round on its own.
 * Undoing and re-applying inside a single tick is invisible, since the render happens after both.</p>
 */
public class KBDisplacement extends Module {
    private static final String[] MODES = new String[]{"Side", "Diagonal", "Behind", "Custom"};

    private static final String[] SIDES = new String[]{"Left", "Right"};

    /** Offset per mode, in degrees. The sign comes from the side setting. */
    private static final float[] MODE_ANGLE = new float[]{90.0F, 45.0F, 180.0F, 135.0F};

    /** Vanilla's {@code Entity.getCollisionBorderSize()}, the slack already on every hit box. */
    private static final float BORDER = 0.1F;

    /** Half a degree: fine enough that the fitted offset hugs the window instead of sitting inside it. */
    private static final float FIT_STEP = 0.5F;

    /** How far off your aim an opponent may sit and still be the one you are swinging at. */
    private static final float CONE = 16.0F;

    private final ModeSetting mode;
    private final ModeSetting side;
    private final SliderSetting angle;
    private final ButtonSetting visible;
    private final ButtonSetting moveFix;
    private final ButtonSetting hitCheck;
    private final SliderSetting tolerance;
    private final ButtonSetting lineOfSight;
    private final ButtonSetting onlyPlayers;
    private final ButtonSetting onlySprinting;
    private final SliderSetting range;

    /** True while this module is currently adding an offset to your aim. */
    private boolean active;

    /** The yaw being sent, already displaced. */
    private float aimYaw;

    /** The pitch being sent. Always the player's own; held only so the publish is one call. */
    private float aimPitch;

    /** The camera yaw before the offset was added. The move fix needs it to know the intended heading. */
    private float viewYaw;

    /** The offset currently added to the camera, so it can be subtracted back out exactly. */
    private float injectedOffset;

    /** The offset last applied, in degrees, for the info line. */
    private float appliedOffset;

    /** Id of the entity the offset was fitted against. Reporting only. */
    private int targetId = -1;

    public KBDisplacement() {
        super("KBDisplacement", category.combat,
                "Turns your aim before the hit lands, so the opponent is knocked sideways instead of back.");
        this.registerSetting(mode = new ModeSetting("Mode", MODES, 0,
                "Side: 90 degrees across the opponent\n" +
                        "Diagonal: 45 degrees, the least likely to drop a hit\n" +
                        "Behind: reverses the knockback, pulling them toward you\n" +
                        "Custom: the angle slider below"));
        this.registerSetting(side = new ModeSetting("Side", SIDES, 0,
                "Which way the knockback goes. Left turns counter-clockwise on the compass."));
        this.registerSetting(angle = new SliderSetting("Angle", 90.0, 10.0, 180.0, 1.0,
                "Displacement in degrees. Used by Custom."));
        this.registerSetting(visible = new ButtonSetting("Visible", true,
                "Turn the camera with the server, like GigaLB. Off keeps your screen still and still sends " +
                        "the rotation."));
        this.registerSetting(moveFix = new ButtonSetting("Move fix", true,
                "Silent only. Keeps WASD pointing where you are looking, since without the camera turning " +
                        "vanilla would walk you along the sent rotation instead."));
        this.registerSetting(hitCheck = new ButtonSetting("Hit check", true,
                "Fit the offset to the opponent's hit box so the click still lands. Turning this off sends " +
                        "the full angle and drops hits that a box this small cannot take."));
        this.registerSetting(tolerance = new SliderSetting("Tolerance", 0.0, -10.0, 10.0, 0.5,
                "How far the fitted window may extend past the box. Hit check only."));
        this.registerSetting(lineOfSight = new ButtonSetting("Line of sight", true,
                "Do not displace when the displaced aim would be looking into a wall."));
        this.registerSetting(onlyPlayers = new ButtonSetting("Only players", false,
                "Skip mobs, so environmental knockback is never touched."));
        this.registerSetting(onlySprinting = new ButtonSetting("Only sprinting", false,
                "Displace only on a sprint hit, where the knockback is strongest."));
        this.registerSetting(range = new SliderSetting("Range", 3.0, 1.0, 6.0, 0.1,
                "Reach used to find the opponent you are swinging at. Vanilla is 3."));
    }

    @Override
    public void onEnable() {
        active = false;
        injectedOffset = 0.0F;
        appliedOffset = 0.0F;
        targetId = -1;
    }

    /**
     * Hands the aim back.
     *
     * <p>On disable the injected angle is subtracted rather than the camera being zeroed: zero is a compass
     * direction, and writing it would spin the player to face north.</p>
     */
    @Override
    public void onDisable() {
        undoInjection();
        deactivate();
        injectedOffset = 0.0F;
        active = false;
    }

    @Override
    public String getInfo() {
        final String label = MODES[(int) mode.getInput()] + " " + SIDES[(int) side.getInput()];
        if (!active) {
            return label;
        }
        final String offset = String.format("%.1f", Math.abs(appliedOffset));
        return label + " " + offset + "\u00B0";
    }

    /**
     * Decides this tick's offset and publishes it.
     *
     * <p>Priority 1: ahead of every other module that publishes a rotation, so whatever is set here is what
     * the rest of the tick reads.</p>
     */
    @EventListener(priority = 1)
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        // Whatever the previous tick added is taken back out first. The aim read below has to be the
        // player's own: reading a camera that already carries last tick's offset would add a fresh offset on
        // top of it every tick, and the view would walk round on its own. Undoing and re-applying inside one
        // tick is invisible, because the render happens after both.
        undoInjection();

        if (!Utils.nullCheck() || mc.currentScreen != null) {
            deactivate();
            return;
        }

        // The player's own aim, read before anything is written this tick. Everything below is relative to
        // it, which is what keeps the module a nudge rather than a target lock.
        viewYaw = mc.thePlayer.rotationYaw;
        final float viewPitch = mc.thePlayer.rotationPitch;

        final EntityLivingBase target = resolveTarget(viewYaw);
        if (target == null
                || (onlyPlayers.isToggled() && !(target instanceof EntityPlayer))
                || (onlySprinting.isToggled() && !mc.thePlayer.isSprinting())) {
            deactivate();
            return;
        }

        final float requested = signedOffset();
        final float fitted = hitCheck.isToggled()
                ? fit(yawWindow(target, viewYaw), requested)
                : requested;

        // Zero means there is no offset that both goes the requested way and still lands. Your aim is
        // either off the box or already as far to one side as the box allows, so there is nothing to add.
        if (fitted == 0.0F) {
            deactivate();
            return;
        }

        final float displaced = RotationUtils.normalize(viewYaw + fitted);
        if (lineOfSight.isToggled() && !hasSight(displaced, viewPitch)) {
            // The displaced ray is in a wall. The straight aim is the hit that is otherwise happening, so
            // send that: refusing to displace costs the displacement on this tick, not the hit.
            deactivate();
            return;
        }

        aimYaw = displaced;
        aimPitch = viewPitch;
        appliedOffset = fitted;
        targetId = target.getEntityId();
        active = true;
        injectedOffset = fitted;

        publish();
    }

    /**
     * Publishes the aim on the packet that decides the knockback direction.
     *
     * <p>This is the line the module exists for: {@code rotationYaw} on this packet is the value the server
     * reads in {@code attackTargetEntityWithCurrentItem}. It is set explicitly rather than left to
     * {@code RotationHandler} retaining it, so the behaviour does not depend on a shared field being kept in
     * step by something else.</p>
     */
    @EventListener
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (!active) {
            return;
        }
        event.setYaw(aimYaw);
        event.setPitch(aimPitch);
    }

    /**
     * Remaps WASD in silent mode, where the camera and the sent rotation disagree.
     *
     * <p>Vanilla builds the movement vector from {@code rotationYaw}. In visible mode this module writes the
     * camera, so the two agree and nothing is needed. In silent mode the camera stays on the player's aim
     * while the packet carries the displaced yaw, so vanilla would walk the player along the displacement.
     * The intended world heading is taken from the camera yaw, and the nearest of the nine input pairs that
     * reproduces it against the sent yaw is used instead — the same construction {@code RotationHandler}
     * uses for its own silent fix.</p>
     */
    @EventListener(priority = 2)
    public void onMoveInput(@NotNull MoveInputEvent event) {
        if (!active || visible.isToggled() || !moveFix.isToggled()) {
            return;
        }

        final float forward = event.getForward();
        final float strafe = event.getStrafe();
        if (forward == 0.0F && strafe == 0.0F) {
            return;
        }

        final double heading = MathHelper.wrapAngleTo180_double(
                Math.toDegrees(MoveUtil.direction(viewYaw, forward, strafe)));

        float closestForward = 0.0F;
        float closestStrafe = 0.0F;
        float closestDifference = Float.MAX_VALUE;

        for (float predictedForward = -1.0F; predictedForward <= 1.0F; predictedForward += 1.0F) {
            for (float predictedStrafe = -1.0F; predictedStrafe <= 1.0F; predictedStrafe += 1.0F) {
                if (predictedStrafe == 0.0F && predictedForward == 0.0F) {
                    continue;
                }

                final double predicted = MathHelper.wrapAngleTo180_double(
                        Math.toDegrees(MoveUtil.direction(aimYaw, predictedForward, predictedStrafe)));
                final float difference = (float) Math.abs(heading - predicted);

                if (difference < closestDifference) {
                    closestDifference = difference;
                    closestForward = predictedForward;
                    closestStrafe = predictedStrafe;
                }
            }
        }

        event.setForward(closestForward);
        event.setStrafe(closestStrafe);
    }

    /**
     * Takes back exactly what this module added to the camera.
     *
     * <p>An inverse, not a restore: any mouse movement made while the offset was applied survives, and only
     * the few degrees this module contributed are removed. That is what keeps a real rotation from drifting
     * the player's view a little further off after every fight.</p>
     *
     * <p>In silent mode the camera was never written, so there is nothing to undo — the offset only ever
     * existed on the rotation handler, and the next publish overwrites it.</p>
     */
    private void undoInjection() {
        if (injectedOffset == 0.0F) {
            return;
        }

        final EntityPlayer self = mc.thePlayer;
        if (self != null && visible.isToggled()) {
            final float restored = RotationUtils.normalize(self.rotationYaw - injectedOffset);
            self.rotationYaw = restored;
            // Written alongside: the renderer interpolates from prevRotationYaw, and leaving it stale would
            // show the camera easing in from the displaced angle a tick after the undo.
            self.prevRotationYaw = restored;
        }

        injectedOffset = 0.0F;
    }

    /**
     * Stops displacing and hands the server's yaw back to the camera.
     *
     * <p>The camera itself was already returned by {@link #undoInjection()} at the top of the tick, so this
     * only has to point the rotation handler at the player's own aim again.</p>
     */
    private void deactivate() {
        targetId = -1;
        appliedOffset = 0.0F;

        if (!active) {
            return;
        }

        active = false;
        injectedOffset = 0.0F;

        if (Utils.nullCheck()) {
            RotationHandler.setRotationYaw(mc.thePlayer.rotationYaw);
            RotationHandler.setRotationPitch(mc.thePlayer.rotationPitch);
        }
    }

    private void publish() {
        RotationHandler.setRotationYaw(aimYaw);
        RotationHandler.setRotationPitch(aimPitch);

        if (!visible.isToggled()) {
            return;
        }

        final EntityPlayer self = mc.thePlayer;
        self.rotationYaw = aimYaw;
        self.rotationPitch = aimPitch;
        self.prevRotationYaw = aimYaw;
        self.prevRotationPitch = aimPitch;
    }

    /**
     * The offset the mode and side ask for, before the fit.
     *
     * <p>For a large angle the sign is close to arbitrary — 170 degrees one way is the same displacement as
     * 190 the other — which is why the fit works on signed offsets and reports the largest that lands.</p>
     */
    private float signedOffset() {
        final int index = (int) mode.getInput();
        final float magnitude = index == 3 ? (float) angle.getInput() : MODE_ANGLE[index];
        return side.getInput() == 0 ? magnitude : -magnitude;
    }

    /**
     * The range of yaw offsets, relative to your aim, that still land on the opponent's box.
     *
     * <p>Returned as {@code {minOffset, maxOffset, minPitch, maxPitch}} with the offsets wrapped to plus or
     * minus 180, so the caller compares a signed offset directly and never has to reason about the seam at the
     * 180th meridian.</p>
     */
    private float[] yawWindow(@NotNull EntityLivingBase target, float viewYaw) {
        final AxisAlignedBB box = target.getEntityBoundingBox().expand(BORDER, BORDER, BORDER);

        boolean found = false;
        float minOffset = Float.MAX_VALUE;
        float maxOffset = -Float.MAX_VALUE;
        float minPitch = Float.MAX_VALUE;
        float maxPitch = -Float.MAX_VALUE;

        for (double x : new double[]{box.minX, box.maxX}) {
            for (double y : new double[]{box.minY, box.maxY}) {
                for (double z : new double[]{box.minZ, box.maxZ}) {
                    final Vec3 corner = new Vec3(x, y, z);
                    final float offset = MathHelper.wrapAngleTo180_float(
                            PlayerRotation.getYaw(corner) - viewYaw);

                    // Corners behind the player are not part of the window. A box the eye is inside has
                    // corners on both sides of it, and including the rear ones would describe a window that
                    // points back through the player.
                    if (Math.abs(offset) > 90.0F) {
                        continue;
                    }

                    found = true;
                    minOffset = Math.min(minOffset, offset);
                    maxOffset = Math.max(maxOffset, offset);
                    minPitch = Math.min(minPitch, PlayerRotation.getPitch(corner));
                    maxPitch = Math.max(maxPitch, PlayerRotation.getPitch(corner));
                }
            }
        }

        if (!found) {
            return new float[]{0.0F, 0.0F, 0.0F, 0.0F};
        }

        final float margin = (float) tolerance.getInput();
        return new float[]{minOffset, maxOffset, minPitch - margin, maxPitch + margin};
    }

    /**
     * The largest part of the requested offset that still falls inside the window.
     *
     * <p>Walks down from the full angle and stops at the first offset that lands, so the result is the
     * strongest displacement the geometry allows rather than the weakest one that happens to fit. Zero is
     * returned when the requested side has no room at all, which is how the caller learns there is nothing
     * worth doing.</p>
     */
    private float fit(float[] window, float offset) {
        if (offset == 0.0F) {
            return 0.0F;
        }

        final float sign = Math.signum(offset);
        final int steps = (int) (Math.abs(offset) / FIT_STEP);

        for (int i = 0; i <= steps; i++) {
            final float candidate = sign * (Math.abs(offset) - i * FIT_STEP);
            if (candidate >= window[0] && candidate <= window[1]) {
                return candidate;
            }
        }

        return 0.0F;
    }

    /**
     * Whether a ray at this aim reaches open air rather than a wall.
     *
     * <p>Cast from the same eye position and to the same reach the crosshair uses, so a hit is only displaced
     * toward a direction the click can actually travel down.</p>
     */
    private boolean hasSight(float yaw, float pitch) {
        final MovingObjectPosition block = RotationUtils.rayCast(range.getInput(), yaw, pitch);
        return block == null || block.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK;
    }

    /**
     * The nearest live opponent your aim is pointing at.
     *
     * <p>Deliberately not {@code objectMouseOver}: that ray is produced by the rotation this module writes, so
     * reading it back would make the aim depend on its own output and oscillate at the edge of the box. The
     * player's own yaw is the stable reference, which is the same rule the rest of the module follows.</p>
     */
    private @Nullable EntityLivingBase resolveTarget(float viewYaw) {
        final EntityPlayer self = mc.thePlayer;
        final double reach = range.getInput();

        final List<Entity> candidates = mc.theWorld.getEntitiesWithinAABBExcludingEntity(self,
                self.getEntityBoundingBox().expand(reach, 4.0D, reach));

        EntityLivingBase best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity candidate : candidates) {
            if (!(candidate instanceof EntityLivingBase)) {
                continue;
            }

            final EntityLivingBase living = (EntityLivingBase) candidate;
            if (living == self || living.isDead || living.deathTime != 0) {
                continue;
            }
            if (onlyPlayers.isToggled() && !(living instanceof EntityPlayer)) {
                continue;
            }
            if (living instanceof EntityPlayer && Utils.isFriended((EntityPlayer) living)) {
                continue;
            }
            if (AntiBot.isBot(living)) {
                continue;
            }

            final Vec3 eyes = new Vec3(living.getPositionEyes(1.0F));
            if (Math.abs(MathHelper.wrapAngleTo180_float(PlayerRotation.getYaw(eyes) - viewYaw)) > CONE) {
                continue;
            }

            final double distance = distanceSq(eyes);
            if (distance > reach * reach || distance >= bestDistance) {
                continue;
            }

            bestDistance = distance;
            best = living;
        }

        return best;
    }

    private double distanceSq(@NotNull Vec3 point) {
        final EntityPlayer self = mc.thePlayer;
        final double dx = point.x() - self.posX;
        final double dy = point.y() - (self.posY + self.getEyeHeight());
        final double dz = point.z() - self.posZ;
        return dx * dx + dy * dy + dz * dz;
    }
}
