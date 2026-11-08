package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S08PacketPlayerPosLook;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Holds an incoming knockback packet back for a moment, so the knockback arrives late instead of
 * being reduced.
 *
 * <h3>What this is, and what it is not</h3>
 *
 * <p>There are two different things people mean by "knockback control". Reducing knockback means
 * editing or cancelling the server's velocity packet, which leaves you standing still inside the hit
 * and is trivially visible. Delaying changes nothing about the knockback itself — the same velocity
 * arrives, at the same strength — it simply arrives later. That is a real advantage in a trade: the
 * hit that lands during the delay does not move you, because your velocity has not changed yet.</p>
 *
 * <p>Because nothing is modified, the only thing measurable from the server is the timing, and
 * timing is indistinguishable from ordinary connection lag. The honest caveat is that the delay also
 * applies to your own ability to counter-move, so a large value is a trade rather than free.</p>
 *
 * <h3>When it engages</h3>
 *
 * <p>Not on every velocity packet. A module that delays constantly produces a delay a check can
 * measure and a fight the player can feel, so it engages only when all of these hold:</p>
 *
 * <ul>
 *     <li>A valid target is under the crosshair, so the velocity being delayed is one caused by an
 *     opponent in front of you and not by a cactus.</li>
 *     <li>The chance roll passes, so the delay is not a fixed constant.</li>
 *     <li>You are not in liquid, when the water check is on: knockback in liquid behaves
 *     differently, so the extra desync is suspicion bought for nothing.</li>
 * </ul>
 *
 * <h3>What it holds</h3>
 *
 * <p>The velocity packet, plus the server's position/look packet if one arrives behind it during the
 * hold. That pairing matters: a correction from the server means it has already moved you, so letting
 * the correction through while the velocity is still held puts the client's position and its velocity
 * on different timelines, and the result is a visible snap. Entity packets are deliberately
 * <i>not</i> held — that would be Backtrack, with a different purpose, and would lag the whole world
 * rather than one knockback.</p>
 *
 * <h3>Ground or air</h3>
 *
 * <p>The two delays are not a preference. Knockback applied a tick after you have landed carries
 * different momentum than knockback applied mid-air, so a delay that holds a combo together on the
 * ground is wrong for a jump. {@code Air Delay} applies until you have been continuously grounded
 * for {@link #GROUNDED_TICKS} ticks; {@code Ground Delay} after that. The threshold is several ticks
 * rather than one because a single landing tick is still mid-jump as far as knockback is
 * concerned.</p>
 */
public class KnockbackDelay extends Module {
    /** Ticks of uninterrupted ground contact before the ground delay applies. */
    private static final int GROUNDED_TICKS = 4;

    /** Cap on held packets. A longer hold is stale anyway, and the queue has to stay bounded. */
    private static final int MAX_HELD = 24;

    private final SliderSetting airDelay;
    private final SliderSetting groundDelay;
    private final SliderSetting chance;
    private final ButtonSetting waterCheck;
    private final ButtonSetting showHeld;

    /**
     * Guarded by itself. The velocity packet is cancelled on the Netty thread and released on the
     * client thread, so an unsynchronized list would be a data race with a real failure mode:
     * two threads appending while a third iterates produces a list that loses or duplicates entries.
     */
    private final List<Held> held = new ArrayList<>();

    private final Random random = new Random();

    // Cached once per tick on the client thread so the packet handler, which must not touch the
    // world, can still make its decision. All volatile: written on the tick, read on Netty.
    private volatile boolean groundedLongEnough;
    private volatile boolean inLiquid;
    private volatile boolean targetUnderCrosshair;

    /**
     * Own entity id, cached on the tick.
     *
     * <p>Read from the packet thread, where {@code mc.thePlayer} may already be null during a
     * disconnect — a null check followed by a dereference is still a race, and this is the field
     * that check would otherwise be protecting.</p>
     */
    private volatile int myEntityId = -1;

    /** When the currently held velocity comes due. Read when stamping the packets behind it. */
    private volatile long holdUntil;

    /** Written on the packet thread, read on the render thread by {@link #getInfo()}. */
    private volatile boolean holding;

    private int groundTicks;

    /**
     * One held packet and the moment it becomes due.
     *
     * <p>A per-packet due time rather than one shared deadline, so the window keeps its spacing and
     * replays in the rhythm it arrived instead of as a single clump.</p>
     */
    private static final class Held {
        final Packet<?> packet;
        final long dueAt;

        Held(Packet<?> packet, long dueAt) {
            this.packet = packet;
            this.dueAt = dueAt;
        }
    }

    public KnockbackDelay() {
        super("KnockbackDelay", category.combat,
                "Delays incoming knockback so it arrives late rather than being reduced.");

        // Constructor order is (name, default, min, max, step, tooltip): there is no unit parameter,
        // so a unit string here would be read as the tooltip and the tooltip silently swallowed.
        this.registerSetting(airDelay = new SliderSetting("Air Delay", 300, 0, 1000, 10,
                "Packet delay in ms while you are airborne or only just landed. Knockback taken in" +
                        " the air is the one that sends you furthest, so this is usually the longer" +
                        " of the two."));

        this.registerSetting(groundDelay = new SliderSetting("Ground Delay", 150, 0, 1000, 10,
                "Packet delay in ms once you have been on the ground for a few ticks."));

        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 5,
                "Percent chance that an incoming knockback is delayed at all. Below 100 the delay is" +
                        " unpredictable rather than a constant, which is the point."));

        this.registerSetting(waterCheck = new ButtonSetting("Water Check", true,
                "Disable while in water or lava. Knockback in liquid behaves differently, so holding" +
                        " it there is suspicious and buys nothing."));

        this.registerSetting(showHeld = new ButtonSetting("Show held", true,
                "Shows how many packets are currently held in the HUD entry."));
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        // Turning the module off must not lose the knockback. The velocity is the server's, so
        // dropping it would leave the client disagreeing with a hit it actually took.
        releaseAll();
        reset();
    }

    @Override
    public String getInfo() {
        if (!showHeld.isToggled() || !holding) {
            return "";
        }

        synchronized (held) {
            return held.size() + " held";
        }
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        // A new world is a new connection timeline; held packets belong to the old one.
        releaseAll();
        reset();
    }

    private void reset() {
        groundTicks = 0;
        groundedLongEnough = false;
        inLiquid = false;
        targetUnderCrosshair = false;
        myEntityId = -1;
        holdUntil = 0L;
        holding = false;
    }

    /**
     * Netty thread.
     *
     * <p>Priority -5, like the other packet holders: after the fixers, so a velocity packet that a
     * checker has already cancelled — an illegal value, for instance — is never held and then quietly
     * replayed later, which would undo the cancel.</p>
     */
    @EventListener(priority = -5)
    public void onReceivePacket(@NotNull ReceivePacketEvent event) {
        if (event.isCancelled() || !Utils.nullCheck()) {
            return;
        }

        final Packet<?> packet = event.getPacket();
        final long now = System.currentTimeMillis();

        if (packet instanceof S12PacketEntityVelocity) {
            // A replay is still a replay. Without this the module would re-hold its own released
            // packet whenever the chance roll failed the first time, turning a 150ms delay into an
            // unbounded one and burning the queue cap on a single knockback.
            if (PacketUtils.isReplayed(packet) || !shouldHold((S12PacketEntityVelocity) packet)) {
                return;
            }

            // One window at a time. A second velocity arriving mid-window must apply immediately:
            // queueing it would put the newer, stronger knockback behind the older one and hand the
            // server a velocity the client has not honoured for far longer than the setting says.
            if (holding) {
                return;
            }

            final long delay = currentDelay();
            final long due = now + delay;
            holdUntil = due;

            synchronized (held) {
                holding = true;
                // The velocity is stamped with the full delay, so it is always the last thing
                // released. Releasing it first would defeat the entire point.
                held.add(new Held(packet, due));
            }

            event.cancel();
            return;
        }

        if (!holding) {
            return;
        }

        // In the window and part of the player's own timeline: it has to travel with the velocity,
        // otherwise the client would apply its position before its velocity and snap.
        if (!(packet instanceof S08PacketPlayerPosLook)) {
            return;
        }

        synchronized (held) {
            // Never before the velocity it follows, so the replay keeps the arrival order. The floor
            // of 25ms covers a zero delay, where otherwise position and velocity would apply in the
            // same instant and the client would snap.
            held.add(new Held(packet, Math.max(holdUntil, now + 25L)));
        }

        event.cancel();
    }

    /**
     * Whether this velocity packet is one to hold.
     *
     * <p>Runs on the Netty thread, so it reads only the values {@link #refreshState()} cached this
     * tick and never touches the world. The target scan happens on the client thread for exactly
     * that reason.</p>
     */
    private boolean shouldHold(@NotNull S12PacketEntityVelocity packet) {
        // Cached id, not mc.thePlayer: this runs on the Netty thread, where the player reference can
        // be cleared mid-disconnect between any check and its use.
        if (myEntityId == -1 || packet.getEntityID() != myEntityId) {
            return false;
        }

        if (waterCheck.isToggled() && inLiquid) {
            return false;
        }

        // No opponent in front of you means this is environmental knockback, which is not worth
        // desyncing for and is far more likely to be observed.
        if (!targetUnderCrosshair) {
            return false;
        }

        if (chance.getInput() >= 100.0) {
            return true;
        }

        return random.nextDouble() * 100.0 < chance.getInput();
    }

    /** Air unless the player has been steadily grounded for long enough to count as a ground hit. */
    private long currentDelay() {
        return (long) (groundedLongEnough ? groundDelay.getInput() : airDelay.getInput());
    }

    /**
     * Client thread, once per tick.
     *
     * <p>Both jobs have to happen here: refreshing the state the packet handler reads, and releasing
     * what is due. Releasing must be on this thread because replaying a packet touches the world.</p>
     */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            releaseAll();
            reset();
            return;
        }

        refreshState();
        releaseDue();
    }

    /** Recomputes the facts the Netty thread is not allowed to look up itself. */
    private void refreshState() {
        if (mc.thePlayer.onGround) {
            if (groundTicks < GROUNDED_TICKS) {
                groundTicks++;
            }
        } else {
            groundTicks = 0;
        }

        myEntityId = mc.thePlayer.getEntityId();
        groundedLongEnough = groundTicks >= GROUNDED_TICKS;
        inLiquid = mc.thePlayer.isInWater() || mc.thePlayer.isInLava();
        targetUnderCrosshair = resolveCrosshairTarget();
    }

    /**
     * True when a living, non-friend, non-bot entity is under the crosshair.
     *
     * <p>Reads {@code objectMouseOver}, which the client has already computed from this tick's ray
     * trace, rather than casting a second one: two traces could disagree, and the one the attack
     * actually uses is this one.</p>
     */
    private boolean resolveCrosshairTarget() {
        final MovingObjectPosition mouseOver = mc.objectMouseOver;
        if (mouseOver == null || mouseOver.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY) {
            return false;
        }
        if (!(mouseOver.entityHit instanceof EntityLivingBase)) {
            return false;
        }

        // Held as EntityLivingBase, not Entity: deathTime lives on the living class, and a dead
        // entity is exactly the case that must not count as a target.
        final EntityLivingBase target = (EntityLivingBase) mouseOver.entityHit;
        if (target == mc.thePlayer || target.isDead || target.deathTime != 0) {
            return false;
        }
        if (target instanceof EntityPlayer && Utils.isFriended((EntityPlayer) target)) {
            return false;
        }

        return !AntiBot.isBot(target);
    }

    /** Replays every packet whose hold has expired, in arrival order. */
    private void releaseDue() {
        final long now = System.currentTimeMillis();
        final List<Packet<?>> due = new ArrayList<>(4);

        synchronized (held) {
            // Collect first, then send outside the lock: processPacket runs arbitrary handlers and
            // holding this monitor across them would block the Netty thread for no reason.
            for (int i = 0; i < held.size(); ) {
                final Held entry = held.get(i);
                if (entry.dueAt <= now) {
                    due.add(entry.packet);
                    held.remove(i);
                } else {
                    i++;
                }
            }

            if (held.size() > MAX_HELD) {
                // Bounded. Releasing the whole backlog is the safe failure: replaying a stale
                // movement packet long after it happened is worse than replaying it late.
                for (final Held entry : held) {
                    due.add(entry.packet);
                }
                held.clear();
            }

            holding = !held.isEmpty();
        }

        for (final Packet<?> packet : due) {
            PacketUtils.receivePacketNoEvent(packet);
        }
    }

    /** Replays everything immediately, in arrival order. */
    private void releaseAll() {
        final List<Packet<?>> all;

        synchronized (held) {
            all = new ArrayList<>(held.size());
            for (final Held entry : held) {
                all.add(entry.packet);
            }
            held.clear();
            holding = false;
        }

        for (final Packet<?> packet : all) {
            PacketUtils.receivePacketNoEvent(packet);
        }
    }
}
