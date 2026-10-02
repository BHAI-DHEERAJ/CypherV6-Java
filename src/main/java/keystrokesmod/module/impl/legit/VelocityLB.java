package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.player.PostVelocityEvent;
import keystrokesmod.event.player.PrePlayerInputEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.PreVelocityEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.TimeUnit;

/**
 * Knock-back mitigation built only out of ordinary PvP inputs: jumping, sprinting and
 * sneaking. Nothing here touches the velocity packet, so the motion the server applies is
 * exactly what vanilla would apply - the reduction comes from what the client does on top of it.
 *
 * <p>The jump is a proper jump reset rather than a reaction on hit. On the tick a hit lands,
 * {@code hurtTime} is at {@code maxHurtTime}; on the next tick it drops by one, and that tick is
 * where jumping resets the vertical half of the knock-back onto the air path. It only fires if the
 * player is on the ground and sprinting, because the reset is only worth anything there, and it is
 * skipped for fall damage, which is detected from the velocity packet itself: a fall sends zero
 * horizontal motion and a negative vertical component.</p>
 *
 * <p>What each input is actually worth:</p>
 * <ul>
 *     <li>Jumping on the tick after you are hit writes {@code motionY = jumpMotion}.</li>
 *     <li>Sprinting makes your own hits carry the sprint knock-back bonus.</li>
 *     <li>Sneaking takes you out of sprint, so your next hit deals the base knock-back instead of
 *     the boosted one. It does nothing to knock-back you receive.</li>
 * </ul>
 */
public class VelocityLB extends Module {

    private static final int JUMP_RESET = 0;
    private static final int SPRINT_JUMP = 1;
    private static final int SNEAK = 2;
    private static final int JUMP_SNEAK = 3;
    private static final int COMBINED = 4;

    /** The tick after a hit: {@code hurtTime} starts at max (10) and drops to 9 the next tick. */
    private static final int HURT_TICK = 9;

    private static final int TRIGGER_HITS = 0;
    private static final int TRIGGER_DELAY = 1;
    private static final int TRIGGER_AUTO = 2;

    private final ModeSetting mode;
    private final ModeSetting jumpTrigger;
    private final SliderSetting range;
    private final SliderSetting chance;
    private final SliderSetting minDelay;
    private final SliderSetting maxDelay;
    private final SliderSetting sneakHold;
    private final SliderSetting hitsUntilJump;
    private final SliderSetting ticksUntilJump;
    private final ButtonSetting requireSprint;
    private final ButtonSetting ignoreFallDamage;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting wallCheck;
    private final ButtonSetting airJump;

    private boolean sprintActive;
    private boolean sprintWasDown;

    private boolean sneakActive;
    private boolean sneakWasDown;

    private int lastHurtTime;
    private long lastReact;

    private int limitUntilJump;
    private boolean isFallDamage;
    private int currentHitsUntilJump;
    private int currentTicksUntilJump;

