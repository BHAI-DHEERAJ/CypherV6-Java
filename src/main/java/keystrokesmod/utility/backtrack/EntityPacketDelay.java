package keystrokesmod.utility.backtrack;

import keystrokesmod.mixins.impl.network.S14PacketEntityAccessor;
import keystrokesmod.utility.PacketUtils;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S14PacketEntity;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Holds every inbound packet that belongs to a single entity and replays it later.
 *
 * <p>This is the receive-side mirror of what {@code FakeLagBlink} does to outbound packets. The
 * netty thread calls {@link #hold(Packet)} from inside a {@code ReceivePacketEvent} listener, the
 * client thread calls {@link #release(long)} from {@code Module.onUpdate} and actually runs the
 * packets. Nothing here is thread safe to run off the client thread except {@code hold} and the
 * tracking predicates, which are the only ones that touch the queue from netty.</p>
 *
 * <p>Hold semantics: each packet is replayed {@code holdMs} after it arrived. A hold of 400ms is a
 * rolling backtrack window, a hold of 4500ms freezes the entity on screen for four and a half
 * seconds and then dumps the whole queue at once. {@code expireAt} is a hard stop so a stuck
 * queue can never grow forever.</p>
 */
public final class EntityPacketDelay {
    /** A hard cap on buffered packets, so a pathological server cannot grow the queue without bound. */
    private static final int MAX_PACKETS = 512;
    /** Extra time after the hold window before whatever is left in the queue is force-released. */
    private static final long GRACE_MS = 1000L;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    private volatile int entityId = -1;
    private volatile long holdMs = 0L;
    private volatile long expireAt = 0L;

    /**
     * Starts holding for a new entity. Anything still queued from the previous target is replayed
     * first, so a packet is never silently dropped when the target changes.
     *
     * <p>Client thread only.</p>
     */
    public void track(int entityId, long holdMs) {
        if (this.entityId != entityId) {
            flush();
        }

        this.entityId = entityId;
        this.holdMs = Math.max(0L, holdMs);
        this.expireAt = System.currentTimeMillis() + this.holdMs + GRACE_MS;
    }

    /** @return true when packets for this entity should be held. Safe on any thread. */
    public boolean isTracking(int id) {
        return entityId != -1 && id == entityId;
    }

    public boolean isIdle() {
        return entityId == -1 && queue.isEmpty();
    }

    public int getEntityId() {
        return entityId;
    }

    public int size() {
        return queue.size();
    }

    /** @return how long the oldest held packet has been waiting, or 0 when the queue is empty. */
    public long oldestAge(long now) {
        TimedPacket head = queue.peek();
        return head == null ? 0L : now - head.getMillis();
    }

    /**
     * Queues a packet for later. Called from the netty thread.
     *
     * <p>Refuses rather than drops once the buffer is full. Dropping a position packet would leave
     * the client permanently behind what the server believes, which is the one failure mode this
     * whole design exists to avoid, so a full buffer simply stops holding and lets traffic through.
     * The caller must only cancel the event when this returns true.</p>
     *
     * @return true when the packet is now queued and the caller should cancel it
     */
    public boolean hold(Packet<?> packet) {
        if (packet == null || queue.size() >= MAX_PACKETS) {
            return false;
        }

        queue.add(new TimedPacket(packet, System.currentTimeMillis()));
        return true;
    }

    /**
     * Replays everything whose hold has elapsed, or everything at all once the grace window is over.
     *
     * <p>Client thread only: the replayed handlers move entities around and are not thread safe.</p>
     *
     * @return how many packets were replayed
     */
    public int release(long now) {
        final boolean windowOver = expireAt > 0L && now >= expireAt;
        int released = 0;

        TimedPacket head;
        while ((head = queue.peek()) != null) {
            final boolean heldLongEnough = now - head.getMillis() >= holdMs;

            if (!heldLongEnough && !windowOver) {
                break;
            }

            queue.poll();
            PacketUtils.receivePacket(head.getPacket());
            released++;
        }

        if (windowOver) {
            stop();
        }

        return released;
    }

    /** Replays and drops everything. Client thread only. */
    public void flush() {
        TimedPacket timed;
        while ((timed = queue.poll()) != null) {
            PacketUtils.receivePacket(timed.getPacket());
        }

        stop();
    }

    /** Drops everything without replaying it. For a world change, where the packets are void. */
    public void clear() {
        queue.clear();
        stop();
    }

    private void stop() {
        entityId = -1;
        holdMs = 0L;
        expireAt = 0L;
    }

    /**
     * Reads the entity id out of a position or velocity packet.
     *
     * <p>{@code S14PacketEntity} is the base class of the three relative move/look packets, so one
     * check covers all of them. {@code S18PacketEntityTeleport} is left alone on purpose: a
     * teleport means the server moved them out from under any aim correction, and holding it would
     * only make the desync worse.</p>
     *
     * @return the entity id, or -1 when the packet does not carry one
     */
    public static int entityIdOf(Packet<?> packet) {
        if (packet instanceof S14PacketEntity) {
            return ((S14PacketEntityAccessor) (Object) packet).getEntityId();
        }

        if (packet instanceof S12PacketEntityVelocity) {
            return ((S12PacketEntityVelocity) packet).getEntityID();
        }

        return -1;
    }
}
