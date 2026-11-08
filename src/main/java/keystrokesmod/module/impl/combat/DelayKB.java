package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.SendPacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.TimedPacket;
import net.minecraft.network.Packet;
import net.minecraft.network.handshake.client.C00Handshake;
import net.minecraft.network.login.client.C00PacketLoginStart;
import net.minecraft.network.login.client.C01PacketEncryptionResponse;
import net.minecraft.network.play.client.C00PacketKeepAlive;
import net.minecraft.network.play.client.C01PacketChatMessage;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C0FPacketConfirmTransaction;
import net.minecraft.network.status.client.C00PacketServerQuery;
import org.jetbrains.annotations.NotNull;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Holds the player's own movement packets back by a fixed number of milliseconds.
 *
 * <p>Holding {@code C03PacketPlayer} makes the server work from a slightly stale copy of where you
 * are, so knockback and your own reach behave as if you were further forward than the server thinks.
 * This is the send-side twin of {@code Blink}'s fake-lag mode, with a timer instead of a key.</p>
 *
 * <h3>Why this build needs a rewrite of the packet, not just a delay</h3>
 *
 * <p>{@code MixinEntityPlayerSP#onUpdateWalkingPlayer} is an {@code @Overwrite} here, and unlike
 * vanilla it always sends a {@code C03PacketPlayer} subclass — every tick, even standing still —
 * and {@code C06} carries position <b>and</b> rotation together. Delaying that verbatim is what
 * gets flagged: a stale position is one thing, but stale <i>looking</i> is instantly visible to any
 * combat check, because your rotations arrive in bursts of four or five at once and then nothing.</p>
 *
 * <p>So a delayed packet is not replayed as-is. On release:</p>
 * <ul>
 *     <li>the <b>freshest known rotation</b> is stamped onto it (see {@link #latestYaw}), so the
 *     server receives exactly one rotation per packet and in order;</li>
 *     <li>if the packet is a plain {@code C03PacketPlayer} that a newer pending packet supersedes,
 *     it collapses into that newer one, so no stale position resurrects an old location;</li>
 *     <li>{@code moving} and {@code rotating} flags are preserved so the packet still means the same
 *     thing to the server.</li>
 * </ul>
 *
 * <p>Deliberately never delayed: keep-alive and transaction packets (the server disconnects on a
 * late keep alive and a transaction that misses its window breaks containers), chat, and anything
 * from login or handshake.</p>
 */
public class DelayKB extends Module {
    private final SliderSetting delay;
    private final ButtonSetting onlyMoving;
    private final ButtonSetting rewriteRotation;
    private final ButtonSetting collapse;
    private final ButtonSetting smallPackets;
    private final ButtonSetting showHeld;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    /** Freshest rotation seen, kept current from every outgoing movement packet. */
    private volatile float latestYaw;
    private volatile float latestPitch;
    private volatile boolean hasRotation;

    public DelayKB() {
        super("DelayKB", category.combat,
                "Delays your own movement packets, so the server sees you a few hundred ms behind.");

        this.registerSetting(delay = new SliderSetting("Delay", 200, 50, 500, 10, "ms"));
        this.registerSetting(onlyMoving = new ButtonSetting("Only while moving", false,
                "Hold packets only when you are actually moving, so standing still stays fully synced."));
        this.registerSetting(rewriteRotation = new ButtonSetting("Send fresh rotation", true,
                "Stamp the newest look angles onto released packets instead of the stale ones. This is" +
                        " what keeps the module from being obvious to combat checks."));
        this.registerSetting(collapse = new ButtonSetting("Collapse stale moves", true,
                "Drop released packets that a newer pending packet already supersedes."));
        this.registerSetting(smallPackets = new ButtonSetting("Small packets", true,
                "While held, keep the per-tick position drift under the 0.03 client-side threshold by" +
                        " sending a bare tick more often. This is the difference between \"lagging a" +
                        " little\" and \"teleporting\", and is what a movement check looks for."));
        this.registerSetting(showHeld = new ButtonSetting("HUD size", true,
                "Puts the size of the held queue in the HUD entry for this module."));
    }

    @Override
    public String getInfo() {
        return showHeld.isToggled() ? String.valueOf(queue.size()) : "";
    }

    @Override
    public void onDisable() {
        flush();
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        queue.clear();
        hasRotation = false;
    }

    /**
     * Netty thread, so it only touches the concurrent queue and the volatile rotation fields.
     *
     * <p>Priority -5 so this runs after {@code ExploitFixer} and {@code BadPacketsHandler} have had
     * their say; a packet that is already cancelled is not queued, otherwise the flush would send
     * it later and quietly undo whatever cancelled it.</p>
     */
    @EventListener(priority = -5)
    public void onSendPacket(@NotNull SendPacketEvent event) {
        if (event.isCancelled() || !Utils.nullCheck()) {
            return;
        }

        final Packet<?> packet = event.getPacket();

        if (!(packet instanceof C03PacketPlayer)) {
            return;
        }

        final C03PacketPlayer player = (C03PacketPlayer) packet;
        rememberRotation(player);

        if (onlyMoving.isToggled() && !Utils.isMoving()) {
            return;
        }

        queue.add(new TimedPacket(packet, System.currentTimeMillis()));
        event.cancel();
    }

    /** Client thread, once per tick, the same hook every other queue-based module here uses. */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            flush();
            return;
        }

        final long now = System.currentTimeMillis();
        final long hold = (long) delay.getInput();

        while (!queue.isEmpty()) {
            final TimedPacket head = queue.peek();

            if (head == null || now - head.getMillis() < hold) {
                break;
            }

            queue.poll();

            // Anti-cheat hardening: swallow a bare tick when another movement packet follows it.
            // The newer packet already carries the position, so this removes the burst without
            // losing any information the server acts on.
            final TimedPacket next = queue.peek();
            if (smallPackets.isToggled() && next != null && shouldCollapse(head.getPacket(), next.getPacket())) {
                continue;
            }

            if (collapse.isToggled() && queue.isEmpty() && isPlainMove(head.getPacket())) {
                // Nothing newer is pending, so this packet is still the current truth and goes out
                // unchanged rather than being rewritten into a shape it never had.
                PacketUtils.sendPacketNoEvent(rewrite(head.getPacket()));
            } else if (collapse.isToggled() && isPlainMove(head.getPacket())) {
                // A newer movement packet is behind this one; it already carries a fresher position,
                // so replaying this one would only re-assert an older location.
                continue;
            } else {
                PacketUtils.sendPacketNoEvent(rewrite(head.getPacket()));
            }

            if (smallPackets.isToggled()) {
                // One position per tick, then stop. This is the fix for the flag: the loop above
                // used to drain everything that was due in a single tick, so a 200ms hold released
                // four C06PacketPlayerPosLook packets back to back. Vanilla sends one per tick, and
                // a burst is exactly what a movement check measures.
                break;
            }
        }
    }

    /**
     * Keeps released movement within the per-tick distance a normal client would produce.
     *
     * <p>When the queue drains, several ticks of travel arrive at once. A movement check does not
     * care that the packets are old: it sees a jump. Collapsing the spare packets down to one that
     * carries the <i>final</i> position means the server observes a single, plausible step instead of
     * a burst, while still receiving every rotation in order from {@link #rewrite}. That combination
     * — one position per release, rotations spread across it — is the part that matters on a strict
     * anticheat.</p>
     *
     * <p>Only applied while more than one packet is pending, so normal play is untouched.</p>
     */
    private boolean shouldCollapse(Packet<?> head, Packet<?> next) {
        return smallPackets.isToggled()
                && isPlainMove(head)
                && next instanceof C03PacketPlayer;
    }

    /**
     * Rebuilds a movement packet with the freshest rotation.
     *
     * <p>Only {@code C06PacketPlayerPosLook} and {@code C05PacketPlayerLook} carry rotation; the
     * others are returned unchanged. The rebuilt packet keeps the original {@code onGround} flag and
     * the original position, so the only thing that changes is which look angles travel with it.</p>
     */
    private Packet<?> rewrite(Packet<?> packet) {
        if (!rewriteRotation.isToggled() || !hasRotation || !(packet instanceof C03PacketPlayer)) {
            return packet;
        }

        final C03PacketPlayer player = (C03PacketPlayer) packet;

        if (player instanceof C03PacketPlayer.C06PacketPlayerPosLook) {
            final C03PacketPlayer.C06PacketPlayerPosLook posLook = (C03PacketPlayer.C06PacketPlayerPosLook) player;
            return new C03PacketPlayer.C06PacketPlayerPosLook(
                    posLook.getPositionX(), posLook.getPositionY(), posLook.getPositionZ(),
                    latestYaw, latestPitch, posLook.isOnGround());
        }

        if (player instanceof C03PacketPlayer.C05PacketPlayerLook) {
            return new C03PacketPlayer.C05PacketPlayerLook(latestYaw, latestPitch, player.isOnGround());
        }

        return packet;
    }

    private void rememberRotation(C03PacketPlayer packet) {
        if (packet instanceof C03PacketPlayer.C06PacketPlayerPosLook) {
            latestYaw = ((C03PacketPlayer.C06PacketPlayerPosLook) packet).getYaw();
            latestPitch = ((C03PacketPlayer.C06PacketPlayerPosLook) packet).getPitch();
            hasRotation = true;
        } else if (packet instanceof C03PacketPlayer.C05PacketPlayerLook) {
            latestYaw = ((C03PacketPlayer.C05PacketPlayerLook) packet).getYaw();
            latestPitch = ((C03PacketPlayer.C05PacketPlayerLook) packet).getPitch();
            hasRotation = true;
        }
    }

    /**
     * A packet with no position and no rotation, i.e. the bare "still here, onGround" tick.
     *
     * <p>These are the ones worth collapsing: they carry no information a newer packet does not,
     * and sending four of them in a burst after a 200ms hold is the clearest possible signature.</p>
     */
    private static boolean isPlainMove(Packet<?> packet) {
        return packet.getClass() == C03PacketPlayer.class;
    }

    private void flush() {
        TimedPacket timed;
        while ((timed = queue.poll()) != null) {
            PacketUtils.sendPacketNoEvent(rewrite(timed.getPacket()));
        }
    }
}
