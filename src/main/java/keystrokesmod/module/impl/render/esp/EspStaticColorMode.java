package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ColorSetting;
import net.minecraft.entity.EntityLivingBase;

import java.awt.Color;

/** Flat colour, with the alpha from the setting respected so a dim ESP stays dim. */
public class EspStaticColorMode extends EspColorMode {
    private final ColorSetting color;

    public EspStaticColorMode(ESP parent) {
        super("Static", parent);
        this.registerSetting(color = new ColorSetting("Color", new Color(255, 255, 255, 100).getRGB()));
    }

    @Override
    public int getColor(EntityLivingBase entity) {
        return color.getValue();
    }
}