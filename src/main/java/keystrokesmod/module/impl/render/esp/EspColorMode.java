package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.SubMode;
import net.minecraft.entity.EntityLivingBase;

/** Base for the colour rules: distance, health, a flat colour or rainbow. */
public abstract class EspColorMode extends SubMode<ESP> {

    public EspColorMode(String name, ESP parent) {
        super(name, parent);
    }

    public abstract int getColor(EntityLivingBase entity);

    protected ESP esp() {
        return parent;
    }

    protected static int alphaOf(ColorSetting setting) {
        return (setting.getValue() >> 24) & 255;
    }
}