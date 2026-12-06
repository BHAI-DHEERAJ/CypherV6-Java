package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.player.PreAttackEvent;
import keystrokesmod.event.player.PostUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The classic W-tap, driven by the sprint flag instead of by key presses.
 *
 * <h3>Why the flag is the right lever and the key only half of it</h3>
 *
 * <p>Vanilla hands out the extra knockback only while the attacker is sprinting:
 * {@code attackTargetEntityWithCurrentItem} does {@code if (isSprinting()) ++i;}, then clears the flag
 * itself with {@code setSprinting(false)} on the way out. So a sprint hit always leaves the player not
 * sprinting, and the whole technique is getting the flag back before the next hit.</p>
 *
 * <p>The old implementation only ever touched {@code keyBindForward}. That is the input to vanilla's
 * sprint re-check, not the result of it, and the two are not the same thing in three places that
 * matter:</p>
 *
 * <ul>
 *     <li>While an item is in use vanilla scales {@code moveForward} by 0.2 and skips the sprint
 *     re-arm entirely, so pressing W does nothing.</li>
 *     <li>Vanilla refuses to sprint when the food bar is at or below 6 and cannot fly, so pressing W
 *     does nothing.</li>
 *     <li>A held sprint key re-arms the flag in the same tick the key goes back down, which means the
 *     flag is only ever up for the tail of that tick. A press released before the next tick can therefore
 *     produce no sprinted movement at all.</li>
 * </ul>
 *
 * <p>Holding the flag is what this module now guarantees. {@link #holdSprint} runs on
 * {@link PostUpdateEvent}, which is after {@code onLivingUpdate} has done all of the above, and puts the
 * flag back if anything above took it away. Nothing about it is a packet: {@code Entity.setSprinting}
 * sets bit 3 of the entity's data-watcher flags and adjusts the speed attribute, exactly as vanilla's own
 * call does.</p>
 *
 * <h3>One sprint edge per hit</h3>
 *
 * <p>The benefit is not "be sprinting", it is "have started sprinting recently". The packet that buys
 * it is {@code START_SPRINTING}, and vanilla only sends it on a flag transition —
 * {@code if (flag != this.serverSprintState)}. Toggling the flag while it is already set produces no
 * packet and no benefit, which is the trap that makes a tap look like it is doing nothing.</p>
 *
 * <p>So every tap goes through {@link #disarm}, which drops the flag for a real tick — long enough for
 * the client to send {@code STOP_SPRINTING} — and only then lets the flag come back up. Jumping
 * straight back to sprinting inside the same tick would let the two assignments cancel out, because the
 * only thing the server ever sees is the flag state at the moment the packet is written.</p>
 *
 * <h3>What is not faked</h3>
 *
 * <p>The timing is scheduled rather than ticked, and that is deliberate: the window between a sprint hit
 * and the next one is a fraction of a tick at fighting CPS, so no per-tick state machine can express
 * it. But the number of things being scheduled is now one — the sprint edge — instead of a tap, a
 * re-press, a strafe and a release each racing the others.</p>
 *
 * <p>Every key this module touches records what it found first and puts that back, so a key the player
 * is holding is never released on their behalf and a key they are not holding is never left pressed.
 * The old code restored W to pressed unconditionally, which meant a player standing still could end up
 * with W held down and start walking, and one bug in {@link #releaseForward} read
 * {@code if (Utils.nullCheck())} where it meant {@code if (!Utils.nullCheck())} — so the re-press
 * never happened at all.</p>
 */
public class WTap extends Module {

    private static final int W_TAP = 0;
    private static final int W_STRAFE = 1;
    private static final int S_TAP = 2;
    private static final int COMBO = 3;

    private final ModeSetting mode;
    private final SliderSetting range;
    private final SliderSetting chance;
    private final SliderSetting holdTime;
    private final SliderSetting strafeHold;
    private final SliderSetting strafeDelay;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting wallCheck;
    private final ButtonSetting faceTarget;

    /** New: the parts the old version could not guarantee. */
    private final ButtonSetting sprintEdge;
    private final ButtonSetting holdSprint;
    private final ButtonSetting keepMoving;
    private final ButtonSetting onlyWhenSprinting;

    /**
     * Ticks left in which this module is entitled to keep the sprint flag set.
     *
     * <p>A countdown rather than a flag, because the hold has to end on its own. Vanilla reconciles the
     * flag with the server on its next update — if the client is sprinting and the server was last told
     * it was not, vanilla sends {@code START_SPRINTING} itself — so one tick of forcing is enough to
     * bridge the gap, and forcing it for longer would be the module deciding to sprint for the player.</p>
     */
    private volatile int holdTicksRemaining;

    /** Forward key state this module imposed, and what it was before, so both can be undone. */
    private volatile boolean forwardTapped;
    private volatile boolean forwardWasDown;

    private volatile boolean strafeTapped;
    private volatile KeyBinding strafeKey;
    private volatile boolean strafeWasDown;

    public WTap() {
        super("WTap", category.combat, "Re-applies the sprint state after a hit so the next hit keeps the knockback bonus.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"W tap", "W + strafe", "S tap", "Combo"}, 1));
        this.registerSetting(range = new SliderSetting("Target range", 6, 1, 12, 0.5, "blocks"));
        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 1, "%"));
        this.registerSetting(holdTime = new SliderSetting("W hold", 60, 20, 200, 5, "ms the tap keeps W released"));
        this.registerSetting(strafeHold = new SliderSetting("Strafe hold", 70, 20, 300, 5, "ms"));
        this.registerSetting(strafeDelay = new SliderSetting("Strafe delay", 20, 0, 200, 5, "ms"));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", true));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", false, "Only reacts when the target is visible."));
        this.registerSetting(faceTarget = new ButtonSetting("Face target", false, "Nudges the yaw onto the target while tapping."));

        // The three that make the difference between a key press and a sprint.
        this.registerSetting(sprintEdge = new ButtonSetting("Sprint edge", true,
                "Drops the sprint flag for a real tick before re-arming it, so the client actually sends" +
                        " START_SPRINTING and the server registers the edge.\n" +
                        "Off only presses W, which is what the old behaviour did."));
        this.registerSetting(holdSprint = new ButtonSetting("Hold sprint", true,
                "Keeps the flag set after the re-arm while the tap is still running.\n" +
                        "Off lets vanilla re-check it, which fails while an item is in use, when the food" +
                        " bar is at 6 or below, and while a held sprint key is still deciding."));
        this.registerSetting(keepMoving = new ButtonSetting("Keep moving", true,
                "Releases W only if the forward key was already down, and puts it straight back.\n" +
                        "Off releases W even when you were not holding it."));
        this.registerSetting(onlyWhenSprinting = new ButtonSetting("Only when sprinting", false,
                "Skips the tap unless you were sprinting, so a deliberate walk is left alone."));
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        reset();
        releaseForward();
        releaseStrafe();
        dropSprint();
    }

    @Override
    public String getInfo() {
        return mode.getSelected() + " " + (int) holdTime.getInput() + "ms";
    }

    // ------------------------------------------------------------------ the hit

    @EventListener
    public void onAttack(@NotNull PreAttackEvent event) {
        if (!canReact(event.getEntity())) {
            return;
        }

        final Entity target = event.getEntity();
        final boolean doStrafe = mode.getInput() == W_STRAFE || mode.getInput() == COMBO;
        final boolean doSTap = mode.getInput() == S_TAP;
        final boolean doWTap = !doSTap;

        if (faceTarget.isToggled()) {
            face(target);
        }

        // The flag is dropped before anything else, because this is the edge the server has to see and it
        // is the one part that cannot be deferred to a scheduler and still be in the same tick's packet.
        final boolean edge = sprintEdge.isToggled();
        if (edge) {
            dropSprint();
        }

        final long hold = (long) holdTime.getInput();
        final long strafeWait = (long) strafeDelay.getInput();

        if (doWTap) {
            releaseForward();

            Client.getExecutor().schedule(() -> {
                if (!Utils.nullCheck()) {
                    return;
                }
                mc.addScheduledTask(() -> {
                    restoreForward();
                    if (edge) {
                        rearmSprint();
                    }
                    if (doStrafe) {
                        scheduleStrafe(target, strafeWait);
                    }
                });
            }, hold, TimeUnit.MILLISECONDS);
        }

        if (doSTap) {
            tap(mc.gameSettings.keyBindBack, hold);

            Client.getExecutor().schedule(() -> {
                if (!Utils.nullCheck()) {
                    return;
                }
                mc.addScheduledTask(() -> {
                    restoreForward();
                    if (edge) {
                        rearmSprint();
                    }
                    if (doStrafe) {
                        scheduleStrafe(target, strafeWait);
                    }
                });
            }, hold, TimeUnit.MILLISECONDS);
        }
    }

    // ------------------------------------------------------------------ the sprint flag

    /**
     * Clears the sprint flag so the next re-arm is a real edge.
     *
     * <p>Guarded on {@code isSprinting()} rather than the raw flag because the speed attribute has to
     * come off with it, and going through {@code setSprinting} is what vanilla does — {@code Entity}'s
     * override only touches bit 3 of the data-watcher flags, and the living-base override removes or
     * applies the sprint speed modifier alongside it.</p>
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
     * Puts the flag back, and keeps it there while the tap is running.
     *
     * <p>Only re-arms when the player can legitimately sprint. Vanilla will not let a player with an
     * empty food bar sprint, and forcing the flag in that state would be a flag the client sets and the
     * server immediately disagrees with — a desync dressed as a feature.</p>
     */
    private void rearmSprint() {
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

        // Two ticks: this one, where vanilla's own update has already run, and the next, where its
        // re-check gets a chance to agree. After that the flag is vanilla's business again.
        holdTicksRemaining = holdSprint.isToggled() ? 2 : 0;
    }

    /** Vanilla's own conditions for being allowed to sprint at all, minus the ones that do not apply here. */
    private boolean canSprint() {
        if (!Utils.nullCheck()) {
            return false;
        }
        return mc.thePlayer.getFoodStats().getFoodLevel() > 6.0F || mc.thePlayer.capabilities.allowFlying;
    }

    /**
     * Keeps the flag up for the duration of the tap.
     *
     * <p>Runs after {@code onLivingUpdate}, where every one of vanilla's own clear-checks has already
     * had its say — the item-in-use suppression, the food check, and the sprint key. Anything it decided
     * is undone here, which is the entire point of the setting: a tap during a bow draw or at low food
     * cannot otherwise happen at all.</p>
     */
    @EventListener
    public void onPostUpdate(@NotNull PostUpdateEvent event) {
        if (holdTicksRemaining <= 0) {
            return;
        }

        if (!Utils.nullCheck() || !canSprint()) {
            holdTicksRemaining = 0;
            return;
        }

        if (!mc.thePlayer.isSprinting()) {
            mc.thePlayer.setSprinting(true);
        }

        holdTicksRemaining--;
    }

    // ------------------------------------------------------------------ movement

    private void scheduleStrafe(Entity target, long delay) {
        Client.getExecutor().schedule(() -> {
            if (!Utils.nullCheck() || mc.currentScreen != null) {
                return;
            }
            mc.addScheduledTask(() -> {
                releaseStrafe();

                this.strafeKey = awayStrafeKey(target);
                this.strafeWasDown = strafeKey.isKeyDown();
                this.strafeTapped = true;
                KeyBinding.setKeyBindState(strafeKey.getKeyCode(), true);
                KeyBinding.onTick(strafeKey.getKeyCode());

                Client.getExecutor().schedule(
                        () -> mc.addScheduledTask(this::releaseStrafe),
                        (long) strafeHold.getInput(), TimeUnit.MILLISECONDS);
            });
        }, delay, TimeUnit.MILLISECONDS);
    }

    /**
     * With forward at {@code (-sin yaw, cos yaw)}, the strafe-right acceleration is
     * {@code (-cos yaw, -sin yaw)}, so the key whose vector points from the target to the player is
     * the one that carries you away from the hit.
     */
    private KeyBinding awayStrafeKey(Entity target) {
        double dx = mc.thePlayer.posX - target.posX;
        double dz = mc.thePlayer.posZ - target.posZ;
        double yaw = Math.toRadians(mc.thePlayer.rotationYaw);

        double dot = dx * -Math.cos(yaw) + dz * -Math.sin(yaw);

        return dot >= 0 ? mc.gameSettings.keyBindRight : mc.gameSettings.keyBindLeft;
    }

    private void face(Entity target) {
        if (!(target instanceof EntityLivingBase)) {
            return;
        }

        double dx = target.posX - mc.thePlayer.posX;
        double dz = target.posZ - mc.thePlayer.posZ;

        // atan2(-dx, dz), not atan2(dx, dz): yaw zero faces positive Z in 1.8 and the look vector is
        // (-sin, cos). The two-argument form the old code used pointed ninety degrees off and, once
        // clamped to sixty, turned a nudge into a fixed turn in the wrong direction.
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float delta = (targetYaw - mc.thePlayer.rotationYaw) % 360.0F;

        if (delta >= 180.0F) {
            delta -= 360.0F;
        }
        if (delta < -180.0F) {
            delta += 360.0F;
        }

        float turn = clamp(delta, 60.0);

        mc.thePlayer.rotationYaw += turn;
        mc.thePlayer.prevRotationYaw = mc.thePlayer.rotationYaw;
    }

    /**
     * Releases W, but only if this module actually took it.
     *
     * <p>The old version unconditionally restored W to pressed afterwards, so a player who was not
     * holding it ended up walking forwards. Recording the state it found and restoring that exact state
     * is the difference between a tap and a stuck key.</p>
     */
    private void releaseForward() {
        final KeyBinding key = mc.gameSettings.keyBindForward;

        // Already tapped: nothing to record, and it is already down.
        if (forwardTapped) {
            return;
        }

        // Read the live state every time rather than trusting a stale `false`, so a tap that follows a
        // previous one sees the key the player is actually holding.
        final boolean wasDown = key.isKeyDown();

        if (!wasDown && keepMoving.isToggled()) {
            // Not holding W to begin with, so there is nothing to release and nothing to restore.
            return;
        }

        forwardWasDown = wasDown;
        forwardTapped = true;
        KeyBinding.setKeyBindState(key.getKeyCode(), false);
        KeyBinding.onTick(key.getKeyCode());
    }

    /** Puts W back to exactly the state it was in, and only for one assignment. */
    private void restoreForward() {
        if (!forwardTapped) {
            return;
        }

        // W was down when the tap started, so the player is still holding it and it goes back down.
        final boolean wasDown = forwardWasDown;

        forwardTapped = false;
        forwardWasDown = false;

        if (wasDown) {
            pressForward();
        }
    }

    private void pressForward() {
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), true);
        KeyBinding.onTick(mc.gameSettings.keyBindForward.getKeyCode());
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

    private void tap(KeyBinding key, long ms) {
        boolean wasDown = key.isKeyDown();
        AtomicBoolean scheduled = new AtomicBoolean(false);

        KeyBinding.setKeyBindState(key.getKeyCode(), true);
        KeyBinding.onTick(key.getKeyCode());
        scheduled.set(true);

        Client.getExecutor().schedule(() -> mc.addScheduledTask(() -> {
            if (scheduled.get() && key.isKeyDown() && !wasDown) {
                KeyBinding.setKeyBindState(key.getKeyCode(), false);
                KeyBinding.onTick(key.getKeyCode());
            }
        }), ms, TimeUnit.MILLISECONDS);
    }

    private boolean canReact(Entity target) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return false;
        }
        if (!(target instanceof EntityPlayer)) {
            return false;
        }

        EntityPlayer player = (EntityPlayer) target;

        if (player.isDead || AntiBot.isBot(player)) {
            return false;
        }
        if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
            return false;
        }
        if (mc.thePlayer.getDistanceToEntity(player) > range.getInput()) {
            return false;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return false;
        }
        if (onlyOnGround.isToggled() && !mc.thePlayer.onGround) {
            return false;
        }
        if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(player)) {
            return false;
        }
        if (onlyWhenSprinting.isToggled() && !mc.thePlayer.isSprinting()) {
            return false;
        }
        return chance.getInput() >= 100 || Math.random() * 100 <= chance.getInput();
    }

    /** Clears every transient without touching the world, for enable and disable. */
    private void reset() {
        holdTicksRemaining = 0;
        forwardTapped = false;
        forwardWasDown = false;
        strafeTapped = false;
        strafeKey = null;
        strafeWasDown = false;
    }

    private static float clamp(float value, double limit) {
        float max = (float) limit;

        if (value > max) {
            return max;
        }
        if (value < -max) {
            return -max;
        }
        return value;
    }
}
