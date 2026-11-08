package keystrokesmod.module.impl.client;

import keystrokesmod.Client;
import keystrokesmod.clickgui.ClickGui;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.Utils;

public class Gui extends Module {
    public static ButtonSetting removePlayerModel, resetPosition, translucentBackground, removeWatermark, rainBowOutlines, toolTip, autoArrange;
    public static ButtonSetting glass, shadows, animations;
    public static SliderSetting cornerRadius;
    public static ModeSetting font;
    public static ModeSetting theme;

    public Gui() {
        super("Gui", Module.category.trash, 54);
        this.registerSetting(rainBowOutlines = new ButtonSetting("Accent outline", true,
                "Tints the outline of an open or hovered ClickGUI category. Off leaves it white."));
        this.registerSetting(removePlayerModel = new ButtonSetting("Remove player model", false));
        this.registerSetting(removeWatermark = new ButtonSetting("Remove watermark", false));
        this.registerSetting(translucentBackground = new ButtonSetting("Translucent background", true));
        this.registerSetting(autoArrange = new ButtonSetting("Auto arrange", true));
        this.registerSetting(toolTip = new ButtonSetting("Tool tip", true));

        // Design tokens for the whole client. Glass blurs what is behind a panel; shadows lift it
        // off the world; the radius is the one knob that changes how "curved" everything reads.
        this.registerSetting(glass = new ButtonSetting("Glass", false,
                "Blur whatever is behind a panel. Off gives flat dark cards, which costs no FPS —" +
                        " the blur is several full-screen passes per panel, and it is the single most" +
                        " expensive thing the client draws."));
        this.registerSetting(shadows = new ButtonSetting("Shadows", false,
                "Draw a soft drop shadow under panels."));
        this.registerSetting(animations = new ButtonSetting("Animations", true,
                "Animate hovers, expansion and progress fills instead of snapping."));
        this.registerSetting(cornerRadius = new SliderSetting("Corner radius", 10, 4, 20, 1, "px"));
        this.registerSetting(resetPosition = new ButtonSetting("Reset position", ClickGui::resetPosition));
        this.registerSetting(font = new ModeSetting("Font", new String[]{"Minecraft", "Product Sans", "Tenacity", "Poppins", "Poppins Medium"}, 0));
        this.registerSetting(theme = new ModeSetting("Theme", Theme.themes, 0, "Liquid glass is the default."));
    }

    public static int getColor() {
        return Theme.getGradient((int) theme.getInput(), 12);
    }

    public void onEnable() {
        if (Utils.nullCheck() && mc.currentScreen != Client.clickGui) {
            mc.displayGuiScreen(Client.clickGui);
            Client.clickGui.initMain();
        }
        this.disable();
    }
}
