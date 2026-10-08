package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.profile.ProfileModule;
import keystrokesmod.utility.render.Animation;
import keystrokesmod.utility.render.Easing;
import keystrokesmod.utility.render.RenderUtils;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.awt.*;

public class ButtonComponent extends Component {
    private final Module mod;
    private final ButtonSetting buttonSetting;
    private final Animation switchAnim = new Animation(Easing.EASE_OUT_QUART, 250);
    private boolean hovering;
    private static final int SWITCH_W = 26;
    private static final int SWITCH_H = 9;
    private static final int SWITCH_RADIUS = 5;
    private static final int KNOB_RADIUS = 4;

    @Nullable
    @Override
    public Setting getSetting() {
        return buttonSetting;
    }

    public ButtonComponent(Module mod, ButtonSetting op, ModuleComponent b, int o) {
        super(b);
        this.mod = mod;
        this.buttonSetting = op;
        this.x = b.categoryComponent.getX() + b.categoryComponent.gw();
        this.y = b.categoryComponent.getY() + b.o;
        this.o = o;
    }

    public static void e() {
        GL11.glDisable(2929);
        GL11.glDisable(3553);
        GL11.glBlendFunc(770, 771);
        GL11.glDepthMask(true);
        GL11.glEnable(2848);
        GL11.glHint(3154, 4354);
        GL11.glHint(3155, 4354);
    }

    public static void d() {
        GL11.glEnable(3553);
        GL11.glEnable(2929);
        GL11.glDisable(2848);
        GL11.glHint(3154, 4352);
        GL11.glHint(3155, 4352);
    }

    public static void d(float x, float y, float x1, float y1, int c) {
        e();
        b(c);
        d(x, y, x1, y1);
        d();
    }

    public static void d(float x, float y, float x1, float y1) {
        GL11.glBegin(7);
        GL11.glVertex2f(x, y1);
        GL11.glVertex2f(x1, y1);
        GL11.glVertex2f(x1, y);
        GL11.glVertex2f(x, y);
        GL11.glEnd();
    }

    public static void b(int h) {
        float a1pha = (float) (h >> 24 & 255) / 350.0F;
        GL11.glColor4f(0.0F, 0.0F, 0.0F, a1pha);
    }

    public void render() {
        if (ModuleManager.clientTheme.test.isToggled()) {
            renderModern();
        } else {
            GL11.glPushMatrix();
            GL11.glScaled(0.5D, 0.5D, 0.5D);
            getFont().drawString(
                    (this.buttonSetting.isMethodButton ? "[=]  " : (this.buttonSetting.isToggled() ? "[+]  " : "[-]  ")) + this.buttonSetting.getPrettyName(),
                    (float) ((this.parent.categoryComponent.getX() + 4) * 2),
                    (float) ((this.parent.categoryComponent.getY() + this.o + 4) * 2),
                    this.buttonSetting.isToggled() ? toggleColor : color,
                    false
            );
            GL11.glPopMatrix();
        }
    }

    private void renderModern() {
        int x = this.parent.categoryComponent.getX();
        int y = this.parent.categoryComponent.getY() + this.o;
        int gw = this.parent.categoryComponent.gw();

        RenderUtils.drawRoundedRectangle(x, y, x + gw, y + 11, 4, hovering ? Component.MODERN_ROW_HOVER : Component.MODERN_ROW);

        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        getFont().drawString(this.buttonSetting.getPrettyName(), (float) ((x + 6) * 2), (float) ((y + 2) * 2), Component.MODERN_TEXT, false);
        GL11.glPopMatrix();

        if (this.buttonSetting.isMethodButton) {
            return;
        }

        this.switchAnim.run(this.buttonSetting.isToggled() ? 1 : 0);
        double kv = this.switchAnim.getValue();
        boolean on = this.buttonSetting.isToggled();

        int ax = x + gw - 8 - SWITCH_W;
        int ay = y + 1;
        int theme = Gui.getColor();

        RenderUtils.drawRoundedRectangle(ax, ay, ax + SWITCH_W, ay + SWITCH_H, SWITCH_RADIUS, on ? RenderUtils.setAlpha(theme, 0.85) : new Color(255, 255, 255, 22).getRGB());
        RenderUtils.drawRoundedRectangleOutline(ax, ay, ax + SWITCH_W, ay + SWITCH_H, SWITCH_RADIUS, 1, on ? RenderUtils.setAlpha(theme, 1) : new Color(255, 255, 255, 70).getRGB());

        int knobColor = on ? Color.white.getRGB() : new Color(140, 140, 150).getRGB();
        double kx = ax + KNOB_RADIUS + (SWITCH_W - KNOB_RADIUS * 2) * kv;
        double ky = ay + SWITCH_H / 2.0;
        RenderUtils.fillCircle(kx, ky, KNOB_RADIUS, knobColor);

        if (kv > 0.75) {
            int c = RenderUtils.setAlpha(Color.white.getRGB(), (kv - 0.75) / 0.25);
            drawCheck(ax + 7, ay + 4.5f, ax + 10, ay + 7.5f, ax + 14, ay + 3, c);
        }
    }

    private static void drawCheck(float x1, float y1, float x2, float y2, float x3, float y3, int color) {
        GL11.glLineWidth(1.5f);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        RenderUtils.glColor(color);
        GL11.glBegin(GL11.GL_LINE_STRIP);
        GL11.glVertex2f(x1, y1);
        GL11.glVertex2f(x2, y2);
        GL11.glVertex2f(x3, y3);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glLineWidth(1.0f);
    }

    public void so(int n) {
        this.o = n;
    }

    public void onDrawScreen(int x, int y) {
        this.y = this.parent.categoryComponent.getY() + this.o;
        this.x = this.parent.categoryComponent.getX();
        this.hovering = this.i(x, y);
    }

    public void onClick(int x, int y, int b) {
        if (this.getSetting() != null && !this.getSetting().isVisible()) return;

        if (this.i(x, y) && b == 0 && this.parent.po) {
            if (this.buttonSetting.isMethodButton) {
                this.buttonSetting.runMethod();
                return;
            }
            this.buttonSetting.toggle();
            try {
                this.mod.guiButtonToggled(this.buttonSetting);
            } catch (Throwable e) {
                Utils.handleException(e);
            }
            if (Client.currentProfile != null) {
                ((ProfileModule) Client.currentProfile.getModule()).saved = false;
            }
            parent.categoryComponent.render();
        }
    }

    public boolean i(int x, int y) {
        return x > this.x && x < this.x + this.parent.categoryComponent.gw() && y > this.y && y < this.y + 11;
    }
}
