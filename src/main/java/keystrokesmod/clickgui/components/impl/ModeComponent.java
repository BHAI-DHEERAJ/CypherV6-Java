package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.utility.render.RenderUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

public class ModeComponent extends Component {
    private final ModeSetting ModeSetting;
    private boolean hovering;

    public ModeComponent(ModeSetting ModeSetting, ModuleComponent moduleComponent, int o) {
        super(moduleComponent);
        this.ModeSetting = ModeSetting;
        this.x = moduleComponent.categoryComponent.getX() + moduleComponent.categoryComponent.gw();
        this.y = moduleComponent.categoryComponent.getY() + moduleComponent.o;
        this.o = o;
    }

    @Override
    public Setting getSetting() {
        return ModeSetting;
    }

    public void render() {
        if (ModuleManager.clientTheme.test.isToggled()) {
            renderModern();
            return;
        }
        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);

        String value = this.ModeSetting.getPrettyOptions()[(int) this.ModeSetting.getInput()];
        getFont().drawString(
                this.ModeSetting.getPrettyName() + ": " + value,
                (float) ((int) ((float) (this.parent.categoryComponent.getX() + 4) * 2.0F)),
                (float) ((int) ((float) (this.parent.categoryComponent.getY() + this.o + 3) * 2.0F)),
                color, true
        );

        GL11.glPopMatrix();
    }

    private void renderModern() {
        int x = this.parent.categoryComponent.getX();
        int y = this.parent.categoryComponent.getY() + this.o;
        int gw = this.parent.categoryComponent.gw();

        RenderUtils.drawRoundedRectangle(x, y, x + gw, y + 11, 4, hovering ? Component.MODERN_ROW_HOVER : Component.MODERN_ROW);

        String value = this.ModeSetting.getPrettyOptions()[(int) this.ModeSetting.getInput()];
        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        getFont().drawString(this.ModeSetting.getPrettyName(), (float) ((int) ((float) (x + 6) * 2.0F)), (float) ((int) ((float) (y + 2) * 2.0F)), Component.MODERN_TEXT, false);
        double rightX = (x + gw - 6) * 2 - getFont().width(value);
        getFont().drawString(value, rightX, (float) ((int) ((float) (y + 2) * 2.0F)), hovering ? RenderUtils.setAlpha(Gui.getColor(), 1) : Component.MODERN_VALUE, false);
        GL11.glPopMatrix();
    }

    public void so(int n) {
        this.o = n;
    }

    public void onDrawScreen(int x, int y) {
        this.y = this.parent.categoryComponent.getY() + this.o;
        this.x = this.parent.categoryComponent.getX();
        this.hovering = isHover(x, y);
    }

    public void onClick(int x, int y, int b) {
        if (this.getSetting() != null && !this.getSetting().isVisible()) return;

        if (isHover(x, y) && this.parent.po) {
            changeValue(b, Keyboard.isKeyDown(Client.mc.gameSettings.keyBindSneak.getKeyCode()));
            parent.categoryComponent.render();
        }
    }

    private void changeValue(int b, boolean reserve) {
        boolean next;
        switch (b) {
            case 0:
                next = true;
                break;
            case 1:
                next = false;
                break;
            default:
                return;
        }

        if (reserve)
            next = !next;

        if (next) {
            this.ModeSetting.nextValue();
        } else {
            this.ModeSetting.prevValue();
        }
    }
}
