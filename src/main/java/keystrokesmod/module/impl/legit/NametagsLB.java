package keystrokesmod.module.impl.legit;

import keystrokesmod.utility.render.RRectUtils;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.event.render.PreRenderNameTag;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.EnchantUtils;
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
    private final ButtonSetting curved;
    private final ButtonSetting glassTag;
    private final ButtonSetting blackBackground;
    private final SliderSetting glassTint;
    private final SliderSetting backgroundAlpha;
    private final ModeSetting fontMode;
    private final ButtonSetting healthBar;
    private final ButtonSetting healthNumber;
    private final ButtonSetting enchantNames;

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
        this.registerSetting(curved = new ButtonSetting("Curved tag", true,
                "Rounded pill behind the name instead of a hard rectangle."));
        this.registerSetting(glassTag = new ButtonSetting("Glass tag", true,
                "Layered translucent plate with a highlight along the top edge and an accent hairline," +
                        " so the tag reads as glass rather than a flat black box."));
        // (name, default, min, max, step, tooltip, visibleWhen) — no unit parameter.
        this.registerSetting(glassTint = new SliderSetting("Glass strength", 55, 0, 100, 5,
                "Percent of the tag that is glass. Lower is clearer, higher is closer to solid black.",
                glassTag::isToggled));
        this.registerSetting(blackBackground = new ButtonSetting("Black background", true,
                "Near-black backing plate so the tag stays readable against any terrain."));
        this.registerSetting(backgroundAlpha = new SliderSetting("Background alpha", 200, 0, 255, 5, "",
                blackBackground::isToggled));
        this.registerSetting(fontMode = new ModeSetting("Font", new String[]{"Poppins", "Minecraft"}, 0));
        this.registerSetting(healthBar = new ButtonSetting("Health bar", true,
                "Draws a curved health bar under the name instead of a coloured number."));
        this.registerSetting(healthNumber = new ButtonSetting("Also show number", false,
                "Keep the numeric health next to the name as well as the bar."));
        this.registerSetting(enchantNames = new ButtonSetting("Enchant names", false,
                "Lists the enchantments on the held item under the name, so a Sharpness V sword" +
                        " reads as one from across the fight."));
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
        // The bar replaces the number by default: a coloured digit reads as noise at nametag scale,
        // and a bar carries the same information in a fraction of the width.
        if (showHealth.isToggled() && (!healthBar.isToggled() || healthNumber.isToggled())) {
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
        final boolean poppins = fontMode.getInput() == 0;
        final IFont tagFont = poppins ? FontManager.poppins16 : null;

        // The enchantment line is built before the plate is sized: the plate has to fit whichever
        // of the two lines is wider, and the name is not always the long one ("Sharpness V,
        // Fire Aspect II, Knockback I" on an anarchy sword beats most names).
        final String enchantLine = enchantNames.isToggled()
                ? EnchantUtils.format(entityPlayer.getHeldItem(), 3)
                : "";

        int textWidth = poppins
                ? (int) tagFont.width(stripColours(name))
                : mc.fontRendererObj.getStringWidth(name);

        if (!enchantLine.isEmpty()) {
            final int enchantWidth = poppins
                    ? (int) tagFont.width(enchantLine)
                    : mc.fontRendererObj.getStringWidth(enchantLine);
            textWidth = Math.max(textWidth, enchantWidth);
        }

        final int n10 = textWidth / 2;
        final boolean twoLines = !enchantLine.isEmpty();

        // The tag is drawn in world space at a scale of roughly 0.026, so the backing plate is
        // built in that same unit space. Radii here are therefore tiny numbers, not pixels:
        // 0.5 units is about 13 pixels on screen at typical nametag distance.
        if (drawBackground.isToggled()) {
            final int alpha = blackBackground.isToggled()
                    ? (int) backgroundAlpha.getInput()
                    : 64;
            final float left = -n10 - 2f;
            final float top = -2f;
            final float width = (n10 * 2f) + 4f;
            final float height = twoLines ? 20f : 11f;
            final Color fill = blackBackground.isToggled()
                    ? new Color(8, 9, 12, alpha)
                    : new Color(0, 0, 0, alpha);

            if (glassTag.isToggled()) {
                // Glass is built from layers, because a nametag is drawn in world space over the
                // scene: there is no framebuffer to blur here, so the effect comes from a dark
                // translucent body, a lighter top band (the highlight a pane catches), and a bright
                // hairline edge. Stacking them is what separates glass from a black rectangle.
                final float glass = (float) (glassTint.getInput() / 100.0);
                // Vanilla caps this quad at ~180 alpha; beyond that it is indistinguishable from
                // solid black and the text contrast stops improving.
                final int bodyAlpha = Math.min(215, (int) (alpha * (0.45f + glass * 0.55f)));

                RRectUtils.drawRound(left, top, width, height, 2f,
                        new Color(10, 12, 18, bodyAlpha));

                // Top half-band: the reflection. Kept at half height so it never reaches the text
                // baseline and does not compete with the health bar on the bottom edge.
                RRectUtils.drawRound(left + 0.4f, top + 0.35f, width - 0.8f, height * 0.45f, 1.8f,
                        Glass.withAlpha(Color.WHITE, 8 + (int) (18 * glass)));

                // Outer hairline: white for the glass edge, tinted where the client accent reads.
                RRectUtils.drawRoundOutline(left, top, width, height, 2f, 0.3,
                        Glass.withAlpha(Color.WHITE, 6),
                        Glass.withAlpha(new Color(Glass.accentAt(0), true), 110));
            } else if (curved.isToggled()) {
                // Rounded pill, with an accent hairline so it reads as part of the client rather
                // than a plain black box floating over the world.
                RRectUtils.drawRound(left, top, width, height, 2f, fill);
                RRectUtils.drawRoundOutline(left, top, width, height, 2f, 0.35,
                        Glass.withAlpha(Color.WHITE, 3), Glass.withAlpha(new Color(Glass.accentAt(0), true), 120));
            } else {
                RRectUtils.drawRound(left, top, width, height, 0f, fill);
            }
        }

        final int textColour = Utils.isFriended(entityPlayer) ? Color.green.getRGB() : new Color(236, 238, 244).getRGB();

        if (poppins) {
            tagFont.drawString(stripColours(name), -n10, -1, textColour, dropShadow.isToggled());
        } else {
            mc.fontRendererObj.drawString(name, -n10, -1, textColour, dropShadow.isToggled());
        }

        if (twoLines) {
            // Dimmer than the name on purpose: the name is identity, the enchantments are detail.
            // Centred because it is a second line of the same tag, not a separate label.
            final int enchantColour = new Color(178, 186, 200).getRGB();
            final int enchantWidth = poppins
                    ? (int) tagFont.width(enchantLine)
                    : mc.fontRendererObj.getStringWidth(enchantLine);
            final float enchantX = -enchantWidth / 2f;

            if (poppins) {
                tagFont.drawString(enchantLine, enchantX, 8f, enchantColour, dropShadow.isToggled());
            } else {
                mc.fontRendererObj.drawString(enchantLine, enchantX, 8f, enchantColour, dropShadow.isToggled());
            }
        }

        // Curved health bar, in the same unit space as the plate. Placed on the bottom edge of the
        // pill so it reads as part of the tag rather than a separate widget.
        if (showHealth.isToggled() && healthBar.isToggled()) {
            final float ratio = Glass.clamp(entityPlayer.getHealth() / Math.max(1f, entityPlayer.getMaxHealth()), 0f, 1f);
            final float barX = -n10 - 2f;
            final float barW = (n10 * 2f) + 4f;
            final float barY = twoLines ? 17.6f : 8.6f;
            final float barH = 1.4f;

            RRectUtils.drawRound(barX, barY, barW, barH, barH / 2f, new Color(0, 0, 0, 150));

            if (ratio > 0f) {
                // Colour follows the same thresholds the numeric helper used, so the bar means the
                // same thing a player already expects from the text version.
                final Color health = ratio > 0.66f ? new Color(88, 214, 141)
                        : ratio > 0.33f ? new Color(241, 196, 15)
                        : new Color(231, 76, 60);
                RRectUtils.drawRound(barX, barY, Math.max(barH, barW * ratio), barH, barH / 2f, health);
            }
        }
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

    /**
     * Removes {@code section-code} pairs for the vector font, which does not parse them.
     *
     * <p>Team colours are sent as legacy codes; Poppins would render them as literal glyphs, so the
     * codes are dropped and the tint is applied per-draw instead.</p>
     */
    private static String stripColours(String text) {
        final StringBuilder builder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '\u00a7' && i + 1 < text.length()) {
                i++;
                continue;
            }
            builder.append(c);
        }
        return builder.toString();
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