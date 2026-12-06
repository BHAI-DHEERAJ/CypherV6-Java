package keystrokesmod.module.impl.combat;

import keystrokesmod.event.client.ClickEvent;
import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Snaps the view sideways for exactly one tick, hits from there, and snaps back.
 *
 * <p>Everything happens inside the single tick of the click, and the turn is real — written to
 * {@code rotationYaw} and sent on a look packet — because the server only ever registers a rotation
 * it has been told about.
 *
 * <h3>Where the knockback direction actually comes from</h3>
 *
 * <p>In 1.8 an attack packet carries no angle. {@code C02PacketUseEntity} is an entity id and an
 * action, nothing more. The direction a victim travels is decided by
 * {@code EntityPlayer#attackTargetEntityWithCurrentItem}, which reads the attacker's own
 * {@code rotationYaw} and passes it to {@code addVelocity(-sin yaw, ·, cos yaw)}.</p>
 *
 * <p>And the yaw that matters there is the server's copy of the player, which is only ever updated
 * by a {@code C03PacketPlayer}. So the question is not "what angle do I put on the hit" — there is
 * nowhere to put one — but "what did the server last hear my yaw to be, when it handles this hit".</p>
 *
 * <h3>Why the turn has to be real</h3>
 *
 * <p>Because that is the only thing the server recognises. A rotation kept only in the client's
 * silent-rotation slot is invisible to the server until the movement packet of a later tick carries
 * it, and by then the hit has already been processed with the old angle. Which brings up the second
 * half of the problem, and it is a matter of ordering inside one tick:</p>
 *
 * <pre>
 * runTick:
 *   getMouseOver(1.0F)   crosshair resolved — the victim is now fixed
 *   clickMouse()         attack written to the buffer
 *   updateEntities()     onUpdateWalkingPlayer sends the movement packet
 * </pre>
 *
 * <p>The attack is always written <i>before</i> that tick's movement packet, and the server processes
 * the buffer in order. A yaw set for "this tick" is therefore always read by the <i>previous</i>
 * attack: one hit late, permanently. That is exactly the shape of a feature that appears to do
 * nothing.</p>
 *
 * <p>So the turn is applied where it can be seen and where it can be ordered. At the head of
 * {@code PlayerControllerMP.attackEntity} — after the victim is known and before the attack is
 * queued — the player's real yaw is set to the flick angle and a look packet carrying it is written
 * immediately. The attack then queues behind that packet, in the same tick, with nothing between
 * them:</p>
 *
 * <pre>
 * C05PacketPlayerLook(flickYaw, pitch, onGround)   ← inserted here
 * C02PacketUseEntity(victim, ATTACK)               ← vanilla's own, untouched
 * </pre>
 *
 * <p>Because the yaw is written to {@code rotationYaw} itself and not to the silent slot, three
 * things follow at once. The server registers the turn twice over — once from the explicit look
 * packet and once from the ordinary movement packet of the same tick, which now carries the same
 * angle. The client's own local copy of the attack, which runs a moment later inside
 * {@code attackEntity}, uses the flicked yaw too, so the victim visibly leaves in the same direction
 * on this screen as on the server instead of snapping across. And the turn is on screen for the one
 * tick it exists, which is what a flick is.</p>
 *
 * <h3>Why exactly one tick</h3>
 *
 * <p>The restore happens at the very start of the next tick, before the crosshair is resolved, so the
 * flick covers one movement packet and no more. The angle is removed by subtracting the offset that
 * was added rather than by writing back a remembered value, so any mouse movement the player made in
 * the meantime survives the snap — the module takes back its own contribution and nothing else.</p>
 *
 * <p>One tick is also all a flick should be. Held any longer it stops being a flick and becomes a
 * camera the player did not ask for; held any shorter and the server has nothing to register.</p>
 *
 * <h3>Why the hit still lands from the new angle</h3>
 *
 * <p>The server never inspects the angle of an attack.
 * {@code NetHandlerPlayServer#processUseEntity} checks only {@code canEntityBeSeen} and a squared
 * distance of 36 — 9, or 3 blocks, when line of sight fails. The client resolved the hit with the
 * real crosshair a fraction earlier in the same tick, so the target is legitimate; only the facing
 * changed. Damage, reach and velocity magnitude are untouched: this moves the knockback, it does not
 * add to it.</p>
 */
public class HitFlick extends Module {
    /**
     * Right of the view. Yaw increases clockwise seen from above, so a positive offset turns to the
     * player's own right — checked against the knockback vector rather than assumed: facing yaw 0
     * (positive Z), an offset of +90 gives {@code addVelocity(-sin 90, ·, cos 90)} = {@code (-0.5, ·, 0)},
     * which pushes the victim towards negative X. Facing positive Z, negative X is the right hand.
     */
    private static final float RIGHT = 90.0F;
    private static final float LEFT = -90.0F;
    private static final float BEHIND = 180.0F;

    private static final int SIDE_RIGHT = 0;
    private static final int SIDE_LEFT = 1;
    private static final int SIDE_RANDOM = 2;
    private static final int SIDE_BEHIND = 3;
    private static final int SIDE_CUSTOM = 4;

    private static final String[] SIDES = new String[]{"Right", "Left", "Random", "Behind", "Custom"};

    private final ModeSetting side;
    private final SliderSetting customAngle;
    private final ButtonSetting visible;
    private final ButtonSetting requireKnockback;
    private final ButtonSetting warnNoKnockback;
    private final ButtonSetting throughWalls;
    private final SliderSetting range;

    /** Armed by a click: the victim of the attack that is about to leave. */
    private @Nullable Entity armedTarget;

    /** True between the attack and the start of the next tick, while the camera is actually turned. */
    private boolean turned;

    /**
     * True when the flick angle was handed to the rotation handler instead of written to the camera.
     *
     * <p>The handler throws its collected rotation away at the head of every tick and re-collects it, so
     * a silent flick only exists for the tick that asked for it. This flag is what skips the camera
     * restore in that case — there is nothing on the camera to restore, and subtracting an offset that
     * was never added would turn the player the wrong way.</p>
     */
    private boolean silent;

    /** What was added to the yaw, so the restore removes exactly that and nothing the player did. */
    private float appliedOffset;

    private boolean warned;

    public HitFlick() {
        super("HitFlick", category.combat, "Turns the view for one tick so the hit knocks back sideways.");

        this.registerSetting(side = new ModeSetting("Side", SIDES, 0,
                "Which way the victim is sent, relative to where you are aiming.\n" +
                        "Right / Left are your own right and left.\n" +
                        "Random picks one per hit.\n" +
                        "Behind turns the hit fully around.\n" +
                        "Custom uses the angle slider."));
        this.registerSetting(customAngle = new SliderSetting("Angle", 90.0D, 30.0D, 180.0D, 5.0D,
                "°", () -> side.getInput() == SIDE_CUSTOM));
        this.registerSetting(visible = new ButtonSetting("Visible", true,
                "Turn the actual view for the one tick of the flick, so the turn is on screen.\n" +
                        "Off keeps the camera still and only the packet carries the angle."));
        this.registerSetting(requireKnockback = new ButtonSetting("Require knockback", true,
                "Only flick hits that knock back anyway: sprinting, or a Knockback weapon.\n" +
                        "Off flicks every hit, including ones that will not move the victim."));
        this.registerSetting(warnNoKnockback = new ButtonSetting("Warn no knockback", true,
                "Says once when a hit carries no knockback, so a flick that does nothing is not silent."));
        this.registerSetting(throughWalls = new ButtonSetting("Through walls", false,
                "Allow a flick when there is no line of sight to the victim.\n" +
                        "The server halves the allowed distance to 3 blocks when it cannot see them."));
        this.registerSetting(range = new SliderSetting("Range", 3.0D, 1.0D, 6.0D, 0.1D, "m"));

    }

    @Override
    public void onEnable() {
        reset();
        warned = false;
    }

    @Override
    public void onDisable() {
        release();
        reset();
        warned = false;
    }

    @Override
    public String getInfo() {
        final int mode = (int) side.getInput();
        return mode == SIDE_CUSTOM ? (int) customAngle.getInput() + "°" : SIDES[mode];
    }

    // ------------------------------------------------------------------ arming

    /**
     * Records the victim the click is about to hit. The angle itself is measured later, at the
     * attack, so it is taken from where the victim actually is at that moment rather than a tick
     * earlier.
     *
     * <p>Deliberately <i>not</i> {@code AttackEntityEvent}. That fires inside
     * {@code PlayerControllerMP.attackEntity}, which every aura and trigger module also reaches, so
     * hooking it would mean adopting their hits as well. {@code ClickEvent} is the mouse button and
     * nothing else, so a KillAura swing is never flicked by this module.</p>
     *
     * <p>The victim is read the way vanilla reads it. {@code objectMouseOver} was written by the
     * render pass of this same tick, before the click queue is drained, so it is not an estimate of
     * what the click hits — it is what the click hits.</p>
     */
    @EventListener
    public void onClick(@NotNull ClickEvent event) {
        if (!Utils.nullCheck() || !mc.playerController.isNotCreative()) {
            return;
        }

        armedTarget = null;

        final MovingObjectPosition over = mc.objectMouseOver;
        if (over == null || over.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY) {
            return;
        }

        final Entity hit = over.entityHit;
        if (!(hit instanceof EntityLivingBase) || hit == mc.thePlayer) {
            return;
        }

        if (!knockbackApplies()) {
            // Once per stretch of hits, not once per click: a player who is not sprinting swings
            // several times a second and does not need the same line repeated at them.
            if (requireKnockback.isToggled() && warnNoKnockback.isToggled() && !warned) {
                Utils.sendMessage("&e[HitFlick] &7No knockback on this hit: sprint, or hold a "
                        + "Knockback weapon, or the victim will not be displaced.");
                warned = true;
            }
            return;
        }

        warned = false;

        if (!targetable(hit)) {
            return;
        }

        armedTarget = hit;
    }

    /**
     * Whether vanilla's own hit would carry knockback.
     *
     * <p>The sprint flag, not the key. Vanilla clears the flag the moment a sprint hit lands — the
     * tail of {@code attackTargetEntityWithCurrentItem} is {@code setSprinting(false)} — so during a
     * fast exchange the second swing of a burst genuinely does not knock back. Reading the flag is
     * the difference between being right about that and flicking hits that were never going to move
     * anyone.</p>
     */
    private boolean knockbackApplies() {
        final EntityPlayer self = mc.thePlayer;
        return self.isSprinting() || EnchantmentHelper.getKnockbackModifier(self) > 0;
    }

    /** The requested turn, chosen per hit so {@code Random} is per hit rather than per tick. */
    private float offset() {
        switch ((int) side.getInput()) {
            case SIDE_LEFT:
                return LEFT;
            case SIDE_RANDOM:
                return Math.random() < 0.5D ? LEFT : RIGHT;
            case SIDE_BEHIND:
                return BEHIND;
            case SIDE_CUSTOM:
                return (float) customAngle.getInput();
            default:
                return RIGHT;
        }
    }

    /**
     * The compass bearing from the player to the victim, in degrees.
     *
     * <p>1.8's convention, written out because this is the part that is easiest to get wrong: yaw
     * zero faces positive Z, and the look vector is {@code (-sin yaw, cos yaw)}. The bearing to a
     * point is therefore {@code atan2(-dx, dz)}. The usual maths convention, {@code atan2(dz, dx)},
     * is ninety degrees out — it would flick to the wrong side while looking entirely plausible.</p>
     *
     * <p>Measured to the victim's position rather than to the point the crosshair crossed, because
     * the knockback follows the yaw towards the body. Taking the body makes the result independent of
     * where in the hitbox the player aimed, which is the part of their aim they do not control
     * precisely and the part that would otherwise leak a few degrees of error into the knockback.</p>
     */
    private float bearingTo(@NotNull Entity target) {
        final double dx = target.posX - mc.thePlayer.posX;
        final double dz = target.posZ - mc.thePlayer.posZ;

        if (dx * dx + dz * dz < 1.0E-4D) {
            return mc.thePlayer.rotationYaw;
        }

        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** The existing filters, reused rather than reimplemented, so this agrees with the other combat modules. */
    private boolean targetable(@NotNull Entity target) {
        if (target instanceof EntityArmorStand) {
            return false;
        }

        if (target instanceof EntityPlayer) {
            if (Utils.isFriended((EntityPlayer) target) || Utils.isTeamMate(target)) {
                return false;
            }
            if (AntiBot.isBot(target)) {
                return false;
            }
        }

        if (target.getDistanceToEntity(mc.thePlayer) > range.getInput()) {
            return false;
        }

        return throughWalls.isToggled() || visibleToEye(target);
    }

    /** Vanilla's own line-of-sight test, run from the eyes so it matches what the server will do. */
    private boolean visibleToEye(@NotNull Entity target) {
        final Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);
        final Vec3 centre = new Vec3(target.posX, target.posY + target.getEyeHeight(), target.posZ);
        return mc.theWorld.rayTraceBlocks(eyes, centre) == null;
    }

    // ------------------------------------------------------------------ turning

    /**
     * Called from the head of {@code PlayerControllerMP.attackEntity}, before the attack is queued.
     *
     * <h3>Why here</h3>
     *
     * <p>This is the last point in the tick where the victim is known and the attack has not been
     * written yet, which is exactly the window the ordering needs: the look packet goes into the
     * buffer, and then vanilla puts the {@code C02PacketUseEntity} behind it.</p>
     *
     * <p>Both halves matter. The explicit look packet is what the server reads when it handles the
     * hit, because the ordinary movement packet of this tick is written too late. And writing
     * {@code rotationYaw} as well is what makes the turn real — visible for the tick, consistent with
     * the movement packet that follows, and used by the local copy of the attack so the victim leaves
     * the same direction on this screen as on the server.</p>
     *
     * <p>Cleared whether or not it fires, so a click whose target stepped out of range, or a click
     * that turned out to be aimed at a block, leaves nothing armed for a later hit to pick up.</p>
     */
    public static void onAttack(@NotNull Entity target) {
        final HitFlick flick = ModuleManager.hitFlick;

        if (flick == null || !flick.isEnabled()) {
            return;
        }

        final @Nullable Entity armed = flick.armedTarget;
        flick.armedTarget = null;

        if (armed == null || armed != target || !Utils.nullCheck()) {
            return;
        }

        // Two attacks in one tick is possible with a double-click module. Unwind the first flick
        // before measuring the second, or the offsets would compound and the restore would leave the
        // camera short of where the player left it.
        flick.release();

        flick.turn(RotationUtils.normalize(flick.bearingTo(target) + flick.offset()));
    }

    /**
     * Applies the flick: the view, the packet, and the record of what was added.
     *
     * <p>{@code prevRotationYaw} and the head yaw are written alongside the current yaw so the
     * renderer interpolates between the same two angles and shows the turn immediately rather than
     * easing into it over a frame. That is also what keeps the third-person body and the arm in the
     * same place as the camera for the tick.</p>
     */
    private void turn(float yaw) {
        final EntityPlayer self = mc.thePlayer;

        if (visible.isToggled()) {
            appliedOffset = wrap(yaw - self.rotationYaw);
            turned = true;
            silent = false;

            self.rotationYaw = yaw;
            self.prevRotationYaw = yaw;
            self.rotationYawHead = yaw;
            self.prevRotationYawHead = yaw;
        } else {
            appliedOffset = 0.0F;
            turned = false;

            // Not moving the camera still has to move the angle the server is told about. The rotation
            // handler is the channel for exactly that: it overrides getLook for the crosshair, and
            // MixinEntityPlayerSP builds the movement packet inside the handler's rotation window, so
            // the tick's C03 carries this yaw while the camera stays put. Writing nothing here at all
            // is what made "Visible off" a no-op before.
            silent = true;
            RotationHandler.setRotationYaw(yaw);
        }

        // Sent regardless: even with the view left alone, the server has to have this angle before it
        // processes the attack, and the movement packet that would otherwise carry it is written
        // after the attack in this same tick.
        PacketUtils.sendPacketNoEvent(new C03PacketPlayer.C05PacketPlayerLook(
                yaw, self.rotationPitch, self.onGround));
    }

    /**
     * Puts the camera back at the start of the next tick, before anything reads it.
     *
     * <p>Subtracting the offset rather than writing back a remembered yaw is what preserves whatever
     * the player did with the mouse during the tick. The module removes its own contribution and
     * leaves the rest of the yaw exactly as it found it, so a flick never accumulates drift — the
     * failure mode of restoring a stored value, where every flick quietly steals a few degrees.</p>
     */
    @EventListener(priority = 10)
    public void onPreTick(@NotNull PreTickEvent event) {
        if (turned) {
            release();
        }
    }

    /** Removes the offset once. Safe to call when nothing is applied. */
    private void release() {
        if (silent) {
            silent = false;
            appliedOffset = 0.0F;
            turned = false;
            return;
        }

        if (!turned) {
            appliedOffset = 0.0F;
            return;
        }

        final EntityPlayer self = mc.thePlayer;
        turned = false;

        if (self != null && appliedOffset != 0.0F) {
            final float restored = RotationUtils.normalize(self.rotationYaw - appliedOffset);

            self.rotationYaw = restored;
            self.prevRotationYaw = restored;
            self.rotationYawHead = restored;
            self.prevRotationYawHead = restored;
        }

        appliedOffset = 0.0F;
    }

    private void reset() {
        armedTarget = null;
    }

    /**
     * Wraps to plus or minus 180, matching the convention the click GUI and {@code rotationYaw} use.
     *
     * <p>Written out rather than calling {@code MathHelper.wrapAngleTo180_float} for the same reason
     * the bearing is: this is the arithmetic the whole module rests on, and it should be readable
     * where it is used.</p>
     */
    private static float wrap(float angle) {
        angle %= 360.0F;
        if (angle >= 180.0F) {
            angle -= 360.0F;
        }
        if (angle < -180.0F) {
            angle += 360.0F;
        }
        return angle;
    }
}
