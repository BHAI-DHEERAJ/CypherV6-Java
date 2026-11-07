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
 * Freezes the opponent you hit, for as long as the setting allows.
 *
 * <p>Same machinery as {@code BackTrack}, turned all the way up. The first hit on a player starts
 * the hold; from then on every position packet the server sends for them is buffered and nothing is
 * replayed until {@code ms} has passed. Visually they stand still for the whole window: hit once,
 * wait out four and a half seconds, and the target is a stationary hitbox you can walk up to and hit
 * at your leisure. When the window ends the queue is dumped in one go and they snap back to where
 * the server always knew they were.</p>
 *
 * <p>Because nothing is dropped or rewritten, the server never sees an inconsistent client. The
 * target does not lose any movement, they just arrive at it all at once. Nothing is sent by this
 * module at all: it holds packets, it does not forge them.</p>
 *
 * <p>Controls:</p>
 * <ul>
 *     <li><b>ms</b> — how long one freeze lasts. 4500-5000 is the value this module is tuned for.</li>
 *     <li><b>Range</b> — only freeze targets inside this distance, and drop the freeze at range.</li>
 *     <li><b>Release on move</b> — drop the freeze the moment you walk, for servers that punish it.</li>
 *     <li><b>Cooldown</b> — how long to wait before another hit may start a new freeze.</li>
 * </ul>
 *
 * <p>Deliberately ignored: {@code S18PacketEntityTeleport}. A teleport is the server correcting the
 * entity's position outright, and holding one would leave the client rendering a body that the
 * server has already moved somewhere else.</p>
 */
public class Freeze extends Module {
    private final SliderSetting freezeMs;
    private final SliderSetting range;
    private final ButtonSetting releaseOnMove;
    private final SliderSetting cooldown;
    private final ButtonSetting hudSize;

    private final EntityPacketDelay buffer = new EntityPacketDelay();

    private Entity frozen;
    private long freezeStarted;
    private long lastFreezeEnd;

    public Freeze() {
        super("Freeze", category.combat,
                "Holds every position packet for the player you hit, freezing them in place for a set time.");

        this.registerSetting(freezeMs = new SliderSetting("ms", 4500, 500, 10000, 100));
        this.registerSetting(range = new SliderSetting("Range", 6.0, 3.0, 16.0, 0.5, "blocks"));
        this.registerSetting(releaseOnMove = new ButtonSetting("Release on move", false,
                "Drop the freeze as soon as you start walking."));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 1500, 0, 10000, 100, "ms"));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Shows how many packets are frozen in the HUD entry for this module."));
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled()) {
            return "";
        }

        if (frozen == null) {
            return "";
        }

        final long left = Math.max(0L, (long) freezeMs.getInput() - (System.currentTimeMillis() - freezeStarted));
        return (left / 1000L) + "s";
    }

    @EventListener
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (!Utils.nullCheck() || isFrozen()) {
            return;
        }

        final Entity target = event.getTarget();

        if (!(target instanceof EntityPlayer) || target == mc.thePlayer || target.isDead) {
            return;
        }

        if (AntiBot.isBot(target) || Utils.isTeamMate(target)) {
            return;
        }

        if (mc.thePlayer.getDistanceToEntity(target) > range.getInput()) {
            return;
        }

        if (System.currentTimeMillis() - lastFreezeEnd < cooldown.getInput()) {
            return;
        }

        start(target);
    }

    /** Netty thread: queue it and cancel it, nothing more. */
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

    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            buffer.clear();
            frozen = null;
            return;
        }

        if (!isFrozen()) {
            return;
        }

        final long elapsed = System.currentTimeMillis() - freezeStarted;

        if (releaseOnMove.isToggled() && Utils.isMoving()) {
            stop();
            return;
        }

        final boolean gone = frozen.isDead
                || mc.theWorld.getEntityByID(frozen.getEntityId()) == null
                || mc.thePlayer.getDistanceToEntity(frozen) > range.getInput() + 2.0;

        if (gone) {
            stop();
            return;
        }

        if (elapsed >= freezeMs.getInput()) {
            stop();
        }
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        buffer.clear();
        frozen = null;
    }

    @Override
    public void onDisable() {
        stop();
    }

    private boolean isFrozen() {
        return frozen != null;
    }

    private void start(Entity target) {
        frozen = target;
        freezeStarted = System.currentTimeMillis();

        // A very long hold has to out-live the client-side timer, otherwise EntityPacketDelay would
        // force-release on its own grace window before the setting is up.
        buffer.track(target.getEntityId(), (long) freezeMs.getInput() + 500L);
    }

    private void stop() {
        if (frozen != null) {
            lastFreezeEnd = System.currentTimeMillis();
        }

        frozen = null;
        freezeStarted = 0L;
        buffer.flush();
    }
}
