package keystrokesmod.utility.backtrack;

import keystrokesmod.mixins.impl.network.S14PacketEntityAccessor;
import keystrokesmod.mixins.impl.network.S15PacketEntityAccessor;
import keystrokesmod.utility.PacketUtils;
import net.minecraft.entity.Entity;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S15PacketEntityRelMove;
import net.minecraft.network.play.server.S18PacketEntityTeleport;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Holds every inbound packet that belongs to a single entity and replays it later.
 *
 * <p>The receive-side mirror of what {@code FakeLagBlink} does to outbound packets. The netty
 * thread queues packets from inside a {@code ReceivePacketEvent} listener, the client thread
 * replays them from {@code Module.onUpdate} and actually runs the handlers.</p>
 *
 * <p>Two release policies, because "lag" and "freeze" are different things:</p>
 * <ul>
 *     <li>{@link #trackRolling} — each packet is replayed {@code holdMs} after <i>it</i> arrived.
 *     The entity keeps moving, just late. Safe for long sessions, and what a backtrack window
 *     wants.</li>
 *     <li>{@link #trackFrozen} — nothing at all is replayed until {@code durationMs} has passed,
 *     then the whole queue goes at once. That is fakelag: the entity stands still on screen for
 *     the whole window, then snaps. This is what {@code Freeze} needs; a rolling window can never
 *     look frozen because packets leak out one at a time.</li>
 * </ul>
 *
 * <p>The buffer refuses rather than drops once it is full. Dropping a position packet would leave
 * the client permanently behind the server, which is the one failure mode this design must avoid,
 * so a full buffer simply stops holding and lets traffic through.</p>
 */
public final class EntityPacketDelay {
    /** A hard cap on buffered packets, so a pathological server cannot grow the queue without bound. */
    private static final int MAX_PACKETS = 512;
    /** Extra time after a freeze window before whatever is left is force-released. */
    private static final long GRACE_MS = 1500L;
    /** Relative move packets carry position in 1/32 of a block. */
    private static final double POSITION_SCALE = 32.0D;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    private volatile int entityId = -1;
    private volatile long holdMs = 0L;
    private volatile long releaseAt = 0L;
    private volatile boolean frozen = false;

    /** Sum of the deltas in the held packets, on top of the entity's last applied position. */
    private double pendingX;
    private double pendingY;
    private double pendingZ;

    /**
     * Rolling hold: every packet is replayed {@code holdMs} after it arrived.
     *
     * <p>Client thread only.</p>
     */
    public void trackRolling(int entityId, long holdMs) {
        if (this.entityId != entityId) {
            flush();
        }

        this.entityId = entityId;
        this.holdMs = Math.max(0L, holdMs);
        this.frozen = false;
        this.releaseAt = System.currentTimeMillis() + this.holdMs + GRACE_MS;
    }

    /**
     * Absolute hold: nothing is replayed until {@code durationMs} has elapsed, then everything is.
     *
     * <p>Client thread only.</p>
     */
    public void trackFrozen(int entityId, long durationMs) {
        if (this.entityId != entityId) {
            flush();
        }

        this.entityId = entityId;
        this.holdMs = Math.max(0L, durationMs);
        this.frozen = true;
        this.releaseAt = System.currentTimeMillis() + this.holdMs + GRACE_MS;
    }

    /** @return true when packets for this entity should be held. Safe on any thread. */
    public boolean isTracking(int id) {
        return entityId != -1 && id == entityId;
    }

    public boolean isIdle() {
        return entityId == -1 && queue.isEmpty();
    }

    public boolean isFrozen() {
        return frozen;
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

    /** @return how long the current absolute hold still has to run, or 0 in rolling mode. */
    public long remainingMs(long now) {
        return frozen ? Math.max(0L, releaseAt - GRACE_MS - now) : 0L;
    }

    /**
     * Where the entity really is, right now, according to the packets being withheld.
     *
     * <p>This is the whole point of the position estimate. The client renders the entity at its last
     * <i>applied</i> position, which is frozen; the true server position is that plus every relative
     * move still sitting in the queue. Summing the queued deltas gives the real position without
     * needing to replay anything, so a module can aim or draw a box at where the target actually is
     * while their body is standing still on screen, which is exactly what {@code FakeLagBlink} does
     * with {@code PacketUtils.getPos} on its own outbound queue.</p>
     *
     * @param entity the tracked entity, used as the base position
     * @return absolute position, or null when the entity is gone
     */
    public double[] estimatePosition(Entity entity) {
        if (entity == null) {
            return null;
        }

        return new double[]{entity.posX + pendingX, entity.posY + pendingY, entity.posZ + pendingZ};
    }

    /**
     * Queues a packet for later. Called from the netty thread.
     *
     * @return true when the packet is now queued and the caller should cancel it
     */
    public boolean hold(Packet<?> packet) {
        if (packet == null || queue.size() >= MAX_PACKETS) {
            return false;
        }

        queue.add(new TimedPacket(packet, System.currentTimeMillis()));
        accumulate(packet);
        return true;
    }

    /** Tracks the held deltas so {@link #estimatePosition} stays accurate. */
    private void accumulate(Packet<?> packet) {
        if (packet instanceof S15PacketEntityRelMove) {
            final S15PacketEntityAccessor accessor = (S15PacketEntityAccessor) (Object) packet;
            pendingX += accessor.getX() / POSITION_SCALE;
            pendingY += accessor.getY() / POSITION_SCALE;
            pendingZ += accessor.getZ() / POSITION_SCALE;
        } else if (packet instanceof S18PacketEntityTeleport) {
            // Absolute position, so the accumulated deltas stop mattering.
            pendingX = pendingY = pendingZ = 0.0D;
        }
    }

    /**
     * Replays everything that is due.
     *
     * <p>Client thread only: the replayed handlers move entities around and are not thread safe.</p>
     *
     * @return how many packets were replayed
     */
    public int release(long now) {
        final boolean windowOver = releaseAt > 0L && now >= releaseAt;

        if (frozen && !windowOver) {
            return 0;
        }

        int released = 0;
        TimedPacket head;

        while ((head = queue.peek()) != null) {
            // In absolute mode one due packet means the whole window is due; in rolling mode each
            // packet has its own deadline, so bail out at the first one that is not ready yet.
            if (!frozen && now - head.getMillis() < holdMs) {
                break;
            }

            queue.poll();
            PacketUtils.receivePacket(head.getPacket());
            released++;
        }

        if (released > 0) {
            pendingX = pendingY = pendingZ = 0.0D;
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

        pendingX = pendingY = pendingZ = 0.0D;
        stop();
    }

    /** Drops everything without replaying it. For a world change, where the packets are void. */
    public void clear() {
        queue.clear();
        pendingX = pendingY = pendingZ = 0.0D;
        stop();
    }

    private void stop() {
        entityId = -1;
        holdMs = 0L;
        releaseAt = 0L;
        frozen = false;
    }

    /**
     * Reads the entity id out of a packet.
     *
     * <p>{@code S14PacketEntity} is the base class of the relative move, look and look-move
     * packets, so one check covers all of them. {@code S18PacketEntityTeleport} is included so a
     * tracker can notice the server correcting the entity and drop its rollback rather than keep
     * holding a body the server has already moved.</p>
     *
     * @return the entity id, or -1 when the packet does not carry one
     */
    public static int entityIdOf(Packet<?> packet) {
        if (packet instanceof S14PacketEntity) {
            return ((S14PacketEntityAccessor) (Object) packet).getEntityId();
        }

        if (packet instanceof S18PacketEntityTeleport) {
            return ((S18PacketEntityTeleport) packet).getEntityId();
        }

        if (packet instanceof S12PacketEntityVelocity) {
            return ((S12PacketEntityVelocity) packet).getEntityID();
        }

        return -1;
    }

    /** @return true for packets that carry the entity's position, so callers can detect a snap. */
    public static boolean carriesPosition(Packet<?> packet) {
        return packet instanceof S15PacketEntityRelMove || packet instanceof S18PacketEntityTeleport;
    }
}
