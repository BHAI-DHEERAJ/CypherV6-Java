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
    private final ButtonSetting releaseOwnKeys;

    private final KeyCombo counterPulse = new KeyCombo();
    private final CounterKeys counterKeys;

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

        this.counterKeys = new CounterKeys(mc.gameSettings);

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
        this.registerSetting(releaseOwnKeys = new ButtonSetting("Release own keys", true,
                "Takes over the movement key that points the wrong way instead of giving up.\n" +
                        "Off leaves your own input alone and skips the counter whenever it would conflict," +
                        " which is what the old behaviour did."));
    }

    @Override
    public void onEnable() {
        clearState();
    }

    @Override
    public void onDisable() {
        counterPulse.release();
        clearState();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        counterPulse.release();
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
        counterPulse.update(tick);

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

        KeyBinding[] keys = chooseCounterInput();
        if (keys.length > 0 && counterPulse.press(tick, (int) inputHoldTicks.getInput(), keys)) {
            lastReactionNanos = now;
        }
    }

    /**
     * The keys to hold so the movement input fights the impulse.
     *
     * <p>Two changes from the one-axis version this replaces. The counter direction is now resolved with
     * {@link CounterKeys}, which can return two adjacent keys and therefore eight directions rather than
     * four — the worst-case error drops from 45 to 22.5 degrees, and a diagonal hit is no longer the case
     * that fails. And the collision with the player's own input is handled rather than avoided: the old
     * code bailed out whenever the relevant axis was already pressed, which on a movement axis is most of
     * the time and always when the pressed key was the wrong way. With {@code Release own keys} on, the
     * keys are taken over for the hold and put back afterwards by the pulse.</p>
     */
    private KeyBinding[] chooseCounterInput() {
        double magnitude = Math.hypot(packetMotionX, packetMotionZ);
        if (magnitude < MIN_HORIZONTAL_PACKET) {
            return new KeyBinding[0];
        }

        if (!releaseOwnKeys.isToggled()
                && (mc.gameSettings.keyBindLeft.isKeyDown() || mc.gameSettings.keyBindRight.isKeyDown())
                && (mc.gameSettings.keyBindForward.isKeyDown() || mc.gameSettings.keyBindBack.isKeyDown())) {
            // Both axes already in use: there is no key left that would not fight the player.
            return new KeyBinding[0];
        }

        float yaw = RotationHandler.getMovementYaw(mc.thePlayer);

        if ((int) control.getInput() == COUNTER_STRAFE) {
            // Strafe only: keep the player's forward intent and answer purely on the sideways axis.
            double radians = Math.toRadians(yaw);
            double leftX = Math.cos(radians);
            double leftZ = Math.sin(radians);
            double projection = -packetMotionX * leftX + -packetMotionZ * leftZ;

            // Below a tenth of the impulse the sideways component is noise, and forcing a sideways key
            // there would fight the axis that does matter.
            if (Math.abs(projection) < magnitude * 0.1D) {
                return new KeyBinding[0];
            }

            return new KeyBinding[]{
                    projection > 0.0D ? mc.gameSettings.keyBindLeft : mc.gameSettings.keyBindRight
            };
        }

        return counterKeys.solve(packetMotionX, packetMotionZ, yaw);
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
