package keystrokesmod.module.impl.legit;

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

/**
 * Momentum-aware counter-input. It chooses a normal movement key from the horizontal velocity
 * packet and current view direction, without turning the camera or changing the received motion.
 */
public class VelocityNew extends Module {
    private static final double MIN_HORIZONTAL_PACKET = 160.0D;
    private static final int COUNTER_STRAFE = 0;
    private static final int COUNTER_MOVE = 1;

    private final ModeSetting control;
    private final SliderSetting range;
    private final SliderSetting hitCooldown;
    private final SliderSetting inputHoldTicks;
    private final ButtonSetting onlyWhileMoving;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting ignoreFallDamage;
    private final ButtonSetting wallCheck;

    private final KeyPulse movementPulse = new KeyPulse();

    private int tick;
    private int packetMotionX;
    private int packetMotionY;
    private int packetMotionZ;
    private boolean awaitingPacketResult;
    private boolean pendingHit;
    private long lastReactionNanos;

    public VelocityNew() {
        super("VelocityNew", category.combat,
                "Counter-strafes with a short normal movement-key input; no camera snap or packet edits.");

        this.registerSetting(control = new ModeSetting("Control",
                new String[]{"Counter strafe", "Counter move"}, COUNTER_STRAFE));
        this.registerSetting(range = new SliderSetting("Enemy range", 6.0, 1.0, 16.0, 0.5, "blocks"));
        this.registerSetting(hitCooldown = new SliderSetting("Hit cooldown", 125, 0, 500, 25, "ms"));
        this.registerSetting(inputHoldTicks = new SliderSetting("Input hold", 1, 1, 4, 1, "ticks"));
        this.registerSetting(onlyWhileMoving = new ButtonSetting("Only while moving", true,
                "Do not create movement input while standing still."));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", false));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(ignoreFallDamage = new ButtonSetting("Ignore vertical fall impulse", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Only reacts when a nearby opponent is visible."));
    }

    @Override
    public void onEnable() {
        clearState();
    }

    @Override
    public void onDisable() {
        movementPulse.release();
        clearState();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        movementPulse.release();
        clearState();
    }

    @Override
    public String getInfo() {
        return control.getSelected();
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
        }
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;
        movementPulse.update(tick);

        if (!pendingHit) {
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

        KeyBinding counterInput = chooseCounterInput();
        if (counterInput != null && movementPulse.press(counterInput, tick, (int) inputHoldTicks.getInput())) {
            lastReactionNanos = now;
        }
    }

    private KeyBinding chooseCounterInput() {
        double impulseX = packetMotionX;
        double impulseZ = packetMotionZ;
        double magnitude = Math.hypot(impulseX, impulseZ);
        if (magnitude < MIN_HORIZONTAL_PACKET) {
            return null;
        }

        double yaw = Math.toRadians(RotationHandler.getMovementYaw(mc.thePlayer));
        double forwardX = -Math.sin(yaw);
        double forwardZ = Math.cos(yaw);
        // Positive strafe input is left in 1.8: (cos(yaw), sin(yaw)).
        double leftX = Math.cos(yaw);
        double leftZ = Math.sin(yaw);
        double counterX = -impulseX;
        double counterZ = -impulseZ;
        double forwardProjection = counterX * forwardX + counterZ * forwardZ;
        double leftProjection = counterX * leftX + counterZ * leftZ;

        if ((int) control.getInput() == COUNTER_STRAFE) {
            if (Math.abs(leftProjection) < magnitude * 0.1D
                    || isAxisInUse(mc.gameSettings.keyBindLeft, mc.gameSettings.keyBindRight)) {
                return null;
            }
            return leftProjection > 0.0D
                    ? mc.gameSettings.keyBindLeft
                    : mc.gameSettings.keyBindRight;
        }

        if (Math.abs(forwardProjection) >= Math.abs(leftProjection)) {
            if (isAxisInUse(mc.gameSettings.keyBindForward, mc.gameSettings.keyBindBack)) {
                return null;
            }
            return forwardProjection > 0.0D
                    ? mc.gameSettings.keyBindForward
                    : mc.gameSettings.keyBindBack;
        }

        if (isAxisInUse(mc.gameSettings.keyBindLeft, mc.gameSettings.keyBindRight)) {
            return null;
        }
        return leftProjection > 0.0D
                ? mc.gameSettings.keyBindLeft
                : mc.gameSettings.keyBindRight;
    }

    private boolean isAxisInUse(KeyBinding positive, KeyBinding negative) {
        return positive.isKeyDown() || negative.isKeyDown();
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
            if (module != this && module.isEnabled() && "VelocityLB".equals(module.getName())) {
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
        lastReactionNanos = 0L;
    }
}
