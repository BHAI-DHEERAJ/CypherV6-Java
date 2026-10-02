package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.EntityLivingBase;

import java.awt.Color;

/** Cycles hue over time. The per-entity offset is derived from the entity id so nearby targets are not all one colour. */
public class EspRainbowColorMode extends EspColorMode {
    private final SliderSetting speed;
    private final SliderSetting alpha;

    public EspRainbowColorMode(ESP parent) {
        super("Rainbow", parent);
        this.registerSetting(speed = new SliderSetting("Speed", 2.0, 0.1, 20.0, 0.1));
        this.registerSetting(alpha = new SliderSetting("Alpha", 200, 10, 255, 5, "%"));
    }

    @Override
    public int getColor(EntityLivingBase entity) {
        int rgb = Utils.getChroma((long) (speed.getInput() * 1000L), entity.getEntityId() * 250L);
        int a = (int) Math.round(Math.max(0.0, Math.min(100.0, alpha.getInput())) / 100.0 * 255.0);

        return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, a).getRGB();
    }
}