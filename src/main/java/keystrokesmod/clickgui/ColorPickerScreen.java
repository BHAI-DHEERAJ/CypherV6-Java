package keystrokesmod.clickgui;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.util.Locale;

/**
 * Blocking colour picker opened from a {@link keystrokesmod.clickgui.components.impl.ColorComponent}.
 *
 * <p>Two bars: the top one is the hue strip with full saturation and value, the bottom one fades the
 * current hue from opaque to transparent over a checkerboard so the alpha edge is visible. Dragging
 * inside either bar picks a value, dragging anywhere else nudges the colour in HSV space. Escape or a
 * click outside the bars closes the screen and the value is already live in the setting, so there is
 * no separate confirm step to get wrong.</p>
 */
public class ColorPickerScreen extends GuiScreen {
    private static final int BAR_HEIGHT = 16;
    private static final int BAR_MARGIN = 10;

    private final ColorSetting setting;
    private final Module parent;
    private final int original;

    private float hue;
    private float saturation;
    private float brightness;
    private int alpha;

    private boolean draggingHue;
    private boolean draggingAlpha;

    public ColorPickerScreen(ColorSetting setting, Module parent) {
        this.setting = setting;
        this.parent = parent;
        this.original = setting.getValue();

        Color color = new Color(setting.getValue(), true);
        float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null);

        this.hue = hsb[0];
        this.saturation = hsb[1];
        this.brightness = hsb[2];
        this.alpha = color.getAlpha();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();

        ScaledResolution resolution = new ScaledResolution(this.mc);
        int width = resolution.getScaledWidth();
        int centerX = width / 2;
        int barWidth = Math.min(240, width - 40);

        int hueLeft = centerX - barWidth / 2;
        int hueTop = resolution.getScaledHeight() / 2 - BAR_HEIGHT - 6;
        int alphaTop = hueTop + BAR_HEIGHT + 6;

        this.drawHueBar(hueLeft, hueTop, barWidth);
        this.drawAlphaBar(hueLeft, alphaTop, barWidth);

        int markerX = hueLeft + Math.round(this.hue * barWidth);
        RenderUtils.drawRect(markerX - 1, hueTop - 2, markerX + 1, hueTop + BAR_HEIGHT + 2, 0xFFFFFFFF);
        RenderUtils.drawRect(markerX, hueTop - 1, markerX + 1, hueTop + BAR_HEIGHT + 1, 0xFF000000);

        int alphaMarkerX = hueLeft + Math.round((this.alpha / 255.0F) * barWidth);
        RenderUtils.drawRect(alphaMarkerX - 1, alphaTop - 2, alphaMarkerX + 1, alphaTop + BAR_HEIGHT + 2, 0xFFFFFFFF);
        RenderUtils.drawRect(alphaMarkerX, alphaTop - 1, alphaMarkerX + 1, alphaTop + BAR_HEIGHT + 1, 0xFF000000);

        String hex = String.format(Locale.ROOT, "#%08X", setting.getValue());
        String rgb = String.format(Locale.ROOT, "R %d   G %d   B %d   A %d",
                (setting.getValue() >> 16) & 255, (setting.getValue() >> 8) & 255,
                setting.getValue() & 255, this.alpha);

        GL11.glPushMatrix();
        GL11.glScaled(0.5D, 0.5D, 0.5D);
        this.fontRendererObj.drawString(hex, (float) ((centerX - 40) * 2), (float) ((alphaTop + BAR_HEIGHT + 6) * 2), 0xFFFFFFFF, true);
        this.fontRendererObj.drawString(rgb, (float) ((centerX - 80) * 2), (float) ((alphaTop + BAR_HEIGHT + 15) * 2), 0xFFA2A2A2, true);
        this.fontRendererObj.drawString(this.setting.getName(), (float) ((hueLeft) * 2), (float) ((hueTop - 12) * 2), 0xFFFFFFFF, true);
        GL11.glPopMatrix();

        pollDrag();
    }

    private void drawHueBar(int left, int top, int width) {
        for (int i = 0; i < width; i++) {
            Color color = Color.getHSBColor((i / (float) width), 1.0F, 1.0F);
            RenderUtils.drawRect(left + i, top, left + i + 1, top + BAR_HEIGHT, color.getRGB());
        }
    }

    private void drawAlphaBar(int left, int top, int width) {
        for (int i = 0; i < width; i++) {
            Color color = Color.getHSBColor(this.hue, this.saturation, this.brightness);

            int checker = (i / 4 + (i / 4) % 2 * 2) % 2 == 0 ? 0xFFCCCCCC : 0xFF888888;
            RenderUtils.drawRect(left + i, top, left + i + 1, top + BAR_HEIGHT, checker);

            color = new Color(color.getRed(), color.getGreen(), color.getBlue(), Math.round((i / (float) width) * 255));
            RenderUtils.drawRect(left + i, top, left + i + 1, top + BAR_HEIGHT, color.getRGB());
        }
    }

    private void apply() {
        Color color = Color.getHSBColor(this.hue, this.saturation, this.brightness);
        this.setting.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), this.alpha).getRGB());
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        ScaledResolution resolution = new ScaledResolution(this.mc);
        int barWidth = Math.min(240, resolution.getScaledWidth() - 40);
        int left = resolution.getScaledWidth() / 2 - barWidth / 2;
        int hueTop = resolution.getScaledHeight() / 2 - BAR_HEIGHT - 6;
        int alphaTop = hueTop + BAR_HEIGHT + 6;

        if (mouseX >= left && mouseX <= left + barWidth) {
            if (mouseY >= hueTop && mouseY <= hueTop + BAR_HEIGHT) {
                this.draggingHue = true;
                this.draggingAlpha = false;
                updateHue(mouseX, left, barWidth);
                apply();
                return;
            }
            if (mouseY >= alphaTop && mouseY <= alphaTop + BAR_HEIGHT) {
                this.draggingAlpha = true;
                this.draggingHue = false;
                updateAlpha(mouseX, left, barWidth);
                apply();
                return;
            }
        }

        this.mc.displayGuiScreen(null);
    }

    /**
     * 1.8.9 has no {@code mouseDragged}, so dragging is polled here while the button is held. That
 * keeps the cursor tracking the slider even when it leaves the bar.
 */
private void pollDrag() {
        if (!this.draggingHue && !this.draggingAlpha) {
            return;
        }
        if (!Mouse.isButtonDown(0)) {
            this.draggingHue = false;
            this.draggingAlpha = false;
            return;
        }

        ScaledResolution resolution = new ScaledResolution(this.mc);
        int barWidth = Math.min(240, resolution.getScaledWidth() - 40);
        int left = resolution.getScaledWidth() / 2 - barWidth / 2;
        int mouseX = Mouse.getX() * resolution.getScaledWidth() / this.mc.displayWidth;

        if (this.draggingHue) {
            updateHue(mouseX, left, barWidth);
            apply();
        } else {
            updateAlpha(mouseX, left, barWidth);
            apply();
        }
    }

    private void updateHue(int mouseX, int left, int barWidth) {
        this.hue = clamp((mouseX - left) / (float) barWidth);
        this.saturation = 1.0F;
        this.brightness = 1.0F;
    }

    private void updateAlpha(int mouseX, int left, int barWidth) {
        this.alpha = Math.round(clamp((mouseX - left) / (float) barWidth) * 255);
    }

    private static float clamp(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            this.mc.displayGuiScreen(null);
            return;
        }

        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}