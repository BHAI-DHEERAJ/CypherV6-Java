package keystrokesmod.module.impl.combat;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.event.player.PostUpdateEvent;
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
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.potion.Potion;
import net.minecraft.util.MovementInput;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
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

    /**
     * The moveForward value vanilla requires before it will sustain a sprint. Taken from
     * {@code EntityPlayerSP.onLivingUpdate}, which uses a flat {@code 0.8F} rather than the health-dependent
     * pair the mob AI uses.
     */
    private static final float SPRINT_MOVE_THRESHOLD = 0.8F;

    /** How far off your aim an opponent may sit and still be the one you are swinging at. */
    private static final float CONE = 16.0F;

    /**
     * The positional impulse from {@code EntityLivingBase.knockBack}: {@code motion -= dir / length * 0.4},
     * then halved, which leaves {@code 0.2} of the 0.4 factor — measured in blocks per tick of the victim's
     * final velocity. This half does not care where the attacker is looking.
     */
    private static final double BASE_IMPULSE = 0.065D;

    /**
     * The yaw-driven impulse added by the sprint hit in {@code attackTargetEntityWithCurrentItem}:
     * {@code -sin(yaw) * i * 0.5} with {@code i == 1} for a sprint, halved on top. This is the half the module
     * controls.
     */
    private static final double SPRINT_IMPULSE = 0.5D;

    /**
     * How much further the knockback can be turned than the hit box allows the camera to turn, when the victim
     * is airborne. Their own knockback no longer has something to be measured against, so the box check on the
     * resultant is a floor rather than the truth — but deliberately not the limit either, because the server
     * still does whatever it does and over-turning is how hits get dropped.
     */
    private static final double AIRBORNE_FACTOR = 1.35D;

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
    private final ButtonSetting flipWhenBlocked;
    private final ButtonSetting warnNoKnockback;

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

    /** True when the requested side had no room and the other side was used instead. */
    private boolean flipped;

    /** True when the victim was airborne, which stretches the achievable angle a little. */
    private boolean airborne;

    /** Sign of the yaw offset as actually applied, for the info line. */
    private float appliedSign;

    /** Whether the no-knockback warning has already been said, so it is not repeated every tick. */
    private boolean warned;

    /** Whether the keys wanted a sprint at the start of this tick, before vanilla's onLivingUpdate ran. */
    private boolean recordingSprint;

    /** Set once a sprint hit has been delivered, so the swing it just cancelled is not counted as sprinting. */
    private boolean clearDelivered;

    /** The entity currently being displaced, held weakly so a dead one cannot keep the module reporting. */
    private WeakReference<EntityLivingBase> aimed;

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
        this.registerSetting(flipWhenBlocked = new ButtonSetting("Flip when blocked", true,
                "If the chosen side has no room in the hit box, use the other side rather than doing nothing. " +
                        "The knockback still goes sideways, just the other way."));
        this.registerSetting(warnNoKnockback = new ButtonSetting("Warn without knockback", false,
                "Say so in chat when you hit without sprinting or holding a Knockback weapon, since your " +
                        "rotation cannot affect the knockback at all in that case."));
    }

    @Override
    public void onEnable() {
        active = false;
        appliedOffset = 0.0F;
        targetId = -1;
        releaseYaw = Float.NaN;
        recordingSprint = false;
        clearDelivered = false;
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

    /**
     * What the victim's knockback actually does, not what was asked for.
     *
     * <p>Two numbers matter and neither is the setting. The camera offset is how far the aim was turned; the
     * knockback figure is how far the victim's travel actually turned, and it is always the smaller of the two
     * because the positional half of the impulse does not care where you are looking. At two blocks the camera
     * can hold about eleven degrees while the knockback only turns about nine.</p>
     */
    @Override
    public String getInfo() {
        final String label = MODES[(int) mode.getInput()] + " " + SIDES[(int) side.getInput()] + (flipped ? "*" : "");
        if (!active) {
            return label;
        }

        final String turn = String.format("%.1f", Math.abs(appliedOffset));
        final String shove = String.format("%.1f", Math.abs(knockbackTurn()));
        return label + " " + turn + "\u00B0 \u2192 " + shove + "\u00B0";
    }

    /**
     * How far the victim's knockback direction actually turns, in degrees.
     *
     * <p>The angle of {@code positional + yaw} against the positional direction alone — the difference between
     * where they would have gone and where they now go. This is the number that decides whether the module is
     * doing anything, and it is the one people are surprised by.</p>
     */
    private double knockbackTurn() {
        final EntityLivingBase target = aimed == null ? null : aimed.get();
        final EntityPlayer self = mc.thePlayer;
        if (target == null || self == null) {
            return 0.0D;
        }

        final double dx = self.posX - target.posX;
        final double dz = self.posZ - target.posZ;
        final double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 1.0E-4D) {
            return 0.0D;
        }

        final double radians = Math.toRadians(aimYaw);
        final double directionX = (dx / distance * BASE_IMPULSE) - Math.sin(radians) * SPRINT_IMPULSE;
        final double directionZ = (dz / distance * BASE_IMPULSE) + Math.cos(radians) * SPRINT_IMPULSE;

        final double homeAngle = Math.atan2(dz / distance, dx / distance);
        final double pushedAngle = Math.atan2(directionZ, directionX);

        return MathHelper.wrapAngleTo180_double(Math.toDegrees(pushedAngle - homeAngle));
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
        // Read before vanilla's onLivingUpdate runs. It has not cleared the sprint flag yet, so this is the only
        // point in the tick where a held Ctrl still reads as "wants to sprint". See sprintWanted().
        recordingSprint = wantsSprintThisTick();

        if (hold()) {
            return;
        }
        // Nothing to hold this tick. The camera is still displaced from the last one, so it is walked back
        // here rather than snapped: it is the player's view and it really is a few degrees off.
        advanceRelease();
    }

    /**
     * Re-checks the sprint state on the other side of the tick.
     *
     * <p>Timing is the whole reason this method exists. In {@code Minecraft.runTick} the order is: the player
     * ticks ({@code EntityPlayerSP.onUpdate} → {@code onLivingUpdate}, which both re-asserts and clears
     * sprinting), then {@code clickMouse()} runs. A sprint hit makes vanilla call {@code setSprinting(false)}
     * immediately after it applies the knockback, so by {@code PreUpdateEvent} of the <i>next</i> tick
     * {@code isSprinting()} reads false — and it keeps reading false, because {@code onLivingUpdate} only
     * restores it later in the same tick. Checking there meant every swing in a fast exchange was judged to
     * have no sprint and the module gave up before the hit landed. {@code PostUpdateEvent} is after
     * {@code onLivingUpdate}, so the flag has been restored to whatever the held keys actually say.</p>
     */
    @EventListener
    public void onPostUpdate(@NotNull PostUpdateEvent event) {
        if (recordingAllowed() && wantsSprintThisTick()) {
            clearDelivered = false;
        }
    }

    /**
     * Whether the server will apply a yaw-driven impulse to the <i>upcoming</i> hit.
     *
     * <p>The condition vanilla uses is not "is the player sprinting right now", it is "is the attack carrying
     * sprint knockback". A player holding Ctrl and pushing forward into a target carries it even in the tick
     * right after a previous hit cleared the flag, because the swing was already in flight when it was cleared.
     * Judging that as "no sprint" is what made the module refuse to aim on the first swing of every exchange —
     * exactly when the hit matters.</p>
     *
     * <p>So an unbroken run of held-Ctrl ticks counts, which is how holding Ctrl actually behaves, and a
     * lingering sprint flag counts too. The one case deliberately excluded is a sprint that has already been
     * spent: {@code clearDelivered} is set by {@link #onPostUpdate} after a sprint hit, so the module does not
     * promise displacement for the follow-up swing that vanilla has just cancelled the sprint for.</p>
     */
    private boolean knockbackApplies() {
        final EntityPlayer self = mc.thePlayer;

        if (EnchantmentHelper.getKnockbackModifier(self) > 0) {
            return true;
        }

        if (self.isSprinting()) {
            return true;
        }

        return recordingSprint && !clearDelivered;
    }

    /** The vanilla sprint conditions, read from the keys rather than from the flag that combat clears. */
    private boolean wantsSprintThisTick() {
        if (!recordingAllowed()) {
            return false;
        }

        final EntityPlayer self = mc.thePlayer;

        // Blindness suppresses sprint outright. Note there is deliberately no flight check: vanilla's own test
        // is `allowFlying`, which creative mode sets, and this module only ever needs to agree with vanilla
        // about whether the upcoming swing carries sprint knockback.
        if (self.isPotionActive(Potion.blindness)) {
            return false;
        }

        // Enough food to be allowed to sprint at all.
        if (!(self.getFoodStats().getFoodLevel() > 6.0F || self.capabilities.allowFlying)) {
            return false;
        }

        // movementInput lives on EntityPlayerSP, not on EntityPlayer, so this reads through mc.thePlayer rather
        // than through the EntityPlayer local above.
        final MovementInput input = mc.thePlayer.movementInput;
        if (input == null) {
            return false;
        }

        // Vanilla's own gate. EntityPlayerSP.onLivingUpdate uses a flat `float f = 0.8F` against moveForward —
        // it is not the health-dependent 0.3/0.8 pair that lives in EntityLivingBase's AI path, and getting
        // that wrong here would read a walking player as sprinting.
        if (input.moveForward < SPRINT_MOVE_THRESHOLD || self.isCollidedHorizontally) {
            return false;
        }

        // keyBindSprint covers both the toggle and the plain Ctrl hold, because the toggle rebinds this field.
        return mc.gameSettings.keyBindSprint.isKeyDown();
    }

    private boolean recordingAllowed() {
        return Utils.nullCheck() && mc.currentScreen == null;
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
        // holds the displaced yaw, so reading it directly next tick would measure the hit box window from the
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

        // Armour stripped case, and the one that makes people think the module is broken: with no sprint and
        // no Knockback enchantment, the server's knockback is positional only and no rotation of yours can
        // move it. Saying so is better than silently doing nothing.
        //
        // The warning latches so it is said once per stretch of failed hits, and re-arms at the line below as
        // soon as a hit does qualify. Note that this branch means the player is not sprinting *and* is not
        // holding a Knockback weapon, so the advice is always the same — vanilla clears the sprint flag
        // (attackTargetEntityWithCurrentItem → setSprinting(false)) at the moment a sprint hit lands, and every
        // wall bump or incoming hit clears it too, so on a fast exchange the second and third swings really do
        // carry positional-only knockback. Re-sprinting is the fix, and saying so is the point of the message.
        if (!knockbackApplies()) {
            if (warnNoKnockback.isToggled() && !warned) {
                Utils.sendMessage("&e[KB Displacement] &7No knockback hit: sprint or hold a Knockback "
                        + "weapon, or your aim cannot change the direction.");
                warned = true;
            }
            startRelease();
            return false;
        }
        warned = false;

        airborne = !target.onGround;

        // Try the requested side first; if it has no room, optionally take the other one. A displacement to the
        // wrong side is still a displacement, which is what the alternative amounts to.
        final float magnitude = modeMagnitude();
        flipped = false;
        float fitted = fitFor(target, base, magnitude);
        if (fitted == 0.0F && flipWhenBlocked.isToggled()) {
            flipped = true;
            fitted = fitFor(target, base, magnitude);
        }

        // Zero means no offset in either direction both lands and turns the knockback. Nothing to hold the
        // camera out for.
        if (fitted == 0.0F) {
            flipped = false;
            startRelease();
            return false;
        }

        final float held = RotationUtils.normalize(base + fitted);
        if (lineOfSight.isToggled() && !hasSight(held, mc.thePlayer.rotationPitch)) {
            flipped = false;
            startRelease();
            return false;
        }

        aimYaw = held;
        aimPitch = mc.thePlayer.rotationPitch;
        appliedOffset = fitted;
        appliedSign = Math.signum(fitted);
        targetId = target.getEntityId();
        aimed = new WeakReference<>(target);
        active = true;

        publish();
        return true;
    }

    /** The full requested offset, in the direction {@link #sideSign()} currently says. */
    private float modeMagnitude() {
        final int index = (int) mode.getInput();
        return index == 3 ? (float) angle.getInput() : MODE_ANGLE[index];
    }

    /**
     * The largest offset of this magnitude that both keeps the click on the box and turns the knockback.
     *
     * <p>Two limits, because there are two things to satisfy. The camera has to stay on the victim for the
     * attack to resolve at all, and the <i>resultant</i> of the positional and yaw impulses has to stay within
     * their half-width for the hit to be a displacement rather than a shove past them. The second is far
     * tighter, which is the whole reason this module reports what it actually achieved.</p>
     */
    private float fitFor(EntityLivingBase target, float baseYaw, float magnitude) {
        final float requested = sideSign() * magnitude;
        final float[] window = yawWindowForKnockback(target, baseYaw);

        final float fitted = fitCheck(window, requested);
        if (fitted == 0.0F || !hitCheck.isToggled()) {
            return fitted;
        }

        // Confirm on the real arithmetic rather than trusting the window: the window is a linearisation of the
        // vector sum, and the sum is what actually happens. Airborne victims get their result checked with the
        // same margin stretched, since a falling target has nothing to be measured against.
        final float sign = Math.signum(fitted);
        final int steps = (int) (Math.abs(fitted) / FIT_STEP);

        for (int i = 0; i <= steps; i++) {
            final float candidate = sign * (Math.abs(fitted) - i * FIT_STEP);
            if (resultantHits(target, baseYaw + candidate)) {
                return candidate;
            }
        }

        return airborne ? fitted : 0.0F;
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
     * The offset the mode and side ask for, before any fitting. Signed, in degrees.
     *
     * <p>Aiming at a yaw of {@code attackerYaw} pushes the victim toward {@code attackerYaw + 180}. So
     * <i>additional</i> yaw means "shove further round this way", and the requested offset is measured that way
     * rather than as a bearing. {@link #sideSign()} decides which way that is, and can flip it when the
     * requested side has no room.</p>
     */
    private float signedOffset() {
        final int index = (int) mode.getInput();
        final float magnitude = index == 3 ? (float) angle.getInput() : MODE_ANGLE[index];
        return sideSign() * magnitude;
    }

    /**
     * Which way round to add yaw.
     *
     * <p>Normally just the Side setting. When {@code Flip when blocked} is on and the requested side has no
     * room in the hit box, the sign is inverted so the knockback still goes sideways rather than the module
     * silently doing nothing — the direction differs, but for the cases this is useful in (off a ledge, into a
     * wall, across a bridge) the other side is still a displacement, while no displacement is not.</p>
     */
    private float sideSign() {
        final float sign = side.getInput() == 0 ? 1.0F : -1.0F;
        return flipped ? -sign : sign;
    }

    /**
     * The range of yaw offsets, relative to the given aim, that still land on the opponent's box.
     *
     * <p>Returned as {@code {minOffset, maxOffset, minPitch, maxPitch}} with the offsets wrapped to plus or
     * minus 180, so the caller compares a signed offset directly and never has to reason about the seam at the
     * 180th meridian.</p>
     */
    private float[] yawWindow(@NotNull EntityLivingBase target, float baseYaw) {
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
                            PlayerRotation.getYaw(corner) - baseYaw);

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
     * The largest part of a requested offset that still falls inside the window.
     *
     * <p>Walks down from the full angle and stops at the first offset that lands, so the result is the strongest
     * displacement the geometry allows rather than the weakest one that happens to fit. Zero means the
     * requested side has no room at all.</p>
     */
    private float fitCheck(float[] window, float offset) {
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
     * How much yaw displacement actually reaches the victim's velocity.
     *
     * <p>This is the part that makes the module honest, and it is not obvious from reading the client alone.
     * Two impulses combine on the victim:</p>
     *
     * <ul>
     *     <li>the base knockback, from {@code EntityLivingBase.knockBack}, pushed along
     *     {@code attacker.pos - victim.pos} — a <b>positional</b> direction, and the bigger impulse;</li>
     *     <li>the sprint / Knockback impulse in {@code attackTargetEntityWithCurrentItem}, pushed along
     *     {@code -sin(attacker.rotationYaw), cos(attacker.rotationYaw)} at half the magnitude.</li>
     * </ul>
     *
     * <p>So the yaw does not set the direction, it adds a vector to it. Asking for a large angle barely turns
     * the result, because the positional half still dominates and does not care where you are looking. The real
     * worst case is therefore the <b>resultant</b> of the two vectors — {@code 0.065} along the positional
     * direction plus {@code 0.5} along the yaw direction — and both have to still point into the opponent's hit
     * box, or the click resolves to the victim's own bounding box and misses.</p>
     *
     * <p>Which means the honest limit on how far the knockback can be turned is much smaller than the limit on
     * how far the camera can be turned, and it shrinks with the square root of range. Requesting a bigger angle
     * is still allowed — the knockback does keep turning, just slowly — but the module reports what it gets.</p>
     */
    private float[] yawWindowForKnockback(@Nullable EntityLivingBase target, float baseYaw) {
        final float[] cameraWindow = target == null
                ? new float[]{-180.0F, 180.0F, -90.0F, 90.0F}
                : yawWindow(target, baseYaw);

        if (!hitCheck.isToggled()) {
            return cameraWindow;
        }

        final float[] knockbackWindow = knockbackWindow(target, baseYaw);
        if (knockbackWindow == null) {
            return cameraWindow;
        }

        // The tighter of the two: the camera has to point at the box for the click to land, and the combined
        // impulse has to point at the box for the hit to be a displacement rather than a shove anywhere.
        return new float[]{
                Math.max(cameraWindow[0], knockbackWindow[0]),
                Math.min(cameraWindow[1], knockbackWindow[1]),
                cameraWindow[2],
                cameraWindow[3]
        };
    }

    /**
     * The range of yaw offsets whose combined knockback still points at the victim.
     *
     * <p>Mirrors the server's arithmetic exactly, in units of blocks-per-tick: the positional impulse is
     * {@code 0.065} over the unit vector from victim to attacker, the yaw impulse is {@code 0.5} along
     * {@code -sin(yaw), cos(yaw)}, and the direction the victim travels is their sum. The victim is treated as
     * its centre plus half its width along the axis perpendicular to the approach — the margin that decides
     * whether the combined push sends them across the box or past it.</p>
     */
    private @Nullable float[] knockbackWindow(@NotNull EntityLivingBase target, float baseYaw) {
        final EntityPlayer self = mc.thePlayer;

        final double dx = self.posX - target.posX;
        final double dz = self.posZ - target.posZ;
        final double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 1.0E-4D) {
            return null;
        }

        // The direction knockBack actually pushes the victim is victim - attacker, i.e. the NEGATIVE of dx/dz.
        // This is where an earlier version of this method was wrong by a flat 180 degrees: knockBack is called
        // with (attacker.pos - victim.pos) and does `motion -= d / len * 0.4`, and that inner minus flips it, so
        // the push points from the attacker out through the victim.
        final double positionalX = -dx / distance * BASE_IMPULSE;
        final double positionalZ = -dz / distance * BASE_IMPULSE;

        // Half the victim's width, which is the angular margin the resultant may stray by.
        final double halfWidth = target.width / 2.0D;
        final double margin = Math.atan2(halfWidth, distance) * 180.0D / Math.PI;

        // Slightly inside the box rather than exactly on the edge, so the fit does not sit on a boundary that
        // integer world coordinates can push it over. An airborne victim has no friction holding them to their
        // own centre line, so the margin is stretched — this is the one place AIRBORNE_FACTOR belongs, because
        // widening the window is what actually lets a bigger offset through; scaling the request would only be
        // clamped straight back down by the window here.
        final double allowed = margin * (airborne ? AIRBORNE_FACTOR : 1.0D) * 0.92D;
        final float limit = (float) Math.max(1.0D, allowed);

        return new float[]{-limit, limit, -90.0F, 90.0F};
    }

    private boolean resultantHits(EntityLivingBase target, float yaw) {
        final EntityPlayer self = mc.thePlayer;

        final double dx = self.posX - target.posX;
        final double dz = self.posZ - target.posZ;
        final double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 1.0E-4D) {
            return true;
        }

        final double radians = Math.toRadians(yaw);
        // Positional term is victim - attacker (see knockbackWindow); the yaw term is vanilla's own
        // (-sin, +cos) * 0.5 from attackTargetEntityWithCurrentItem.
        final double directionX = (-dx / distance * BASE_IMPULSE) - Math.sin(radians) * SPRINT_IMPULSE;
        final double directionZ = (-dz / distance * BASE_IMPULSE) + Math.cos(radians) * SPRINT_IMPULSE;

        // The victim's own back direction is the bearing it would travel on with no displacement at all, and
        // that is the same victim - attacker vector, so it must be negated here too.
        final double homeX = -dx / distance;
        final double homeZ = -dz / distance;

        final double homeAngle = Math.atan2(homeZ, homeX);
        final double pushedAngle = Math.atan2(directionZ, directionX);

        final double halfWidth = target.width / 2.0D;
        final double margin = Math.atan2(halfWidth, distance) * (airborne ? AIRBORNE_FACTOR : 1.0D);

        return Math.abs(MathHelper.wrapAngleTo180_double(Math.toDegrees(pushedAngle - homeAngle))) <=
                Math.toDegrees(margin);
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
