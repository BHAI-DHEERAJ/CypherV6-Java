package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.player.PostVelocityEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.TimeUnit;

/**
 * Second knock-back module, deliberately built from the opposite idea to {@link VelocityLB}.
 * Instead of reacting with jump / sprint / sneak, this one reads the motion the server just
 * applied and drives the player against it: turn to face back into the knock-back and press the
 * strafe key that opposes it.
 *
 * <p>Why that works in vanilla: every tick the client runs friction and then adds
 * {@code moveForward * 0.98 * 0.1 * speed} and {@code moveStrafe * 0.98 * 0.1 * speed} along the
 * rotated yaw. Those accelerations are the only thing standing between a hit and a full shove, so
 * pointing them at the incoming motion eats part of it. It is input only - no packet is cancelled,
 * nothing is scaled, and the motion the server sent is applied untouched.</p>
 *
 * <p>Turn rate is clamped and every wait is randomised, because an instant 180 snap on every hit is
 * exactly the kind of signature that gets flagged. Lower {@code Chance} and widen the delay window
 * if the server is strict.</p>
 */
public class VelocityNew extends Module {

    private static final int FACE = 0;
    private static final int STRAFE = 1;
    private static final int AD = 2;
    private static final int W_TAP = 3;
    private static final int SNEAK = 4;
    private static final int COMBINED = 5;

    private final ModeSetting mode;
    private final SliderSetting range;
    private final SliderSetting chance;
    private final SliderSetting minDelay;
    private final SliderSetting maxDelay;
    private final SliderSetting maxTurn;
    private final SliderSetting holdTime;
    private final ButtonSetting onlyOnGround;
    private final ButtonSetting ignoreLiquid;
    private final ButtonSetting wallCheck;
    private final ButtonSetting restoreYaw;

    private long lastReact;
    private boolean keyHeld;
    private KeyBinding heldKey;
    private boolean keyWasDown;

