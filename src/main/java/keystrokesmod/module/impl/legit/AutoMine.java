package keystrokesmod.module.impl.legit;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;

public class AutoMine extends Module {

    private final SliderSetting maxReach;
    private final ButtonSetting lockTarget;
    private final ButtonSetting requireSneak;

    private BlockPos locked;
    private boolean holding;

    public AutoMine() {
        super("AutoMine", category.player,
                "Keeps mining the block you are looking at.");

        this.registerSetting(maxReach = new SliderSetting("Max reach", 4.5, 1.0, 6.0, 0.1));
        this.registerSetting(lockTarget = new ButtonSetting("Lock target", false,
                "Keep mining the same block until it breaks, even if you look away"));
        this.registerSetting(requireSneak = new ButtonSetting("Require sneak", false,
                "Only mine while holding sneak"));
    }

    @Override
    public void onDisable() {
        release();
        this.locked = null;
    }

    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            release();
            this.locked = null;
            return;
        }

        if (requireSneak.isToggled() && !mc.gameSettings.keyBindSneak.isKeyDown()) {
            release();
            this.locked = null;
            return;
        }

        // Turning "Lock target" off has to drop the current lock, otherwise the old
        // block keeps being mined even though the setting says it should not be.
        if (!lockTarget.isToggled()) {
            this.locked = null;
        }

        if (this.locked != null) {
            if (mc.thePlayer.getDistanceSq(this.locked)
                    > Math.pow(maxReach.getInput(), 2.0)) {

                // Walked out of range: drop the lock rather than mining into the floor.
                release();
                this.locked = null;
            } else if (!mc.theWorld.isAirBlock(this.locked)) {
                press();
                return;
            } else {
                // Block broke (or was replaced with air): unlock and re-acquire.
                release();
                this.locked = null;
            }
        }

        BlockPos target = lookedAtBlock();

        if (target == null) {
            release();
            return;
        }

        if (lockTarget.isToggled()) {
            this.locked = target;
        }

        press();
    }

    private BlockPos lookedAtBlock() {
        MovingObjectPosition hit = mc.objectMouseOver;

        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }

        if (mc.thePlayer.getDistanceSq(hit.getBlockPos()) > Math.pow(maxReach.getInput(), 2.0)) {
            return null;
        }

        return hit.getBlockPos();
    }

    private void press() {
        Utils.setMouseButtonState(0, true);
        this.holding = true;
    }

    private void release() {
        if (this.holding) {
            Utils.setMouseButtonState(0, false);
            this.holding = false;
        }
    }
}