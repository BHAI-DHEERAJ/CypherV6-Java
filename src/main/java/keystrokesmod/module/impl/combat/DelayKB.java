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
 * <p>This is the send-side half of {@code FakeLagBlink}: same idea, but instead of a global
 * "blink everything" toggle it delays only the position stream and it releases on a timer rather
 * than on a key. Holding {@code C03PacketPlayer} back makes the server work from a slightly stale
 * copy of where you are. Your own client keeps moving at full speed, so hits you throw land from
 * where you see yourself, while the server still believes you are a few hundred milliseconds
 * behind. In practice that is what makes knockback arrive late and makes your own reach feel
 * longer.</p>
 *
 * <p>Deliberately <b>not</b> delayed:</p>
 * <ul>
 *     <li>{@code C00PacketKeepAlive} and {@code C0FPacketConfirmTransaction} — the server kicks for
 *     a late keep alive, and a transaction that misses its window breaks containers and inventories.</li>
 *     <li>chat, handshake and login packets — nothing to gain, and login must never be delayed.</li>
 * </ul>
 *
 * <p>Every packet carries the wall clock time it was captured, exactly like {@code FakeLagBlink}:
 * the queue drains strictly in order and only a packet older than the setting is let go, so the
 * stream stays in sequence.</p>
 */
public class DelayKB extends Module {
    private final SliderSetting delay;
    private final ButtonSetting onlyMoving;
    private final ButtonSetting showHeld;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();

    public DelayKB() {
        super("DelayKB", category.combat,
                "Delays your own movement packets, so the server sees you a few hundred ms behind.");

        this.registerSetting(delay = new SliderSetting("Delay", 200, 50, 1000, 10, "ms"));
        this.registerSetting(onlyMoving = new ButtonSetting("Only while moving", false,
                "Hold packets only when you are actually moving, so standing still stays fully synced."));
        this.registerSetting(showHeld = new ButtonSetting("Show held", true,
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
    }

    /**
     * Runs on the netty thread, so it only ever touches the concurrent queue.
     *
     * <p>Priority is negative so this runs after {@code ExploitFixer} and friends have had their
     * say; a packet that is already cancelled is not queued, otherwise it would be sent later by
     * the flush and bypass whatever cancelled it.</p>
     */
    @EventListener(priority = -5)
    public void onSendPacket(@NotNull SendPacketEvent event) {
        if (event.isCancelled() || !Utils.nullCheck()) {
            return;
        }

        final Packet<?> packet = event.getPacket();

        if (!shouldDelay(packet)) {
            return;
        }

        queue.add(new TimedPacket(packet, System.currentTimeMillis()));
        event.cancel();
    }

    /** Client thread, once per tick, same hook every other queue-based module here uses. */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            flush();
            return;
        }

        final long now = System.currentTimeMillis();
        final long hold = (long) delay.getInput();

        TimedPacket head;
        while ((head = queue.peek()) != null) {
            if (now - head.getMillis() < hold) {
                break;
            }

            queue.poll();
            PacketUtils.sendPacketNoEvent(head.getPacket());
        }
    }

    private boolean shouldDelay(Packet<?> packet) {
        if (packet instanceof C0FPacketConfirmTransaction || packet instanceof C00PacketKeepAlive) {
            return false;
        }

        if (packet instanceof C00Handshake
                || packet instanceof C00PacketLoginStart
                || packet instanceof C01PacketEncryptionResponse
                || packet instanceof C00PacketServerQuery
                || packet instanceof C01PacketChatMessage) {
            return false;
        }

        if (onlyMoving.isToggled() && !Utils.isMoving()) {
            return false;
        }

        return isMovement(packet);
    }

    /**
     * Only the position stream is worth holding. Everything else (use item, animation, digging,
     * inventory) has to go out on time or the server acts on a state the client has already left.
     */
    private static boolean isMovement(Packet<?> packet) {
        return packet instanceof C03PacketPlayer;
    }

    private void flush() {
        TimedPacket timed;
        while ((timed = queue.poll()) != null) {
            PacketUtils.sendPacketNoEvent(timed.getPacket());
        }
    }
}
