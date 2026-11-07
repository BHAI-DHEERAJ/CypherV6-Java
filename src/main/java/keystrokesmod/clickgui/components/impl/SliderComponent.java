package keystrokesmod.clickgui.components.impl;

import keystrokesmod.Client;
import keystrokesmod.clickgui.components.Component;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.profile.ProfileModule;
import keystrokesmod.utility.render.RenderUtils;
import keystrokesmod.utility.render.Glass;
import org.lwjgl.opengl.GL11;

import java.math.BigDecimal;
import java.math.RoundingMode;

public class SliderComponent extends Component {
    private final SliderSetting sliderSetting;
    private int o;
    private int x;
    private int y;
    private boolean d = false;
    private double w;

    public SliderComponent(SliderSetting sliderSetting, ModuleComponent moduleComponent, int o) {
        super(moduleComponent);
        this.sliderSetting = sliderSetting;
        this.x = moduleComponent.categoryComponent.getX() + moduleComponent.categoryComponent.gw();
        this.y = moduleComponent.categoryComponent.getY() + moduleComponent.o;
        this.o = o;
    }

    @Override
    public Setting getSetting() {
        return sliderSetting;
    }

    public void render() {
        // Track and fill from the design system: a rounded inset groove with an accent fill that
        // grows from the left. The old version hardcoded two ARGB ints and a fixed radius of 3,
        // which is why the slider looked unrelated to the rounded panels around it.
        final float barX = this.parent.categoryComponent.getX() + 4;
        final float barY = this.parent.categoryComponent.getY() + this.o + 11;
        final float barW = this.parent.categoryComponent.gw() - 8;
        final float barH = 4f;
        final float range = (float) (this.sliderSetting.getMax() - this.sliderSetting.getMin());
        final float progress = range <= 0f ? 0f : (float) ((this.sliderSetting.getInput() - this.sliderSetting.getMin()) / range);

        Glass.progress(barX, barY, barW, barH, progress);

        // Knob, so the current value is visible at a glance and the bar reads as draggable.
        final float knobX = barX + barW * Glass.clamp(progress, 0f, 1f);
        Glass.surface(knobX - 2f, barY - 1.5f, 4f, barH + 3f, 2f, Glass.TEXT.getRGB());

        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        String value;
        double input = this.sliderSetting.getInput();
        String info = this.sliderSetting.getPrettyInfo();
        if (this.sliderSetting.isString) {
            value = this.sliderSetting.getOptions()[(int) this.sliderSetting.getInput()];
        } else {
            value = Utils.isWholeNumber(input) ? (int) input + "" : String.valueOf(input);
        }
        getFont().drawString(
                this.sliderSetting.getName() + ": " + value + " " + info,
                (float) ((int) ((float) (this.parent.categoryComponent.getX() + 4) * 2.0F)),
                (float) ((int) ((float) (this.parent.categoryComponent.getY() + this.o + 3) * 2.0F)),
                Glass.TEXT.getRGB(), true
        );
        GL11.glPopMatrix();
    }

    public void so(int n) {
        this.o = n;
    }

    public void onDrawScreen(int x, int y) {
        this.y = this.parent.categoryComponent.getY() + this.o;
        this.x = this.parent.categoryComponent.getX();
        double d = Math.min(this.parent.categoryComponent.gw() - 8, (0 >= x - this.x) ? 0 : x - this.x);
        this.w = (double) (this.parent.categoryComponent.gw() - 8) * (this.sliderSetting.getInput() - this.sliderSetting.getMin()) / (this.sliderSetting.getMax() - this.sliderSetting.getMin());
        if (this.d) {
            if (d == 0.0D) {
                this.sliderSetting.setValue(this.sliderSetting.getMin());
                parent.categoryComponent.render();
            } else {
                double n = roundToInterval(d / (double) (this.parent.categoryComponent.gw() - 8) * (this.sliderSetting.getMax() - this.sliderSetting.getMin()) + this.sliderSetting.getMin());
                this.sliderSetting.setValue(n);
                parent.categoryComponent.render();
            }
            if (Client.currentProfile != null) {
                ((ProfileModule) Client.currentProfile.getModule()).saved = false;
            }
        }

    }

    private static double roundToInterval(double v) {
        BigDecimal bd = new BigDecimal(v);
        bd = bd.setScale(2, RoundingMode.HALF_UP);
        return bd.doubleValue();
    }

    public void onClick(int x, int y, int b) {
        if (this.getSetting() != null && !this.getSetting().isVisible()) return;

        if (this.u(x, y) && b == 0 && this.parent.po) {
            this.d = true;
        }

        if (this.i(x, y) && b == 0 && this.parent.po) {
            this.d = true;
        }

    }

    public void mouseReleased(int x, int y, int m) {
        this.d = false;
    }

    public boolean u(int x, int y) {
        return x > this.x && x < this.x + this.parent.categoryComponent.gw() / 2 + 1 && y > this.y && y < this.y + 16;
    }

    public boolean i(int x, int y) {
        return x > this.x + this.parent.categoryComponent.gw() / 2 && x < this.x + this.parent.categoryComponent.gw() && y > this.y && y < this.y + 16;
    }

    public void onGuiClosed() {
        this.d = false;
    }
}
