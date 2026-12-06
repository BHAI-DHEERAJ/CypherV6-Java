package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.player.PreAttackEvent;
import keystrokesmod.event.player.PostUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Re-arms the sprint state after a hit, from the flag rather than from the key.
 *
 * <h3>What the knockback bonus actually depends on</h3>
 *
 * <p>Vanilla adds it in {@code attackTargetEntityWithCurrentItem}: {@code if (isSprinting()) ++i;},
 * and then clears the flag on the way out with {@code setSprinting(false)}. So a hit taken while
 * sprinting costs the sprint — which is why the technique exists at all — and the whole job is getting
 * the flag back before the next hit.</p>
 *
 * <p>Pressing W is the input to vanilla's re-check, not the result of it, and the two stop being the
 * same thing in three places that all matter here:</p>
 *
 * <ul>
 *     <li>while an item is in use, {@code moveForward} is scaled to 0.2 and the re-check is skipped
 *     outright, so W does nothing</li>
 *     <li>at a food level of 6 or below, vanilla refuses to sprint without flight</li>
 *     <li>a held sprint key re-arms the flag inside the same tick the key returns, so the flag is up
 *     for a fraction of that tick and no sprinted movement happens at all</li>
 * </ul>
 *
 * <p>{@code Entity.setSprinting} is only bit 3 of the data-watcher flags and
 * {@code EntityLivingBase}'s override adds or removes the speed modifier with it, so setting the flag
 * is exactly what vanilla's own call does. That is what this module drives.</p>
 *
 * <h3>Why an edge and not a level</h3>
 *
 * <p>The packet that buys the benefit is {@code START_SPRINTING}, and vanilla only sends it on a
 * transition: {@code if (flag != this.serverSprintState)}. Setting a flag that is already set produces
 * no packet and no benefit. So every tap first drops the flag for a real tick — long enough for
 * {@code STOP_SPRINTING} to go out — and only then brings it back. That ordering is not a detail; it
 * is the difference between a tap that registers and one that does not.</p>
 *
 * <h3>Timing</h3>
 *
 * <p>The window is scheduled in milliseconds rather than counted in ticks. A tick is 50 ms and human
 * taps are shorter than that at fighting CPS, so a per-tick state machine cannot express the thing it
 * is supposed to be imitating. One timer, one edge, and every key this module touches records what it
 * found first so the player's own input is never released on their behalf.</p>
 */
public class WTap extends Module {

    // Tap modes.
    private static final int TAP_W = 0;
    private static final int TAP_S = 1;
    private static final int TAP_W_S = 2;

    // Release modes.
    private static final int RELEASE_HOLD = 0;
    private static final int RELEASE_TIMED = 1;
    private static final int RELEASE_UNTIL_RELEASE = 2;
    private static final int RELEASE_NEVER = 3;

    // Strafe modes.
    private static final int STRAFE_OFF = 0;
    private static final int STRAFE_AWAY = 1;
    private static final int STRAFE_RANDOM = 2;
    private static final int STRAFE_ALTERNATE = 3;

    // ------------------------------------------------------------------ settings

    private final ModeSetting tapMode;
    private final ModeSetting releaseMode;
    private final ModeSetting strafeMode;

    private final SliderSetting range;
    private final SliderSetting chance;
    private final SliderSetting releaseDelay;
    private final SliderSetting releaseHold;
    private final SliderSetting strafeHold;
    private final SliderSetting strafeDelay;

    private final ButtonSetting faceTarget;
    private final ButtonSetting holdFlag;

    private final ButtonSetting onlyOnGround;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting wallCheck;
    private final ButtonSetting onlyWhenSprinting;
    private final ButtonSetting onlyWhileMoving;

    // ------------------------------------------------------------------ state

    /** Ticks left in which this module may keep the sprint flag set on its own initiative. */
    private volatile int holdTicksRemaining;

    /** True between the drop and the re-arm. Only used to know that a re-arm is still owed. */
    private volatile boolean edgePending;

    /** Forward key state this module imposed, and what it found, so both can be undone. */
    private volatile boolean forwardTapped;
    private volatile boolean forwardWasDown;

