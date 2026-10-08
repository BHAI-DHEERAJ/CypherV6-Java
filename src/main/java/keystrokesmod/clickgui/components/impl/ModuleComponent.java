package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.clickgui.components.IComponent;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.impl.render.ClientTheme;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.utility.render.Animation;
import keystrokesmod.utility.render.Easing;
import keystrokesmod.utility.render.RenderUtils;
import keystrokesmod.utility.render.ColorUtils;
import keystrokesmod.utility.profile.ProfileManagerModule;
import keystrokesmod.utility.profile.ProfileModule;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.awt.*;
import java.util.ArrayList;

public class ModuleComponent implements IComponent {
    private static final int c2 = (new Color(154, 2, 255)).getRGB();
    private static final int hoverColor = (new Color(0, 0, 0, 150)).getRGB();
    private static final int UNSAVED_COLOR = new Color(114, 188, 250).getRGB();
    private static final int INVALID_COLOR = new Color(255, 80, 80).getRGB();
    private static final int ENABLED_COLOR = new Color(24, 154, 255).getRGB();
    private static final int DISABLED_COLOR = new Color(216, 216, 216).getRGB();
    public static final int NEW_ENABLED_COLOR = new Color(255, 255, 255, 0).getRGB();
    public static final int NEW_DISABLED_COLOR = new Color(255, 255, 255).getRGB();
    private static final int ROW_HEIGHT = 15;
    private final Animation onAnim = new Animation(Easing.EASE_OUT_QUART, 350);
    private final Animation hoverAnim = new Animation(Easing.EASE_OUT_EXPO, 200);
    public Module mod;
    public CategoryComponent categoryComponent;
    public int o;
    public ArrayList<Component> settings;
    public boolean po;
    private boolean hovering;

    public ModuleComponent(Module mod, CategoryComponent p, int o) {
        this.mod = mod;
        this.categoryComponent = p;
        this.o = o;
        this.settings = new ArrayList<>();
        this.po = false;
        updateSetting();
    }

    public void updateSetting() {
        int y = o + 12;
        if (mod != null && !mod.getSettings().isEmpty()) {
            this.settings.clear();
            for (Setting v : mod.getSettings()) {
                this.settings.add(Component.fromSetting(v, this, y));
                y += 12;
            }
        }
        this.settings.add(new BindComponent(this, y));
    }

    public void so(int n) {
        this.o = n;
        int y = this.o + 16;

        for (Component co : this.settings) {
            Setting setting = co.getSetting();
            if (setting == null || setting.isVisible()) {
                co.so(y);
                if (co instanceof SliderComponent) {
                    y += 16;
                } else {
                    y += 12;
                }
            }
        }
    }

    public static void e() {
        RenderUtils.enableGL2D();
    }

    public static void f() {
        RenderUtils.disableGL2D();
        GL11.glEdgeFlag(true);
    }

    public static void g(int h) {
        float a = 0.0F;
        float r = 0.0F;
        float g = 0.0F;
        float b = 0.0F;
        GL11.glColor4f(r, g, b, a);
    }

    public static void v(float x, float y, float x1, float y1, int t, int b) {
        e();
        GL11.glShadeModel(7425);
        GL11.glBegin(7);
        g(t);
        GL11.glVertex2f(x, y1);
        GL11.glVertex2f(x1, y1);
        g(b);
        GL11.glVertex2f(x1, y);
        GL11.glVertex2f(x, y);
        GL11.glEnd();
        GL11.glShadeModel(7424);
        f();
    }

