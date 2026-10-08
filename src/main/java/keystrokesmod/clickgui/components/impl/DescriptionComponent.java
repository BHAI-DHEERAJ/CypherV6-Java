package keystrokesmod.clickgui.components.impl;

import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;

public class DescriptionComponent extends Component {
    private final DescriptionSetting desc;

    @Nullable
    @Override
    public Setting getSetting() {
        return desc;
    }

    public DescriptionComponent(DescriptionSetting desc, ModuleComponent b, int o) {
        super(b);
        this.desc = desc;
        this.x = b.categoryComponent.getX() + b.categoryComponent.gw();
        this.y = b.categoryComponent.getY() + b.o;
        this.o = o;
    }

    public void render() {
        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        if (ModuleManager.clientTheme.test.isToggled()) {
            int x = this.parent.categoryComponent.getX();
            int y = this.parent.categoryComponent.getY() + this.o;
            int gw = this.parent.categoryComponent.gw();
            RenderUtils.drawRoundedRectangle(x, y, x + gw, y + 10, 4, Component.MODERN_ROW);
            getFont().drawString(this.desc.getPrettyDesc(), (float) ((x + 6) * 2), (float) ((y + 2) * 2), Component.MODERN_VALUE, true);
        } else {
            getFont().drawString(this.desc.getPrettyDesc(), (float) ((this.parent.categoryComponent.getX() + 4) * 2), (float) ((this.parent.categoryComponent.getY() + this.o + 4) * 2), Gui.getColor(), true);
        }
        GL11.glPopMatrix();
    }

    public void so(int n) {
        this.o = n;
    }
}
