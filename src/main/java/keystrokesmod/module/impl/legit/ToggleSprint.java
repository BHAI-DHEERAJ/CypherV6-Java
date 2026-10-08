package keystrokesmod.module.impl.legit;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.potion.Potion;
import net.minecraft.util.MovementInput;
import org.jetbrains.annotations.NotNull;

/**
 * Always sprint.
 *
 * <p>Holds the sprint keybind down instead of only poking the local sprint flag.
 * Vanilla clears {@code isSprinting} on its own whenever it thinks you should not
 * be sprinting, so a bare {@code setSprinting(true)} gets undone a tick later.
 * Driving the key makes the vanilla sprint path agree with us, and the motion
 * event forwards the state so the server gets the action packet too.</p>
 */
public class ToggleSprint extends Module {

    private final ButtonSetting onlyForward;
    private final ButtonSetting whileSneaking;
    private final ButtonSetting whileUsingItem;
    private final ButtonSetting whileBlinded;
    private final ButtonSetting whileInAir;

    private boolean holding;
    private boolean wasDown;

    public ToggleSprint() {
        super("ToggleSprint", category.movement,
                "Always sprints while you move. Holds the sprint key so vanilla keeps the state.");

        this.registerSetting(onlyForward = new ButtonSetting("Only forward", true,
                "Require full forward input, like vanilla sprint does."));
        this.registerSetting(whileSneaking = new ButtonSetting("While sneaking", false,
                "Keep sprinting even when sneak is held."));
        this.registerSetting(whileUsingItem = new ButtonSetting("While using item", false,
                "Keep sprinting while eating, drinking or using a block item."));
        this.registerSetting(whileBlinded = new ButtonSetting("While blinded", false,
                "Keep sprinting with the blindness effect."));
        this.registerSetting(whileInAir = new ButtonSetting("While in air", false,
                "Keep sprinting after jumping."));
    }

    @Override
    public void onDisable() {
        release();
    }

    @Override
    public String getInfo() {
        return this.holding ? "on" : null;
    }

    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        if (!Utils.nullCheck()) {
            release();
            return;
        }

        if (shouldSprint()) {
            press();
        } else {
            release();
        }
    }

    @EventListener
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (!Utils.nullCheck() || !shouldSprint()) {
            return;
        }

        // local flag plus the packet flag, so the server is told as well
        mc.thePlayer.setSprinting(true);
        event.setSprinting(true);
    }

    private boolean shouldSprint() {
        MovementInput input = mc.thePlayer.movementInput;

        if (input.moveForward <= 0.0F && input.moveStrafe <= 0.0F) {
            return false;
        }

        if (onlyForward.isToggled() && input.moveForward < 0.8F) {
            return false;
        }

        if (!whileInAir.isToggled() && !mc.thePlayer.onGround
                && !mc.thePlayer.capabilities.allowFlying) {
            return false;
        }

        if (mc.thePlayer.isSneaking() && !whileSneaking.isToggled()) {
            return false;
        }

        if (mc.thePlayer.isUsingItem() && !whileUsingItem.isToggled()) {
            return false;
        }

        return !mc.thePlayer.isPotionActive(Potion.blindness) || whileBlinded.isToggled();
    }

    private void press() {
        int key = mc.gameSettings.keyBindSprint.getKeyCode();

        if (!this.holding) {
            this.holding = true;
            this.wasDown = mc.gameSettings.keyBindSprint.isKeyDown();
        }

        KeyBinding.setKeyBindState(key, true);
        KeyBinding.onTick(key);
    }

    private void release() {
        if (!this.holding) {
            return;
        }

        this.holding = false;

        int key = mc.gameSettings.keyBindSprint.getKeyCode();

        KeyBinding.setKeyBindState(key, this.wasDown);
        KeyBinding.onTick(key);

        if (!this.wasDown) {
            mc.thePlayer.setSprinting(false);
        }
    }
}