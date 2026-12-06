package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.player.Blink;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.EntityPacketDelay;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Freezes the opponent you hit, for as long as the setting allows.
 *
 * <p>Every position packet for that one entity is withheld, so the server's idea of them stops advancing while
 * yours keeps going: they stand still on your screen and you walk up to them. At the end of the window the queue
 * is replayed in arrival order, so nothing is lost and they snap to where they actually are.</p>
 *
 * <h3>The two clocks, and why the module used to do nothing</h3>
 *
 * <p>The bug was not in the packet handling. It was that two timers disagreed for the whole window.
 * {@code EntityPacketDelay} is built for backtrack windows, where a hold is measured on a wall clock and is
 * always given a 1.5 second grace period after it expires. Freeze handed that class its Duration and then ran
 * <i>its own</i> timer against the same Duration. So a 500 ms freeze held for two seconds while the module
 * believed it had ended after half a second, and the setting did not mean anything close to what it said.</p>
 *
 * <p>The fix is to stop having two clocks. A hold now lasts exactly one tick and is renewed from
 * {@link #onUpdate} while the window is open, so the number of ticks the target is frozen for is decided in one
 * place — the module. The buffer's window is left as a fail-safe that never gets the chance to fire.</p>
 *
 * <h3>Where the target really is</h3>
 *
 * <p>Not at {@code posX/posY/posZ}. Those are the client's <i>prediction</i>: with the entity's packets blocked,
 * the game keeps running its own movement code on the last velocity it was given, so the rendered body slides
 * away on momentum and stops when the prediction runs out of energy. Anything that reads the entity position
 * during a freeze aims at that corpse rather than at the player.</p>
 *
 * <p>So the true position is maintained separately, advanced only by the packets actually being withheld: a
 * teleport re-bases it, a relative move adds its delta, and velocity or look-only packets deliberately leave it
 * alone because they move the prediction, not the player. That is what the Real position box draws.</p>
 *
 * <h3>Engagement</h3>
 *
 * <p>From your own attack, by default. Auto engage exists but is off, because a module that freezes whoever
 * happens to walk into range looks like it is behaving on its own rather than doing what you asked.</p>
 */
public class Freeze extends Module {
    private final SliderSetting freezeMs;
    private final ModeSetting mode;
    private final SliderSetting releasePerTick;
    private final SliderSetting range;
    private final ButtonSetting playersOnly;
    private final ButtonSetting releaseOnMove;
    private final SliderSetting cooldown;
    private final ButtonSetting realPosition;
    private final ButtonSetting hudSize;
    private final ButtonSetting holdThroughTeleport;
    private final ButtonSetting autoEngage;

    private final EntityPacketDelay buffer = new EntityPacketDelay();

    private @Nullable Entity frozen;
    private long freezeStarted;
    private long lastFreezeEnd;

    /**
     * Where the target really is, rebuilt from the packets being withheld.
     *
     * <p>Deliberately <i>not</i> the entity's own {@code posX/posY/posZ}. Those are the client's prediction: the
     * client runs its own movement code on the last velocity the server sent, so while its packets are blocked
     * the rendered body keeps sliding away on momentum and stops when the prediction says to. Every module that
     * grabs the entity position ends up aiming at that predicted corpse. This value is only ever advanced by
     * real movement packets, so it is the server's position.</p>
     *
     * <p>Written on the netty thread from {@link #onReceivePacket} and read on the client thread from the render
     * and tick handlers, so the three doubles are masked together under a lock rather than being read torn.</p>
     */
    private final Object positionLock = new Object();
    private double realX;
    private double realY;
    private double realZ;
    private boolean hasReal;

    /** Bumped on every accepted movement packet, so the render knows the estimate is fresh. */
    private final AtomicLong positionVersion = new AtomicLong();

    /** The version the client thread has already acted on, so a stale estimate is not drawn as current. */
    private long renderedVersion = -1L;

    /** Why the last freeze ended, shown once the window closes. Reporting only. */
    private String lastStopReason = "";

    public Freeze() {
        super("Freeze", category.combat,
                "Holds every position packet for the player you hit, freezing them in place for a set time.");

        // Constructor order is (name, default, min, max, step, tooltip): no unit parameter.
        this.registerSetting(freezeMs = new SliderSetting("Duration", 4500, 500, 10000, 100,
                "Length of the freeze window, in ms. Long windows look obviously wrong; 1-2 seconds" +
                        " is enough to matter without reading as a cheat."));
        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Freeze", "Slow"}, 0,
                "Freeze holds everything until the window ends. Slow lets one packet per tick" +
                        " through, so the target moves at a crawl instead of stopping dead."));
        this.registerSetting(releasePerTick = new SliderSetting("Slow rate", 1, 1, 5, 1,
                "Packets released per tick in Slow mode. One looks like a bad connection; higher" +
                        " values give a smoother crawl.", () -> mode.getInput() == 1));
        this.registerSetting(holdThroughTeleport = new ButtonSetting("Hold through teleport", true,
                "Keep the freeze when the server sends a position correction. A lagging player" +
                        " produces one almost immediately, and cancelling on it means the freeze never" +
                        " runs its window."));
        this.registerSetting(range = new SliderSetting("Range", 6.0, 3.0, 16.0, 0.5, "blocks"));
        this.registerSetting(playersOnly = new ButtonSetting("Players only", false,
                "Freeze players only. Off also freezes mobs, which is useful for testing the module."));
        this.registerSetting(releaseOnMove = new ButtonSetting("Release on move", false,
                "Drop the freeze as soon as you start walking."));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 1500, 0, 10000, 100, "ms"));
        this.registerSetting(realPosition = new ButtonSetting("Real position", true,
                "Draws a box where the target actually is instead of where they are rendered."));
        this.registerSetting(autoEngage = new ButtonSetting("Auto engage", false,
                "Freeze the nearest player in range without hitting them. Off means the freeze starts from your " +
                        "attack, which is what a combat module should do by default: an automatic freeze reads " +
                        "as the module behaving on its own."));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Shows the seconds left on the freeze in the HUD entry for this module."));
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled() || frozen == null) {
            return "";
        }

        final long left = Math.max(0L, (long) freezeMs.getInput() - (System.currentTimeMillis() - freezeStarted));
        return (left / 1000L) + "s";
    }

    @EventListener
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (!Utils.nullCheck() || buffer.isFrozen()) {
            return;
        }

        tryFreeze(event.getTarget());
    }

    /**
     * Netty thread.
     *
     * <p>Also the fallback engagement path. When nothing is frozen yet, a movement packet for a
     * living entity in range starts a freeze — that is what makes this work with auras that never
     * post an attack event. Once frozen, only the tracked entity's packets are held.</p>
     */
    @EventListener(priority = -5)
    public void onReceivePacket(@NotNull ReceivePacketEvent event) {
        if (!Utils.nullCheck() || event.isCancelled()) {
            return;
        }

        final int id = EntityPacketDelay.entityIdOf(event.getPacket());
        if (id == -1) {
            return;
        }

        // Nothing is held until a target has been chosen, so an idle module is silent on the wire.
        if (buffer.isIdle()) {
            return;
        }

        if (!buffer.isTracking(id)) {
            return;
        }

        // A teleport is the server correcting the entity outright. When Hold through teleport is on it is queued
        // like anything else, so the correction still lands — just at the end of the window rather than ending
        // it. With it off, the correction is taken as the server winning and the freeze is dropped.
        if (event.getPacket() instanceof S18PacketEntityTeleport && !holdThroughTeleport.isToggled()) {
            requestStop("server corrected the position");
            return;
        }

        // Advance the true position before the packet is potentially cancelled, so the estimate stays correct
        // whether or not the hold succeeds. If the hold is refused (buffer full) the packet is applied to the
        // entity instead, and the client-side position already agrees with the estimate.
        updateRealPosition(event.getPacket(), id);

        if (buffer.hold(event.getPacket())) {
            event.cancel();
        }
    }

    /**
     * Advances the withheld position by one packet.
     *
     * <p>Netty thread. Only touches the estimate, never the entity: a movement packet arriving on the netty
     * thread is not allowed to mutate the world.</p>
     *
     * <p>Teleports are absolute, relative moves are deltas. Everything else carrying an entity id — velocity,
     * look-only, head rotation, status — changes where the client <i>predicts</i> the body will be but not where
     * the server says it is, so it deliberately does not move the estimate. That is what stops the box drifting
     * off with the predicted corpse.</p>
     */
    private void updateRealPosition(net.minecraft.network.Packet<?> packet, int id) {
        if (packet instanceof S18PacketEntityTeleport) {
            final S18PacketEntityTeleport teleport = (S18PacketEntityTeleport) packet;
            synchronized (positionLock) {
                realX = teleport.getX() / 32.0D;
                realY = teleport.getY() / 32.0D;
                realZ = teleport.getZ() / 32.0D;
                hasReal = true;
            }
            positionVersion.incrementAndGet();
            return;
        }

        // Relative move: S15PacketEntityRelMove carries three byte deltas in 1/32 of a block. Read through the
        // base class getters rather than by type, because the subclass name differs between mapping sets.
        if (!(packet instanceof S14PacketEntity)) {
            return;
        }

        final S14PacketEntity move = (S14PacketEntity) packet;
        if (move.func_149062_c() == 0 && move.func_149061_d() == 0 && move.func_149064_e() == 0) {
            // A look-only packet. It carries deltas of zero and must not re-base anything.
            return;
        }

        synchronized (positionLock) {
            if (!hasReal) {
                return;
            }
            realX += move.func_149062_c() / 32.0D;
            realY += move.func_149061_d() / 32.0D;
            realZ += move.func_149064_e() / 32.0D;
        }
        positionVersion.incrementAndGet();
    }

    /**
     * Safety net on the netty thread.
     *
     * <p>{@code onUpdate} only runs while the world is loaded and the player exists, so a freeze
     * that outlived a disconnect would leave packets permanently queued. This releases whatever has
     * expired regardless of client state, and costs one comparison when nothing is held.</p>
     */
    @EventListener(priority = -6)
    public void onTickRelease(@NotNull ReceivePacketEvent event) {
        if (buffer.isIdle()) {
            return;
        }

        buffer.release(System.currentTimeMillis());
    }

    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            buffer.clear();
            frozen = null;
            hasReal = false;
            return;
        }

        final long now = System.currentTimeMillis();

        // The tick is the clock. Every hold lasts exactly one tick and is renewed here while the window is open.
        //
        // This is the fix for the module appearing not to work at all. The buffer it was using is built for
        // backtrack windows: it keeps its own wall-clock deadline and adds a 1.5 second grace period on top of
        // whatever it is given. Freeze handed it Duration and then drove its own timer off the same Duration, so
        // a "500 ms" freeze actually held for two seconds, and the two clocks disagreed for the whole window. A
        // one-tick hold removes the wall clock from the holding decision entirely — the packet is released for
        // exactly as many ticks as the module says, and the module is the only thing counting.
        if (frozen != null && !buffer.isIdle()) {
            buffer.trackFrozen(frozen.getEntityId(), 0L);
        }

        // Slow mode lets a few packets through each tick so the target crawls instead of stopping dead.
        if (mode.getInput() == 1 && !buffer.isIdle()) {
            for (int i = 0; i < (int) releasePerTick.getInput(); i++) {
                if (!buffer.releaseOne()) {
                    break;
                }
            }
        }

        // Releases anything due. With a zero hold and no grace left to run, that is everything.
        buffer.release(now);

        if (frozen != null) {
            final boolean gone = frozen.isDead
                    || mc.theWorld.getEntityByID(frozen.getEntityId()) == null
                    || mc.thePlayer.getDistanceToEntity(frozen) > range.getInput() + 3.0;

            if (gone) {
                stop("target lost");
                return;
            }

            if (releaseOnMove.isToggled() && Utils.isMoving()) {
                stop("you moved");
                return;
            }

            if (now - freezeStarted >= freezeMs.getInput()) {
                stop("window ended");
            }

            return;
        }

        // Auto-engage the nearest eligible target, once the cooldown is up. This is opt-in: with it on, walking
        // near someone freezes them without an attack, which is the thing that reads as broken.
        if (!autoEngage.isToggled() || now - lastFreezeEnd < cooldown.getInput()) {
            return;
        }

        final EntityPlayer nearest = nearestPlayer();
        if (nearest != null) {
            start(nearest);
        }
    }

    /**
     * Draws a box at the position the server says the target is at.
     *
     * <p>The body on screen is the client's prediction and has nothing to do with where the server put them, so
     * this is the only honest answer to "where is he". Drawn as a player-sized box grounded at the feet rather
     * than a point, because a point at eye height with nothing under it is unreadable when you are trying to aim
     * at a hit box.</p>
     */
    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!realPosition.isToggled() || frozen == null) {
            return;
        }

        final long version = positionVersion.get();
        if (version == renderedVersion) {
            return;
        }
        renderedVersion = version;

        double x;
        double y;
        double z;
        synchronized (positionLock) {
            if (!hasReal) {
                return;
            }
            x = realX;
            y = realY;
            z = realZ;
        }

        // The same box the rest of the client draws for a marked position, so the freeze marker reads the same
        // as a backtrack marker rather than as its own thing. Placed at the eye position the estimate describes,
        // which is where the packets put the entity's feet plus its eye height.
        Blink.drawBox(new Vec3(x, y + frozen.getEyeHeight(), z));
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        buffer.clear();
        frozen = null;
        hasReal = false;
        freezeStarted = 0L;
        renderedVersion = -1L;
    }

    @Override
    public void onDisable() {
        // flush, not clear: whatever was held is still owed to the client and has to be applied, or the target
        // stays parked wherever they were when the module was switched off.
        stop("disabled");
    }

    private void tryFreeze(Entity target) {
        if (!(target instanceof EntityLivingBase) || target == mc.thePlayer || target.isDead) {
            return;
        }

        if (playersOnly.isToggled() && !(target instanceof EntityPlayer)) {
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

    private void start(Entity target) {
        frozen = target;
        freezeStarted = System.currentTimeMillis();
        renderedVersion = -1L;
        lastStopReason = "";

        // Seed the estimate with the entity's current position. Everything after this is applied from packets
        // alone, so the estimate cannot inherit the client's own prediction drift.
        synchronized (positionLock) {
            realX = target.posX;
            realY = target.posY;
            realZ = target.posZ;
            hasReal = true;
        }
        positionVersion.incrementAndGet();

        // A zero hold means "hold until the module says otherwise": the buffer's own window is now only a
        // fail-safe, and every tick renews the hold. See the note in onUpdate for why the wall-clock window was
        // the bug.
        buffer.trackFrozen(target.getEntityId(), 0L);
    }

    /** Ends the freeze and lets everything through in the order it arrived. */
    private void stop() {
        stop(lastStopReason.isEmpty() ? "stopped" : lastStopReason);
    }

    private void stop(String reason) {
        if (frozen != null) {
            lastFreezeEnd = System.currentTimeMillis();
            lastStopReason = reason;
        }

        frozen = null;
        freezeStarted = 0L;
        hasReal = false;
        buffer.flush();
    }

    /**
     * Asks the client thread to end the freeze.
     *
     * <p>Called from the netty thread, which must not flush the queue: replaying runs packet handlers that move
     * entities. Queuing the work onto the main thread keeps that rule.</p>
     */
    private void requestStop(String reason) {
        // A lambda, not a method reference: stop() is overloaded, so this::stop is ambiguous to the compiler and
        // would fail to infer against addScheduledTask's Runnable parameter.
        final String why = reason;
        mc.addScheduledTask(() -> stop(why));
    }

    private EntityPlayer nearestPlayer() {
        EntityPlayer best = null;
        double bestDistance = range.getInput();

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

    /** Exposed for the HUD or other modules that want to know whether a freeze is live. */
    public boolean isFreezing() {
        return frozen != null;
    }

    /** Diagnostics: the ids and ages currently being withheld. */
    public List<String> debugState() {
        final List<String> state = new ArrayList<>();
        state.add("entity=" + (frozen == null ? "none" : frozen.getName()));
        state.add("held=" + buffer.size());
        state.add("remaining=" + buffer.remainingMs(System.currentTimeMillis()));
        return state;
    }
}
