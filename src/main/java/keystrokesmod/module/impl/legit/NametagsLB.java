package keystrokesmod.module.impl.legit;

import keystrokesmod.event.render.PreRenderNameTag;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.MathHelper;
import keystrokesmod.eventbus.annotations.EventListener;
import org.lwjgl.opengl.GL11;

import java.awt.*;

public class NametagsLB extends Module {
    private final SliderSetting scale;
    private final ButtonSetting autoScale;
    private final ButtonSetting drawBackground;
    private final ButtonSetting dropShadow;
    private final ButtonSetting showDistance;
    private final ButtonSetting showHealth;
    private final ButtonSetting showInvis;
    private final ButtonSetting teamColor;
    private final ButtonSetting hudDisplay;

    public NametagsLB() {
        super("NametagsLB", category.render, "Custom nametags colored by your current team.");
        this.registerSetting(scale = new SliderSetting("Scale", 1.0, 0.5, 5.0, 0.1));
        this.registerSetting(autoScale = new ButtonSetting("Auto-scale", true));
        this.registerSetting(drawBackground = new ButtonSetting("Draw background", true));
        this.registerSetting(dropShadow = new ButtonSetting("Drop shadow", true));
        this.registerSetting(showDistance = new ButtonSetting("Show distance", false));
        this.registerSetting(showHealth = new ButtonSetting("Show health", true));
        this.registerSetting(showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(teamColor = new ButtonSetting("Team color", true, "Colors the tag with your team's color."));
        this.registerSetting(hudDisplay = new ButtonSetting("HUD display", false, "Shows the held item and armor above the nametag."));
    }

    @EventListener
    public void onRenderNameTag(PreRenderNameTag e) {
        if (!(e.getEntity() instanceof EntityPlayer) || e.getEntity() == mc.thePlayer || e.getEntity().deathTime != 0) {
            return;
        }
        final EntityPlayer entityPlayer = (EntityPlayer) e.getEntity();
        if (!showInvis.isToggled() && entityPlayer.isInvisible()) {
            return;
        }
        if (entityPlayer.getDisplayNameString().isEmpty() || AntiBot.isBot(entityPlayer)) {
            return;
        }

        e.cancel();

        String name = entityPlayer.getDisplayName().getFormattedText();
        if (teamColor.isToggled()) {
            name = getTeamColor(entityPlayer) + entityPlayer.getName();
            if (Utils.isTeamMate(entityPlayer)) {
                name = "§a" + name;
            }
        }
        if (showHealth.isToggled()) {
            name = name + " §f" + Utils.getHealthStr(entityPlayer);
        }
        if (showDistance.isToggled()) {
            int distance = Math.round(mc.thePlayer.getDistanceToEntity(entityPlayer));
            String color = "§";
            if (distance <= 8) {
                color += "c";
            } else if (distance <= 15) {
                color += "6";
            } else if (distance <= 25) {
                color += "e";
            } else {
                color = "";
            }
            name = color + distance + "m§r " + name;
        }

        GlStateManager.pushMatrix();
        GlStateManager.translate((float) e.getX(), (float) e.getY() + entityPlayer.height + 0.5f, (float) e.getZ());
        GL11.glNormal3f(0.0f, 1.0f, 0.0f);
        GlStateManager.rotate(-mc.getRenderManager().playerViewY, 0.0f, 1.0f, 0.0f);
        GlStateManager.rotate(mc.getRenderManager().playerViewX, 1.0f, 0.0f, 0.0f);
        final float n = 0.02666667f;
        if (autoScale.isToggled()) {
            float renderPartialTicks = Utils.getTimer().renderPartialTicks;
            double n2 = mc.thePlayer.lastTickPosX + (mc.thePlayer.posX - mc.thePlayer.lastTickPosX) * renderPartialTicks - (entityPlayer.lastTickPosX + (entityPlayer.posX - entityPlayer.lastTickPosX) * renderPartialTicks);
            double n3 = mc.thePlayer.lastTickPosY + (mc.thePlayer.posY - mc.thePlayer.lastTickPosY) * renderPartialTicks - (entityPlayer.lastTickPosY + (entityPlayer.posY - entityPlayer.lastTickPosY) * renderPartialTicks);
            double n4 = mc.thePlayer.lastTickPosZ + (mc.thePlayer.posZ - mc.thePlayer.lastTickPosZ) * renderPartialTicks - (entityPlayer.lastTickPosZ + (entityPlayer.posZ - entityPlayer.lastTickPosZ) * renderPartialTicks);
            double n5 = MathHelper.sqrt_double(n2 * n2 + n3 * n3 + n4 * n4);
            float n6 = (float) Math.max(n, 0.003 * n5 + 0.011);
            float n7 = (float) (-(Math.max(0.07, -0.03866143897175789 + 0.018833419308066368 * n5 - 5.270970286801457E-4 * Math.pow(n5, 2.0) + 5.4459292186948005E-6 * Math.pow(n5, 3.0) - 1.9360259173595296E-8 * Math.pow(n5, 4.0)) * n5));
            GlStateManager.scale(-n6 * scale.getInput(), -n6 * scale.getInput(), n6 * scale.getInput());
            GlStateManager.translate(0.0f, n7, 0.0f);
        } else {
            float n8 = (float) (n * scale.getInput());
            GlStateManager.scale(-n8, -n8, n8);
        }
        GlStateManager.disableLighting();
        GlStateManager.depthMask(false);
        GlStateManager.disableDepth();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
        int n10 = mc.fontRendererObj.getStringWidth(name) / 2;
        GlStateManager.disableTexture2D();

        if (drawBackground.isToggled()) {
            float a = 0.25f;
            final Tessellator getInstance = Tessellator.getInstance();
            final WorldRenderer getWorldRenderer = getInstance.getWorldRenderer();
            getWorldRenderer.begin(7, DefaultVertexFormats.POSITION_COLOR);
            getWorldRenderer.pos(-n10 - 1, -1, 0.0).color(0.0f, 0.0f, 0.0f, a).endVertex();
            getWorldRenderer.pos(-n10 - 1, 8, 0.0).color(0.0f, 0.0f, 0.0f, a).endVertex();
            getWorldRenderer.pos(n10 + 1, 8, 0.0).color(0.0f, 0.0f, 0.0f, a).endVertex();
            getWorldRenderer.pos(n10 + 1, -1, 0.0).color(0.0f, 0.0f, 0.0f, a).endVertex();
            getInstance.draw();
        }
        GlStateManager.enableTexture2D();
        mc.fontRendererObj.drawString(name, -n10, 0, Utils.isFriended(entityPlayer) ? Color.green.getRGB() : -1, dropShadow.isToggled());
        if (hudDisplay.isToggled()) {
            renderEquipment(entityPlayer);
        }
        GlStateManager.enableDepth();
        GlStateManager.depthMask(true);
        GlStateManager.enableLighting();
        GlStateManager.disableBlend();
        GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
        GlStateManager.popMatrix();
    }

    private void renderEquipment(EntityPlayer player) {
        int pos = 0;
        for (ItemStack stack : player.inventory.armorInventory) {
            if (stack != null) {
                pos -= 8;
            }
        }

        ItemStack heldItem = player.getHeldItem();
        if (heldItem != null) {
            pos -= 8;
            renderItemStack(heldItem.copy(), pos);
            pos += 16;
        }

        for (int i = 3; i >= 0; i--) {
            ItemStack stack = player.inventory.armorInventory[i];
            if (stack != null) {
                renderItemStack(stack.copy(), pos);
                pos += 16;
            }
        }
    }

    private void renderItemStack(ItemStack stack, int xPos) {
        GlStateManager.pushMatrix();
        GlStateManager.disableLighting();
        mc.getRenderItem().zLevel = -150.0F;
        mc.getRenderItem().renderItemAndEffectIntoGUI(stack, xPos, -20);
        mc.getRenderItem().zLevel = 0.0F;
        GlStateManager.enableLighting();
        GlStateManager.popMatrix();
    }

    private String getTeamColor(EntityPlayer p) {
        String formatted = p.getDisplayName().getFormattedText();
        if (formatted.length() >= 2 && formatted.startsWith("§")) {
            String prefix = formatted.substring(0, 2);
            if (!prefix.isEmpty()) {
                return "§r" + prefix + p.getName();
            }
        }
        return Utils.isEnemy(p) ? "§c§r" + p.getName() : "§f§r" + p.getName();
    }
}