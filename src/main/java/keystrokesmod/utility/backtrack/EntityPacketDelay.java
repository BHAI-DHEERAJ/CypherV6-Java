package keystrokesmod.utility.backtrack;

import keystrokesmod.mixins.impl.network.S14PacketEntityAccessor;
import keystrokesmod.utility.PacketUtils;
import net.minecraft.entity.Entity;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S18PacketEntityTeleport;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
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

    /**
     * Delta fields, resolved per packet class on first sight.
     *
     * <p>Deliberately reflective rather than a typed cast: the relative-move packet's class name
     * differs between mapping sets (it is {@code S15PacketEntityRelMove} upstream but resolves to
     * {@code S15PacketEntityMoving} here), and a compile-time reference to the wrong one does not
     * build. The three {@code short x/y/z} fields are what actually identify the packet, so probing
     * for them is both mapping-proof and self-documenting.</p>
     */
    private static final Map<Class<?>, Field[]> DELTA_FIELDS = new ConcurrentHashMap<>();
    private static final Field[] NO_DELTAS = new Field[0];

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    private volatile int entityId = -1;
    private volatile long holdMs = 0L;
    private volatile long releaseAt = 0L;
    private volatile boolean frozen = false;

    /**
     * Where the queue says the entity really is, in absolute world coordinates.
     *
     * <p>Rebuilt from the queue by {@code rebuildEstimate} rather than kept as a running sum. A
     * running sum cannot survive a partial release: rolling mode hands back only the packets whose
     * deadline passed, and the old code zeroed the sum whenever it released anything, which silently
     * discarded the deltas of every packet still held. The estimate then under-reported the real
     * position, so {@code BackTrack}'s Max offset guard and Flush when closer check were comparing
     * against a position that was too close, and Freeze's Real position box drew the wrong place.</p>
     *
     * <p>Rebuilding unconditionally is also the correct thing to do for a second reason: the base
     * is the entity's current position, which changes every tick even when the queue does not. A
     * cached value would be a tick stale as soon as it was written.</p>
     */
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

        rebuildEstimate(entity);

        return new double[]{pendingX, pendingY, pendingZ};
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

        final TimedPacket timed = new TimedPacket(packet, System.currentTimeMillis());
        resolveOffset(packet, timed);
        queue.add(timed);

        return true;
    }

    /**
     * Records what a packet does to the entity's position, on the packet itself.
     *
     * <p>A teleport is absolute — it re-bases the position outright — while a relative move is a
     * delta on top of it. Resolving this at queue time is what lets the estimate be recomputed from
     * whatever is still held, without re-scanning the packets or guessing which ones were released.</p>
     */
    private void resolveOffset(Packet<?> packet, TimedPacket timed) {
        if (packet instanceof S18PacketEntityTeleport) {
            final S18PacketEntityTeleport teleport = (S18PacketEntityTeleport) packet;
            timed.setPositionOffset(true, teleport.getX(), teleport.getY(), teleport.getZ());
            return;
        }

        final Field[] deltas = deltaFields(packet.getClass());
        if (deltas.length != 3) {
            return;
        }

        try {
            timed.setPositionOffset(false,
                    deltas[0].getShort(packet) / POSITION_SCALE,
                    deltas[1].getShort(packet) / POSITION_SCALE,
                    deltas[2].getShort(packet) / POSITION_SCALE);
        } catch (IllegalAccessException ignored) {
            // A field we cannot read simply means no estimate, never a crash mid-packet.
        }
    }

    /**
     * Replays the queue against the entity's last applied position to get the true one.
     *
     * <p>Walks the packets in the order they arrived, which is the order the server produced them,
     * so a teleport in the middle correctly re-bases everything after it instead of being averaged
     * with the deltas that preceded it.</p>
     */
    private void rebuildEstimate(Entity entity) {
        double x = entity.posX;
        double y = entity.posY;
        double z = entity.posZ;

        for (TimedPacket timed : queue) {
            if (!timed.hasPositionOffset()) {
                continue;
            }

            if (timed.isAbsolute()) {
                x = timed.getOffsetX();
                y = timed.getOffsetY();
                z = timed.getOffsetZ();
            } else {
                x += timed.getOffsetX();
                y += timed.getOffsetY();
                z += timed.getOffsetZ();
            }
        }

        pendingX = x;
        pendingY = y;
        pendingZ = z;
    }

    /**
     * Finds the {@code x/y/z} shorts on a packet class.
     *
     * <p>Runs on the netty thread, hence the concurrent map. Nothing is cached for classes that do
     * not have the fields, so look-look packets do not pay for the probe twice.</p>
     */
    private static Field[] deltaFields(Class<?> packetClass) {
        final Field[] cached = DELTA_FIELDS.get(packetClass);
        if (cached != null) {
            return cached;
        }

        Field x = null;
        Field y = null;
        Field z = null;

        for (Field field : packetClass.getDeclaredFields()) {
            if (field.getType() != short.class) {
                continue;
            }

            final String name = field.getName();

            if (isName(name, "x")) {
                x = field;
            } else if (isName(name, "y")) {
                y = field;
            } else if (isName(name, "z")) {
                z = field;
            }
        }

        final Field[] resolved = x != null && y != null && z != null
                ? new Field[]{x, y, z}
                : NO_DELTAS;

        for (Field field : resolved) {
            field.setAccessible(true);
        }

        DELTA_FIELDS.put(packetClass, resolved);
        return resolved;
    }

    /**
     * Matches the readable name or a searge-style name.
     *
     * <p>The build compiles against the deobfuscated sources, so {@code x/y/z} are what is actually
     * present; the {@code field_*} prefix is accepted as a fallback in case a future mapping set
     * leaves the members obfuscated. Both are short and unambiguous, and a wrong match cannot happen
     * because the type is already pinned to {@code short} and all three must resolve together.</p>
     */
    private static boolean isName(String name, String expected) {
        return expected.equals(name) || name.endsWith("_" + expected);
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

        if (windowOver) {
            stop();
        }

        return released;
    }

    /**
     * Replays exactly one queued packet, regardless of its deadline.
     *
     * <p>Used by Freeze's Slow mode, which wants the entity to crawl rather than stop: the buffer
     * deliberately releases nothing during a freeze window, so the module has to drain it by hand.
     * Returns false when the queue is empty, so callers can stop looping.</p>
     */
    public boolean releaseOne() {
        final TimedPacket head = queue.poll();
        if (head == null) {
            return false;
        }

        PacketUtils.receivePacket(head.getPacket());
        return true;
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
        return deltaFields(packet.getClass()).length == 3 || packet instanceof S18PacketEntityTeleport;
    }
}
