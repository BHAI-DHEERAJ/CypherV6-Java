package keystrokesmod.utility;

import keystrokesmod.script.classes.Vec3;
import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.ThreadQuickExitException;
import net.minecraft.network.play.INetHandlerPlayClient;
import net.minecraft.network.play.INetHandlerPlayServer;
import net.minecraft.network.play.client.C03PacketPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static keystrokesmod.Client.mc;
import keystrokesmod.module.impl.exploit.ExploitFixer;

public class PacketUtils {
    public static List<Packet<INetHandlerPlayServer>> skipSendEvent = new ArrayList<>();
    public static List<Packet<INetHandlerPlayClient>> skipReceiveEvent = new ArrayList<>();

    /**
     * Packets that are being replayed after a module held them.
     *
     * <p>Distinct from {@link #skipReceiveEvent}, which suppresses the event entirely. A replayed
     * packet still has to be seen by the modules — other code may legitimately react to it — but the
     * module that released it must not hold it a second time. This marks it so that module can tell
     * its own replay from a fresh packet off the wire.</p>
     */
    public static List<Packet<?>> replayed = new ArrayList<>();

    /** True if this packet is a replay rather than something that just arrived from the server. */
    public static boolean isReplayed(Packet<?> packet) {
        if (packet == null)
            return false;
        // Identity, not equality: packet classes do not override equals, but relying on that is an
        // assumption waiting to break. The same instance is what was queued.
        for (Packet<?> candidate : replayed) {
            if (candidate == packet)
                return true;
        }
        return false;
    }

    public static void sendPacketNoEvent(Packet<?> packet) {
        if (packet == null)
            return;
        try {
            Packet<INetHandlerPlayServer> casted = castPacket(packet);
            skipSendEvent.add(casted);
            mc.thePlayer.sendQueue.addToSendQueue(casted);
        } catch (ThreadQuickExitException | ClassCastException ignored) {
        }
    }

    public static void sendPacket(Packet<?> packet) {
        if (packet == null)
            return;
        try {
            Packet<INetHandlerPlayServer> casted = castPacket(packet);
            mc.thePlayer.sendQueue.addToSendQueue(casted);
        } catch (ThreadQuickExitException | ClassCastException ignored) {
        }
    }

    public static void receivePacketNoEvent(Packet<?> packet) {
        if (packet == null)
            return;
        try {
            Packet<INetHandlerPlayClient> casted = castPacket(packet);
            skipReceiveEvent.add(casted);
            // Marked even though the event is skipped, so the marker is correct for any caller that
            // routes a replay through the plain receivePacket path instead.
            replayed.add(packet);
            try {
                casted.processPacket(mc.getNetHandler());
            } finally {
                // Removed on the way out: holding the reference any longer would keep a packet alive
                // past its use and make a later, identical instance look like a replay.
                removeReplayed(packet);
            }
        } catch (ThreadQuickExitException ignored) {
        } catch (Exception e) {
            ExploitFixer.onBadPacket(packet, e);
        }
    }

    /** Removes one entry of a replayed packet by identity. */
    private static void removeReplayed(Packet<?> packet) {
        for (int i = 0; i < replayed.size(); i++) {
            if (replayed.get(i) == packet) {
                replayed.remove(i);
                return;
            }
        }
    }

    public static void receivePacket(Packet<?> packet) {
        if (packet == null)
            return;
        try {
            Packet<INetHandlerPlayClient> casted = castPacket(packet);
            casted.processPacket(mc.getNetHandler());
        } catch (ThreadQuickExitException ignored) {
        } catch (Exception e) {
            ExploitFixer.onBadPacket(packet, e);
        }
    }

    public static @NotNull Optional<Vec3> getPos(Packet<?> packet) {
        if (packet instanceof C03PacketPlayer.C06PacketPlayerPosLook) {
            final C03PacketPlayer.C06PacketPlayerPosLook p = (C03PacketPlayer.C06PacketPlayerPosLook) packet;
            return Optional.of(new Vec3(p.getPositionX(), p.getPositionY(), p.getPositionZ()));
        }
        if (packet instanceof C03PacketPlayer.C04PacketPlayerPosition) {
            final C03PacketPlayer.C04PacketPlayerPosition p = (C03PacketPlayer.C04PacketPlayerPosition) packet;
            return Optional.of(new Vec3(p.getPositionX(), p.getPositionY(), p.getPositionZ()));
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    public static <H extends INetHandler> Packet<H> castPacket(Packet<?> packet) throws ClassCastException {
        return (Packet<H>) packet;
    }

}
