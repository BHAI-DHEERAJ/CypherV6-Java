package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.MoveInputEvent;
import keystrokesmod.event.player.PostVelocityEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.PreVelocityEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Jump-reset and counter-input, built around the order vanilla actually runs.
 *
 * <h3>Three mechanics this depends on, all verified</h3>
 *
 * <ol>
 *     <li>A jump only overwrites the knockback if the player is <b>sprinting</b>. {@code jump()} pushes
 *     {@code (-sin yaw, cos yaw) * 0.2} along the view when sprinting and does nothing horizontally
 *     otherwise, so a sprint jump thrown on top of a knockback mostly replaces it.</li>
 *     <li>{@code jumpTicks == 0} is required and is only true on the tick where the jump key was not
 *     held. A jump key held across a hit therefore does nothing at all.</li>
 *     <li>The jump has to be pressed <i>before</i> the update that still has the knockback motion —
 *     {@code motionX *= f4} runs at the end of that same update, so anything pressed after it is pressing
 *     against 37% less motion than it thinks.</li>
 * </ol>
 *
 * <p>That third point is the timing bug in the obvious design, and it is why this module posts nothing
 * from a scheduler: {@link #onPlayerInput} runs where {@code MovementInputFromOptions.updatePlayerMoveState}
 * writes {@code movementInput.jump}, which is consumed by {@code updateEntityActionState} at the start of
 * the same tick's living update. Injecting the key there sees the knockback at full strength.</p>
 *
 * <h3>Two reactions, because one is not always available</h3>
 *
 * <p>A jump reset needs the ground. Mid-air there is no {@code jump()}, so a hit taken while airborne is
 * answered with the counter press instead — the closest of the eight key directions to the opposite of
 * the impulse, held for a configurable number of ticks. Both reactions normalise the impulse to a unit
 * length first, because the packet's units and the player's move speed are unrelated and the only thing
 * that matters is the bearing.</p>
 *
 * <p>Nothing here cancels, edits or fabricates a velocity packet or writes motion directly. Only key
 * state is touched, which is the line that separates this from the modules it sits next to.</p>
 */
public class VelocityLB extends Module {
    private static final double MIN_HORIZONTAL_PACKET = 160.0D;
    private static final int PENDING_HIT_TIMEOUT_TICKS = 3;
    private static final int JUMP_RESET = 0;
    private static final int SNEAK_TAP = 1;
    private static final int JUMP_AND_COUNTER = 2;
    private static final int COUNTER = 3;

    private final ModeSetting action;
    private final SliderSetting range;
    private final SliderSetting hitCooldown;
    private final SliderSetting sneakHoldTicks;
    private final SliderSetting counterTicks;
    private final ButtonSetting requireSprint;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting onlyWhileMoving;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting ignoreFallDamage;
    private final ButtonSetting wallCheck;
    private final ButtonSetting requireHurt;
    private final ButtonSetting autoSprint;
    private final ButtonSetting airCounter;
    private final ButtonSetting backOff;

    private final KeyPulse jumpPulse = new KeyPulse();
    private final KeyPulse sneakPulse = new KeyPulse();
    private final KeyPulse sprintPulse = new KeyPulse();
    private final KeyCombo counterPulse = new KeyCombo();
    private final CounterKeys counterKeys;

    /** Written from the network thread, drained from the client thread. */
    private final ConcurrentLinkedQueue<Impulse> pending = new ConcurrentLinkedQueue<>();

    private int tick;
    private int packetMotionX;
    private int packetMotionY;
    private int packetMotionZ;
    private boolean awaitingPacketResult;
    private long lastReactionNanos;

    /** Set for the one tick whose move input must carry a jump the keys are not providing. */
    private boolean injectJump;

    public VelocityLB() {
        super("VelocityLB", category.combat,
                "Jump-reset from normal key input after a real hit, with a counter press when a jump is not possible.");

        this.counterKeys = new CounterKeys(mc.gameSettings);

        this.registerSetting(action = new ModeSetting("Action",
                new String[]{"Jump reset", "Sneak tap", "Jump + counter", "Counter"}, JUMP_RESET));
        this.registerSetting(range = new SliderSetting("Enemy range", 4.0, 1.0, 8.0, 0.5, "blocks"));
        this.registerSetting(hitCooldown = new SliderSetting("Hit cooldown", 150, 0, 500, 25, "ms"));
        this.registerSetting(sneakHoldTicks = new SliderSetting("Sneak hold", 2, 1, 4, 1, "ticks"));
        this.registerSetting(counterTicks = new SliderSetting("Counter hold", 2, 1, 6, 1, "ticks"));
        this.registerSetting(requireSprint = new ButtonSetting("Require sprint", false,
                "Only jump-reset while vanilla sprinting is active."));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", false));
        this.registerSetting(onlyWhileMoving = new ButtonSetting("Only while moving", true));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(ignoreFallDamage = new ButtonSetting("Ignore vertical fall impulse", true,
                "Ignores velocity packets with no horizontal motion and a downward Y impulse."));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Only reacts when a nearby opponent is visible."));
        this.registerSetting(requireHurt = new ButtonSetting("Require hurt timer", true,
                "Only reset after the hurt animation starts; for servers without it, turn off."));
        this.registerSetting(autoSprint = new ButtonSetting("Auto sprint", true,
                "Brings the sprint state back before the jump, which a jump reset needs to land."));
        this.registerSetting(airCounter = new ButtonSetting("Counter in air", true,
                "Answers a hit taken mid-air with the counter press, where a jump reset cannot work."));
        this.registerSetting(backOff = new ButtonSetting("Back off", true,
                "Counters by moving away from the hit. Off counters by moving into it, which trades the" +
                        " knockback for position."));
    }

    @Override
    public void onEnable() {
        clearState();
    }

    @Override
    public void onDisable() {
        releaseAll();
        clearState();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        releaseAll();
        clearState();
    }

    @Override
    public String getInfo() {
        return action.getSelected();
    }

    @EventListener
    public void onPreVelocity(@NotNull PreVelocityEvent event) {
        packetMotionX = event.getMotionX();
        packetMotionY = event.getMotionY();
        packetMotionZ = event.getMotionZ();
        awaitingPacketResult = true;
    }

    /**
     * Queues the hit.
     *
     * <p>A queue rather than a flag, because the reaction is consumed by the input hook and several
     * packets can arrive between two ticks. The old code kept one pending flag and overwrote it, so two
     * hits in one tick became one reaction — and the second one, the one that actually needed countering,
     * was the one lost.</p>
     */
    @EventListener
    public void onPostVelocity(@NotNull PostVelocityEvent event) {
        if (!awaitingPacketResult) {
            return;
        }

        awaitingPacketResult = false;

        if (otherVelocityModuleEnabled()) {
            return;
        }
        if (ignoreFallDamage.isToggled() && packetMotionX == 0 && packetMotionZ == 0 && packetMotionY < 0) {
            return;
        }
        if (Math.hypot((double) packetMotionX, (double) packetMotionZ) < MIN_HORIZONTAL_PACKET) {
            return;
        }

        // Queued and nothing more. This method runs on the network thread, where touching key bindings
        // or reading the player is not safe; the queue is the handoff, and PreUpdateEvent drains it on
        // the client thread within the same tick whenever the packet beat the player's update.
        pending.add(new Impulse(packetMotionX, packetMotionZ, tick));

        // Bounded, so a burst of packets on a laggy server cannot grow this without limit.
        while (pending.size() > 6) {
            pending.poll();
        }
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;
        jumpPulse.update(tick);
        sneakPulse.update(tick);
        sprintPulse.update(tick);
        counterPulse.update(tick);

        // Expire anything that arrived while nothing could be done about it, so a reaction is never
        // spent on a bearing that is half a second old.
        while (!pending.isEmpty() && tick - pending.peek().tick > PENDING_HIT_TIMEOUT_TICKS) {
            pending.poll();
        }

        if (pending.isEmpty()) {
            return;
        }

        // The hurt timer is set on the first hurt tick after the status packet, so it is the earliest
        // point at which the hit is confirmed rather than assumed.
        if (requireHurt.isToggled() && Utils.nullCheck() && mc.thePlayer.hurtTime <= 0) {
            return;
        }

        react();
    }

    /**
     * Chooses and performs the reaction for the newest queued impulse.
     *
     * <p>Called from two places and guarded so it runs once per impulse: the impulse is popped either
     * way, so a reaction that is skipped for a cooldown or a failed condition does not stay queued and
     * fire later against a stale bearing.</p>
     */
    private void react() {
        Impulse impulse = pollNewest();
        if (impulse == null) {
            return;
        }

        if (!canReact()) {
            return;
        }

        long now = System.nanoTime();
        if (now - lastReactionNanos < (long) hitCooldown.getInput() * 1_000_000L) {
            return;
        }

        int mode = (int) action.getInput();
        boolean wantJump = mode == JUMP_RESET || mode == JUMP_AND_COUNTER;
        boolean wantCounter = mode == JUMP_AND_COUNTER || mode == COUNTER;
        boolean wantSneak = mode == SNEAK_TAP;

        if (requireSprint.isToggled() && !mc.thePlayer.isSprinting()) {
            return;
        }

        boolean acted = false;

        // A jump reset is only physically possible from the ground; a press while falling would be spent
        // producing no reaction at all, or worse, a jump the player did not ask for on landing.
        boolean canJump = mc.thePlayer.onGround && !mc.thePlayer.isInWater() && !mc.thePlayer.isInLava();

        if (wantJump && canJump) {
            if (autoSprint.isToggled() && !mc.thePlayer.isSprinting()) {
                // Only when the sprint key itself is not providing the flag. Setting it while the player
                // holds it would be a pulse that records the key as pressed and restores nothing.
                if (!mc.gameSettings.keyBindSprint.isKeyDown()) {
                    acted |= sprintPulse.press(mc.gameSettings.keyBindSprint, tick, 2);
                }
            }

            // The jump itself goes in through the move-input hook, not through the key: the key binding
            // can only be set at the head of a tick, which is after the movement it needs to affect.
            injectJump = true;
            acted = true;
        } else if (wantCounter && (canJump || airCounter.isToggled())) {
            acted |= counterPress(impulse);
        } else if (wantJump && airCounter.isToggled()) {
            // Jump mode, but no ground to jump from: the counter press is the only thing left.
            acted |= counterPress(impulse);
        }

        if (wantSneak) {
            acted |= sneakPulse.press(mc.gameSettings.keyBindSneak, tick, (int) sneakHoldTicks.getInput());
        }

        if (acted) {
            lastReactionNanos = now;
        }
    }

    /**
     * The counter press for one impulse.
     *
     * <p>The yaw handed to the solver is the movement yaw, not the raw one. They differ only while a
     * rotation module has silently turned the player, and in that case the movement input is remapped so
     * a key press lands relative to the movement yaw — which is the frame the solver has to reason in to
     * predict where the press will actually send the player.</p>
     */
    private boolean counterPress(Impulse impulse) {
        float yaw = RotationHandler.getMovementYaw(mc.thePlayer);

        // "Back off" is the normal reading: move opposite the impulse. With it off the solver is handed
        // the impulse un-negated, which picks the keys that accelerate into the hit instead.
        double x = backOff.isToggled() ? impulse.x : -impulse.x;
        double z = backOff.isToggled() ? impulse.z : -impulse.z;

        KeyBinding[] keys = counterKeys.solve(x, z, yaw);

        return keys.length > 0 && counterPulse.press(tick, (int) counterTicks.getInput(), keys);
    }

    private Impulse pollNewest() {
        Impulse newest = pending.poll();
        Impulse next;
        while ((next = pending.poll()) != null) {
            newest = next;
        }
        return newest;
    }

    /**
     * Where the jump is injected.
     *
     * <p>{@link MoveInputEvent} is posted from the head of {@code updatePlayerMoveState}, and its values
     * are written straight onto {@code MovementInput}. Writing {@code jump} here means
     * {@code updateEntityActionState} copies it to {@code isJumping} in the same tick, and the living
     * update's jump block then runs before the knockback is frictioned away.</p>
     */
    @EventListener
    public void onPlayerInput(@NotNull MoveInputEvent event) {
        if (!injectJump) {
            return;
        }

        if (!Utils.nullCheck()) {
            injectJump = false;
            return;
        }

        injectJump = false;
        event.setJump(true);
    }

    private boolean canReact() {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.isDead
                || mc.thePlayer.deathTime != 0 || !mc.thePlayer.isEntityAlive()) {
            return false;
        }
        if (onlyOnGround.isToggled() && !mc.thePlayer.onGround) {
            return false;
        }
        if (onlyWhileMoving.isToggled() && !isMovementKeyDown()) {
            return false;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return false;
        }
        return enemyNearby();
    }

    private boolean isMovementKeyDown() {
        return mc.gameSettings.keyBindForward.isKeyDown()
                || mc.gameSettings.keyBindBack.isKeyDown()
                || mc.gameSettings.keyBindLeft.isKeyDown()
                || mc.gameSettings.keyBindRight.isKeyDown();
    }

    private boolean enemyNearby() {
        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (player == mc.thePlayer || player.isDead || player.deathTime != 0
                    || !player.isEntityAlive() || AntiBot.isBot(player)) {
                continue;
            }
            if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
                continue;
            }
            if (mc.thePlayer.getDistanceToEntity(player) > range.getInput()) {
                continue;
            }
            if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(player)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private boolean otherVelocityModuleEnabled() {
        for (Module module : ModuleManager.allModules()) {
            if (module != this && module.isEnabled() && "VelocityNew".equals(module.getName())) {
                return true;
            }
        }
        return false;
    }

    private void releaseAll() {
        jumpPulse.release();
        sneakPulse.release();
        sprintPulse.release();
        counterPulse.release();
        injectJump = false;
    }

    private void clearState() {
        tick = 0;
        packetMotionX = 0;
        packetMotionY = 0;
        packetMotionZ = 0;
        awaitingPacketResult = false;
        pending.clear();
        lastReactionNanos = 0L;
        injectJump = false;
    }

    /** One velocity packet's horizontal bearing, with the tick it arrived on. */
    private static final class Impulse {
        final double x;
        final double z;
        final int tick;

        Impulse(double x, double z, int tick) {
            this.x = x;
            this.z = z;
            this.tick = tick;
        }
    }
}
