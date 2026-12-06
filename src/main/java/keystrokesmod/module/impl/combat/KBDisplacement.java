package keystrokesmod.module.impl.combat;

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
 * <h3>Real rotation: the camera is the rotation</h3>
 *
 * <p>There is no silent mode here. The displaced yaw is written straight to {@code rotationYaw}, so the view,
 * the crosshair, the arm swing and the yaw on the movement packet are all the same angle. Not a visible
 * rotation layered over a hidden one — one rotation, owned by the camera, which is also why it is applied the
 * way {@code RotationHandler} and {@code GigaLB} apply theirs: to both {@code rotationYaw} and
 * {@code prevRotationYaw}, since the renderer interpolates between the two across the partial tick and a stale
 * previous value shows the camera easing in a tick behind the packet. {@code rotationYawHead} follows as well,
 * so the body turns with the view instead of swinging after it.</p>
 *
 * <p>Holding an angle rather than flicking through one is what makes this usable. The camera is locked onto
 * the displaced angle every tick, and the player's own mouse movement keeps working within it: the offset is
 * re-fitted each tick against the aim as it now is, so aiming further round drags the held angle with it and
 * aiming toward the edge of the box pulls the offset back in. A flick would have to be timed to a few
 * milliseconds to land on the swing; a lock holds until you are ready to hit.</p>
 *
 * <p>The cost of a real rotation is bookkeeping, and it is the part that goes wrong quietly. Because the
 * camera really is a few degrees off, that offset would stay in the player's view for good if it were simply
 * stopped — a little further off after every fight. So releasing subtracts exactly what was applied, easing
 * the camera back to {@code yaw - offset}; anything the player did with the mouse in the meantime survives,
 * and only this module's contribution is removed.</p>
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
    private final ButtonSetting hitCheck;
    private final SliderSetting tolerance;
    private final ButtonSetting lineOfSight;
    private final ButtonSetting onlyPlayers;
    private final ButtonSetting onlySprinting;
    private final SliderSetting range;
    private final SliderSetting returnSpeed;
    private final ButtonSetting smoothBack;

    /** True while this module is currently adding an offset to your aim. */
    private boolean active;

    /** The yaw being sent, already displaced. */
    private float aimYaw;

    /** The pitch being sent. Always the player's own; held only so the publish is one call. */
    private float aimPitch;

    /** Yaw the camera is being eased toward while releasing. NaN when no release is in flight. */
    private float releaseYaw = Float.NaN;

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
        this.registerSetting(returnSpeed = new SliderSetting("Return speed", 60.0, 5.0, 180.0, 1.0,
                "Degrees per tick the camera eases back once the angle is released."));
        this.registerSetting(smoothBack = new ButtonSetting("Smooth back", true,
                "Ease the camera home on release. Off snaps it back in one tick, which is visible."));
    }

    @Override
    public void onEnable() {
        active = false;
        appliedOffset = 0.0F;
        targetId = -1;
        releaseYaw = Float.NaN;
    }

    /**
     * Hands the camera back.
     *
     * <p>The offset is subtracted rather than the camera being zeroed: zero is a compass direction, and
     * writing it would spin the player to face north. Toggling off returns the view to the angle the player
     * was aiming at, not to a fixed one.</p>
     */
    @Override
    public void onDisable() {
        if (Utils.nullCheck() && appliedOffset != 0.0F) {
            writeCamera(RotationUtils.normalize(mc.thePlayer.rotationYaw - appliedOffset),
                    mc.thePlayer.rotationPitch);
        }
        deactivate();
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
     * Holds the camera at the displaced angle, or walks it back when there is nothing to hold it for.
     *
     * <p>Priority 1: above {@code RotationHandler}, whose publish runs at -2 and would otherwise be the last
     * word on the movement packet. Ours runs after it and sets the handler to the same angle the camera is on,
     * so the yaw the server receives is the yaw the player is looking down.</p>
     */
    @EventListener(priority = 1)
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (hold()) {
            return;
        }
        // Nothing to hold this tick. The camera is still displaced from the last one, so it is walked back
        // here rather than snapped: it is the player's view and it really is a few degrees off.
        advanceRelease();
    }

    /**
     * Tries to take the aim over for this tick.
     *
     * @return true when the camera is now being held at a displaced angle
     */
    private boolean hold() {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            startRelease();
            return false;
        }

        // The angle the player actually means, with this module's own contribution taken back out. The camera
        // holds the displaced yaw, so reading it directly next tick would measure the box window from the
        // displaced angle instead of from the aim — the offset would be fitted against itself and the module
        // would displace once and immediately let go. Subtracting first is what makes the lock hold across
        // ticks, and it also means mouse movement made while the angle is held is picked up rather than
        // fought.
        final float base = RotationUtils.normalize(mc.thePlayer.rotationYaw - appliedOffset);

        final EntityLivingBase target = resolveTarget(base);
        if (target == null
                || (onlyPlayers.isToggled() && !(target instanceof EntityPlayer))
                || (onlySprinting.isToggled() && !mc.thePlayer.isSprinting())) {
            startRelease();
            return false;
        }

        final float requested = signedOffset();
        final float fitted = hitCheck.isToggled()
                ? fit(yawWindow(target, base), requested)
                : requested;

        // Zero means no offset goes the requested way and still lands: the aim is either off the box or
        // already against that edge of it. Nothing worth turning the camera out for.
        if (fitted == 0.0F) {
            startRelease();
            return false;
        }

        final float held = RotationUtils.normalize(base + fitted);
        if (lineOfSight.isToggled() && !hasSight(held, mc.thePlayer.rotationPitch)) {
            startRelease();
            return false;
        }

        aimYaw = held;
        aimPitch = mc.thePlayer.rotationPitch;
        appliedOffset = fitted;
        targetId = target.getEntityId();
        active = true;

        publish();
        return true;
    }

    /**
     * The camera <i>is</i> the rotation. This is what "real" means here.
     *
     * <p>The yaw goes straight to {@code rotationYaw}, so the view, the crosshair, the arm swing and the yaw on
     * the movement packet are all the displaced angle — one rotation, not a visible one plus a hidden one.
     * {@code prevRotationYaw} is written alongside it because the renderer interpolates between the two across
     * the partial tick; leaving it on the previous frame's angle would show the camera easing in a tick behind
     * the packet. {@code rotationYawHead} follows too, so the body turns with the view instead of after it.</p>
     *
     * <p>{@code RotationHandler} is handed the same yaw rather than cleared. It publishes a rotation on the
     * packet at its own priority, and pointing it at the displaced angle means that whichever of the two runs
     * second, the packet still carries the displaced yaw.</p>
     */
    private void publish() {
        final EntityPlayer self = mc.thePlayer;

        self.rotationYaw = aimYaw;
        self.rotationPitch = aimPitch;
        self.prevRotationYaw = aimYaw;
        self.prevRotationPitch = aimPitch;

        self.rotationYawHead = aimYaw;
        self.prevRotationYawHead = aimYaw;

        RotationHandler.setRotationYaw(aimYaw);
        RotationHandler.setRotationPitch(aimPitch);
    }

    /**
     * Ends the hold and remembers where the camera should be handed back to.
     *
     * <p>Because the camera really is displaced, that offset would stay in the player's view for good if it
     * were simply dropped — a few degrees further off after every fight. So the target is
     * {@code yaw - appliedOffset}: exactly the contribution this module made, removed, with anything the
     * player did with the mouse in the meantime left intact.</p>
     */
    private void startRelease() {
        if (appliedOffset != 0.0F && Utils.nullCheck()) {
            releaseYaw = RotationUtils.normalize(mc.thePlayer.rotationYaw - appliedOffset);
        }

        active = false;
        appliedOffset = 0.0F;
        targetId = -1;
    }

    /** Walks the camera toward {@link #releaseYaw}, one step per tick. */
    private void advanceRelease() {
        if (Float.isNaN(releaseYaw)) {
            return;
        }

        if (!Utils.nullCheck()) {
            releaseYaw = Float.NaN;
            return;
        }

        final EntityPlayer self = mc.thePlayer;
        final float step = smoothBack.isToggled() ? (float) returnSpeed.getInput() : 180.0F;
        final float eased = AimSimulator.rotMove(releaseYaw, self.rotationYaw, step);

        if (Math.abs(RotationUtils.normalize(eased - releaseYaw)) < 0.05F) {
            writeCamera(releaseYaw, self.rotationPitch);
            releaseYaw = Float.NaN;
            return;
        }

        writeCamera(eased, self.rotationPitch);
    }

    /** Writes the camera as one coherent rotation. */
    private void writeCamera(float yaw, float pitch) {
        final EntityPlayer self = mc.thePlayer;

        self.rotationYaw = yaw;
        self.rotationPitch = pitch;
        self.prevRotationYaw = yaw;
        self.prevRotationPitch = pitch;
        self.rotationYawHead = yaw;
        self.prevRotationYawHead = yaw;

        RotationHandler.setRotationYaw(yaw);
        RotationHandler.setRotationPitch(pitch);
    }

    private void deactivate() {
        active = false;
        appliedOffset = 0.0F;
        targetId = -1;
        releaseYaw = Float.NaN;

        if (Utils.nullCheck()) {
            RotationHandler.setRotationYaw(mc.thePlayer.rotationYaw);
            RotationHandler.setRotationPitch(mc.thePlayer.rotationPitch);
        }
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
