package keystrokesmod.module.impl.player;

import keystrokesmod.event.network.SendPacketEvent;
import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.TimedPacket;
import keystrokesmod.utility.render.Animation;
import keystrokesmod.utility.render.Easing;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.render.progress.Progress;
import keystrokesmod.utility.render.progress.ProgressManager;
import net.minecraft.network.Packet;
import net.minecraft.network.handshake.client.C00Handshake;
import net.minecraft.network.login.client.C00PacketLoginStart;
import net.minecraft.network.login.client.C01PacketEncryptionResponse;
import net.minecraft.network.play.client.C01PacketChatMessage;
import net.minecraft.network.status.client.C00PacketServerQuery;
import org.jetbrains.annotations.NotNull;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Standalone fake lag: hold every outgoing packet for a window, then release on a timer.
 *
 * <p>This is the {@code FakeLagBlink} sub-mode lifted out of {@code Blink} into its own module, with
 * one deliberate difference. In {@code Blink} a hold only starts when you toggle the module, and ends
 * either at the hard {@code Max blink time} or when you toggle it off — so a 20-second blink is one
 * long stall and the release is a single huge dump. Here the hold is a repeating cycle: gather for
 * {@code hold} milliseconds, release for {@code release} milliseconds, repeat, while the module stays
 * on. That is the shape a lag module actually wants in combat, because the release is bounded and
 * predictable instead of arriving whenever you happen to press a key.</p>
 *
 * <h3>What is never held</h3>
 *
 * <p>Keep-alive, transactions, chat, handshake and login. The server disconnects on a late keep
 * alive, and a transaction that misses its window breaks containers and inventory clicks. This is
 * the same exclusion list {@code DelayKB} uses, and for the same reasons.</p>
 *
 * <p>Everything here is send-side and self-inflicted: your own movement appears late to the server
 * while your client renders normally. Nothing is forged, and the queue drains in the order it was
 * filled so the stream stays valid.</p>
 */
public class FakeLag extends Module {
    private final SliderSetting hold;
    private final SliderSetting release;
    private final SliderSetting maxQueued;
    private final ButtonSetting drawRealPosition;
    private final ButtonSetting showProgress;

    private final Queue<TimedPacket> queue = new ConcurrentLinkedQueue<>();
    private final Animation animationX = new Animation(Easing.EASE_OUT_CIRC, 200);
    private final Animation animationY = new Animation(Easing.EASE_OUT_CIRC, 200);
    private final Animation animationZ = new Animation(Easing.EASE_OUT_CIRC, 200);
    private final Progress progress = new Progress("FakeLag");

    private Vec3 realPosition = Vec3.ZERO;
    private boolean releasing;
    private long phaseStart;

    public FakeLag() {
        super("FakeLag", category.player,
                "Repeating fake lag: holds your outgoing packets, then releases them on a timer.");

        this.registerSetting(hold = new SliderSetting("Hold", 300, 50, 5000, 50, "ms"));
        this.registerSetting(release = new SliderSetting("Release", 150, 0, 2000, 25, "ms"));
        this.registerSetting(maxQueued = new SliderSetting("Max queued", 60, 5, 400, 5,
                "Hard cap on held packets. Reached, the hold stops and the queue drains early."));
        this.registerSetting(drawRealPosition = new ButtonSetting("Draw real position", true,
                "Box where you actually are, since the server sees you behind this point."));
        this.registerSetting(showProgress = new ButtonSetting("Progress bar", true,
                "Draws the hold/release cycle on screen."));
    }

    @Override
    public String getInfo() {
        return String.valueOf(queue.size());
    }

    @Override
    public void onEnable() {
        queue.clear();
        releasing = false;
        phaseStart = System.currentTimeMillis();
        realPosition = new Vec3(mc.thePlayer);
        animationX.setValue(realPosition.x());
        animationY.setValue(realPosition.y());
        animationZ.setValue(realPosition.z());

        if (showProgress.isToggled()) {
            ProgressManager.add(progress);
        }
    }

    @Override
    public void onDisable() {
        flush();
        ProgressManager.remove(progress);
    }

    /** Netty thread: queue and cancel, nothing else. */
    @EventListener(priority = -5)
    public void onSendPacket(@NotNull SendPacketEvent event) {
        if (!Utils.nullCheck() || event.isCancelled() || releasing) {
            return;
        }

        if (!shouldHold(event.getPacket())) {
            return;
        }

        if (queue.size() >= maxQueued.getInput()) {
            // Drain rather than drop: dropping a position packet would desync for good.
            releasing = true;
            phaseStart = System.currentTimeMillis();
            return;
        }

        queue.add(new TimedPacket(event.getPacket(), System.currentTimeMillis()));
        event.cancel();
    }

    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            queue.clear();
            return;
        }

        final long now = System.currentTimeMillis();
        final long phaseLength = (long) (releasing ? release.getInput() : hold.getInput());

        if (now - phaseStart >= phaseLength) {
            releasing = !releasing;
            phaseStart = now;

            if (releasing) {
                // Drain the whole hold in one go; a partial release leaves the stream split.
                flush();
            }
        }

        // A hold with no new packets still has to expire, so packets are never stranded.
        if (releasing && !queue.isEmpty()) {
            flush();
        }
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!drawRealPosition.isToggled()) {
            return;
        }

        animationX.run(realPosition.x());
        animationY.run(realPosition.y());
        animationZ.run(realPosition.z());
        Blink.drawBox(new net.minecraft.util.Vec3(animationX.getValue(), animationY.getValue(),
                animationZ.getValue()));
    }

    @EventListener
    public void onRender2D(@NotNull Render2DEvent event) {
        if (!showProgress.isToggled() || mc.currentScreen != null) {
            return;
        }

        final long now = System.currentTimeMillis();
        final long phaseLength = (long) (releasing ? release.getInput() : hold.getInput());
        final float progressValue = phaseLength <= 0L ? 0f
                : Glass.clamp((float) (now - phaseStart) / phaseLength, 0f, 1f);

        progress.setProgress(progressValue);
        progress.setText(releasing ? "Release" : "Hold");
    }

    private boolean shouldHold(Packet<?> packet) {
        if (packet == null) {
            return false;
        }

        if (packet instanceof C00Handshake
                || packet instanceof C00PacketLoginStart
                || packet instanceof C01PacketEncryptionResponse
                || packet instanceof C00PacketServerQuery
                || packet instanceof C01PacketChatMessage) {
            return false;
        }

        // Keep-alive and transactions must go out on time or the session dies.
        final String name = packet.getClass().getSimpleName();
        return !name.contains("KeepAlive") && !name.contains("ConfirmTransaction");
    }

    private void flush() {
        TimedPacket timed;
        while ((timed = queue.poll()) != null) {
            PacketUtils.getPos(timed.getPacket()).ifPresent(pos -> realPosition = pos);
            PacketUtils.sendPacketNoEvent(timed.getPacket());
        }
    }

    /** So other modules can tell whether the local player is currently faking lag. */
    public static boolean isFaking() {
        return ModuleManager.fakeLag != null && ModuleManager.fakeLag.isEnabled();
    }
}