    public VelocityLB() {
        super("VelocityLB", category.legit, "Jump reset / sprint / sneak reaction when an enemy is close, reducing knock-back without touching packets.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Jump reset", "Sprint jump", "Sneak", "Jump + sneak", "Combined"}, 4));
        this.registerSetting(jumpTrigger = new ModeSetting("Jump trigger", new String[]{"Hits", "Delay", "Automatic"}, 2,
                "Hits waits for a set number of hits, Delay waits a set number of ticks after one."));
        this.registerSetting(range = new SliderSetting("Enemy range", 4, 1, 8, 0.5, "blocks"));
        this.registerSetting(chance = new SliderSetting("Chance", 80, 0, 100, 1, "%"));
        this.registerSetting(minDelay = new SliderSetting("Min delay", 0, 0, 150, 1, "ms"));
        this.registerSetting(maxDelay = new SliderSetting("Max delay", 25, 0, 150, 1, "ms"));
        this.registerSetting(sneakHold = new SliderSetting("Sneak hold", 200, 50, 600, 10, "ms"));
        this.registerSetting(hitsUntilJump = new SliderSetting("Hits until jump", 2, 0, 10, 1, "hits"));
        this.registerSetting(ticksUntilJump = new SliderSetting("Ticks until jump", 2, 0, 20, 1, "ticks"));
        this.registerSetting(requireSprint = new ButtonSetting("Require sprint", true, "The reset is only worth doing while sprinting."));
        this.registerSetting(ignoreFallDamage = new ButtonSetting("Ignore fall damage", true, "Detected from the velocity packet: no horizontal motion, negative vertical."));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", true));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", false, "Only reacts when the enemy is visible."));
        this.registerSetting(airJump = new ButtonSetting("Jump in air", false, "Also jump-resets while airborne."));

        randomiseCounters();
    }

    @Override
    public void onDisable() {
        stopSprint();
        stopSneak();
        this.lastHurtTime = 0;
        this.lastReact = 0L;
        this.limitUntilJump = 0;
        this.isFallDamage = false;
    }

    @Override
    public void onEnable() {
        randomiseCounters();
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minDelay, maxDelay);
    }

    @Override
    public String getInfo() {
        return mode.getSelected() + " " + (int) range.getInput() + "b";
    }

    /**
     * Reads the velocity packet for the fall-damage shape. A fall sends zero horizontal motion and
     * a negative vertical component, which is the only way to tell it apart from a hit before the
     * server applies anything.
     */
    @EventListener
    public void onPreVelocity(@NotNull PreVelocityEvent event) {
        this.isFallDamage = event.getMotionX() == 0
                && event.getMotionZ() == 0
                && event.getMotionY() < 0;
    }

    /**
     * The velocity packet is the reliable "I just got hit" signal. The hurt flag rising edge is a
     * fallback for servers that send status before velocity. Both funnel into {@link #trigger()}
     * and a short cooldown keeps them from double firing.
     */
    @EventListener
    public void onPostVelocity(@NotNull PostVelocityEvent event) {
        trigger();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            this.lastHurtTime = 0;
            return;
        }

        int hurt = mc.thePlayer.hurtTime;

        if (hurt > 0 && hurt > this.lastHurtTime) {
            trigger();
        }

        this.lastHurtTime = hurt;
    }

    /**
     * The jump reset itself. Everything outside the conditions below walks the counter forward
     * instead, so a hit only fires the jump once the configured number of hits or ticks is up.
     */
    @EventListener(priority = 2)
    public void onPrePlayerInput(@NotNull PrePlayerInputEvent event) {
        if (!Utils.nullCheck() || !usesJumpReset()) {
            return;
        }

        if (shouldJump()) {
            MoveUtil.jump();
            this.limitUntilJump = 0;
            randomiseCounters();
            return;
        }

        updateLimit();
    }

    private boolean shouldJump() {
        if (mc.thePlayer.hurtTime != HURT_TICK) {
            return false;
        }
        if (requireSprint.isToggled() && !mc.thePlayer.isSprinting()) {
            return false;
        }
        if (!mc.thePlayer.onGround && !(airJump.isToggled() && onlyOnGround.isToggled())) {
            return false;
        }
        if (ignoreFallDamage.isToggled() && this.isFallDamage) {
            return false;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return false;
        }
        if (chance.getInput() < 100 && Math.random() * 100 > chance.getInput()) {
            return false;
        }

        return isCooldownOver();
    }

    private boolean isCooldownOver() {
        if (jumpTrigger.getInput() == TRIGGER_HITS) {
            return this.limitUntilJump >= this.currentHitsUntilJump;
        }
        if (jumpTrigger.getInput() == TRIGGER_DELAY) {
            return this.limitUntilJump >= this.currentTicksUntilJump;
        }
        return true;
    }

    private void updateLimit() {
        if (jumpTrigger.getInput() == TRIGGER_HITS) {
            if (mc.thePlayer.hurtTime == HURT_TICK) {
                this.limitUntilJump++;
            }
            return;
        }

        this.limitUntilJump++;
    }

    private void randomiseCounters() {
        this.currentHitsUntilJump = (int) hitsUntilJump.getInput();
        this.currentTicksUntilJump = (int) ticksUntilJump.getInput();
    }

    /** Modes that carry a jump share the reset above instead of the scheduled reaction. */
    private boolean usesJumpReset() {
        int selected = (int) mode.getInput();

        return selected == JUMP_RESET || selected == JUMP_SNEAK || selected == COMBINED;
    }

    private void trigger() {
        long now = System.currentTimeMillis();

        if (now - this.lastReact < 120L) {
            return;
        }

        if (!Utils.nullCheck()) {
            return;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return;
        }
        if (onlyOnGround.isToggled() && !mc.thePlayer.onGround) {
            return;
        }
        if (!enemyNearby(range.getInput())) {
            return;
        }
        if (chance.getInput() < 100 && Math.random() * 100 > chance.getInput()) {
            return;
        }

        this.lastReact = now;

        boolean jump = !usesJumpReset() && (mode.getInput() == SPRINT_JUMP);
        boolean doSprint = mode.getInput() == SPRINT_JUMP || mode.getInput() == COMBINED;
        boolean doSneak = mode.getInput() == SNEAK || mode.getInput() == JUMP_SNEAK || mode.getInput() == COMBINED;

        if (!jump && !doSprint && !doSneak) {
            return;
        }

        long delay = (long) (Math.random() * (maxDelay.getInput() - minDelay.getInput()) + minDelay.getInput());

        if (delay <= 0) {
            react(jump, doSprint, doSneak);
        } else {
            Client.getExecutor().schedule(() -> {
                if (!Utils.nullCheck()) {
                    return;
                }
                mc.addScheduledTask(() -> react(jump, doSprint, doSneak));
            }, delay, TimeUnit.MILLISECONDS);
        }
    }

    private boolean enemyNearby(double dist) {
        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (player == mc.thePlayer || player.isDead || AntiBot.isBot(player)) {
                continue;
            }
            if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
                continue;
            }
            if (mc.thePlayer.getDistanceToEntity(player) < dist) {
                if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(player)) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }

    private void react(boolean doJump, boolean doSprint, boolean doSneak) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }
        if (onlyOnGround.isToggled() && !airJump.isToggled() && !mc.thePlayer.onGround) {
            return;
        }

        if (doJump) {
            MoveUtil.jump();
        }
        if (doSprint) {
            startSprint();
        }
        if (doSneak) {
            startSneak();
        }
    }

    private void startSprint() {
        if (sprintActive) {
            return;
        }
        sprintActive = true;
        sprintWasDown = mc.gameSettings.keyBindSprint.isKeyDown();
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSprint.getKeyCode(), true);
        KeyBinding.onTick(mc.gameSettings.keyBindSprint.getKeyCode());
        Client.getExecutor().schedule(() -> mc.addScheduledTask(this::stopSprint), 200, TimeUnit.MILLISECONDS);
    }

    private void stopSprint() {
        if (!sprintActive) {
            return;
        }
        sprintActive = false;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSprint.getKeyCode(), sprintWasDown);
        KeyBinding.onTick(mc.gameSettings.keyBindSprint.getKeyCode());
    }

    /**
     * Holding sneak cancels the sprint state, so the next attack lands with the base knock-back
     * instead of the sprint-boosted one. Release after {@link #sneakHold} so the player does not
     * end up stuck crouching.
     */
    private void startSneak() {
        if (sneakActive) {
            return;
        }
        sneakActive = true;
        sneakWasDown = mc.gameSettings.keyBindSneak.isKeyDown();
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), true);
        KeyBinding.onTick(mc.gameSettings.keyBindSneak.getKeyCode());
        Client.getExecutor().schedule(() -> mc.addScheduledTask(this::stopSneak), (long) sneakHold.getInput(), TimeUnit.MILLISECONDS);
    }

    private void stopSneak() {
        if (!sneakActive) {
            return;
        }
        sneakActive = false;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), sneakWasDown);
        KeyBinding.onTick(mc.gameSettings.keyBindSneak.getKeyCode());
    }
}