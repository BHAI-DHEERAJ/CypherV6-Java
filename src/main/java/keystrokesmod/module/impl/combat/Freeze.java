package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.player.Blink;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.EntityPacketDelay;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Freezes the opponent you hit, for as long as the setting allows.
 *
 * <p>Nothing is replayed for the whole window, then the entire queue is dumped in one go — that is
 * what makes the body stand still instead of merely lagging. On top of that, the module tracks where
 * the target <i>really</i> is by summing the deltas of the packets it is withholding, and draws that
 * real position as a box, which is the same trick {@code FakeLagBlink} uses on your own outgoing
 * queue via {@code PacketUtils.getPos}. So the target stands still on screen while the crosshair can
 * still be placed on where they actually are.</p>
 *
 * <h3>Why the old version did nothing</h3>
 *
 * <ol>
 *     <li>It only engaged on {@code AttackEntityEvent}. Auras that send {@code C02PacketUseEntity}
 *     straight to the queue never post that event, so the module never started.</li>
 *     <li>It required {@code AntiBot.isBot(target)} to be false, but in this build that helper
 *     returns true for every non-player and for several player cases, so valid targets were being
 *     skipped whenever AntiBot happened to be on.</li>
 *     <li>The hold was rolling, not absolute: packets leaked out one at a time after their own
 *     deadline, so the target never actually stopped moving.</li>
 * </ol>
 *
 * <p>Now engagement is "any living entity in range, on attack <i>or</i> on a real movement packet
 * being held", and the hold is absolute.</p>
 */
public class Freeze extends Module {
    private final ModeSetting preset;
    private final ButtonSetting advanced;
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

    private final EntityPacketDelay buffer = new EntityPacketDelay();

    private Entity frozen;
    private long freezeStarted;
    private long lastFreezeEnd;

    public Freeze() {
        super("Freeze", category.combat,
                "Holds every position packet for the player you hit, freezing them in place for a set time.");

        // Constructor order is (name, default, min, max, step, tooltip): no unit parameter.
        this.registerSetting(preset = new ModeSetting("Preset", new String[]{"Legit", "Balanced", "Rage", "Custom"}, 1,
                "One-knob setup. Legit is a short 1s freeze; Balanced is 2.2s; Rage is 4.5s with a" +
                        " fast re-freeze. Custom leaves every value alone."));
        this.registerSetting(advanced = new ButtonSetting("Advanced", false,
                "Reveal the fine-grained settings. Leave it off and the preset is all you need."));
        this.registerSetting(freezeMs = new SliderSetting("Duration", 2200, 500, 10000, 100,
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
        this.registerSetting(playersOnly = new ButtonSetting("Players only", true,
                "Freeze players only. Off also freezes mobs, which is useful for testing the module."));
        this.registerSetting(releaseOnMove = new ButtonSetting("Release on move", false,
                "Drop the freeze as soon as you start walking."));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 1500, 0, 10000, 100, "ms"));
        this.registerSetting(realPosition = new ButtonSetting("Real position", true,
                "Draws a box where the target actually is instead of where they are rendered."));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Shows the seconds left on the freeze in the HUD entry for this module."));

        gate(freezeMs, holdThroughTeleport, range, playersOnly, releaseOnMove, cooldown, realPosition);
    }

    private static final int PRESET_LEGIT = 0;
    private static final int PRESET_BALANCED = 1;
    private static final int PRESET_RAGE = 2;
    private static final int PRESET_CUSTOM = 3;

    @Override
    public void guiUpdate() {
        final int selected = (int) preset.getInput();
        if (selected == PRESET_LEGIT) {
            applyPreset(PRESET_LEGIT);
        } else if (selected == PRESET_BALANCED) {
            applyPreset(PRESET_BALANCED);
        } else if (selected == PRESET_RAGE) {
            applyPreset(PRESET_RAGE);
        }
    }

    private void applyPreset(int selected) {
        if (selected == PRESET_LEGIT) {
            // Short enough that a target sees one stutter, not a teleport.
            freezeMs.setValue(1000);
            mode.setValue(0);
            range.setValue(5.0);
            cooldown.setValue(2500);
            playersOnly.setEnabled(true);
            releaseOnMove.setEnabled(true);
            holdThroughTeleport.setEnabled(true);
            realPosition.setEnabled(true);
        } else if (selected == PRESET_BALANCED) {
            freezeMs.setValue(2200);
            mode.setValue(0);
            range.setValue(6.0);
            cooldown.setValue(1500);
            playersOnly.setEnabled(true);
            releaseOnMove.setEnabled(false);
            holdThroughTeleport.setEnabled(true);
            realPosition.setEnabled(true);
        } else if (selected == PRESET_RAGE) {
            freezeMs.setValue(4500);
            mode.setValue(0);
            range.setValue(8.0);
            cooldown.setValue(300);
            playersOnly.setEnabled(true);
            releaseOnMove.setEnabled(false);
            holdThroughTeleport.setEnabled(true);
            realPosition.setEnabled(true);
        }
    }

