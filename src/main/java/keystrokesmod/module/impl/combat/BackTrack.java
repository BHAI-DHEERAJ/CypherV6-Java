package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.player.Blink;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.backtrack.EntityPacketDelay;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import org.jetbrains.annotations.NotNull;

import java.util.Random;
import java.util.function.Supplier;

/**
 * Delays an opponent's position updates so their hitbox lags behind where they really are.
 *
 * <p>Modelled on how Vape V4 describes its own Backtrack: <i>"temporarily delays position updates
 * for a player you attack while they are moving away, giving you the useful parts of higher latency
 * without applying constant lag."</i> The important half of that sentence is the condition. Holding
 * packets at all times is FakeLag, and it is both obvious and unusable — this only engages when the
 * target is moving out of reach, which is precisely the moment a lagging position is worth anything,
 * and lets go the rest of the time so the connection looks normal.</p>
 *
 * <h3>Why lags a position rather than extending reach</h3>
 *
 * <p>The server keeps its own copy of where everyone is, and every client sees that copy a little
 * late. Servers compensate for that delay, which is why high ping effectively gives a wider attack
 * window. Backtrack reproduces the effect deliberately: by holding the target's position packets,
 * the client keeps rendering and attacking the position the server still believes in, so hits land
 * on a body that has already moved on.</p>
 *
 * <h3>When it stops itself</h3>
 *
 * <p>Three guards, and all three exist because the failure mode is worse than not working:</p>
 * <ul>
 *     <li><b>Cooldown</b> — backtracking continuously for a whole fight is a pattern; short windows
 *     separated by normal play are not.</li>
 *     <li><b>Pause on hurt</b> — a target mid-hurt-animation is already in the hit window, so
 *     holding packets there buys nothing and only adds desync.</li>
 *     <li><b>Flush when closer</b> — if the real position is nearer than the lagged one, the lag is
 *     now costing a hit instead of gaining one, so the queue is released immediately.</li>
 * </ul>
 *
 * <p>The latency is randomised per cycle rather than fixed. A constant delay produces a constant
 * offset, which is measurable; a value that moves around looks like an ordinary connection.</p>
 */
public class BackTrack extends Module {
    private final ModeSetting preset;
    private final ButtonSetting advanced;
    /** Targets further than this are not worth backtracking: the lag would not be in reach anyway. */
    private final SliderSetting range;
    private final SliderSetting minLatency;
    private final SliderSetting maxLatency;
    private final SliderSetting cooldown;
    private final SliderSetting chance;
    private final SliderSetting trackingBuffer;
    private final SliderSetting lastAttack;

    private final ButtonSetting movingAwayOnly;
    private final ButtonSetting pauseOnHurt;
    private final SliderSetting hurtTime;
    private final ButtonSetting flushWhenCloser;
    private final SliderSetting maxOffset;

    private final ModeSetting targetMode;
    private final ButtonSetting renderServerPos;
    private final ButtonSetting showHeld;

    private final EntityPacketDelay buffer = new EntityPacketDelay();
    private final Random random = new Random();

    private Entity tracked;
    /** Real position of {@link #tracked}, refreshed once per tick and read by the render pass. */
    private double[] realPosition;
    private long lastAttackAt;
    /** Whether the current attack won its chance roll; re-rolled on every hit, not per tick. */
    private boolean chancePassed;
    private long cooldownUntil;
    /** Latency chosen for the current cycle; re-rolled each time backtrack re-engages. */
    private long currentLatency;
    /**
     * Whether a cycle is open.
     *
     * <p>Written on the client thread by the tick, but also cleared from the netty thread when a
     * teleport ends a cycle, so the client sees the end instead of holding against a buffer that has
     * already flushed.</p>
     */
    private volatile boolean engaged;
    /** Set from the netty thread when a teleport ends the cycle; consumed by the next tick. */
    private volatile boolean flushRequested;

    private static final int MODE_ATTACK = 0;
    private static final int MODE_RANGE = 1;