    public void render() {
        int x = this.categoryComponent.getX();
        int y = this.categoryComponent.getY() + this.o;
        int x2 = this.categoryComponent.getX() + this.categoryComponent.gw();
        int y2 = y + ROW_HEIGHT;

        if (ModuleManager.clientTheme.test.isToggled()) {
            renderModern(x, y, x2, y2);
        } else {
            if (hovering) {
                RenderUtils.drawRoundedRectangle(x, y, x2, y + 16, 8, hoverColor);
            }
            v((float) x, (float) y, (float) x2, (float) (y + 15), this.mod.isEnabled() ? this.c2 : -12829381, this.mod.isEnabled() ? this.c2 : -12302777);
        }

        int button_rgb = ModuleManager.clientTheme.test.isToggled() ? (mod.isEnabled() ? Component.MODERN_TEXT : Component.MODERN_TEXT_DIM) : DISABLED_COLOR;
        if (mod.isEnabled()) {
            button_rgb = ModuleManager.clientTheme.test.isToggled() ? Component.MODERN_TEXT : ENABLED_COLOR;
        }
        if (this.mod.script != null && this.mod.script.error) {
            button_rgb = INVALID_COLOR;
        }
        if (this.mod.moduleCategory() == Module.category.profiles && !(this.mod instanceof ProfileManagerModule) && !((ProfileModule) this.mod).saved && Client.currentProfile.getModule() == this.mod) {
            button_rgb = UNSAVED_COLOR;
        }
        String display = ModuleManager.clientTheme.buttonLowerCase.isToggled() ? this.mod.getPrettyName().toLowerCase() : this.mod.getPrettyName();
        GL11.glPushMatrix();
        if (ModuleManager.clientTheme.test.isToggled()) {
            getFont().drawString(display, (float) (this.categoryComponent.getX() + (double) this.categoryComponent.gw() / 2 - getFont().width(display) / 2), (float) (this.categoryComponent.getY() + this.o + 4), button_rgb);
        } else {
            getFont().drawStringWithShadow(this.mod.getPrettyName(), (float) (this.categoryComponent.getX() + (double) this.categoryComponent.gw() / 2 - getFont().width(this.mod.getPrettyName()) / 2), (float) (this.categoryComponent.getY() + this.o + 4), button_rgb);
        }
        GL11.glPopMatrix();
        if (this.po && !this.settings.isEmpty()) {
            for (Component c : this.settings) {
                Setting setting = c.getSetting();
                if (setting == null || setting.isVisible()) {
                    c.render();
                }
            }
        }
    }

    private void renderModern(int x, int y, int x2, int y2) {
        boolean enabled = this.mod.isEnabled();
        this.onAnim.run(enabled ? 1 : 0);
        this.hoverAnim.run(hovering ? 1 : 0);
        float hover = (float) this.hoverAnim.getValue();

        RenderUtils.drawRoundedRectangle(x, y, x2, y2, 4, hovering ? Component.MODERN_MODULE_HOVER : Component.MODERN_MODULE_OFF);

        if (enabled) {
            float alpha = (float) this.onAnim.getValue();
            Color base = ColorUtils.colorFromInt(Gui.getColor());
            int top = RenderUtils.setAlpha(base.getRGB(), Math.max(0.3, alpha));
            int bottom = RenderUtils.setAlpha(base.darker().getRGB(), Math.max(0.3, alpha));
            RenderUtils.drawRoundedGradientRect(x, y, x2, y2, 4, top, bottom, bottom, top);
            if (hover > 0.05) {
                RenderUtils.drawRoundedRectangle(x, y, x2, y2, 4, RenderUtils.setAlpha(new Color(255, 255, 255, 45).getRGB(), hover));
            }
        }
    }

    @Override
    public @NotNull ModuleComponent getParent() {
        return this;
    }

    public int gh() {
        if (!this.po) {
            return 16;
        } else {
            int h = 16;

            for (Component c : this.settings) {
                Setting setting = c.getSetting();
                if (setting == null || setting.isVisible()) {
                    if (c instanceof SliderComponent) {
                        h += 16;
                    } else {
                        h += 12;
                    }
                }
            }

            return h;
        }
    }

    public void onDrawScreen(int x, int y) {
        if (!this.settings.isEmpty()) {
            for (Component c : this.settings) {
                c.drawScreen(x, y);
            }
        }
        hovering = isHover(x, y);

        if (hovering && categoryComponent.isCategoryOpened() && Gui.toolTip.isToggled() && mod.getPrettyToolTip() != null) {
            Client.clickGui.run(() -> RenderUtils.drawToolTip(mod.getPrettyToolTip(), x, y));
        }
    }

    public String getName() {
        return mod.getName();
    }

    public void onClick(int x, int y, int b) {
        if (this.isHover(x, y) && b == 0 && this.mod.canBeEnabled()) {
            this.mod.toggle();
            if (this.mod.moduleCategory() != Module.category.profiles) {
                if (Client.currentProfile != null) {
                    ((ProfileModule) Client.currentProfile.getModule()).saved = false;
                }
            }
        }

        if (this.isHover(x, y) && b == 1) {
            this.po = !this.po;
            this.categoryComponent.render();
        }

        for (Component c : this.settings) {
            c.onClick(x, y, b);
        }
    }

    public void mouseReleased(int x, int y, int m) {
        for (Component c : this.settings) {
            c.mouseReleased(x, y, m);
        }

    }

    public void keyTyped(char t, int k) {
        for (Component c : this.settings) {
            c.keyTyped(t, k);
        }
    }

    public void onGuiClosed() {
        for (Component c : this.settings) {
            c.onGuiClosed();
        }
    }

    public boolean isHover(int x, int y) {
        return x > this.categoryComponent.getX() && x < this.categoryComponent.getX() + this.categoryComponent.gw() && y > this.categoryComponent.getY() + this.o && y < this.categoryComponent.getY() + 16 + this.o;
    }
}
