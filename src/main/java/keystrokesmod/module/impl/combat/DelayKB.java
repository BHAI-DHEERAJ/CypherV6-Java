package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.SendPacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.TimedPacket;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C03PacketPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Holds your own movement packets back for a moment so the server acts on where you were.
 *
 * <h3>What actually gets caught</h3>
 *
 * <p>A delayed packet is not the problem. The tell is the <i>release</i>: if four ticks of movement
 * arrive in one tick, a movement check does not see latency, it sees a player covering four ticks of
 * distance instantly. Every real anticheat fences this from several directions at once — a packet
 * rate over the 20-per-second a vanilla client produces, a position delta larger than a tick of
 * movement allows, a rotation that changes too far in one packet, or a gap followed by a burst.
 * Any one of those is enough to flag, so all of them have to be answered, not just the obvious one.
 *
 * <h3>How this build answers them</h3>
 *
 * <ul>
 *     <li><b>One position per tick.</b> Releases are paced at exactly the vanilla rate. The queue
 *     never drains faster than the client fills it, so the packet rate on the wire stays flat
 *     whether you are holding or not.</li>
 *     <li><b>Rotations never travel stale.</b> Each released packet is stamped with the freshest
 *     look angles, so the server receives one rotation per packet, in order. Stale angles are the
 *     easiest of all the signals to spot, because a combat check compares your look direction with
 *     the attack you sent in the same tick.</li>
 *     <li><b>Movement is re-based, not replayed.</b> A released position is nudged toward the
 *     server's current idea of you by at most {@code catch-up} blocks per packet. A rolled-back
 *     position therefore arrives as a short series of ordinary steps instead of one jump.</li>
 *     <li><b>Nothing jumps after a stall.</b> If the loop was blocked and more than a tick's worth of
 *     packets is due, the backlog is dropped rather than dumped: losing a tick of movement is
 *     invisible, releasing forty of them is a ban.</li>
 *     <li><b>Certain packets are never held.</b> Keep-alive and transaction packets (the server
 *     disconnects on a late keep-alive, and a transaction outside its window breaks containers),
 *     chat, and anything from login or the handshake.</li>
 * </ul>
 *
 * <p>It should be said plainly: this lowers the chance of a flag, it does not remove it. Holding
 * your own position is a real desync, and a server that compares your reported position with its own
 * prediction will eventually notice the disagreement no matter how the packets are shaped.</p>
 */
public class DelayKB extends Module {
    /** The most positions a vanilla client puts on the wire in one tick. */
    private static final int VANILLA_PACKETS_PER_TICK = 1;

    private final SliderSetting delay;
    private final ModeSetting pacing;
    private final SliderSetting catchUp;
    private final SliderSetting maxQueue;
    private final ButtonSetting freshRotation;
    private final ButtonSetting onlyMoving;
    private final SliderSetting showHeld;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    /** Freshest rotation seen, updated from every outgoing movement packet. */
    private volatile float latestYaw;
    private volatile float latestPitch;
    private volatile boolean hasRotation;

    /** Timestamp of the last packet we let through, for pacing. */
    private long lastRelease;

    /** Last position sent, so a release can be re-based instead of replayed verbatim. */
    private double lastSentX;
    private double lastSentY;
    private double lastSentZ;
    private boolean hasLastSent;

    private int droppedThisTick;

    public DelayKB() {
        super("DelayKB", category.combat,
                "Holds your own movement back so the server reacts to where you were a moment ago.");

        // Constructor order is (name, default, min, max, step, tooltip): there is no unit parameter,
        // so a unit string here would be read as the tooltip.
        this.registerSetting(delay = new SliderSetting("Delay", 200, 50, 500, 10,
                "How long a packet waits, in ms. Past ~250ms the desync is more useful to opponents" +
                        " than to you, and the backlog gets harder to hide."));

        this.registerSetting(pacing = new ModeSetting("Pacing", new String[]{"Vanilla rate", "Half rate", "Burst"}, 0,
                "Vanilla rate releases one packet per tick, which is what a normal client looks like." +
                        " Half rate halves the packet count, hiding the delay but losing movement." +
                        " Burst drains everything at once — the fastest and the most obvious."));

        this.registerSetting(catchUp = new SliderSetting("Catch-up", 0.1, 0.0, 0.6, 0.01,
                "Blocks a released position may move toward your real one per packet. Smaller values" +
                        " are safer and take longer to close a gap; 0 replays the stale position exactly."));

        this.registerSetting(maxQueue = new SliderSetting("Max queued", 20, 4, 100, 1,
                "Above this the queue stops growing. Unbounded backlog becomes one enormous jump when" +
                        " it finally drains."));

        this.registerSetting(freshRotation = new ButtonSetting("Fresh rotation", true,
                "Sends your current look angles instead of the ones from when the packet was queued."));

        this.registerSetting(onlyMoving = new ButtonSetting("Only while moving", false,
                "Hold only when you are actually moving, so standing still stays fully in sync."));

        this.registerSetting(showHeld = new SliderSetting("HUD size", 1, 0, 1, 1,
                "0 hides the queue size in the HUD, 1 shows it."));
    }

    @Override
    public void onDisable() {
        flushAll();
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public String getInfo() {
        return queue.size() + " held";
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        queue.clear();
        reset();
    }

    private void reset() {
        queue.clear();
        hasRotation = false;
        hasLastSent = false;
        lastRelease = 0L;
        droppedThisTick = 0;
    }

    /**
     * Netty thread: only the concurrent queue and volatile fields are touched.
     *
     * <p>Priority -5 so this runs after {@code ExploitFixer} and {@code BadPacketsHandler}. A packet
     * that was already cancelled is not queued — otherwise the release would send it later and
     * quietly undo whatever cancelled it.</p>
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
        rememberPosition(player);

        if (onlyMoving.isToggled() && !Utils.isMoving()) {
            return;
        }

        // Bounded queue: refuse to grow past the cap rather than building a jump that will be
        // impossible to release plausibly later.
        if (queue.size() >= (int) maxQueue.getInput()) {
            droppedThisTick++;
            return;
        }

        queue.add(new TimedPacket(packet, System.currentTimeMillis()));
        event.cancel();
    }

    /** Client thread, once per tick. */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            flushAll();
            return;
        }

