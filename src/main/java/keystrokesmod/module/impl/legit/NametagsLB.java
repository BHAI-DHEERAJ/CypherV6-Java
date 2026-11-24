package keystrokesmod.module.impl.legit;

import keystrokesmod.utility.render.RRectUtils;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.event.render.PreRenderNameTag;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.EnchantUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.MathHelper;
import keystrokesmod.eventbus.annotations.EventListener;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import java.awt.*;

/**
 * Replaces vanilla nametags with the client's own, for players and — when enabled — for mobs.
 *
 * <p>Players are drawn from the {@code PreRenderNameTag} hook, which is where vanilla's own tag can
 * be cancelled and replaced in place. Mobs are drawn from the 3D pass instead, because vanilla only
 * asks for a nametag on a living entity that already has a custom name: an unnamed zombie never
 * produces an event to intercept, so the hook cannot reach most of the mobs on any server. See
 * {@code onRender3D} for how the mob pass projects each mob's head to screen space.</p>
 */
public class NametagsLB extends Module {
    /** Scratch matrices for {@link #projectPoint}. Client thread only, like the render pass. */
    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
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
    private final ButtonSetting showMobs;
    private final ButtonSetting mobsWithTagOnly;
    private final SliderSetting mobRange;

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

        // Mobs are opt-in and separately ranged: a farm or a mob arena will always have more of them
        // on screen than players, so they are the group that needs a limit of its own.
        this.registerSetting(showMobs = new ButtonSetting("Mobs", false,
                "Also tags living mobs and animals, not just players. Armour stands are skipped —" +
                        " they are scenery, and their names are usually hologram text."));
        this.registerSetting(mobsWithTagOnly = new ButtonSetting("Named mobs only", false,
                showMobs::isToggled,
                "Only tag mobs that already carry a name (name tag, spawner name, boss bar), which" +
                        " keeps the screen readable on a mob-heavy server."));
        this.registerSetting(mobRange = new SliderSetting("Mob range", 24, 4, 64, 1,
                "Mobs further away than this are not tagged. Mobs are drawn at plain block distance," +
                        " not the auto-scale curve, so this is what keeps a mob farm off your screen.",
                showMobs::isToggled));
    }

    /**
     * The vanilla nametag hook: players drawn here, named mobs suppressed here.
     *
     * <p>Mob tags are not drawn from this hook. Vanilla only asks for a nametag on a living entity
     * that already has a custom name, so an unnamed zombie — most mobs on any server — never
     * produces a render event at all. Mobs are drawn from the 3D pass instead, see
     * {@link #onRender3D}.</p>
     */
    @EventListener
    public void onRenderNameTag(PreRenderNameTag e) {
        final EntityLivingBase entity = e.getEntity();
        if (entity == null || entity == mc.thePlayer || entity.deathTime != 0) {
            return;
        }

        if (!(entity instanceof EntityPlayer)) {
            // A named mob does reach this hook. Cancel the vanilla tag when ours will be drawn by
            // the 3D pass, otherwise the mob gets two tags stacked on top of each other; when ours
            // will not be drawn, leave vanilla to do what it always did.
            if (showMob(entity)) {
                e.cancel();
            }
            return;
        }

        final EntityPlayer entityPlayer = (EntityPlayer) entity;
        if (!showInvis.isToggled() && entityPlayer.isInvisible()) {
            return;
        }
        if (entityPlayer.getDisplayNameString().isEmpty() || AntiBot.isBot(entityPlayer)) {
            return;
        }

        e.cancel();

        drawTag(entity, e.getX(), e.getY(), e.getZ(), true);
    }

    /**
     * Mobs and animals, drawn once per frame in the 3D pass.
     *
     * <p>This exists because the nametag hook cannot do it: vanilla only asks for a nametag when the
     * entity has a custom name, so most mobs never produce an event to intercept. Walking
     * {@code loadedEntityList} is the same approach {@code EntityESP} uses, and it reaches every mob
     * whether or not it was named. The range check in {@link #showMob} is what keeps the loop cheap
     * on a mob-heavy server.</p>
     *
     * <p>A named mob also comes through {@link #onRenderNameTag}, where its vanilla tag is cancelled,
     * so it ends up with exactly one tag: this one.</p>
     *
     * <p>The tag itself is drawn as projected screen text rather than as a billboard in world space.
     * World-space text here would be a third of the way down a mob's body by the time the 3D pass
     * runs (the model has already been rendered, so the depth buffer is against it), whereas text in
     * the 2D pass always lands on top and is sized in pixels, which is what the plate and the health
     * bar are already made for.</p>
     */
    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!showMobs.isToggled() || !Utils.nullCheck()) {
            return;
        }

        final float partialTicks = event.getPartialTicks();

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase) || entity instanceof EntityPlayer) {
                continue;
            }

            final EntityLivingBase living = (EntityLivingBase) entity;
            if (!showMob(living)) {
                continue;
            }

            // Interpolated, because the entity is drawn between ticks: the tick position would put
            // the tag up to a tick behind the model whenever it is moving.
            final double x = entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks
                    - mc.getRenderManager().viewerPosX;
            final double y = entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partialTicks
                    - mc.getRenderManager().viewerPosY + entity.height + 0.4D;
            final double z = entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partialTicks
                    - mc.getRenderManager().viewerPosZ;

            drawMobTag(living, x, y, z);
        }
    }

    /**
     * One mob tag, as screen text at the projected head position.
     *
     * <p>Deliberately a simpler tag than the player one: name, health and distance, at the fixed
     * {@code Scale}, with no glass plate, no equipment and no enchantment line. That is the set a
     * player actually reads off a mob, and every one of the heavier parts costs a quad per mob per
     * frame on a server where mobs outnumber players by an order of magnitude.</p>
     */
    private void drawMobTag(EntityLivingBase mob, double x, double y, double z) {
        final float[] projected = new float[3];
        if (!projectPoint(x, y, z, projected)) {
            return;
        }

        // The projection answers in window pixels; the font renderer works in GUI pixels, and the
        // two differ by the GUI scale factor.
        final int guiScale = guiScale();
        final float pixelX = projected[0] / guiScale;
        final float pixelY = projected[1] / guiScale;

        String text = displayNameOf(mob, false);

        if (showHealth.isToggled()) {
            text = text + " §r" + Utils.getHealthStr(mob);
        }
        if (showDistance.isToggled()) {
            text = "§7" + Math.round(mc.thePlayer.getDistanceToEntity(mob)) + "m §r" + text;
        }

        drawTextAt(text, pixelX, pixelY, new Color(236, 238, 244).getRGB(), guiScale);
    }

    /**
     * Draws one tag at an already world-relative position.
     *
     * <p>Both entry points share this: the only difference between a player and a mob is which
     * settings apply, and duplicating the drawing code to express that would mean two places to fix
     * every time the plate, the bar or the font changes.</p>
     */
    private void drawTag(EntityLivingBase entity, double x, double y, double z, boolean player) {
        final String label = displayNameOf(entity, player);

        String name = label;
        if (player && teamColor.isToggled()) {
            final EntityPlayer entityPlayer = (EntityPlayer) entity;
            name = getTeamColor(entityPlayer) + entityPlayer.getName();
            if (Utils.isTeamMate(entityPlayer)) {
                name = "§a" + name;
            }
        }
        // The bar replaces the number by default: a coloured digit reads as noise at nametag scale,
        // and a bar carries the same information in a fraction of the width.
        if (showHealth.isToggled() && (!healthBar.isToggled() || healthNumber.isToggled())) {
            name = name + " §f" + Utils.getHealthStr(entity);
        }
        if (showDistance.isToggled()) {
            int distance = Math.round(mc.thePlayer.getDistanceToEntity(entity));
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
        GlStateManager.translate((float) x, (float) y + entity.height + 0.5f, (float) z);
        GL11.glNormal3f(0.0f, 1.0f, 0.0f);
        GlStateManager.rotate(-mc.getRenderManager().playerViewY, 0.0f, 1.0f, 0.0f);
        GlStateManager.rotate(mc.getRenderManager().playerViewX, 1.0f, 0.0f, 0.0f);
        final float n = 0.02666667f;
        // The auto-scale curve is tuned for players: it grows the tag as a player gets further away
        // so a fight across a field stays legible. A mob at that distance is usually not something
        // you are fighting, and a farm would turn into a wall of text, so mobs stay at the fixed
        // size and rely on Mob range instead.
        if (autoScale.isToggled() && player) {
            final EntityPlayer entityPlayer = (EntityPlayer) entity;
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
        final String enchantLine = enchantNames.isToggled() && entity instanceof EntityPlayer
                ? EnchantUtils.format(((EntityPlayer) entity).getHeldItem(), 3)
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

        final int textColour = player && Utils.isFriended((EntityPlayer) entity)
                ? Color.green.getRGB()
                : new Color(236, 238, 244).getRGB();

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
            final float ratio = Glass.clamp(entity.getHealth() / Math.max(1f, entity.getMaxHealth()), 0f, 1f);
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
        if (hudDisplay.isToggled() && entity instanceof EntityPlayer) {
            renderEquipment((EntityPlayer) entity);
        }
        GlStateManager.enableDepth();
        GlStateManager.depthMask(true);
        GlStateManager.enableLighting();
        GlStateManager.disableBlend();
        GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
        GlStateManager.popMatrix();
    }

    /**
     * Projects a world-relative point to window pixels.
     *
     * <p>Hand-rolled rather than taken from {@code EntityESP}, whose projection helpers are private.
     * This is the small half of that code: model-view times the point, projection times that, then
     * the perspective divide and the two remaps into window coordinates. {@code GLU.gluProject}
     * would do it too, but it allocates buffers per call, and this runs once per mob per frame.</p>
     *
     * <p>Called from the 3D pass, which is the only place the matrices are still the world ones.</p>
     */
    private boolean projectPoint(double x, double y, double z, float[] out) {
        // Reused across calls: this runs once per mob per frame, and allocating three buffers per
        // mob is eighteen thousand short-lived buffers a second on a hundred mobs at sixty fps.
        MODEL.clear();
        PROJECTION.clear();
        VIEWPORT.clear();

        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODEL);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);

        final FloatBuffer model = MODEL;
        final FloatBuffer projection = PROJECTION;
        final IntBuffer viewport = VIEWPORT;

        final double ex = model.get(0) * x + model.get(4) * y + model.get(8) * z + model.get(12);
        final double ey = model.get(1) * x + model.get(5) * y + model.get(9) * z + model.get(13);
        final double ez = model.get(2) * x + model.get(6) * y + model.get(10) * z + model.get(14);
        final double ew = model.get(3) * x + model.get(7) * y + model.get(11) * z + model.get(15);

        final double cx = projection.get(0) * ex + projection.get(4) * ey + projection.get(8) * ez + projection.get(12) * ew;
        final double cy = projection.get(1) * ex + projection.get(5) * ey + projection.get(9) * ez + projection.get(13) * ew;
        final double cz = projection.get(2) * ex + projection.get(6) * ey + projection.get(10) * ez + projection.get(14) * ew;
        final double cw = projection.get(3) * ex + projection.get(7) * ey + projection.get(11) * ez + projection.get(15) * ew;

        // Behind the camera, there is no screen position, and dividing by a negative w would mirror
        // the point onto the front of the screen.
        if (cw <= 0.0D) {
            return false;
        }

        out[0] = (float) ((cx / cw * 0.5D + 0.5D) * viewport.get(2) + viewport.get(0));
        out[1] = (float) ((cy / cw * 0.5D + 0.5D) * viewport.get(3) + viewport.get(1));
        out[2] = (float) (cz / cw);

        return true;
    }

    /**
     * Draws text in GUI pixels, over everything.
     *
     * <p>The font renderer draws in pixels, so the world matrices are pushed and replaced with a
     * pixel-space ortho, then restored. Depth is off for the duration: a mob's tag is meant to be
     * read, not occluded by the mob it belongs to or by the terrain in between.</p>
     *
     * <p>Coordinates are GUI pixels (window pixels divided by the GUI scale), which is the space the
     * ortho is set up in. {@code Scale} is applied around the anchor point so the text grows away
     * from its centre instead of drifting off the mob.</p>
     */
    private void drawTextAt(String text, float pixelX, float pixelY, int colour, int guiScale) {
        final float scaledWidth = mc.displayWidth / (float) guiScale;
        final float scaledHeight = mc.displayHeight / (float) guiScale;
        final float scaleFactor = (float) scale.getInput();

        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, scaledWidth, scaledHeight, 0.0, -1000.0, 1000.0);

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_TEXTURE_2D);

        GL11.glTranslatef(pixelX, pixelY, 0.0f);
        GL11.glScalef(scaleFactor, scaleFactor, 1.0f);

        mc.fontRendererObj.drawString(
                text,
                -mc.fontRendererObj.getStringWidth(text) / 2.0F,
                -mc.fontRendererObj.FONT_HEIGHT - 2.0F,
                colour,
                dropShadow.isToggled()
        );

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
    }

    /** The GUI scale in use, which converts window pixels to the font renderer's pixels. */
    private int guiScale() {
        return new ScaledResolution(mc).getScaleFactor();
    }

    /**
     * Whether a non-player living entity gets a tag.
     *
     * <p>Armour stands are excluded outright: they are made for holograms and display, their "name"
     * is often a whole line of shop text, and tagging them would put a pill over every hologram on a
     * lobby server. Everything else is a plain opt-in plus a distance check.</p>
     */
    private boolean showMob(EntityLivingBase entity) {
        if (!showMobs.isToggled() || entity instanceof EntityArmorStand) {
            return false;
        }

        if (entity.deathTime != 0) {
            return false;
        }

        if (!showInvis.isToggled() && entity.isInvisible()) {
            return false;
        }

        // AntiBot treats every non-player as a bot by design, so it is deliberately not consulted
        // here — it answers "is this a player worth hitting", not "is this a real entity".
        if (mc.thePlayer.getDistanceToEntity(entity) > mobRange.getInput()) {
            return false;
        }

        return !mobsWithTagOnly.isToggled() || entity.hasCustomName();
    }

    /**
     * The name to draw, with the incoming pre-1.13 colour codes handled.
     *
     * <p>Players keep the text exactly as it arrives, because the server owns their display name and
     * the formatting is usually the point. A mob's name is only used when it has one; otherwise the
     * entity's registry name is tidied up ("Zombie", "Cow"), since "entity.Zombie.name" is not
     * something to put in a tag.</p>
     */
    private String displayNameOf(EntityLivingBase entity, boolean player) {
        if (player || entity.hasCustomName()) {
            final String display = entity.getDisplayName().getFormattedText();
            if (!display.isEmpty()) {
                return display;
            }
        }

        final String unlocalised = entity.getName();
        if (unlocalised == null || unlocalised.isEmpty()) {
            return entity.getClass().getSimpleName();
        }

        // Unnamed mobs fall through to the raw name. Vanilla answers with the localised key
        // ("entity.Zombie.name"), which has to be reduced to its middle word; anything else is
        // already something readable, like a mod's own "Pig" or "minecraft:pig".
        if (unlocalised.startsWith("entity.") && unlocalised.endsWith(".name")) {
            return unlocalised.substring("entity.".length(), unlocalised.length() - ".name".length());
        }

        final int namespace = unlocalised.indexOf(':');
        if (namespace < 0 || namespace == unlocalised.length() - 1) {
            return unlocalised;
        }

        return unlocalised.substring(namespace + 1);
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