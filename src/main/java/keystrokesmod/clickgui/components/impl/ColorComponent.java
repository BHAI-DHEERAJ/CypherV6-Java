package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.clickgui.ColorPickerScreen;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.utility.render.RenderUtils;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.util.Locale;

public class ColorComponent extends Component {
    private final ColorSetting colorSetting;

    public ColorComponent(ColorSetting colorSetting, ModuleComponent moduleComponent, int o) {
        super(moduleComponent);
        this.colorSetting = colorSetting;
        this.x = moduleComponent.categoryComponent.getX() + moduleComponent.categoryComponent.gw();
        this.y = moduleComponent.categoryComponent.getY() + moduleComponent.o;
        this.o = o;
    }

    @Override
    public Setting getSetting() {
        return colorSetting;
    }

    public void render() {
        int baseX = (int) this.parent.categoryComponent.getX();
        int baseY = (int) this.parent.categoryComponent.getY() + this.o;
        int width = this.parent.categoryComponent.gw();

        if (ModuleManager.clientTheme.test.isToggled()) {
            RenderUtils.drawRoundedRectangle(baseX, baseY, baseX + width, baseY + 11, 4, Component.MODERN_ROW);
            GL11.glPushMatrix();
            GL11.glScaled(0.5D, 0.5D, 0.5D);
            getFont().drawString(
                    this.colorSetting.getName(),
                    (float) ((int) ((float) (baseX + 6) * 2.0F)),
                    (float) ((int) ((float) (baseY + 2) * 2.0F)),
                    Component.MODERN_TEXT, true
            );
            GL11.glPopMatrix();
            RenderUtils.drawRoundedRectangle(baseX + width - 24, baseY + 2, baseX + width - 8, baseY + 9, 3, this.colorSetting.getValue());
            RenderUtils.drawRoundedRectangleOutline(baseX + width - 24, baseY + 2, baseX + width - 8, baseY + 9, 3, 1, new Color(255, 255, 255, 50).getRGB());
            return;
        }

        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        getFont().drawString(
                this.colorSetting.getName() + ":",
                (float) ((int) ((float) (baseX + 4) * 2.0F)),
                (float) ((int) ((float) (baseY + 3) * 2.0F)),
                color, true
        );
        GL11.glPopMatrix();

        int swatch = width - 8;
        RenderUtils.drawRoundedRectangle(baseX + 4, baseY + 11, baseX + 4 + swatch, baseY + 15, 2, this.colorSetting.getValue());
        RenderUtils.drawRoundedRectangleOutline(baseX + 4, baseY + 11, baseX + 4 + swatch, baseY + 15, 2, 1, -1);
    }

    public void so(int n) {
        this.o = n;
    }

    public void onDrawScreen(int x, int y) {
        this.y = this.parent.categoryComponent.getY() + this.o;
        this.x = this.parent.categoryComponent.getX();
    }

    public void onClick(int x, int y, int b) {
        if (this.getSetting() != null && !this.getSetting().isVisible()) {
            return;
        }

        if (isHover(x, y) && b == 0 && this.parent.po) {
            Client.mc.displayGuiScreen(new ColorPickerScreen(this.colorSetting, this.parent.mod));
        }
    }

    public static String toHex(int argb) {
        return String.format(Locale.ROOT, "#%08X", argb);
    }

    public static Color toColor(int argb) {
        return new Color(argb, true);
    }
}