    public VelocityNew() {
        super("VelocityNew", category.legit, "Faces and strafes against incoming knock-back using input only.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Face it", "Counter strafe", "AD", "W tap", "Sneak", "Combined"}, 5));
        this.registerSetting(range = new SliderSetting("Enemy range", 6, 1, 16, 0.5, "blocks"));
        this.registerSetting(chance = new SliderSetting("Chance", 70, 0, 100, 1, "%"));
        this.registerSetting(minDelay = new SliderSetting("Min delay", 0, 0, 120, 1, "ms"));
        this.registerSetting(maxDelay = new SliderSetting("Max delay", 40, 0, 200, 1, "ms"));
        this.registerSetting(maxTurn = new SliderSetting("Max turn", 180, 5, 180, 5, "degrees"));
        this.registerSetting(holdTime = new SliderSetting("Hold time", 60, 20, 400, 10, "ms"));
        this.registerSetting(onlyOnGround = new ButtonSetting("Only on ground", false));
        this.registerSetting(ignoreLiquid = new ButtonSetting("Ignore liquid", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", false, "Only reacts when the enemy is visible."));
        this.registerSetting(restoreYaw = new ButtonSetting("Restore yaw", false, "Turns back to the original yaw afterwards."));
    }

    @Override
    public void onDisable() {
        releaseKey();
        this.lastReact = 0L;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minDelay, maxDelay);
    }

    @Override
    public String getInfo() {
        return mode.getSelected() + " " + (int) chance.getInput() + "%";
    }

    @EventListener
    public void onPostVelocity(@NotNull PostVelocityEvent event) {
        if (!canReact()) {
            return;
        }

        double motionX = mc.thePlayer.motionX;
        double motionZ = mc.thePlayer.motionZ;

        if (Math.sqrt(motionX * motionX + motionZ * motionZ) < 0.05) {
            return;
        }

        this.lastReact = System.currentTimeMillis();

boolean doFace = mode.getInput() == FACE || mode.getInput() == COMBINED;
        boolean doStrafe = mode.getInput() == STRAFE || mode.getInput() == COMBINED;
        boolean doAd = mode.getInput() == AD || mode.getInput() == COMBINED;
        boolean doTap = mode.getInput() == W_TAP;
        boolean doSneak = mode.getInput() == SNEAK || mode.getInput() == COMBINED;

        float originalYaw = mc.thePlayer.rotationYaw;
        long delay = (long) (Math.random() * (maxDelay.getInput() - minDelay.getInput()) + minDelay.getInput());

        Client.getExecutor().schedule(() -> {
            if (!Utils.nullCheck() || mc.currentScreen != null) {
                return;
            }
            mc.addScheduledTask(() -> apply(motionX, motionZ, doFace, doStrafe, doAd, doTap, doSneak, originalYaw));
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void apply(double motionX, double motionZ, boolean doFace, boolean doStrafe, boolean doAd,
                       boolean doTap, boolean doSneak, float originalYaw) {
        if (!Utils.nullCheck()) {
            return;
        }

        if (doFace) {
            turnInto(motionX, motionZ);
        }

        if (doAd) {
            playAd(motionX, motionZ);
        } else if (doStrafe) {
            holdKey(opposingStrafeKey(motionX, motionZ));
        } else if (doTap) {
            holdKey(mc.gameSettings.keyBindForward);
        }

        if (doSneak) {
            holdKey(mc.gameSettings.keyBindSneak);
        }

        if (restoreYaw.isToggled() && !doFace) {
            mc.thePlayer.rotationYaw = originalYaw;
        }
    }

    /**
     * Yaw points at {@code (-sin, cos)}, so the yaw that looks back along {@code (-motionX, -motionZ)}
     * is {@code atan2(motionX, -motionZ)}. The turn is clamped to {@link #maxTurn} so the player
     * never snaps around in a single hit.
     */
    private void turnInto(double motionX, double motionZ) {
        float target = (float) Math.toDegrees(Math.atan2(motionX, -motionZ));
        float turn = clamp(shortestDelta(mc.thePlayer.rotationYaw, target), maxTurn.getInput());
        mc.thePlayer.rotationYaw = mc.thePlayer.rotationYaw + turn;
        mc.thePlayer.prevRotationYaw = mc.thePlayer.rotationYaw;
    }

    /**
     * Picks the strafe key whose acceleration points against the knock-back: the movement vector
     * for yaw is {@code (-sin yaw, cos yaw)}, strafing right adds it and strafing left subtracts it,
     * so whichever sign lines up with {@code -motion} is the one to hold.
     */
    private KeyBinding opposingStrafeKey(double motionX, double motionZ) {
        double yaw = Math.toRadians(mc.thePlayer.rotationYaw);
        double forwardX = -Math.sin(yaw);
        double forwardZ = Math.cos(yaw);

        double dot = (-motionX) * forwardX + (-motionZ) * forwardZ;

        return dot >= 0 ? mc.gameSettings.keyBindRight : mc.gameSettings.keyBindLeft;
    }

    private void holdKey(KeyBinding key) {
        releaseKey();

        this.heldKey = key;
        this.keyHeld = true;
        this.keyWasDown = key.isKeyDown();
        KeyBinding.setKeyBindState(key.getKeyCode(), true);
        KeyBinding.onTick(key.getKeyCode());

        Client.getExecutor().schedule(() -> mc.addScheduledTask(this::releaseKey), (long) holdTime.getInput(), TimeUnit.MILLISECONDS);
    }

    /**
     * Taps {@code A} then {@code D}, or {@code D} then {@code A}, starting with whichever key
     * opposes the knock-back. Two strafe accelerations in opposing directions cancel the
     * sideways component out faster than holding one, and the shuffle reads like a normal
     * strafe correction rather than a single held key.
     */
    private void playAd(double motionX, double motionZ) {
        KeyBinding against = opposingStrafeKey(motionX, motionZ);
        KeyBinding with = against == mc.gameSettings.keyBindLeft
                ? mc.gameSettings.keyBindRight
                : mc.gameSettings.keyBindLeft;

        long step = Math.max(10L, (long) holdTime.getInput() / 2L);

        tap(against, step);
        Client.getExecutor().schedule(() -> {
            if (!Utils.nullCheck()) {
                mc.addScheduledTask(() -> tap(with, step));
            }
        }, step, TimeUnit.MILLISECONDS);
    }

    /** Presses a key for {@code ms} and releases it again, restoring whatever state it was in. */
    private void tap(KeyBinding key, long ms) {
        boolean wasDown = key.isKeyDown();

        KeyBinding.setKeyBindState(key.getKeyCode(), true);
        KeyBinding.onTick(key.getKeyCode());

        Client.getExecutor().schedule(() -> mc.addScheduledTask(() -> {
            if (key.isKeyDown() && !wasDown) {
                KeyBinding.setKeyBindState(key.getKeyCode(), false);
                KeyBinding.onTick(key.getKeyCode());
            }
        }), ms, TimeUnit.MILLISECONDS);
    }

    private void releaseKey() {
        if (!keyHeld || heldKey == null) {
            return;
        }
        keyHeld = false;
        KeyBinding.setKeyBindState(heldKey.getKeyCode(), keyWasDown);
        KeyBinding.onTick(heldKey.getKeyCode());
        heldKey = null;
    }

    private boolean canReact() {
        long now = System.currentTimeMillis();

        if (now - this.lastReact < 120L) {
            return false;
        }
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return false;
        }
        if (ignoreLiquid.isToggled() && Utils.inLiquid()) {
            return false;
        }
        if (onlyOnGround.isToggled() && !mc.thePlayer.onGround) {
            return false;
        }
        if (chance.getInput() < 100 && Math.random() * 100 > chance.getInput()) {
            return false;
        }
        return enemyNearby(range.getInput());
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

    /** Signed shortest rotation from one yaw to another, in degrees, within -180..180. */
    private static float shortestDelta(float from, float to) {
        float delta = (to - from) % 360.0F;

        if (delta >= 180.0F) {
            delta -= 360.0F;
        }
        if (delta < -180.0F) {
            delta += 360.0F;
        }
        return delta;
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