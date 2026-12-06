package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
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
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Turns your aim just before the hit lands, so the opponent is knocked sideways instead of straight back.
 *
 * <h3>Why the aim decides the knockback</h3>
 *
 * <p>Knockback is not a property of the hit, it is a property of the attacker's facing. The server applies
 * it in {@code EntityPlayer.attackTargetEntityWithCurrentItem}, and the only thing deciding direction is
 * this line:</p>
 *
 * <pre>
 * targetEntity.addVelocity(-sin(attacker.rotationYaw) * i * 0.5, 0.1, cos(attacker.rotationYaw) * i * 0.5)
 * </pre>
 *
 * <p>Two consequences follow, and the module is built entirely on them. The direction is the attacker's yaw
 * at the moment the attack is processed — not the target's position, and not the angle the damage came
 * from. And the {@code rotationYaw} read there is the yaw of the last movement packet the server received,
 * because that is the only copy the server has.</p>
 *
 * <p>So a rotation sent before the attack decides where the victim travels. Face the target so the hit
 * lands, then displace the yaw by a fixed angle, and the knockback leaves at that angle: forty-five sends
 * them off the diagonal, ninety sends them across their own back. It is purely positional — the velocity
 * magnitude is untouched and the reach is unchanged. It does not hit harder, further, or more often.</p>
 *
 * <h3>The order the client actually ticks in</h3>
 *
 * <p>This is the part that makes or breaks the module, and it is not the order one would expect.</p>
 *
 * <ol>
 *     <li>{@code Minecraft.runTick} processes the queued attack first: {@code clickMouse} runs
 *     {@code attackEntity}, which sends the {@code C02PacketUseEntity}.</li>
 *     <li>{@code World.updateEntities} runs afterwards in the same tick, which is where the player's
 *     {@code onUpdate} fires, and therefore where {@link PreUpdateEvent} and {@link PreMotionEvent} happen.</li>
 *     <li>The crosshair raycast runs later still, in the render pass.</li>
 * </ol>
 *
 * <p>The consequence is that the rotation published at step 2 is what the server holds when it processes the
 * attack sent at step 1 of the <i>next</i> tick. That is exactly what the module needs — and it is also why
 * the aim has to be in place before the swing rather than eased toward it. A displacement that is only half
 * complete when the click is captured displaces the hit by half the angle, or misses. So the aim is written
 * whole in the tick it is decided, which is also what the technique is: a flick, not a drift.</p>
 *
 * <h3>The failure mode that has to be designed around</h3>
 *
 * <p>The raycast at step 3 uses the rotation from step 2, so displacing the yaw moves the crosshair off the
 * opponent. Get it wrong and the click resolves to air — a module that looks like it is working is simply
 * not hitting. Three things prevent it:</p>
 *
 * <ul>
 *     <li><b>The offset is fitted to the hit box.</b> Each corner of the victim's bounding box, grown by
 *     vanilla's 0.1 collision border, is turned into a yaw offset from the straight aim, which gives the
 *     range of angles that still land on the box. The requested offset is used if it falls inside that
 *     range, and the largest offset that does is used if it does not. A partially displaced hit beats a
 *     missed one. Turning the check off allows the full angle at the cost of hits.</li>
 *     <li><b>Reach and line of sight are checked.</b> The aim is only solved for an opponent inside reach
 *     and down a corridor of open air; displacing toward a wall is a wasted click.</li>
 *     <li><b>The target is not tracked through the crosshair.</b> Reading {@code objectMouseOver} would be
 *     circular: the displaced yaw is what produces that raycast, so a displacement that grazed the edge of
 *     the box would lose the target, release the aim, find it again, and oscillate every tick. The target is
 *     resolved from the player's own view direction instead, so the aim never depends on its own output.</li>
 * </ul>
 *
 * <h3>Real rotation, the way GigaLB does it</h3>
 *
 * <p>The rotation is applied exactly as {@code GigaLB} applies its placement rotation: the yaw is written to
 * {@code RotationHandler}, published on the movement packet, and with <i>Visible</i> on it is also written to
 * the player's own {@code rotationYaw}, so the camera turns and the corridor being hit along is visible.
 * {@code prevRotationYaw} is written alongside, so the renderer does not interpolate the camera in from the
 * old angle and lag the hit by a frame.</p>
 *
 * <p>Visible mode has a side effect that has to be answered: vanilla builds the movement vector from
 * {@code rotationYaw}, so a displaced camera walks you diagonally. The move fix remaps WASD so the world
 * heading you asked for survives — the same remap {@code RotationHandler} uses for its silent fix.</p>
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

    /** How far off the view direction an opponent may sit and still be the one being aimed at. */
    private static final float CONE = 14.0F;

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
    private final SliderSetting returnSpeed;
    private final ButtonSetting smoothBack;

    /** Live aim, absolute. Client thread only. */
    private float currentYaw;
    private float currentPitch;

    /** The player's own view when the aim was taken over. Input is authored against this. */
    private float viewYaw;
    private float viewPitch;

    /** True while this module is driving the aim. */
    private boolean active;

    /** True while the camera is being eased back after a displacement. */
    private boolean returning;

    /** Id of the entity being aimed at, so a hit can be matched to it. */
    private int targetId = -1;

    /** Set when an attack left with this aim; consumed on the tick after. */
    private boolean displaced;

    /** The displacement last actually applied, in degrees. Reported, so it can be seen being clamped. */
    private float appliedOffset;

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
                "Keep WASD pointing where you are looking while the camera is displaced."));
        this.registerSetting(hitCheck = new ButtonSetting("Hit check", true,
                "Reduce the displacement until it still lands on the opponent's box. Turning this off lets " +
                        "a large angle drop the click."));
        this.registerSetting(tolerance = new SliderSetting("Tolerance", 0.0, -10.0, 10.0, 0.5,
                "How far the aimed pitch may sit below the middle of the box. Hit check only."));
        this.registerSetting(lineOfSight = new ButtonSetting("Line of sight", true,
                "Do not displace when the displaced aim would be looking into a wall."));
        this.registerSetting(onlyPlayers = new ButtonSetting("Only players", false,
                "Skip mobs, so environmental knockback is never touched."));
        this.registerSetting(onlySprinting = new ButtonSetting("Only sprinting", false,
                "Displace only on a sprint hit, where the knockback is strongest."));
        this.registerSetting(range = new SliderSetting("Range", 3.0, 1.0, 6.0, 0.1,
                "Reach used while aiming. Vanilla is 3."));
        this.registerSetting(returnSpeed = new SliderSetting("Return speed", 60.0, 5.0, 180.0, 1.0,
                "Degrees per tick the camera eases back once there is nothing to displace."));
        this.registerSetting(smoothBack = new ButtonSetting("Smooth back", true,
                "Ease the camera home on release. Off snaps it back in one tick."));
    }

    @Override
    public void onEnable() {
        active = false;
        returning = false;
        displaced = false;
        targetId = -1;
        appliedOffset = 0.0F;
        viewYaw = 0.0F;
        viewPitch = 0.0F;
    }

    @Override
    public void onDisable() {
        // Nothing may be left published: a stale yaw or a NaN here keeps the player's packets pointed at
        // an angle nothing is maintaining any more.
        active = false;
        returning = false;
        displaced = false;
        targetId = -1;

        if (Utils.nullCheck()) {
            if (visible.isToggled()) {
                mc.thePlayer.rotationYaw = viewYaw;
                mc.thePlayer.rotationPitch = viewPitch;
                mc.thePlayer.prevRotationYaw = viewYaw;
                mc.thePlayer.prevRotationPitch = viewPitch;
            }
            clearRotationHandler();
        }
    }

    /**
     * What was <i>actually</i> applied, not what was asked for.
     *
     * <p>These are different numbers and pretending otherwise would make the module look broken. An
     * opponent's hit box only tolerates about eight degrees of yaw offset at normal fight range and half
     * that at full reach, so a ninety degree request is fitted down to a handful of degrees on nearly
     * every real hit. Reporting the request would hide the only figure worth reading.</p>
     */
    @Override
    public String getInfo() {
        // Named label, not mode: a local declared as the initializer's own name is in scope from that
        // initializer onward (JLS 6.3), so a local called mode would shadow the setting field and
        // mode.getInput() would resolve against a String.
        final String label = MODES[(int) mode.getInput()] + " " + SIDES[(int) side.getInput()];
        if (!active) {
            return label;
        }
        final String offset = String.format("%.1f", Math.abs(appliedOffset));
        return label + " " + offset + "\u00B0";
    }

    /**
     * Decides this tick's displacement and publishes it.
     *
     * <p>Priority 1: ahead of the move fix and ahead of every other module that publishes a rotation, so
     * whatever is set here is what the rest of the tick reads.</p>
     */
    @EventListener(priority = 1)
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        // Any attack sent with this aim has already been processed by now; see the class notes on packet
        // ordering. Consume the flag so it cannot be read as a hit on a later tick.
        final boolean hitLanded = displaced;
        displaced = false;

        if (!Utils.nullCheck() || mc.currentScreen != null) {
            idle(hitLanded);
            return;
        }

        final EntityLivingBase target = resolveTarget();
        if (target == null
                || (onlyPlayers.isToggled() && !(target instanceof EntityPlayer))
                || (onlySprinting.isToggled() && !mc.thePlayer.isSprinting())) {
            idle(hitLanded);
            return;
        }

        final Vec3 targetEyes = new Vec3(target.getPositionEyes(1.0F));
        if (distanceSq(targetEyes) > range.getInput() * range.getInput()) {
            idle(hitLanded);
            return;
        }

        final float toTarget = PlayerRotation.getYaw(targetEyes);
        final float toTargetPitch = PlayerRotation.getPitch(targetEyes);

        final float signed = signedOffset();
        final float[] window = hitCheck.isToggled() ? yawWindow(target, toTarget) : null;
        final float fitted = window == null ? signed : fit(window, signed);

        final float finalYaw;
        if (lineOfSight.isToggled() && !hasSight(toTarget + fitted, toTargetPitch)) {
            // The displaced ray is in a wall. The straight aim is still the hit that is otherwise happening,
            // so send that: refusing to displace costs the displacement on this tick, not the hit.
            finalYaw = toTarget;
            appliedOffset = 0.0F;
        } else {
            finalYaw = toTarget + fitted;
            appliedOffset = fitted;
        }

        if (!active) {
            // Taken over this tick. The view is read before anything is written, so it is genuinely the
            // direction the player was facing, which is what the move fix needs.
            viewYaw = mc.thePlayer.rotationYaw;
            viewPitch = mc.thePlayer.rotationPitch;
            active = true;
            returning = false;
        }

        // Written whole rather than stepped: the click that carries this rotation is captured before the
        // next tick's handlers run, so a partial displacement would be sent as a partial angle.
        currentYaw = RotationUtils.normalize(finalYaw);
        currentPitch = MathHelper.clamp_float(toTargetPitch, -90.0F, 90.0F);
        targetId = target.getEntityId();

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
        event.setYaw(currentYaw);
        event.setPitch(currentPitch);
    }

    /**
     * Records that an attack left while the aim was displaced.
     *
     * <p>Priority -1, after the modules that decide whether to attack at all: a swing cancelled by a
     * HitSelect or an aura never reaches here, so it is never counted as a displaced hit.</p>
     */
    @EventListener(priority = -1)
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (!active || !(event.getTarget() instanceof EntityLivingBase)) {
            return;
        }
        if (event.getTarget().getEntityId() == targetId) {
            displaced = true;
        }
    }

    /**
     * Remaps WASD so a displaced camera still walks where the player asked.
     *
     * <p>Vanilla builds the movement vector from {@code rotationYaw}, so writing the camera yaw directly also
     * swings the walk round by the displacement. The heading the player intended is taken from the view yaw
     * recorded at takeover, and the nearest of the nine input pairs that reproduces it against the displaced
     * yaw is sent instead — the same construction {@code RotationHandler} uses for its silent fix. Only
     * meaningful when the camera is actually displaced; in silent mode the camera was never touched, so
     * vanilla never lost the heading.</p>
     */
    @EventListener(priority = 2)
    public void onMoveInput(@NotNull MoveInputEvent event) {
        if ((!active && !returning) || !visible.isToggled() || !moveFix.isToggled()) {
            return;
        }
        if (event.getForward() == 0.0F && event.getStrafe() == 0.0F) {
            return;
        }

        final double heading = MathHelper.wrapAngleTo180_double(
                Math.toDegrees(MoveUtil.direction(viewYaw, event.getForward(), event.getStrafe())));

        float closestForward = 0.0F;
        float closestStrafe = 0.0F;
        float closestDifference = Float.MAX_VALUE;

        for (float forward = -1.0F; forward <= 1.0F; forward += 1.0F) {
            for (float strafe = -1.0F; strafe <= 1.0F; strafe += 1.0F) {
                if (strafe == 0.0F && forward == 0.0F) {
                    continue;
                }

                final double predicted = MathHelper.wrapAngleTo180_double(
                        Math.toDegrees(MoveUtil.direction(currentYaw, forward, strafe)));
                final float difference = (float) Math.abs(heading - predicted);

                if (difference < closestDifference) {
                    closestDifference = difference;
                    closestForward = forward;
                    closestStrafe = strafe;
                }
            }
        }

        event.setForward(closestForward);
        event.setStrafe(closestStrafe);
    }

    /**
     * Hands the aim back when there is nothing to displace.
     *
     * @param hitLanded whether the previous tick's attack left displaced. A hit that has already gone needs
     *                  no lingering aim, so the camera is returned without the usual easing.
     */
    private void idle(boolean hitLanded) {
        targetId = -1;

        if (active) {
            stopDrivingAim(hitLanded);
        }

        if (!returning) {
            return;
        }

        final float step = (float) returnSpeed.getInput();
        currentYaw = AimSimulator.rotMove(viewYaw, currentYaw, step);
        currentPitch = AimSimulator.rotMove(viewPitch, currentPitch, step);

        if (Math.abs(RotationUtils.normalize(currentYaw - viewYaw)) < 0.01F
                && Math.abs(currentPitch - viewPitch) < 0.01F) {
            // Home. The camera is already the player's own again, so clearing the handler hands it back
            // without a visible jump.
            currentYaw = viewYaw;
            currentPitch = viewPitch;
            if (visible.isToggled()) {
                writeCamera(viewYaw, viewPitch);
            }
            clearRotationHandler();
            returning = false;
            return;
        }

        if (visible.isToggled()) {
            writeCamera(currentYaw, currentPitch);
        }
    }

    /**
     * Stops displacement and starts handing the camera back.
     *
     * <p>In silent mode the return is a single packet, which is an ordinary rotation change and not worth
     * easing. In visible mode the camera is displaced, so the handler is cleared at once (the camera is the
     * real yaw from here on) and the camera itself eases home, which also walks the server's view back
     * smoothly because the camera yaw is what the movement packet carries.</p>
     */
    private void stopDrivingAim(boolean immediate) {
        active = false;
        displaced = false;

        if (!Utils.nullCheck()) {
            returning = false;
            return;
        }

        if (!visible.isToggled()) {
            returning = false;
            clearRotationHandler();
            return;
        }

        if (immediate || !smoothBack.isToggled()) {
            returning = false;
            currentYaw = viewYaw;
            currentPitch = viewPitch;
            writeCamera(viewYaw, viewPitch);
            clearRotationHandler();
            return;
        }

        returning = true;
        clearRotationHandler();
    }

    private void publish() {
        RotationHandler.setRotationYaw(currentYaw);
        RotationHandler.setRotationPitch(currentPitch);

        if (visible.isToggled()) {
            writeCamera(currentYaw, currentPitch);
        }
    }

    private void writeCamera(float yaw, float pitch) {
        final EntityPlayer self = mc.thePlayer;
        self.rotationYaw = yaw;
        self.rotationPitch = pitch;
        // Written alongside: the renderer interpolates from prevRotationYaw, and leaving it stale would
        // show the camera easing in from the old angle a tick after the hit has already gone.
        self.prevRotationYaw = yaw;
        self.prevRotationPitch = pitch;
    }

    /** Hands the server's yaw back to whatever the player is actually looking at. */
    private void clearRotationHandler() {
        RotationHandler.setRotationYaw(mc.thePlayer.rotationYaw);
        RotationHandler.setRotationPitch(mc.thePlayer.rotationPitch);
    }

    /**
     * The offset the mode and side ask for, before the fit clamp.
     *
     * <p>For a large angle the sign is close to arbitrary — 170 degrees one way is the same displacement as
     * 190 the other — which is why the fit works on signed offsets and simply reports the largest that
     * lands.</p>
     */
    private float signedOffset() {
        final int index = (int) mode.getInput();
        final float magnitude = index == 3 ? (float) angle.getInput() : MODE_ANGLE[index];
        return side.getInput() == 0 ? magnitude : -magnitude;
    }

    /**
     * The range of yaw offsets from the straight aim that still land on the opponent's box.
     *
     * <p>Returned as {@code {minOffset, maxOffset, minPitch, maxPitch}} with the offsets already wrapped to
     * plus or minus 180, so the caller can compare a signed offset directly and never has to reason about the
     * seam at the 180th meridian.</p>
     */
    private @Nullable float[] yawWindow(@NotNull EntityLivingBase target, float toTargetYaw) {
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
                            PlayerRotation.getYaw(corner) - toTargetYaw);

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
            return null;
        }

        final float margin = (float) tolerance.getInput();
        return new float[]{minOffset, maxOffset, minPitch - margin, maxPitch + margin};
    }

    /**
     * The largest part of the requested offset that still falls inside the window.
     *
     * <p>Walks down from the full angle and stops at the first offset that lands, so the result is the
     * strongest displacement the current geometry allows rather than the weakest one that happens to fit.
     * Zero is always inside — the straight aim points at the box by construction — so a fit that finds
     * nothing returns the full angle rather than nothing, and the caller falls back to the straight hit
     * through the line of sight check.</p>
     */
    private float fit(float[] window, float offset) {
        if (offset == 0.0F) {
            return 0.0F;
        }

        final float sign = Math.signum(offset);
        final int steps = (int) (Math.abs(offset) / FIT_STEP);

        for (int i = 0; i <= steps; i++) {
            final float candidate = Math.abs(offset) - i * FIT_STEP;
            final float signed = sign * candidate;

            if (signed >= window[0] && signed <= window[1]) {
                return signed;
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
     * Nearest living, non-bot opponent ahead of the player's view and within reach.
     *
     * <p>Deliberately not {@code objectMouseOver}: that ray is produced by the rotation this module writes,
     * so using it as the input would make the aim depend on its own output and oscillate at the edge of the
     * hit box. The player's own view is the stable reference.</p>
     */
    private @Nullable EntityLivingBase resolveTarget() {
        final EntityPlayer self = mc.thePlayer;
        final double reach = range.getInput();
        final float viewYawNow = active ? viewYaw : self.rotationYaw;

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
            if (Math.abs(MathHelper.wrapAngleTo180_float(
                    PlayerRotation.getYaw(eyes) - viewYawNow)) > CONE) {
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
