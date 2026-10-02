package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.render.esp.*;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.ModeValue;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;

/**
 * Wall ESP with selectable draw style and colour rules.
 *
 * <p>Draw styles are sub-modes, so each brings its own settings: {@code Box} is a wireframe box with
 * an optional fill, {@code 2D} is a flat screen-space rectangle, {@code Legacy 2D} is the old
 * two-rail silhouette and {@code Glow} re-renders the model tinted. Colour is a second sub-mode group
 * covering distance, health, a flat colour and rainbow.</p>
 *
 * <p>Overrides are checked before the colour mode and win over it: hurt entities go red, invisible
 * entities take the invisible colour and friends take the friend colour. Setting the friend alpha to
 * zero disables that override without needing a separate toggle.</p>
 */
public class ESP extends Module {
    private final ModeValue mode;
    private final ModeValue colorMode;
    private final ColorSetting invisibleColor;
    private final ColorSetting friendColor;
    private final SliderSetting maximumDistance;
    private final ButtonSetting showInvisible;
    private final ButtonSetting showFriends;
    private final ButtonSetting ignoreBots;

    public ESP() {
        super("ESP", category.render, "See entities through walls: box, 2D, legacy 2D or glow.");

        this.registerSetting(mode = new ModeValue("Mode", this)
                .add(new EspBoxMode(this))
                .add(new Esp2DMode(this))
                .add(new EspLegacy2DMode(this))
                .add(new EspGlowMode(this))
        );
        this.registerSetting(colorMode = new ModeValue("ColorMode", this)
                .add(new EspDistanceColorMode(this))
                .add(new EspHealthColorMode(this))
                .add(new EspStaticColorMode(this))
                .add(new EspRainbowColorMode(this))
        );
        this.registerSetting(invisibleColor = new ColorSetting("Invisible", new Color(255, 165, 0, 255).getRGB()));
        this.registerSetting(friendColor = new ColorSetting("Friends", new Color(0, 255, 0, 255).getRGB()));
        this.registerSetting(maximumDistance = new SliderSetting("MaximumDistance", 128.0, 1.0, 512.0, 1.0));
        this.registerSetting(showInvisible = new ButtonSetting("Show invisible", true));
        this.registerSetting(showFriends = new ButtonSetting("Show friends", true));
        this.registerSetting(ignoreBots = new ButtonSetting("Ignore bots", true, "Skips entities the AntiBot module flags."));
    }

    @Override
    public void onEnable() {
        mode.enable();
        colorMode.enable();
    }

    @Override
    public void onDisable() {
        mode.disable();
        colorMode.disable();
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (Utils.nullCheck()) {
            return;
        }

        EspMode active = (EspMode) mode.getSelected();
        EspColorMode activeColor = (EspColorMode) colorMode.getSelected();

        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (!shouldRender(player)) {
                continue;
            }

            active.render(player, getColor(player, activeColor));
        }
    }

    private boolean shouldRender(EntityPlayer player) {
        if (player == null || player == mc.thePlayer || player.isDead) {
            return false;
        }
        if (player.deathTime != 0) {
            return false;
        }
        if (player.getDistanceToEntity(mc.thePlayer) > maximumDistance.getInput()) {
            return false;
        }
        if (player.isInvisible() && !showInvisible.isToggled()) {
            return false;
        }
        if (Utils.isFriended(player) && !showFriends.isToggled()) {
            return false;
        }
        return !(ignoreBots.isToggled() && AntiBot.isBot(player));
    }

    private int getColor(EntityLivingBase entity, EspColorMode activeColor) {
        if (entity.hurtTime > 0) {
            return Color.RED.getRGB();
        }
        if (entity.isInvisible()) {
            return invisibleColor.getValue();
        }
        if (entity instanceof EntityPlayer
                && Utils.isFriended((EntityPlayer) entity)
                && (friendColor.getValue() >> 24 & 255) > 0) {
            return friendColor.getValue();
        }
        return activeColor.getColor(entity);
    }

    @Override
    public String getInfo() {
        return mode.getSelected().getRawPrettyName();
    }
}