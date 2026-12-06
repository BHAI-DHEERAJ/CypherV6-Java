package keystrokesmod.module.impl.combat;

import keystrokesmod.event.client.ClickEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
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

/**
 * Faces sideways for an instant before the hit, so the victim is knocked across instead of back,
 * then faces back — the camera never moves.
 *
 * <h3>Where the knockback direction comes from</h3>
 *
 * <p>In 1.8 an attack packet carries no angle of its own. {@code C02PacketUseEntity} is an entity id
 * and an action, nothing more. The direction a victim travels is decided by
 * {@code EntityPlayer#attackTargetEntityWithCurrentItem}, which reads the attacker's own
 * {@code rotationYaw} and feeds it to {@code addVelocity(-sin yaw, ·, cos yaw)}.</p>
 *
 * <p>The yaw the <i>server</i> reads there is its own copy of the player, which is only ever updated
 * by a {@code C03PacketPlayer}. So the question this module answers is not "what angle do I put on the
 * hit" — there is nowhere to put one — but "what did the server last hear my yaw to be, at the moment
 * it handles this hit".</p>
 *
 * <h3>Why the flick has to be sent, not just set</h3>
 *
 * <p>The tempting implementation is to set a silent rotation and let the tick's movement packet carry
 * it. That lands one hit late, permanently, and for a reason worth spelling out. Vanilla's
 * {@code Minecraft.runTick} resolves the crosshair first
 * ({@code entityRenderer.getMouseOver(1.0F)}), dispatches the attack next ({@code clickMouse}), and
 * only then ticks the player ({@code theWorld.updateEntities}), which is where the movement packet is
 * written. The attack is therefore always queued <i>before</i> the rotation that tick, and the server
 * processes them in that order — so the hit reads the yaw from before the flick.</p>
 *
 * <p>What does work is writing a look packet at the instant the hit is dispatched, which puts it
 * ahead of the attack in the same buffer with nothing between them. The server then reads the flick
 * when it handles the hit. That single packet is the whole mechanism:</p>
 *
 * <pre>
 * C05PacketPlayerLook(flickYaw, pitch, onGround)   ← inserted, immediately before
 * C02PacketUseEntity(victim, ATTACK)               ← vanilla's own attack, untouched
 * </pre>
 *
 * <p>It also cleans up after itself. The tick's ordinary movement packet is sent later with the
 * player's real yaw, because this module never writes {@code rotationYaw} — so the flick exists for
 * exactly the gap between those two packets and there is no state left behind, no release to walk
 * back, and nothing to reconcile if the fight ends mid-swing.</p>
 *
 * <h3>Why the hit still lands</h3>
 *
 * <p>The server never inspects the angle of an attack.
 * {@code NetHandlerPlayServer#processUseEntity} checks only {@code canEntityBeSeen} and a squared
 * distance of 36 — 9, or 3 blocks, when line of sight fails. The client resolved the hit with the
 * real crosshair, so the target is legitimate; it is only the facing that changed. Damage, reach and
 * velocity magnitude are all untouched. This module moves the knockback, it does not add to it.</p>
 *
 * <h3>What the player sees</h3>
 *
 * <p>Their own camera, arm and body, because none of the three rotation fields is written. The
 * client's local copy of the attack runs on the real yaw too — {@code PlayerControllerMP.attackEntity}
 * calls {@code attackTargetEntityWithCurrentItem} locally before this module has done anything — so
 * the damage number, the hit sound and the local reaction all stay on the target where they belong.</p>
 *
 * <p>The one thing that is visible on the wire is the extra look packet. It is a single frame of a
 * different facing immediately followed by the real one, which is what the technique is; there is no
 * version of this that both changes the server's yaw for the hit and leaves no trace of it.</p>
 */
public class HitFlick extends Module {
    /** Right of the view: yaw increases clockwise in 1.8, so a positive offset is a left-hand turn. */
    private static final float RIGHT = -90.0F;
    private static final float LEFT = 90.0F;
    private static final float BEHIND = 180.0F;

    private static final int SIDE_RIGHT = 0;
    private static final int SIDE_LEFT = 1;
    private static final int SIDE_RANDOM = 2;
    private static final int SIDE_BEHIND = 3;
    private static final int SIDE_CUSTOM = 4;

    private static final String[] SIDES = new String[]{"Right", "Left", "Random", "Behind", "Custom"};

