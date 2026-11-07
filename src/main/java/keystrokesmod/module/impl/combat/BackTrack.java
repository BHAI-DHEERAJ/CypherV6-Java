package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.EntityPacketDelay;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

/**
 * Freezes one opponent's position stream for a rolling window while you fight them.
 *
 * <p>The inbound twin of {@code FakeLagBlink}. Whenever you hit somebody, every movement packet
 * that server sends for them is held for {@code hold} milliseconds and then replayed in the order
 * it arrived. Because the packets are only replayed, never dropped or rewritten, the server and the
 * client end up at exactly the same place they would have without the module; they just get there a
 * little late. What that buys you is a target whose rendered position sits in the recent past, so
 * the hitbox you are aiming at is the one you were looking at a moment ago rather than the one that
 * rubber-banded away.</p>
 *
 * <p>Why the delay is smaller than {@code Freeze}: a rolling window has to be short enough that
 * packets still drain continuously. Past roughly {@code 1 / server tick rate} of backlog the mob
 * layer starts teleporting in visible steps instead of interpolating. Freeze is the version that
 * deliberately goes all the way.</p>
 *
 * <p>Scope: only <i>other players</i>. Mobs and items do not need it, and holding your own entity's
 * packets would fight the client's prediction loop.</p>
 */
public class BackTrack extends Module {
    private final SliderSetting hold;
    private final SliderSetting engageRange;
    private final ButtonSetting onAttackOnly;
    private final ButtonSetting showHeldPackets;

    private final EntityPacketDelay buffer = new EntityPacketDelay();

    private Entity tracked;

    public BackTrack() {
        super("BackTrack", category.combat,
                "Holds an opponent's movement packets for a moment, so their hitbox lags behind.");

        this.registerSetting(hold = new SliderSetting("Hold", 300, 100, 2000, 50, "ms"));
        this.registerSetting(engageRange = new SliderSetting("Range", 6.0, 3.0, 16.0, 0.5, "blocks"));
        this.registerSetting(onAttackOnly = new ButtonSetting("Only after attacking", true,
                "Only engage on players you have actually hit, rather than anyone in range."));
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
        buffer.track(target.getEntityId(), (long) hold.getInput());
    }

    /**
     * Netty thread. Only the concurrent queue and the volatile target id are touched here.
     *
     * <p>{@code event.isCancelled()} is respected so this never double-holds a packet another
     * module already took; if somebody else is holding it, replaying it from here would duplicate
     * it.</p>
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

        if (!onAttackOnly.isToggled() && tracked == null) {
            final EntityPlayer nearest = nearestTarget();
            if (nearest != null) {
                tracked = nearest;
                buffer.track(nearest.getEntityId(), (long) hold.getInput());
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

        // Nobody to hold for any more: make sure a queued packet cannot sit there forever.
        if (tracked == null && !buffer.isIdle()) {
            buffer.flush();
        }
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

    /** Closest real opponent inside engagement range, or null. Bots and teammates are skipped. */
    private EntityPlayer nearestTarget() {
        EntityPlayer best = null;
        double bestDistance = engageRange.getInput();

        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (player == mc.thePlayer || player.isDead || AntiBot.isBot(player) || Utils.isTeamMate(player)) {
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

    /** Exposed so Freeze and other modules can check whether a target is already being held. */
    public boolean isHolding() {
        return !buffer.isIdle();
    }
}
