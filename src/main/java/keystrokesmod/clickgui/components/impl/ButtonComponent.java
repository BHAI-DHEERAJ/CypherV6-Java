package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.profile.ProfileModule;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;

public class ButtonComponent extends Component {
    private final Module mod;
    private final ButtonSetting buttonSetting;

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
        final float x = this.parent.categoryComponent.getX() + 4;
        final float y = this.parent.categoryComponent.getY() + this.o;
        final float w = this.parent.categoryComponent.gw() - 8;

        // Toggle pill on the right, label on the left. The old rendering prefixed the label with
        // "[+] " or "[-] ", which is a text hack standing in for a control; a real pill is both
        // clearer and the single most "modern" element in a settings list.
        final float pillW = 14f;
        final float pillH = 7f;
        final float pillX = x + w - pillW;
        final float pillY = y + (12f - pillH) / 2f;

        if (this.buttonSetting.isMethodButton) {
            // Method buttons run an action and have no on/off state, so no pill.
            Glass.surface(x, y, w, 12f, Glass.radius(Glass.RADIUS_ROW), Glass.INSET);
        } else {
            Glass.pill(pillX, pillY, pillW, pillH, this.buttonSetting.isToggled() ? 1f : 0f);
        }

        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        getFont().drawString(
                this.buttonSetting.getPrettyName(),
                (float) ((x + 3) * 2),
                (float) ((y + 4) * 2),
                Glass.textColor(this.buttonSetting.isToggled(), false),
                false
        );
        GL11.glPopMatrix();
    }

    public void so(int n) {
        this.o = n;
    }

    public void onDrawScreen(int x, int y) {
        this.y = this.parent.categoryComponent.getY() + this.o;
        this.x = this.parent.categoryComponent.getX();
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
