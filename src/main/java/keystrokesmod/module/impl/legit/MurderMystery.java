package keystrokesmod.module.impl.legit;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBow;

import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MurderMystery extends Module {
    private static final List<Item> KNIFE_ITEMS = Collections.unmodifiableList(new ArrayList<Item>() {{
        add(Items.wooden_sword);
        add(Items.stone_sword);
        add(Items.golden_sword);
        add(Items.iron_sword);
        add(Items.diamond_sword);
        add(Items.wooden_axe);
        add(Items.stone_axe);
        add(Items.golden_axe);
        add(Items.iron_axe);
        add(Items.diamond_axe);
        add(Items.stick);
        add(Items.blaze_rod);
        add(Items.stone_shovel);
        add(Items.diamond_shovel);
        add(Items.quartz);
        add(Items.golden_pickaxe);
        add(Items.carrot_on_a_stick);
        add(Items.bone);
        add(Items.shears);
    }});

    private final ButtonSetting alert;
    private final ButtonSetting highlightMurderer;
    private final ButtonSetting highlightBow;
    private final ButtonSetting highlightInnocent;
    private final ButtonSetting rememberMurderer;

    private final List<EntityPlayer> murderers = new ArrayList<>();
    private final List<EntityPlayer> hasBow = new ArrayList<>();
    private final List<EntityPlayer> spotted = new ArrayList<>();

    public MurderMystery() {
        super("Murder Mystery", category.legit, "Detects roles by held item and highlights them. No server checks needed.");
        this.registerSetting(alert = new ButtonSetting("Alert", true));
        this.registerSetting(highlightMurderer = new ButtonSetting("Highlight murderer", true));
        this.registerSetting(highlightBow = new ButtonSetting("Highlight bow", true));
        this.registerSetting(highlightInnocent = new ButtonSetting("Highlight innocent", true));
        this.registerSetting(rememberMurderer = new ButtonSetting("Remember murderer", true));
    }

    @Override
    public void onDisable() {
        clear();
    }

    public boolean isEmpty() {
        return murderers.isEmpty() && hasBow.isEmpty();
    }

    @EventListener
    public void onRender3D(Render3DEvent event) {
        if (!Utils.nullCheck()) {
            clear();
            return;
        }

        List<EntityPlayer> players = new ArrayList<>(mc.theWorld.playerEntities);
        for (EntityPlayer en : players) {
            if (en == mc.thePlayer || en.isInvisible()) {
                continue;
            }

            boolean isMurderer = isMurderer(en);
            boolean isBow = !isMurderer && isBowHolder(en);

            // memory: once detected as a murderer, keep tracking even after they swap their held item
            if (isMurderer && !murderers.contains(en)) {
                murderers.add(en);
                if (spotted.contains(en)) spotted.remove(en);
                if (alert.isToggled()) {
                    mc.thePlayer.playSound("note.pling", 1.0F, 1.0F);
                    Utils.sendMessage("&7[&cALERT&7] &e" + en.getName() + " &3is a murderer!");
                }
            } else if (isBow && !hasBow.contains(en)) {
                hasBow.add(en);
                if (spotted.contains(en)) spotted.remove(en);
                if (alert.isToggled()) {
                    mc.thePlayer.playSound("note.pling", 1.0F, 1.0F);
                    Utils.sendMessage("&7[&cALERT&7] &e" + en.getName() + " &3has a bow!");
                }
            } else if (!isMurderer && !isBow && !spotted.contains(en)) {
                spotted.add(en);
            }

            boolean isKnownMurderer = rememberMurderer.isToggled() && murderers.contains(en);
            boolean isKnownBow = rememberMurderer.isToggled() && hasBow.contains(en);

            if ((isMurderer || isKnownMurderer) && !highlightMurderer.isToggled()) {
                continue;
            }
            if ((isBow || isKnownBow) && !highlightBow.isToggled()) {
                continue;
            }
            if (!isMurderer && !isBow && !isKnownMurderer && !isKnownBow && !highlightInnocent.isToggled()) {
                continue;
            }

            int rgb = Color.green.getRGB();
            if (isMurderer || isKnownMurderer) {
                rgb = Color.red.getRGB();
            } else if (isBow || isKnownBow) {
                rgb = Color.orange.getRGB();
            }
            RenderUtils.renderEntity(en, 2, 0.0D, 0.0D, rgb, false);
        }

        // remove players that died or left the game from memory
        murderers.removeIf(en -> en == null || en.isDead || !mc.theWorld.playerEntities.contains(en));
        hasBow.removeIf(en -> en == null || en.isDead || !mc.theWorld.playerEntities.contains(en));
        spotted.removeIf(en -> en == null || en.isDead || !mc.theWorld.playerEntities.contains(en));
    }

    private boolean isMurderer(EntityPlayer en) {
        if (en.getHeldItem() == null) {
            return false;
        }
        String name = en.getHeldItem().hasDisplayName()
                ? Utils.stripColor(en.getHeldItem().getDisplayName()).toLowerCase()
                : "";
        if (name.contains("knife") || name.contains("sword") || name.contains("shank")) {
            return true;
        }
        Item item = en.getHeldItem().getItem();
        return KNIFE_ITEMS.contains(item);
    }

    private boolean isBowHolder(EntityPlayer en) {
        if (en.getHeldItem() == null) {
            return false;
        }
        Item item = en.getHeldItem().getItem();
        if (item instanceof ItemBow) {
            return true;
        }
        String name = en.getHeldItem().hasDisplayName()
                ? Utils.stripColor(en.getHeldItem().getDisplayName()).toLowerCase()
                : "";
        return name.contains("bow");
    }

    private void clear() {
        murderers.clear();
        hasBow.clear();
        spotted.clear();
    }
}