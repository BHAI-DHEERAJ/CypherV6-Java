package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import net.minecraft.entity.EntityLivingBase;

import java.awt.Color;

/** Green at full health down to red at zero, so a target's condition is readable at a glance. */
public class EspHealthColorMode extends EspColorMode {

    public EspHealthColorMode(ESP parent) {
        super("Health", parent);
    }

    @Override
    public int getColor(EntityLivingBase entity) {
        float health = entity.getHealth() / entity.getMaxHealth();
        int green = (int) (255 * Math.max(0.0F, Math.min(1.0F, health)));

        return new Color(255, green, 0, 200).getRGB();
    }
}