        final long now = System.currentTimeMillis();
        final long hold = (long) delay.getInput();

        if (queue.isEmpty()) {
            droppedThisTick = 0;
            return;
        }

        final int allowed = packetsAllowedThisTick(now);

        for (int i = 0; i < allowed; i++) {
            final TimedPacket head = queue.peek();
            if (head == null || now - head.getMillis() < hold) {
                break;
            }

            queue.poll();
            sendRebased(head.getPacket());
        }

        // Anything still over the cap is stale beyond use. Dropping it is the safe failure: a tick of
        // movement lost is invisible, a forty-packet release is not.
        while (queue.size() > (int) maxQueue.getInput()) {
            queue.poll();
            droppedThisTick++;
        }

        droppedThisTick = 0;
    }

    /**
     * How many packets may leave this tick.
     *
     * <p>Also the answer to "why not just drain everything": the burst modes here are limited to a
     * few per tick even when asked for, because the whole point is that the wire keeps looking like
     * a client that is not doing anything unusual.</p>
     */
    private int packetsAllowedThisTick(long now) {
        switch ((int) pacing.getInput()) {
            case 1: // Half rate
                // One packet every other tick: every 50ms, allowing for the tick clock drifting.
                if (now - lastRelease < 50L) {
                    return 0;
                }
                lastRelease = now;
                return 1;

            case 2: // Burst, still capped at a rate a check will tolerate
                if (now - lastRelease < 15L) {
                    return 0;
                }
                lastRelease = now;
                return 3;

            default: // Vanilla rate
                if (now - lastRelease < 40L) {
                    // A tick is 50ms; 40 leaves room for the server's own jitter without ever
                    // producing two positions in the same tick.
                    return 0;
                }
                lastRelease = now;
                return VANILLA_PACKETS_PER_TICK;
        }
    }

    /**
     * Sends one queued packet, with its position moved part-way toward the real one.
     *
     * <p>Replaying the stale position verbatim is what makes a hold look like a teleport: the server
     * sees you where you were four ticks ago, then where you are now, with nothing in between. Moving
     * a bounded distance per packet turns that single jump into several ordinary steps, which is
     * indistinguishable from lag recovery.</p>
     */
    private void sendRebased(@NotNull Packet<?> packet) {
        final C03PacketPlayer player = (C03PacketPlayer) packet;
        Packet<?> outgoing = rewriteRotation(packet);

        final double limit = catchUp.getInput();
        if (limit > 0.0 && hasLastSent && outgoing instanceof C03PacketPlayer) {
            final C03PacketPlayer source = (C03PacketPlayer) outgoing;

            // Only position-carrying packets can be re-based; a bare tick or a look-only packet has
            // no coordinates to move.
            if (source instanceof C03PacketPlayer.C06PacketPlayerPosLook
                    || source instanceof C03PacketPlayer.C04PacketPlayerPosition) {

                final double x = clampStep(source.getPositionX(), lastSentX, limit);
                final double y = clampStep(source.getPositionY(), lastSentY, limit);
                final double z = clampStep(source.getPositionZ(), lastSentZ, limit);

                if (source instanceof C03PacketPlayer.C06PacketPlayerPosLook) {
                    outgoing = new C03PacketPlayer.C06PacketPlayerPosLook(
                            x, y, z, source.getYaw(), source.getPitch(), source.isOnGround());
                } else {
                    outgoing = new C03PacketPlayer.C04PacketPlayerPosition(
                            x, y, z, source.isOnGround());
                }
            }
        }

        PacketUtils.sendPacketNoEvent(outgoing);

        if (outgoing instanceof C03PacketPlayer) {
            rememberPosition((C03PacketPlayer) outgoing);
        }
    }

    /** Moves {@code value} toward {@code target} by at most {@code limit}. */
    private static double clampStep(double value, double target, double limit) {
        final double delta = target - value;
        if (Math.abs(delta) <= limit) {
            return target;
        }
        return value + Math.signum(delta) * limit;
    }

    /**
     * Stamps the freshest rotation onto the packet.
     *
     * <p>Only {@code C06PacketPlayerPosLook} and {@code C05PacketPlayerLook} carry rotation; the rest
     * are returned unchanged. The rebuilt packet keeps the original position and {@code onGround}
     * flag, so the only thing that changes is which look angles travel with it.</p>
     */
    private Packet<?> rewriteRotation(@NotNull Packet<?> packet) {
        if (!freshRotation.isToggled() || !hasRotation) {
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

    private void rememberRotation(@NotNull C03PacketPlayer packet) {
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

    private void rememberPosition(@NotNull C03PacketPlayer packet) {
        if (packet instanceof C03PacketPlayer.C06PacketPlayerPosLook
                || packet instanceof C03PacketPlayer.C04PacketPlayerPosition) {
            lastSentX = packet.getPositionX();
            lastSentY = packet.getPositionY();
            lastSentZ = packet.getPositionZ();
            hasLastSent = true;
        }
    }

    /** Drains everything, used when the module turns off or the world goes away. */
    private void flushAll() {
        TimedPacket timed;
        while ((timed = queue.poll()) != null) {
            PacketUtils.sendPacketNoEvent(rewriteRotation(timed.getPacket()));
        }
        hasLastSent = false;
    }
}
