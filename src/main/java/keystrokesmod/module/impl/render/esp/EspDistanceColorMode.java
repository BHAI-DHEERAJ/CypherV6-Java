package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import net.minecraft.entity.EntityLivingBase;

import java.awt.Color;

/**
 * Hue mapped onto distance: green up close, red at the configured maximum. Both ends are user
 * colours so the ramp can match a server's colour scheme instead of always being green-to-red.
 */
public class EspDistanceColorMode extends EspColorMode {
    private final ColorSetting nearColor;
    private final ColorSetting farColor;
    private final SliderSetting range;

    public EspDistanceColorMode(ESP parent) {
        super("Distance", parent);
        this.registerSetting(nearColor = new ColorSetting("Near", new Color(0, 255, 0, 160).getRGB()));
        this.registerSetting(farColor = new ColorSetting("Far", new Color(255, 0, 0, 160).getRGB()));
        this.registerSetting(range = new SliderSetting("Range", 128.0, 1.0, 512.0, 1.0, "blocks"));
    }

    @Override
    public int getColor(EntityLivingBase entity) {
        double distance = Math.min(entity.getDistanceToEntity(mc.thePlayer), range.getInput());
        float t = (float) (distance / range.getInput());

        int near = nearColor.getValue();
        int far = farColor.getValue();

        int r = Math.round(((far >> 16) & 255) * t + ((near >> 16) & 255) * (1 - t));
        int g = Math.round(((far >> 8) & 255) * t + ((near >> 8) & 255) * (1 - t));
        int b = Math.round((far & 255) * t + (near & 255) * (1 - t));
        int a = Math.round(((far >> 24) & 255) * t + ((near >> 24) & 255) * (1 - t));

        return new Color(r, g, b, a).getRGB();
    }
}