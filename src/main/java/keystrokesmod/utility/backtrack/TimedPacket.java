package keystrokesmod.utility.backtrack;

import net.minecraft.network.Packet;

public class TimedPacket {

    private final Packet<?> packet;
    private final Cold time;
    private final long millis;

    /** Set once the buffer has resolved what this packet does to the entity's position. */
    private boolean hasOffset;
    /** Absolute for a teleport (the target position), relative for a movement packet (the delta). */
    private boolean absolute;
    private double offsetX;
    private double offsetY;
    private double offsetZ;

    public TimedPacket(Packet<?> packet) {
        this.packet = packet;
        this.time = new Cold();
        this.millis = System.currentTimeMillis();
    }

    public TimedPacket(final Packet<?> packet, final long millis) {
        this.packet = packet;
        this.millis = millis;
        this.time = new Cold();
    }

    public Packet<?> getPacket() {
        return packet;
    }

    public Cold getCold() {
        return getTime();
    }

    public Cold getTime() {
        return time;
    }

    public long getMillis() {
        return millis;
    }

    /**
     * Position effect of this packet, resolved by {@code EntityPacketDelay} when it is queued.
     *
     * <p>The offset lives on the packet rather than in one running sum for the whole queue because
     * a release is not all-or-nothing: rolling mode drops the packets that are due and keeps the
     * rest, so the estimate has to subtract exactly the packets that left.</p>
     */
    public void setPositionOffset(boolean absolute, double x, double y, double z) {
        this.hasOffset = true;
        this.absolute = absolute;
        this.offsetX = x;
        this.offsetY = y;
        this.offsetZ = z;
    }

    public boolean hasPositionOffset() {
        return hasOffset;
    }

    public boolean isAbsolute() {
        return absolute;
    }

    public double getOffsetX() {
        return offsetX;
    }

    public double getOffsetY() {
        return offsetY;
    }

    public double getOffsetZ() {
        return offsetZ;
    }

}