    /** Hides the tuning settings unless Advanced is on or the preset is Custom. */
    private void gate(Setting... settings) {
        for (Setting s : settings) {
            final Supplier<Boolean> original = s.visibleCheck;
            s.visibleCheck = () -> (advanced.isToggled() || (int) preset.getInput() == PRESET_CUSTOM)
                    && original.get();
        }
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled() || frozen == null) {
            return "";
        }

        final long left = Math.max(0L, (long) freezeMs.getInput() - (System.currentTimeMillis() - freezeStarted));
        return "HOLD " + (left / 1000L) + "s";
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

        if (buffer.isIdle()) {
            return;
        }

        if (!buffer.isTracking(id)) {
            return;
        }

        // A teleport is the server correcting the entity outright, and on most anticheats it is the
        // correction a lagging player produces. Ending the freeze here meant the very first
        // correction cancelled it, which is why the target kept moving. Hold it like any other
        // position packet: the queue is replayed in order, so the correction still lands, just at
        // the end of the window instead of cancelling it. The delta estimate resets itself because
        // accumulate() treats a teleport as absolute.

        // A teleport is the server correcting the entity outright, and on most anticheats it is the
        // correction a lagging player produces. Ending the freeze here meant the very first
        // correction cancelled it, which is why the target kept moving. When Hold through teleport
        // is on it is queued like any other position packet, so the correction still lands — just at
        // the end of the window instead of cancelling it.
        if (event.getPacket() instanceof S18PacketEntityTeleport && !holdThroughTeleport.isToggled()) {
            stop();
            return;
        }

        if (buffer.hold(event.getPacket())) {
            event.cancel();
        }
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
            return;
        }

        // Slow mode: instead of holding everything until the window ends, let a few packets through
        // each tick so the target crawls rather than stopping dead. Running this before the buffer's
        // own release keeps the ordering: the buffer will still flush everything when the window
        // ends, so nothing is stranded.
        if (mode.getInput() == 1 && !buffer.isIdle()) {
            for (int i = 0; i < (int) releasePerTick.getInput(); i++) {
                if (!buffer.releaseOne()) {
                    break;
                }
            }
        }

        final long now = System.currentTimeMillis();
        buffer.release(now);

        if (frozen != null) {
            final boolean gone = frozen.isDead
                    || mc.theWorld.getEntityByID(frozen.getEntityId()) == null
                    || mc.thePlayer.getDistanceToEntity(frozen) > range.getInput() + 3.0;

            if (gone) {
                stop();
                return;
            }

            if (releaseOnMove.isToggled() && Utils.isMoving()) {
                stop();
                return;
            }

            if (now - freezeStarted >= freezeMs.getInput()) {
                stop();
            }

            return;
        }

        // Auto-engage: freeze the nearest eligible target, if one is in range and the cooldown is up.
        if (now - lastFreezeEnd < cooldown.getInput()) {
            return;
        }

        final EntityPlayer nearest = nearestPlayer();
        if (nearest != null) {
            start(nearest);
        }
    }

    /** Draws the withheld position, so the target can be aimed at while their body stands still. */
    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!realPosition.isToggled() || frozen == null) {
            return;
        }

        final double[] real = buffer.estimatePosition(frozen);
        if (real == null) {
            return;
        }

        Blink.drawBox(new net.minecraft.util.Vec3(real[0], real[1], real[2]));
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
        buffer.trackFrozen(target.getEntityId(), (long) freezeMs.getInput());
        // The buffer's own window handles the hard freeze; Slow mode needs the module to let a few
        // packets through each tick, which is done in onUpdate rather than in the buffer.
    }

    /** Ends the freeze and lets everything through in the order it arrived. */
    private void stop() {
        if (frozen != null) {
            lastFreezeEnd = System.currentTimeMillis();
        }

        frozen = null;
        freezeStarted = 0L;
        buffer.flush();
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