    public BackTrack() {
        super("BackTrack", category.combat,
                "Lags an opponent's position while they back away, so your hits still reach them.");

        // Registered first: the Chance setting below uses it in a visibility lambda, and a lambda
        // cannot capture a field that javac has not yet proved assigned.
        this.registerSetting(targetMode = new ModeSetting("Target", new String[]{"Attack", "Range"}, MODE_ATTACK,
                "Attack tracks whoever you hit. Range tracks the nearest opponent each tick."));
        this.registerSetting(preset = new ModeSetting("Preset", new String[]{"Legit", "Balanced", "Rage", "Custom"}, 1,
                "One-knob setup. Legit lags 80-120ms and stops the moment you are hit; Balanced is" +
                        " 120-180ms; Rage goes to 250ms with a wider offset. Custom leaves every value alone."));
        this.registerSetting(advanced = new ButtonSetting("Advanced", false,
                "Reveal the fine-grained settings. Leave it off and the preset is all you need."));
        this.registerSetting(range = new SliderSetting("Range", 6.0, 3.0, 16.0, 0.5,
                "Targets further than this are ignored; lagging someone out of reach gains nothing."));
        this.registerSetting(minLatency = new SliderSetting("Min latency", 120, 0, 500, 10,
                "Lower bound of the delay, in ms, rolled once per engagement."));
        this.registerSetting(maxLatency = new SliderSetting("Max latency", 180, 0, 500, 10,
                "Upper bound of the delay, in ms. A range rather than a fixed value keeps the offset" +
                        " from being a constant a check can measure."));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 750, 0, 5000, 50,
                "ms of normal play required after an engagement ends. Continuous backtracking is a" +
                        " pattern; short windows are not."));
        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 5,
                "Percent chance of engaging on a given attack.", () -> targetMode.getInput() == MODE_ATTACK));
        this.registerSetting(trackingBuffer = new SliderSetting("Tracking buffer", 500, 0, 2000, 50,
                "ms to keep tracking after the target leaves range, so a step out and back does not" +
                        " restart the whole cycle."));
        this.registerSetting(lastAttack = new SliderSetting("Last attack", 1000, 100, 5000, 50,
                "ms after your last attack that backtrack may stay active."));

        this.registerSetting(movingAwayOnly = new ButtonSetting("Only when moving away", true,
                "Engage only while the target is moving out of reach. This is what makes the module" +
                        " useful rather than just laggy: the rest of the time the connection is normal."));
        this.registerSetting(pauseOnHurt = new ButtonSetting("Pause on hurt", true,
                "Release while the target is already in their hurt animation, where the lag buys" +
                        " nothing and only adds desync."));
        this.registerSetting(hurtTime = new SliderSetting("Hurt time", 3, 0, 10, 1,
                "Remaining hurt ticks that trigger the pause.", pauseOnHurt::isToggled));
        this.registerSetting(flushWhenCloser = new ButtonSetting("Flush when closer", true,
                "Release immediately if the real position is nearer than the lagged one, so the lag" +
                        " never costs a hit it was meant to gain."));
        this.registerSetting(maxOffset = new SliderSetting("Max offset", 2.0, 0.5, 6.0, 0.25,
                "Blocks of drift allowed before the queue is released. Past this the target would" +
                        " rubber-band a distance a movement check would call impossible."));

        this.registerSetting(renderServerPos = new ButtonSetting("Render server pos", true,
                "Draws where the server believes the target is, so the gap is visible."));
        this.registerSetting(showHeld = new ButtonSetting("HUD size", true,
                "Shows the held packet count in the HUD entry."));

        gate(range, minLatency, maxLatency, cooldown, chance, trackingBuffer, lastAttack,
                movingAwayOnly, pauseOnHurt, hurtTime, flushWhenCloser, maxOffset, renderServerPos);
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

        Utils.correctValue(minLatency, maxLatency);
    }

    private void applyPreset(int selected) {
        if (selected == PRESET_LEGIT) {
            minLatency.setValue(80);
            maxLatency.setValue(120);
            cooldown.setValue(1200);
            chance.setValue(100);
            maxOffset.setValue(1.5);
            trackingBuffer.setValue(400);
            lastAttack.setValue(900);
            movingAwayOnly.setEnabled(true);
            pauseOnHurt.setEnabled(true);
            flushWhenCloser.setEnabled(true);
        } else if (selected == PRESET_BALANCED) {
            minLatency.setValue(120);
            maxLatency.setValue(180);
            cooldown.setValue(750);
            chance.setValue(100);
            maxOffset.setValue(2.0);
            trackingBuffer.setValue(500);
            lastAttack.setValue(1000);
            movingAwayOnly.setEnabled(true);
            pauseOnHurt.setEnabled(true);
            flushWhenCloser.setEnabled(true);
        } else if (selected == PRESET_RAGE) {
            minLatency.setValue(200);
            maxLatency.setValue(260);
            cooldown.setValue(250);
            chance.setValue(100);
            maxOffset.setValue(3.5);
            trackingBuffer.setValue(800);
            lastAttack.setValue(1500);
            movingAwayOnly.setEnabled(false);
            pauseOnHurt.setEnabled(false);
            flushWhenCloser.setEnabled(true);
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
        if (!showHeld.isToggled()) {
            return "";
        }

        // Human status rather than a bare count: the reason a user could not tell whether the
        // module was working was that "0" is both "idle" and "just flushed".
        if (!buffer.isIdle()) {
            return "HOLD " + buffer.size();
        }

        final long now = System.currentTimeMillis();
        if (now < cooldownUntil) {
            return String.format("cd %.1fs", (cooldownUntil - now) / 1000.0);
        }
        return "ready";
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        releaseNow();
        reset();
    }

    private void reset() {
        buffer.clear();
        tracked = null;
        realPosition = null;
        flushRequested = false;
        engaged = false;
        chancePassed = false;
        lastAttackAt = 0L;
        cooldownUntil = 0L;
        currentLatency = (long) minLatency.getInput();
    }

    // ------------------------------------------------------------------ decisions

    @EventListener
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        final Entity target = event.getTarget();
        if (!(target instanceof EntityPlayer) || target == mc.thePlayer || target.isDead) {
            return;
        }

        lastAttackAt = System.currentTimeMillis();

        // Rolled here rather than in shouldEngage: that method runs every tick, so a roll there
        // would either re-roll continuously (making a low chance never engage, then engage forever
        // once it passed) or would need its own state anyway. One roll per attack is what the
        // setting describes.
        chancePassed = random.nextDouble() * 100.0 < chance.getInput();

        // A hit on a different player retargets rather than stacking two held entities.
        if (tracked != null && tracked != target) {
            releaseNow();
        }

        tracked = target;
    }

    /** Client thread, once per tick: the only place engagement actually starts and stops. */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            releaseNow();
            return;
        }

        // A teleport was seen on the netty thread. Ending the cycle here flushes the queue in
        // arrival order — the correction included — and starts the cooldown, so the module does not
        // immediately re-hold a position the server has just corrected.
        if (flushRequested) {
            flushRequested = false;
            disengage(System.currentTimeMillis());
            return;
        }

        buffer.release(System.currentTimeMillis());

        final long now = System.currentTimeMillis();

        // Range mode re-acquires as soon as the current target is gone rather than waiting for the
        // world change that used to be the only thing clearing it. Done before the estimate so the
        // cached position belongs to whoever is tracked now.
        if (targetMode.getInput() == MODE_RANGE && (tracked == null || tracked.isDead || !tracked.isEntityAlive())) {
            tracked = nearestTarget();
        }

        // Refreshed once a tick: onRender3D runs on the same thread but far more often than a tick,
        // so recomputing the estimate there would walk the queue every frame for no new information.
        realPosition = buffer.estimatePosition(tracked);

        // Offset guard, on the tick because it releases the queue: doing that from the render pass
        // meant mutating the queue while the netty thread could still be adding to it. Only checked
        // inside a cycle — with nothing held the gap is zero by definition, and tripping here would
        // start a cooldown the module never earned.
        if (engaged && offsetExceeded()) {
            disengage(now);
            return;
        }

        if (!shouldEngage(now)) {
            if (engaged) {
                disengage(now);
            }
            return;
        }

        if (!engaged) {
            engaged = true;
            currentLatency = rollLatency();
        }

        buffer.trackRolling(tracked.getEntityId(), currentLatency);
    }

    /**
     * Whether the module should be holding right now.
     *
     * <p>Every condition here is a reason not to hold, and they are ordered cheapest first: the
     * per-tick checks run before anything that touches the target's state.</p>
     */
    private boolean shouldEngage(long now) {
        if (tracked == null || tracked.isDead || !tracked.isEntityAlive()) {
            return false;
        }
        if (now < cooldownUntil) {
            return false;
        }

        final double distance = mc.thePlayer.getDistanceToEntity(tracked);
        if (distance > range.getInput()) {
            // Out of range: still allowed for the buffer window, so briefly stepping out and back
            // does not restart the cycle.
            return now - lastAttackAt < trackingBuffer.getInput() && distance <= range.getInput() + 3.0;
        }

        // Attack mode requires a recent hit that won its roll; Range mode has no attack to roll for,
        // so the setting does not apply to it (it is hidden in the GUI for that reason).
        if (targetMode.getInput() == MODE_ATTACK) {
            if (!chancePassed) {
                return false;
            }
            if (now - lastAttackAt > lastAttack.getInput()) {
                return false;
            }
        }

        if (pauseOnHurt.isToggled() && tracked.hurtResistantTime > hurtTime.getInput()) {
            return false;
        }

        // The core condition: only while they are moving away from us.
        if (movingAwayOnly.isToggled() && !isMovingAway()) {
            return false;
        }

        if (flushWhenCloser.isToggled() && realPositionIsCloser()) {
            return false;
        }

        return true;
    }

    private void disengage(long now) {
        engaged = false;
        buffer.flush();
        cooldownUntil = now + (long) cooldown.getInput();
    }

    /**
     * True when the target's horizontal velocity points away from the player.
     *
     * <p>Dot product of their motion against the direction from us to them: positive means moving
     * away, negative means closing. Their position deltas are used rather than the difference between
     * our positions, because a target standing still while we walk backwards is not "moving away".</p>
     */
    private boolean isMovingAway() {
        final double motionX = tracked.posX - tracked.lastTickPosX;
        final double motionZ = tracked.posZ - tracked.lastTickPosZ;

        if (motionX * motionX + motionZ * motionZ < 1.0E-6) {
            return false;
        }

        final double towardsX = tracked.posX - mc.thePlayer.posX;
        final double towardsZ = tracked.posZ - mc.thePlayer.posZ;

        return motionX * towardsX + motionZ * towardsZ > 0.0;
    }

    /** True when holding is actively losing distance we could otherwise use. */
    private boolean realPositionIsCloser() {
        final double[] real = realPosition;
        if (real == null) {
            return false;
        }

        final double lagged = mc.thePlayer.getDistanceToEntity(tracked);
        final double dx = real[0] - mc.thePlayer.posX;
        final double dy = real[1] - mc.thePlayer.posY;
        final double dz = real[2] - mc.thePlayer.posZ;
        final double actual = Math.sqrt(dx * dx + dy * dy + dz * dz);

        return actual < lagged;
    }

    private long rollLatency() {
        final int min = (int) minLatency.getInput();
        final int max = Math.max(min, (int) maxLatency.getInput());
        return min + (max > min ? random.nextInt(max - min + 1) : 0);
    }

    // ------------------------------------------------------------------ packet handling

    /**
     * Netty thread. Only the concurrent queue and the volatile flags are touched here.
     *
     * <p>A teleport means the server moved the entity outright, so any held rollback is already
     * wrong. It is queued like the rest and the cycle is ended on the client thread, so the replay
     * stays in arrival order and happens on the thread that owns the world.</p>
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
            // The correction is queued like any other position packet, and the cycle is ended on the
            // client thread instead of here. Flushing from this thread would replay packets — which
            // runs their handlers, moves entities and is client-thread-only work — inside netty, and
            // letting the teleport through while older packets are still queued would apply those
            // older deltas on top of the corrected position. Ending the cycle from onUpdate keeps
            // both properties: arrival order, and every replay on the thread that owns the world.
            flushRequested = true;
        }

        if (EntityPacketDelay.carriesPosition(event.getPacket())) {
            if (buffer.hold(event.getPacket())) {
                event.cancel();
            }
        }
    }

    /**
     * Whether the gap between the rendered and the real position has grown past {@code Max offset}.
     *
     * <p>A target that snaps two blocks is ordinary lag; one that snaps six is a movement check
     * waiting to fire. Tripping this ends the cycle properly, cooldown included, instead of releasing
     * the queue and letting the next tick re-hold it — which is how the guard used to oscillate.
     */
    private boolean offsetExceeded() {
        if (realPosition == null || tracked == null) {
            return false;
        }

        final double dx = realPosition[0] - tracked.posX;
        final double dy = realPosition[1] - tracked.posY;
        final double dz = realPosition[2] - tracked.posZ;

        return dx * dx + dy * dy + dz * dz > maxOffset.getInput() * maxOffset.getInput();
    }

    /** Draws where the server believes the target is, so the gap the module creates is visible. */
    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck() || tracked == null) {
            // Drop the cached estimate so a box cannot outlive the target it belonged to.
            realPosition = null;
            return;
        }

        if (renderServerPos.isToggled() && realPosition != null) {
            Blink.drawBox(new net.minecraft.util.Vec3(realPosition[0], realPosition[1], realPosition[2]));
        }
    }

    @EventListener
    public void onWorldChange(WorldChangeEvent event) {
        reset();
    }

    private void releaseNow() {
        buffer.flush();
        engaged = false;
    }

    /** Closest opponent inside range, or null. Teammates and bots are skipped. */
    private EntityPlayer nearestTarget() {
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

    /** Exposed so other modules can check whether a target is already being held. */
    public boolean isHolding() {
        return !buffer.isIdle();
    }

    /** @return the real position of the tracked target, or null when nothing is tracked. */
    public double[] realPosition() {
        return realPosition;
    }
}