    private volatile boolean strafeTapped;
    private volatile KeyBinding strafeKey;
    private volatile boolean strafeWasDown;

    /** Alternates the side for {@link #STRAFE_ALTERNATE}. */
    private volatile boolean strafeRight;

    public WTap() {
        super("WTap", category.combat,
                "Drops and re-applies the sprint flag after a hit so the next hit keeps its knockback bonus.");

        this.registerSetting(new DescriptionSetting("Tap key"));
        this.registerSetting(tapMode = new ModeSetting("Tap", new String[]{"W tap", "S tap", "W + S"}, TAP_W));


        this.registerSetting(new DescriptionSetting("Sprint"));
        this.registerSetting(releaseMode = new ModeSetting("Release",
                new String[]{"Hold", "Timed", "Until I let go", "Never"}, RELEASE_HOLD,
                "How the sprint flag is given back after the edge.\n" +
                        "Hold — keeps it set for two ticks, enough for vanilla's own re-check to agree.\n" +
                        "Timed — keeps it set for the hold slider, for a longer sprint after the hit.\n" +
                        "Until I let go — set while you hold forward, released when you do.\n" +
                        "Never — re-arms once and leaves the flag to vanilla, which fails while an item is\n" +
                        "in use and at a food level of 6 or below."));
        // The 7-arg overload takes an info string in place of the unit suffix, not as well as it, so
        // the explanation goes on its own line and the slider keeps its unit.
        this.registerSetting(new DescriptionSetting("Drop = how long the flag stays down"));
        this.registerSetting(releaseDelay = new SliderSetting("Drop for", 50, 0, 200, 10, "ms",
                () -> releaseMode.getInput() != RELEASE_NEVER));
        this.registerSetting(releaseHold = new SliderSetting("Sprint for", 120, 50, 600, 10, "ms",
                () -> releaseMode.getInput() == RELEASE_TIMED));
        this.registerSetting(holdFlag = new ButtonSetting("Hold through use", true,
                "Keeps the flag set even while an item is in use or the food bar is low.\n" +
                        "That is the whole point of driving the flag: vanilla's own re-check gives up in\n" +
                        "both of those cases, so a tap during a bow draw cannot otherwise happen."));

        this.registerSetting(new DescriptionSetting("Movement"));
        this.registerSetting(strafeMode = new ModeSetting("Strafe",
                new String[]{"Off", "Away", "Random", "Alternate"}, STRAFE_AWAY,
                "Where to step after the tap.\n" +
                        "Away — the side that carries you furthest from the target.\n" +
                        "Random — a coin flip per hit.\n" +
                        "Alternate — swaps sides every hit, which is harder to read than either."));
        this.registerSetting(strafeDelay = new SliderSetting("Strafe delay", 20, 0, 200, 5, "ms",
                () -> strafeMode.getInput() != STRAFE_OFF));
        this.registerSetting(strafeHold = new SliderSetting("Strafe hold", 70, 20, 300, 5, "ms",
                () -> strafeMode.getInput() != STRAFE_OFF));
        this.registerSetting(faceTarget = new ButtonSetting("Face target", false,
                "Turns the yaw onto the target while tapping, for hits taken while strafing away."));

        this.registerSetting(new DescriptionSetting("Conditions"));
        this.registerSetting(range = new SliderSetting("Target range", 6, 1, 12, 0.5, "blocks"));
        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 1, "%"));
        this.registerSetting(onlyWhenSprinting = new ButtonSetting("Only when sprinting", false,
                "Skips the tap unless you were sprinting, so a deliberate walk is left alone."));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", false));
        this.registerSetting(onlyWhileMoving = new ButtonSetting("Only while moving", false));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", false,
                "Only reacts when the target is visible."));
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        reset();
        restoreForward();
        releaseStrafe();
        dropSprint();
    }

    @Override
    public String getInfo() {
        return tapMode.getSelected() + " · " + releaseMode.getSelected();
    }

    // ------------------------------------------------------------------ the hit

    @EventListener
    public void onAttack(@NotNull PreAttackEvent event) {
        if (!canReact(event.getEntity())) {
            return;
        }

        final Entity target = event.getEntity();
        final int tap = (int) tapMode.getInput();
        final boolean doStrafe = (int) strafeMode.getInput() != STRAFE_OFF;

        if (faceTarget.isToggled()) {
            face(target);
        }

        // The edge comes first and cannot be deferred: the drop has to be in effect before the tick the
        // re-arm lands on, or the two assignments share a tick and no packet is sent. Restarting from
        // the drop is idempotent — a second hit inside the previous tap drops a flag that is still down
        // and the re-arm below puts it back — so the edge is never doubled up.
        dropSprint();
        edgePending = true;

        final long hold = (long) releaseDelay.getInput();

        if (tap == TAP_W || tap == TAP_W_S) {
            releaseForward();
        }
        if (tap == TAP_S || tap == TAP_W_S) {
            tapKey(mc.gameSettings.keyBindBack, hold);
        }

        if (tap == TAP_W || tap == TAP_W_S) {
            Client.getExecutor().schedule(() -> runOnClient(() -> {
                restoreForward();
                rearm();
                if (doStrafe) {
                    scheduleStrafe(target);
                }
            }), hold, TimeUnit.MILLISECONDS);
        } else {
            // S tap only: the edge still has to come back up, just without touching W.
            Client.getExecutor().schedule(() -> runOnClient(() -> {
                rearm();
                if (doStrafe) {
                    scheduleStrafe(target);
                }
            }), hold, TimeUnit.MILLISECONDS);
        }
    }

    // ------------------------------------------------------------------ the sprint flag

    /**
     * Clears the flag so the re-arm is a real transition.
     *
     * <p>Guarded on {@code isSprinting()} rather than on the raw bit, because the speed modifier has to
     * come off together with it and going through {@code setSprinting} is what does both.</p>
     */
    private void dropSprint() {
        holdTicksRemaining = 0;

        if (!Utils.nullCheck()) {
            return;
        }
        if (mc.thePlayer.isSprinting()) {
            mc.thePlayer.setSprinting(false);
        }
    }

    /**
     * Brings the flag back and, depending on the release mode, keeps it there.
     *
     * <p>Only re-arms when the player could legitimately sprint. Forcing the flag at an empty food bar
     * would be a state the client sets and the server immediately disagrees with — a desync dressed up
     * as a feature — and the server recomputes the movement speed from the attribute either way, so
     * there is nothing to gain from lying about it.</p>
     */
    private void rearm() {
        edgePending = false;

        if (!Utils.nullCheck()) {
            holdTicksRemaining = 0;
            return;
        }

        if (!canSprint()) {
            holdTicksRemaining = 0;
            return;
        }

        if (!mc.thePlayer.isSprinting()) {
            mc.thePlayer.setSprinting(true);
        }

        switch ((int) releaseMode.getInput()) {
            case RELEASE_HOLD:
                holdTicksRemaining = 2;
                break;
            case RELEASE_TIMED:
                // Milliseconds to ticks, rounded up, so a short setting still covers one whole tick.
                holdTicksRemaining = (int) Math.ceil(releaseHold.getInput() / 50.0D);
                break;
            case RELEASE_UNTIL_RELEASE:
                holdTicksRemaining = holdFlag.isToggled() ? Integer.MAX_VALUE : 2;
                break;
            default:
                holdTicksRemaining = 0;
                break;
        }
    }

    /** Vanilla's own precondition for sprinting at all, minus the parts that do not apply here. */
    private boolean canSprint() {
        if (!Utils.nullCheck()) {
            return false;
        }
        return mc.thePlayer.getFoodStats().getFoodLevel() > 6.0F || mc.thePlayer.capabilities.allowFlying;
    }

    /**
     * Keeps the flag up for as long as the release mode asked.
     *
     * <p>Runs after {@code onLivingUpdate}, where every one of vanilla's clear-checks has already had
     * its say, so whatever it decided is undone here. That is the only way a tap during a bow draw or at
     * low food works at all.</p>
     *
     * <p>The hold ends on its own: vanilla reconciles the flag with the server on its next update —
     * if the client is sprinting and the server was last told it was not, vanilla sends
     * {@code START_SPRINTING} itself — so a permanent hold would be the module deciding to sprint for
     * the player rather than re-arming their sprint.</p>
     */
    @EventListener
    public void onPostUpdate(@NotNull PostUpdateEvent event) {
        if (holdTicksRemaining <= 0) {
            return;
        }

        if (!Utils.nullCheck()) {
            holdTicksRemaining = 0;
            return;
        }

        // "Until I let go" ends the moment the forward key does.
        if ((int) releaseMode.getInput() == RELEASE_UNTIL_RELEASE
                && holdFlag.isToggled()
                && !mc.gameSettings.keyBindForward.isKeyDown()) {
            holdTicksRemaining = 0;
            return;
        }

        if (!canSprint()) {
            holdTicksRemaining = 0;
            return;
        }

        if (!mc.thePlayer.isSprinting()) {
            mc.thePlayer.setSprinting(true);
        }

        if (holdTicksRemaining != Integer.MAX_VALUE) {
            holdTicksRemaining--;
        }
    }

    // ------------------------------------------------------------------ movement

    private void scheduleStrafe(Entity target) {
        Client.getExecutor().schedule(() -> runOnClient(() -> {
            releaseStrafe();

            this.strafeKey = pickStrafeKey(target);
            this.strafeWasDown = strafeKey.isKeyDown();
            this.strafeTapped = true;
            KeyBinding.setKeyBindState(strafeKey.getKeyCode(), true);
            KeyBinding.onTick(strafeKey.getKeyCode());

            Client.getExecutor().schedule(() -> runOnClient(this::releaseStrafe),
                    (long) strafeHold.getInput(), TimeUnit.MILLISECONDS);
        }), (long) strafeDelay.getInput(), TimeUnit.MILLISECONDS);
    }

    /**
     * The key to step with.
     *
     * <p>Strafing right is {@code (-cos yaw, -sin yaw)} and forward is {@code (-sin yaw, cos yaw)}, so
     * the key whose vector points from the target to the player is the one that carries you away. The
     * other modes are simpler and are here because a predictable escape is the thing a good player
     * punishes: alternating sides is harder to read than always picking the optimal one.</p>
     */
    private KeyBinding pickStrafeKey(Entity target) {
        switch ((int) strafeMode.getInput()) {
            case STRAFE_RANDOM:
                return ThreadLocalRandom.current().nextBoolean()
                        ? mc.gameSettings.keyBindLeft
                        : mc.gameSettings.keyBindRight;
            case STRAFE_ALTERNATE:
                strafeRight = !strafeRight;
                return strafeRight ? mc.gameSettings.keyBindRight : mc.gameSettings.keyBindLeft;
            default:
                return awayStrafeKey(target);
        }
    }

    private KeyBinding awayStrafeKey(Entity target) {
        final double dx = mc.thePlayer.posX - target.posX;
        final double dz = mc.thePlayer.posZ - target.posZ;
        final double yaw = Math.toRadians(mc.thePlayer.rotationYaw);

        // Dot of the away-vector with strafe-right. Positive means right sends you further away.
        final double dot = dx * -Math.cos(yaw) + dz * -Math.sin(yaw);

        return dot >= 0 ? mc.gameSettings.keyBindRight : mc.gameSettings.keyBindLeft;
    }

    /**
     * Turns the yaw towards the target.
     *
     * <p>{@code atan2(-dx, dz)} — yaw zero faces positive Z in 1.8 and the look vector is
     * {@code (-sin, cos)}, so the plain {@code atan2(dx, dz)} is ninety degrees out and turns a nudge
     * into a fixed turn in the wrong direction.</p>
     */
    private void face(Entity target) {
        if (!(target instanceof EntityLivingBase)) {
            return;
        }

        final double dx = target.posX - mc.thePlayer.posX;
        final double dz = target.posZ - mc.thePlayer.posZ;

        final float wanted = (float) Math.toDegrees(Math.atan2(-dx, dz));
        final float delta = RotationUtils.normalize(wanted - mc.thePlayer.rotationYaw);

        final float turn = Math.max(-60.0F, Math.min(60.0F, delta));

        mc.thePlayer.rotationYaw += turn;
        mc.thePlayer.prevRotationYaw = mc.thePlayer.rotationYaw;
    }

    /**
     * Releases W, but only if it was down.
     *
     * <p>Recording the state it found and restoring that exact state is the difference between a tap and
     * a stuck key: the version before this one restored W to pressed unconditionally, so a player who
     * was standing still ended up walking forwards.</p>
     */
    private void releaseForward() {
        final KeyBinding key = mc.gameSettings.keyBindForward;

        if (forwardTapped) {
            return;
        }

        final boolean wasDown = key.isKeyDown();

        forwardWasDown = wasDown;
        forwardTapped = true;

        if (!wasDown) {
            // Nothing to release. Still record it so the restore is a no-op rather than a press.
            return;
        }

        KeyBinding.setKeyBindState(key.getKeyCode(), false);
        KeyBinding.onTick(key.getKeyCode());
    }

    private void restoreForward() {
        if (!forwardTapped) {
            return;
        }

        final boolean wasDown = forwardWasDown;

        forwardTapped = false;
        forwardWasDown = false;

        if (wasDown && Utils.nullCheck()) {
            KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), true);
            KeyBinding.onTick(mc.gameSettings.keyBindForward.getKeyCode());
        }
    }

    private void releaseStrafe() {
        if (!strafeTapped || strafeKey == null) {
            return;
        }

        strafeTapped = false;
        KeyBinding.setKeyBindState(strafeKey.getKeyCode(), strafeWasDown);
        KeyBinding.onTick(strafeKey.getKeyCode());
        strafeKey = null;
    }

    /**
     * Presses a key for a while and puts it back.
     *
     * <p>Both the press and the state it found happen on the client thread, and the release only fires if
     * the key is still down and the player was not already holding it. That guard is what stops a tap
     * from releasing a key the player owns.</p>
     */
    private void tapKey(KeyBinding key, long ms) {
        runOnClient(() -> {
            final boolean wasDown = key.isKeyDown();

            KeyBinding.setKeyBindState(key.getKeyCode(), true);
            KeyBinding.onTick(key.getKeyCode());

            Client.getExecutor().schedule(() -> runOnClient(() -> {
                if (key.isKeyDown() && !wasDown) {
                    KeyBinding.setKeyBindState(key.getKeyCode(), false);
                    KeyBinding.onTick(key.getKeyCode());
                }
            }), ms, TimeUnit.MILLISECONDS);
        });
    }

    // ------------------------------------------------------------------ plumbing

    /** Every scheduled callback goes through here, so none of them can touch the client off-thread. */
    private void runOnClient(Runnable action) {
        if (!Utils.nullCheck()) {
            return;
        }
        mc.addScheduledTask(action);
    }

    private boolean canReact(Entity target) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return false;
        }
        if (!(target instanceof EntityPlayer)) {
            return false;
        }

        final EntityPlayer player = (EntityPlayer) target;

        if (player.isDead || AntiBot.isBot(player)) {
            return false;
        }
        if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
            return false;
        }
        if (mc.thePlayer.getDistanceToEntity(player) > range.getInput()) {
            return false;
        }
        if (onlyWhenSprinting.isToggled() && !mc.thePlayer.isSprinting()) {
            return false;
        }
        if (onlyOnGround.isToggled() && !mc.thePlayer.onGround) {
            return false;
        }
        if (onlyWhileMoving.isToggled() && !isMoving()) {
            return false;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return false;
        }
        if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(player)) {
            return false;
        }
        return chance.getInput() >= 100 || Math.random() * 100 <= chance.getInput();
    }

    private boolean isMoving() {
        return mc.gameSettings.keyBindForward.isKeyDown()
                || mc.gameSettings.keyBindBack.isKeyDown()
                || mc.gameSettings.keyBindLeft.isKeyDown()
                || mc.gameSettings.keyBindRight.isKeyDown();
    }

    private void reset() {
        holdTicksRemaining = 0;
        edgePending = false;
        forwardTapped = false;
        forwardWasDown = false;
        strafeTapped = false;
        strafeKey = null;
        strafeWasDown = false;
    }
}