    private final ModeSetting side;
    private final SliderSetting customAngle;
    private final ButtonSetting requireKnockback;
    private final ButtonSetting warnNoKnockback;
    private final ButtonSetting throughWalls;
    private final SliderSetting range;

    /** Written by a click, read once at the attack, and cleared either way. */
    private int armedTargetId = -1;
    private float armedYaw;

    private boolean warned;

    public HitFlick() {
        super("HitFlick", category.combat, "Turns a hit's knockback sideways without moving your view.");

        this.registerSetting(side = new ModeSetting("Side", SIDES, 0,
                "Which way the victim is sent, relative to where you are aiming.\n" +
                        "Right / Left are your own right and left.\n" +
                        "Random picks one per hit.\n" +
                        "Behind turns the hit fully around.\n" +
                        "Custom uses the angle slider."));
        this.registerSetting(customAngle = new SliderSetting("Angle", 120.0D, 30.0D, 180.0D, 5.0D,
                "°", () -> side.getInput() == SIDE_CUSTOM));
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
        disarm();
        warned = false;
    }

    @Override
    public void onDisable() {
        disarm();
        warned = false;
    }

    @Override
    public String getInfo() {
        final int mode = (int) side.getInput();
        return mode == SIDE_CUSTOM ? (int) customAngle.getInput() + "°" : SIDES[mode];
    }

    // ------------------------------------------------------------------ arming

    /**
     * The only place a flick is born: the player's own click, about to become an attack.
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

        disarm();

        final MovingObjectPosition over = mc.objectMouseOver;
        if (over == null || over.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY) {
            return;
        }

        final Entity hit = over.entityHit;
        if (hit == null || !(hit instanceof EntityLivingBase) || hit == mc.thePlayer) {
            return;
        }

        if (!knockbackApplies()) {
            // Once per stretch of hits, not once per click: a player who is not sprinting swings
            // several times a second and does not need the same line each time.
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

        armedYaw = RotationUtils.normalize(bearingTo(hit) + offset());
        armedTargetId = hit.getEntityId();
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
                // The slider is a magnitude, and the sign alone decides the side, so a mirrored flick
                // is still reachable — Right at 90 and Left at 90 are the same angle from opposite
                // approaches, and Custom is the way to ask for one side with an unusual amount.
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

        return throughWalls.isToggled() || visible(target);
    }

    /** Vanilla's own line-of-sight test, run from the eyes so it matches what the server will do. */
    private boolean visible(@NotNull Entity target) {
        final Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);
        final Vec3 centre = new Vec3(target.posX, target.posY + target.getEyeHeight(), target.posZ);
        return mc.theWorld.rayTraceBlocks(eyes, centre) == null;
    }

    private void disarm() {
        armedTargetId = -1;
        armedYaw = 0.0F;
    }

    // ------------------------------------------------------------------ delivering

    /**
     * Called from the head of {@code PlayerControllerMP.attackEntity}, before the attack is queued.
     *
     * <h3>Why here, and not on the event next to it</h3>
     *
     * <p>This is the last point in the tick at which the victim is known and the attack has not been
     * written yet. Queuing the look packet from here puts it in the buffer immediately ahead of the
     * {@code C02PacketUseEntity} that follows, in the same tick, which is the only arrangement the
     * server will read in the right order.</p>
     *
     * <p>The flick is matched on entity id and then cleared whether or not it fired. That is what
     * makes it one-shot: a click whose target walked out of range, or a click that turned out to be
     * aimed at a block, leaves nothing armed for some later hit to pick up.</p>
     */
    public static void onAttack(@NotNull Entity target) {
        final HitFlick flick = ModuleManager.hitFlick;
        if (flick == null || !flick.isEnabled() || !flick.isArmedFor(target)) {
            return;
        }

        final float yaw = flick.armedYaw;
        flick.disarm();

        if (!Utils.nullCheck()) {
            return;
        }

        // Pitch and the ground flag are the player's own. Only the yaw is the flick: the server keeps
        // one angle per player, so sending a coherent pitch here avoids a packet that contradicts the
        // movement update arriving moments later.
        PacketUtils.sendPacketNoEvent(new C03PacketPlayer.C05PacketPlayerLook(
                yaw, mc.thePlayer.rotationPitch, mc.thePlayer.onGround));
    }

    private boolean isArmedFor(@NotNull Entity target) {
        return armedTargetId != -1 && armedTargetId == target.getEntityId();
    }
}
