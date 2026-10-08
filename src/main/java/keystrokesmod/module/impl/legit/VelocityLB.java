package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PostVelocityEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.PreVelocityEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

/**
 * A deterministic jump-reset helper. It waits for a real server velocity packet, then briefly
 * presses vanilla movement keys; it never edits or cancels the velocity packet or local motion.
 */
public class VelocityLB extends Module {
    private static final double MIN_HORIZONTAL_PACKET = 160.0D;
    private static final int PENDING_HIT_TIMEOUT_TICKS = 4;
    private static final int JUMP_RESET = 0;
    private static final int SNEAK_TAP = 1;
    private static final int JUMP_AND_SNEAK = 2;

    private final ModeSetting action;
    private final SliderSetting range;
    private final SliderSetting hitCooldown;
    private final SliderSetting sneakHoldTicks;
    private final ButtonSetting requireSprint;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting onlyWhileMoving;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting ignoreFallDamage;
    private final ButtonSetting wallCheck;
    private final ButtonSetting requireHurt;
    private final ButtonSetting autoSprint;

    private final KeyPulse jumpPulse = new KeyPulse();
    private final KeyPulse sneakPulse = new KeyPulse();
    private final KeyPulse sprintPulse = new KeyPulse();

    private int tick;
    private int packetMotionX;
    private int packetMotionY;
    private int packetMotionZ;
    private boolean awaitingPacketResult;
    private boolean pendingHit;
    private int pendingSinceTick;
    private long lastReactionNanos;

    public VelocityLB() {
        super("VelocityLB", category.combat,
                "Jump reset from normal key input after a confirmed hit; no velocity packet edits.");

        this.registerSetting(action = new ModeSetting("Action",
                new String[]{"Jump reset", "Sneak tap", "Jump + sneak"}, JUMP_RESET));
        this.registerSetting(range = new SliderSetting("Enemy range", 4.0, 1.0, 8.0, 0.5, "blocks"));
        this.registerSetting(hitCooldown = new SliderSetting("Hit cooldown", 150, 0, 500, 25, "ms"));
        this.registerSetting(sneakHoldTicks = new SliderSetting("Sneak hold", 2, 1, 4, 1, "ticks"));
        this.registerSetting(requireSprint = new ButtonSetting("Require sprint", false,
                "Only jump-reset while vanilla sprinting is active."));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", true));
        this.registerSetting(onlyWhileMoving = new ButtonSetting("Only while moving", true));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(ignoreFallDamage = new ButtonSetting("Ignore vertical fall impulse", true,
                "Ignores velocity packets with no horizontal motion and a downward Y impulse."));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Only reacts when a nearby opponent is visible."));
        this.registerSetting(requireHurt = new ButtonSetting("Require hurt timer", true,
                "Only reset after the hurt animation starts; for servers without it, turn off."));
        this.registerSetting(autoSprint = new ButtonSetting("Auto sprint", true,
                "Holds the sprint key during the reset so the jump carries no knockback."));
    }

    @Override
    public void onEnable() {
        clearState();
    }

    @Override
    public void onDisable() {
        jumpPulse.release();
        sneakPulse.release();
        sprintPulse.release();
        clearState();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        jumpPulse.release();
        sneakPulse.release();
        sprintPulse.release();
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

        if (Math.hypot((double) packetMotionX, (double) packetMotionZ) >= MIN_HORIZONTAL_PACKET) {
            pendingHit = true;
            pendingSinceTick = tick;
        }
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;
        jumpPulse.update(tick);
        sneakPulse.update(tick);
        sprintPulse.update(tick);

        if (!pendingHit) {
            return;
        }
        if (!Utils.nullCheck()) {
            pendingHit = false;
            return;
        }

        int hitAge = tick - pendingSinceTick;
        if (hitAge > PENDING_HIT_TIMEOUT_TICKS) {
            pendingHit = false;
            return;
        }
        // The hurt timer is set on the very first hurt tick after the status packet; react on it
        // instead of waiting a couple of ticks, otherwise the knockback is already spent.
        if (requireHurt.isToggled() && mc.thePlayer.hurtTime <= 0) {
            return;
        }
        pendingHit = false;

        if (!canReact() || otherVelocityModuleEnabled()) {
            return;
        }

        long now = System.nanoTime();
        if (now - lastReactionNanos < (long) hitCooldown.getInput() * 1_000_000L) {
            return;
        }

        int selectedAction = (int) action.getInput();
        boolean doJump = selectedAction == JUMP_RESET || selectedAction == JUMP_AND_SNEAK;
        boolean doSneak = selectedAction == SNEAK_TAP || selectedAction == JUMP_AND_SNEAK;

        if (doJump && requireSprint.isToggled() && !mc.thePlayer.isSprinting()) {
            return;
        }

        boolean acted = false;
        if (doJump) {
            // A 1.8 forget-jump keeps the knockback: only a sprint-jump overwrites the horizontal
            // motion, so hold the sprint key for a few ticks around the jump.
            if (autoSprint.isToggled() && !mc.thePlayer.isSprinting()) {
                acted |= sprintPulse.press(mc.gameSettings.keyBindSprint, tick, 2);
            }
            acted |= jumpPulse.press(mc.gameSettings.keyBindJump, tick, 1);
        }
        if (doSneak) {
            acted |= sneakPulse.press(mc.gameSettings.keyBindSneak, tick, (int) sneakHoldTicks.getInput());
        }
        if (acted) {
            lastReactionNanos = now;
        }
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

    private void clearState() {
        tick = 0;
        packetMotionX = 0;
        packetMotionY = 0;
        packetMotionZ = 0;
        awaitingPacketResult = false;
        pendingHit = false;
        pendingSinceTick = 0;
        lastReactionNanos = 0L;
    }
}
