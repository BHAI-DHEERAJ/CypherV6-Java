package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.player.Blink;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.EntityPacketDelay;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import org.jetbrains.annotations.NotNull;

/**
 * Holds an opponent's position stream for a rolling window while you fight them.
 *
 * <p>Every movement packet the server sends for the target is replayed {@code hold} milliseconds
 * after it arrived, so their rendered body sits in the recent past while the server is already
 * somewhere else. The queued deltas are summed as they come in, which gives the real position of the
 * target at any moment — the same estimate {@code FakeLagBlink} keeps for your own movement via
 * {@code PacketUtils.getPos}. With {@code Real position} on, that estimate is drawn as a box, so the
 * gap between the body on screen and the body you should be aiming at is visible.</p>
 *
 * <h3>Why the old version did nothing</h3>
 *
 * <ul>
 *     <li>It engaged only on {@code AttackEntityEvent}, which auras that write
 *     {@code C02PacketUseEntity} straight into the queue never post.</li>
 *     <li>Target selection ran {@code AntiBot.isBot}, which returns true for every non-player and
 *     several player cases, so real opponents were skipped whenever AntiBot was enabled.</li>
 *     <li>It ignored {@code S18PacketEntityTeleport} entirely, so a server correction left the
 *     estimate permanently offset.</li>
 * </ul>
 */
public class BackTrack extends Module {
    private final SliderSetting hold;
    private final SliderSetting engageRange;
    private final ButtonSetting onAttackOnly;
    private final ButtonSetting realPosition;
    private final SliderSetting maxOffset;
    private final ButtonSetting showHeldPackets;

    private final EntityPacketDelay buffer = new EntityPacketDelay();

    private Entity tracked;

    public BackTrack() {
        super("BackTrack", category.combat,
                "Holds an opponent's movement packets for a moment, so their hitbox lags behind.");

        this.registerSetting(hold = new SliderSetting("Hold", 300, 50, 1000, 25, "ms"));
        this.registerSetting(engageRange = new SliderSetting("Range", 6.0, 3.0, 16.0, 0.5, "blocks"));
        this.registerSetting(onAttackOnly = new ButtonSetting("Only after attacking", false,
                "Only engage on players you have hit. Off tracks the nearest opponent automatically."));
        this.registerSetting(realPosition = new ButtonSetting("Real position", true,
                "Draws a box where the target actually is, instead of where they are rendered."));
        this.registerSetting(maxOffset = new SliderSetting("Max offset", 2.0, 0.5, 6.0, 0.25, "blocks"));
        this.registerSetting(showHeldPackets = new ButtonSetting("HUD size", true,
                "Shows the number of held packets in the HUD entry for this module."));
    }

    @Override
    public String getInfo() {
        return showHeldPackets.isToggled() ? String.valueOf(buffer.size()) : "";
    }

    @EventListener
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        final Entity target = event.getTarget();

        if (!(target instanceof EntityPlayer) || target == mc.thePlayer || target.isDead) {
            return;
        }

        if (mc.thePlayer.getDistanceToEntity(target) > engageRange.getInput()) {
            return;
        }

        tracked = target;
        buffer.trackRolling(target.getEntityId(), (long) hold.getInput());
    }

    /**
     * Netty thread. Only the concurrent queue and the volatile target id are touched here.
     *
     * <p>A teleport means the server moved the entity outright, so the held rollback is already
     * wrong: flush it and let the correction through, instead of freezing a position the server has
     * abandoned.</p>
     */
    @EventListener(priority = -5)
    public void onReceivePacket(@NotNull ReceivePacketEvent event) {
        if (!Utils.nullCheck() || event.isCancelled() || buffer.isIdle()) {
            return;
        }

        final int id = EntityPacketDelay.entityIdOf(event.getPacket());
        if (id == -1 || !buffer.isTracking(id)) {
            return;
        }

        if (event.getPacket() instanceof S18PacketEntityTeleport) {
            buffer.flush();
            tracked = null;
            return;
        }

        if (buffer.hold(event.getPacket())) {
            event.cancel();
        }
    }

    /** Client thread: drain what is due, and drop the target once they leave reach. */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            buffer.clear();
            tracked = null;
            return;
        }

        buffer.release(System.currentTimeMillis());

        // Anti-cheat hardening: a backtrack window is only plausible while the gap between what the
        // client renders and where the server thinks the entity is stays small. Once the accumulated
        // rollback passes Max offset, flush and re-engage, so the target never rubber-bands a
        // distance a movement check would call impossible.
        if (tracked != null) {
            final double[] real = buffer.estimatePosition(tracked);
            if (real != null) {
                final double dx = real[0] - tracked.posX;
                final double dy = real[1] - tracked.posY;
                final double dz = real[2] - tracked.posZ;

                if (dx * dx + dy * dy + dz * dz > maxOffset.getInput() * maxOffset.getInput()) {
                    buffer.flush();
                    tracked = null;
                }
            }
        }

        if (!onAttackOnly.isToggled() && (tracked == null || tracked.isDead)) {
            final EntityPlayer nearest = nearestTarget();
            if (nearest != null) {
                tracked = nearest;
                buffer.trackRolling(nearest.getEntityId(), (long) hold.getInput());
            }
        }

        if (tracked != null) {
            final boolean gone = tracked.isDead
                    || mc.theWorld.getEntityByID(tracked.getEntityId()) == null
                    || mc.thePlayer.getDistanceToEntity(tracked) > engageRange.getInput() + 2.0;

            if (gone) {
                buffer.flush();
                tracked = null;
            }
        }

        // Nobody to hold for any more: never leave a packet stuck in the queue.
        if (tracked == null && !buffer.isIdle()) {
            buffer.flush();
        }
    }

    /** Marks the real position of the target, so the offset from their rendered body is visible. */
    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!realPosition.isToggled() || tracked == null) {
            return;
        }

        final double[] real = buffer.estimatePosition(tracked);
        if (real == null) {
            return;
        }

        Blink.drawBox(new net.minecraft.util.Vec3(real[0], real[1], real[2]));
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        buffer.clear();
        tracked = null;
    }

    @Override
    public void onDisable() {
        buffer.flush();
        tracked = null;
    }

    /** Closest opponent inside engagement range, or null. Teammates are skipped. */
    private EntityPlayer nearestTarget() {
        EntityPlayer best = null;
        double bestDistance = engageRange.getInput();

        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (player == mc.thePlayer || player.isDead || Utils.isTeamMate(player)) {
                continue;
            }

            final double distance = mc.thePlayer.getDistanceToEntity(player);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = player;
            }
        }

        return best;
    }

    /** Exposed so other modules can check whether a target is already being held. */
    public boolean isHolding() {
        return !buffer.isIdle();
    }

    /** @return the real position of the tracked target, or null when nothing is tracked. */
    public double[] realPosition() {
        return buffer.estimatePosition(tracked);
    }
}
