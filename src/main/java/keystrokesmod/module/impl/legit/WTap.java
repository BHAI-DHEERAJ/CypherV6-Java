package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.player.PreAttackEvent;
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

/**
 * Classic PvP W-tap, performed with nothing but key state.
 *
 * <p>Vanilla only hands out the sprint knock-back bonus while {@code isSprinting()} is true, and the
 * client pushes that flag from the forward key. So letting go of W for a few milliseconds after a
 * hit and pressing it again re-sends the sprint state and lines the next attack up with the bonus.
 * Players do this by hand, which is exactly why it is treated as legitimate.</p>
 *
 * <p>The follow-up strafe is the second half of the real technique: after the tap you flick away
 * with A or D so the enemy lands behind you instead of eating your momentum. Both parts run through
 * {@link KeyBinding#setKeyBindState} on a randomised schedule, no packet is touched, and every
 * release restores whatever state the key was already in.</p>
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

    private boolean forwardHeld;
    private boolean forwardWasDown;
    private boolean strafeHeld;
    private KeyBinding strafeKey;
    private boolean strafeWasDown;

    public WTap() {
        super("WTap", category.combat, "Releases and re-presses W after a hit to re-apply the sprint state, optionally flicking sideways.");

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
    }

    @Override
    public void onDisable() {
        releaseForward();
        releaseStrafe();
    }

    @Override
    public String getInfo() {
        return mode.getSelected() + " " + (int) holdTime.getInput() + "ms";
    }

    @EventListener
    public void onAttack(@NotNull PreAttackEvent event) {
        if (!canReact(event.getEntity())) {
            return;
        }

        Entity target = event.getEntity();
        boolean doStrafe = mode.getInput() == W_STRAFE || mode.getInput() == COMBO;
        boolean doSTap = mode.getInput() == S_TAP;
        boolean doWTap = !doSTap;

        if (faceTarget.isToggled()) {
            face(target);
        }

        releaseForward();
        releaseStrafe();

        long hold = (long) holdTime.getInput();
        long strafeWait = (long) strafeDelay.getInput();

        if (doWTap) {
            releaseForward();

            // Re-press W after the window closes: the client sees the sprint flag drop and rise again.
            Client.getExecutor().schedule(() -> {
                if (Utils.nullCheck()) {
                    return;
                }
                mc.addScheduledTask(() -> {
                    pressForward();
                    if (doStrafe) {
                        scheduleStrafe(target, strafeWait);
                    }
                });
            }, hold, TimeUnit.MILLISECONDS);
        }

        if (doSTap) {
            tap(mc.gameSettings.keyBindBack, hold);
            Client.getExecutor().schedule(() -> {
                if (Utils.nullCheck()) {
                    return;
                }
                mc.addScheduledTask(() -> {
                    pressForward();
                    if (doStrafe) {
                        scheduleStrafe(target, strafeWait);
                    }
                });
            }, hold, TimeUnit.MILLISECONDS);
        }
    }

    private void scheduleStrafe(Entity target, long delay) {
        Client.getExecutor().schedule(() -> {
            if (!Utils.nullCheck() || mc.currentScreen != null) {
                return;
            }
            mc.addScheduledTask(() -> {
                releaseStrafe();

                this.strafeKey = awayStrafeKey(target);
                this.strafeWasDown = strafeKey.isKeyDown();
                this.strafeHeld = true;
                KeyBinding.setKeyBindState(strafeKey.getKeyCode(), true);
                KeyBinding.onTick(strafeKey.getKeyCode());

                Client.getExecutor().schedule(() -> mc.addScheduledTask(this::releaseStrafe), (long) strafeHold.getInput(), TimeUnit.MILLISECONDS);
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
        float targetYaw = (float) Math.toDegrees(Math.atan2(dx, dz));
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

    private void pressForward() {
        this.forwardHeld = true;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), true);
        KeyBinding.onTick(mc.gameSettings.keyBindForward.getKeyCode());
    }

    private void releaseForward() {
        KeyBinding key = mc.gameSettings.keyBindForward;

        if (!forwardHeld) {
            this.forwardWasDown = key.isKeyDown();
        }
        this.forwardHeld = true;
        KeyBinding.setKeyBindState(key.getKeyCode(), false);
        KeyBinding.onTick(key.getKeyCode());
    }

    private void releaseStrafe() {
        if (!strafeHeld || strafeKey == null) {
            return;
        }
        strafeHeld = false;
        KeyBinding.setKeyBindState(strafeKey.getKeyCode(), strafeWasDown);
        KeyBinding.onTick(strafeKey.getKeyCode());
        strafeKey = null;
    }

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
        return chance.getInput() >= 100 || Math.random() * 100 <= chance.getInput();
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