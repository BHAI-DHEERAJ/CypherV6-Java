package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;

public class RightSpamLB extends Module {
    private final SliderSetting minCps;
    private final SliderSetting maxCps;

    private long nextClick;

    public RightSpamLB() {
        super("RightSpamLB", category.legit, "Spam right clicks with humanized timing.");
        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 20, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 20, 1));
    }

    @Override
    public void onDisable() {
        nextClick = 0;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
    }

    @EventListener
    public void onPreMotion(PreMotionEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.isDead || !mc.inGameHasFocus) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextClick) {
            return;
        }

        // BowAim holds this same key down while drawing. Tapping it mid draw would cancel the draw
        // and fire on our behalf, so leave it alone until the bow is released.
        if (BowAim.isUsingUseKey()) {
            return;
        }

        double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());
        Utils.sendClick(1, true);
        Utils.sendClick(1, false);
        nextClick = now + Math.max(1L, Math.round(1000.0 / cps));
    }
}
