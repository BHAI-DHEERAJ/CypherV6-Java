package keystrokesmod.module.impl.legit;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.entity.player.EntityPlayer;

import java.awt.*;

public class TracersLB extends Module {
    private final ButtonSetting showInvis;
    private final SliderSetting lineWidth;
    private final SliderSetting red;
    private final SliderSetting green;
    private final SliderSetting blue;
    private final ButtonSetting rainbow;
    private final ButtonSetting distanceColor;
    private boolean oldViewBobbing;
    private int rgb_c = 0;

    public TracersLB() {
        super("TracersLB", Module.category.render, "Draws a line to every player, through walls.");
        this.registerSetting(showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(lineWidth = new SliderSetting("Line Width", 1.0D, 1.0D, 5.0D, 1.0D));
        this.registerSetting(red = new SliderSetting("Red", 0.0D, 0.0D, 255.0D, 1.0D));
        this.registerSetting(green = new SliderSetting("Green", 255.0D, 0.0D, 255.0D, 1.0D));
        this.registerSetting(blue = new SliderSetting("Blue", 0.0D, 0.0D, 255.0D, 1.0D));
        this.registerSetting(rainbow = new ButtonSetting("Rainbow", false));
        this.registerSetting(distanceColor = new ButtonSetting("Distance Color", false));
    }

    public void onEnable() {
        this.oldViewBobbing = mc.gameSettings.viewBobbing;
        if (this.oldViewBobbing) {
            mc.gameSettings.viewBobbing = false;
        }
    }

    public void onDisable() {
        mc.gameSettings.viewBobbing = this.oldViewBobbing;
    }

    public void onUpdate() {
        if (mc.gameSettings.viewBobbing) {
            mc.gameSettings.viewBobbing = false;
        }
    }

    public void guiUpdate() {
        this.rgb_c = (new Color((int) red.getInput(), (int) green.getInput(), (int) blue.getInput())).getRGB();
    }

    @EventListener
    public void onRender3D(Render3DEvent event) {
        if (Utils.nullCheck()) {
            for (EntityPlayer en : mc.theWorld.playerEntities) {
                if (en != mc.thePlayer && en.deathTime == 0 && (showInvis.isToggled() || !en.isInvisible()) && !AntiBot.isBot(en)) {
                    int rgb;
                    if (distanceColor.isToggled()) {
                        double distance = mc.thePlayer.getDistanceToEntity(en);
                        rgb = getColorBasedOnDistance(distance);
                    } else {
                        rgb = rainbow.isToggled() ? Utils.getChroma(2L, 0L) : this.rgb_c;
                    }
                    RenderUtils.dtl(en, rgb, (float) lineWidth.getInput());
                }
            }
        }
    }

    private int getColorBasedOnDistance(double distance) {
        float maxDistance = 40.0f;
        float ratio = (float) Math.min(distance / maxDistance, 1.0);
        int red = (int) (255 * ratio);
        int green = (int) (255 * (1 - ratio));
        return new Color(green, red, 0).getRGB();
    }
}