package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.utils.ModeOnly;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.glu.GLU;

import java.awt.Color;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * One ESP covering all three entity groups, each behind its own toggle.
 *
 * <p>{@link ESP} already exists and handles players only, and {@link ItemESP} handles drops only, so
 * this is the combined view: {@code Players}, {@code Mobs} and {@code Items} can be mixed freely.
 * The two existing modules are untouched, so a profile can keep using either instead.</p>
 *
 * <p>Draw style and colour rule are one setting each rather than a setting per group, so the box
 * stays readable instead of turning into three parallel lists. Static mode is what makes it
 * per-group: each group keeps its own colour and they only collapse onto one rule when a gradient
 * mode is chosen.</p>
 *
 * <p>Every drawing mode runs in the 3D pass with the depth test off, the approach
 * {@code EspCorners} and {@code BedESP} use, so entities behind terrain still show. The 2D mode is
 * the exception: it projects the eight box corners and then swaps in an ortho matrix to draw the
 * rectangle in pixels.</p>
 *
 * <p>Hurt players are forced to red before the colour mode, the same override {@link ESP} applies.
 * That check wins over friends and over every colour rule, because a player you just hit is the one
 * entity you cannot afford to misread.</p>
 */
public class EntityESP extends Module {
    private static final int MODE_BOX = 0;
    private static final int MODE_CORNERS = 1;
    private static final int MODE_2D = 2;

    private static final int COLOR_STATIC = 0;
    private static final int COLOR_DISTANCE = 1;
    private static final int COLOR_HEALTH = 2;
    private static final int COLOR_RAINBOW = 3;

    private static final String[] DRAW_MODES = {"Box", "Corners", "2D"};
    private static final String[] COLOR_MODES = {"Static", "Distance", "Health", "Rainbow"};

    /**
     * Junk that clutters a highlight without being worth it. Bare registry paths, so a modded item
     * with a different domain is not swept in by accident. Shares the list {@link ItemESP} uses.
     */
    private static final Set<String> TRIVIAL = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "bone", "string", "flint", "wheat_seeds", "rotten_egg", "spider_eye", "clay_ball"
    )));

    private final ButtonSetting players;
    private final ButtonSetting mobs;
    private final ButtonSetting items;
    private final ModeSetting mode;
    private final ModeSetting colorMode;
    private final ColorSetting playerColor;
    private final ColorSetting mobColor;
    private final ColorSetting itemColor;
    private final ColorSetting nearColor;
    private final ColorSetting farColor;
    private final SliderSetting range;
    private final SliderSetting expand;
    private final SliderSetting lineWidth;
    private final SliderSetting cornerLength;
    private final SliderSetting rainbowSpeed;
    private final ButtonSetting fill;
    private final ButtonSetting showInvisible;
    private final ButtonSetting showFriends;
    private final ButtonSetting ignoreBots;
    private final ButtonSetting hostileOnly;
    private final ButtonSetting itemName;
    private final ButtonSetting trivial;

    private int playerCount;
    private int mobCount;
    private int itemCount;

    public EntityESP() {
        super("EntityESP", category.render, "Highlights players, mobs and dropped items through walls.");

        this.registerSetting(players = new ButtonSetting("Players", true));
        this.registerSetting(mobs = new ButtonSetting("Mobs", true, "Hostile and passive living entities."));
        this.registerSetting(items = new ButtonSetting("Items", true, "Dropped item entities."));

        this.registerSetting(mode = new ModeSetting("Mode", DRAW_MODES, MODE_BOX));
        this.registerSetting(colorMode = new ModeSetting("ColorMode", COLOR_MODES, COLOR_STATIC));

        this.registerSetting(playerColor = new ColorSetting(
                "Player color", new Color(255, 80, 80, 160).getRGB(), () -> colorMode.getInput() == COLOR_STATIC));
        this.registerSetting(mobColor = new ColorSetting(
                "Mob color", new Color(255, 190, 60, 160).getRGB(), () -> colorMode.getInput() == COLOR_STATIC));
        this.registerSetting(itemColor = new ColorSetting(
                "Item color", new Color(90, 180, 255, 160).getRGB(), () -> colorMode.getInput() == COLOR_STATIC));

        this.registerSetting(nearColor = new ColorSetting(
                "Near", new Color(0, 255, 0, 160).getRGB(), new ModeOnly(colorMode, COLOR_DISTANCE)));
        this.registerSetting(farColor = new ColorSetting(
                "Far", new Color(255, 0, 0, 160).getRGB(), new ModeOnly(colorMode, COLOR_DISTANCE)));
        this.registerSetting(rainbowSpeed = new SliderSetting(
                "Rainbow speed", 2.0, 0.1, 20.0, 0.1, new ModeOnly(colorMode, COLOR_RAINBOW)));

        this.registerSetting(range = new SliderSetting("Range", 128.0, 1.0, 512.0, 1.0, "blocks"));
        this.registerSetting(expand = new SliderSetting("Expand", 0.1, 0.0, 1.0, 0.05, "blocks"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 2.0, 0.5, 5.0, 0.5));
        this.registerSetting(fill = new ButtonSetting(
                "Fill", true, new ModeOnly(mode, MODE_BOX), "Fills the box. Off in 2D and Corners."));
        this.registerSetting(cornerLength = new SliderSetting(
                "Corner length", 0.3, 0.05, 1.0, 0.05, "blocks", new ModeOnly(mode, MODE_CORNERS)));

        this.registerSetting(showInvisible = new ButtonSetting("Show invisible", true, () -> players.isToggled()));
        this.registerSetting(showFriends = new ButtonSetting(
                "Show friends", true, () -> players.isToggled(), "Friends are still highlighted, just in your colour."));
        this.registerSetting(ignoreBots = new ButtonSetting(
                "Ignore bots", true, () -> players.isToggled(), "Skips entities the AntiBot module flags."));
        this.registerSetting(hostileOnly = new ButtonSetting(
                "Hostile only", false, () -> mobs.isToggled(), "Off shows passive animals too."));
        this.registerSetting(itemName = new ButtonSetting(
                "Item name", false, () -> items.isToggled(), "Draws the item name above the box."));
        this.registerSetting(trivial = new ButtonSetting(
                "Trivial", false, () -> items.isToggled(), "Also highlights bones, string, seeds and similar junk."));
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        playerCount = 0;
        mobCount = 0;
        itemCount = 0;

        float partialTicks = event.getPartialTicks();
        double max = range.getInput();

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity == mc.thePlayer || entity.isDead
                    || mc.thePlayer.getDistanceToEntity(entity) > max) {
                continue;
            }

            // Players are checked before mobs because EntityPlayer extends EntityLivingBase, and
            // an EntityItem is neither, so the three groups never overlap.
            if (entity instanceof EntityPlayer) {
                if (players.isToggled() && validPlayer((EntityPlayer) entity)) {
                    draw(entity, playerColor.getValue(), partialTicks);
                    playerCount++;
                }
            } else if (entity instanceof EntityItem) {
                if (items.isToggled() && validItem((EntityItem) entity)) {
                    draw(entity, itemColor.getValue(), partialTicks);
                    itemCount++;
                }
            } else if (entity instanceof EntityLivingBase) {
                if (mobs.isToggled() && validMob((EntityLivingBase) entity)) {
                    draw(entity, mobColor.getValue(), partialTicks);
                    mobCount++;
                }
            }
        }
    }

    @Override
    public void onDisable() {
        playerCount = 0;
        mobCount = 0;
        itemCount = 0;
    }

    @Override
    public String getInfo() {
        int total = playerCount + mobCount + itemCount;

        return total == 0 ? "" : playerCount + "/" + mobCount + "/" + itemCount;
    }

    private boolean validPlayer(EntityPlayer player) {
        if (player.deathTime != 0) {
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

    private boolean validMob(EntityLivingBase mob) {
        // Armor stands are living but are scenery, not a target.
        if (mob.deathTime != 0 || mob instanceof EntityArmorStand) {
            return false;
        }
        // EntityMob is the top of the hostile tree here: zombies, skeletons, creepers, spiders,
        // endermen and the rest extend it, while passives come through EntityCreature. It is the
        // same test TriggerBot and AuraLB use. Slimes, magma cubes and ghasts sit beside it in
        // net.minecraft.entity.monster but extend EntityLivingBase directly, so they count as
        // non-hostile.
        return !hostileOnly.isToggled() || mob instanceof EntityMob;
    }

    private boolean validItem(EntityItem item) {
        ItemStack stack = item.getEntityItem();

        if (stack == null || stack.stackSize <= 0) {
            return false;
        }
        return trivial.isToggled() || !isTrivial(stack);
    }

    private void draw(Entity entity, int baseColor, float partialTicks) {
        int color = colorFor(entity, baseColor);
        AxisAlignedBB box = boxFor(entity, partialTicks);

        switch ((int) mode.getInput()) {
            case MODE_CORNERS:
                drawCorners(box, color);
                break;
            case MODE_2D:
                draw2D(box, color);
                break;
            default:
                drawBox(box, color);
                break;
        }

        if (entity instanceof EntityItem && itemName.isToggled()) {
            drawName(((EntityItem) entity).getEntityItem(), box, color);
        }
    }

    /**
     * Resolves the colour mode. {@code base} is the group's own colour, which doubles as the
     * fallback whenever a mode has nothing to work from — Health cannot describe an item, so items
     * keep their own colour under it.
     */
    private int colorFor(Entity entity, int base) {
        // Checked before the colour mode, and wins over it.
        if (entity instanceof EntityPlayer && ((EntityPlayer) entity).hurtTime > 0) {
            return Color.RED.getRGB();
        }

        switch ((int) colorMode.getInput()) {
            case COLOR_DISTANCE:
                return distanceColor(entity);
            case COLOR_HEALTH:
                return entity instanceof EntityLivingBase ? healthColor((EntityLivingBase) entity) : base;
            case COLOR_RAINBOW:
                return rainbowColor(entity, base);
            default:
                return base;
        }
    }

    private int distanceColor(Entity entity) {
        // Normalised over the module's own range, so the ramp always spans what is on screen.
        double max = range.getInput();
        float t = (float) (Math.min(mc.thePlayer.getDistanceToEntity(entity), max) / max);

        int near = nearColor.getValue();
        int far = farColor.getValue();

        int r = Math.round(((far >> 16) & 255) * t + ((near >> 16) & 255) * (1 - t));
        int g = Math.round(((far >> 8) & 255) * t + ((near >> 8) & 255) * (1 - t));
        int b = Math.round((far & 255) * t + (near & 255) * (1 - t));
        int a = Math.round(((far >> 24) & 255) * t + ((near >> 24) & 255) * (1 - t));

        return new Color(r, g, b, a).getRGB();
    }

    private static int healthColor(EntityLivingBase entity) {
        float health = entity.getHealth() / entity.getMaxHealth();
        int green = (int) (255 * Math.max(0.0F, Math.min(1.0F, health)));

        return new Color(255, green, 0, 200).getRGB();
    }

    private int rainbowColor(Entity entity, int base) {
        int rgb = Utils.getChroma((long) (rainbowSpeed.getInput() * 1000L), entity.getEntityId() * 250L);

        // Keep the base alpha so Rainbow does not suddenly become more or less opaque than the
        // colour it replaced.
        return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, base >> 24 & 255).getRGB();
    }

    /**
     * The entity box moved into render space. The bounding box is in world coordinates, so it is
     * shifted by the interpolated position rather than the tick position, otherwise the box trails
     * the entity by up to a tick while it moves.
     */
    private AxisAlignedBB boxFor(Entity entity, float partialTicks) {
        double x = entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks - mc.getRenderManager().viewerPosX;
        double y = entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partialTicks - mc.getRenderManager().viewerPosY;
        double z = entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partialTicks - mc.getRenderManager().viewerPosZ;

        double grow = expand.getInput();
        AxisAlignedBB bounds = entity.getEntityBoundingBox();

        if (grow > 0.0) {
            bounds = bounds.expand(grow, grow, grow);
        }

        return new AxisAlignedBB(
                bounds.minX - entity.posX + x, bounds.minY - entity.posY + y, bounds.minZ - entity.posZ + z,
                bounds.maxX - entity.posX + x, bounds.maxY - entity.posY + y, bounds.maxZ - entity.posZ + z
        );
    }

    private void drawBox(AxisAlignedBB box, int color) {
        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);

        if (fill.isToggled()) {
            RenderUtils.drawFilledBox(box, color);
        }

        RenderUtils.glColor(color);
        GL11.glLineWidth((float) lineWidth.getInput());
        RenderGlobal.drawSelectionBoundingBox(box);

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }

    /**
     * Strokes only the corners rather than the whole box. Each of the four vertical edges gets a
     * short segment top and bottom, plus horizontal arms, which reads as a box without the visual
     * weight of a full outline on every entity.
     */
    private void drawCorners(AxisAlignedBB box, int color) {
        double length = cornerLength.getInput();

        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glLineWidth((float) lineWidth.getInput());
        RenderUtils.glColor(color);

        double minX = box.minX;
        double minY = box.minY;
        double minZ = box.minZ;
        double maxX = box.maxX;
        double maxY = box.maxY;
        double maxZ = box.maxZ;

        GL11.glBegin(GL11.GL_LINES);

        corner(minX, maxY, minZ, maxY - length, 1, 1, length);
        corner(minX, maxY, maxZ, maxY - length, 1, -1, length);
        corner(maxX, maxY, minZ, maxY - length, -1, 1, length);
        corner(maxX, maxY, maxZ, maxY - length, -1, -1, length);

        corner(minX, minY, minZ, minY + length, 1, 1, length);
        corner(minX, minY, maxZ, minY + length, 1, -1, length);
        corner(maxX, minY, minZ, minY + length, -1, 1, length);
        corner(maxX, minY, maxZ, minY + length, -1, -1, length);

        GL11.glEnd();

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }

    /**
     * Emits one vertical corner segment and the two horizontal arms that turn it into an L shape.
     * {@code sx} and {@code sz} are the inward directions along the two box edges meeting here.
     */
    private static void corner(double x, double y, double z, double endY, int sx, int sz, double length) {
        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x, endY, z);

        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x + sx * length, y, z);

        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x, y, z + sz * length);
    }

    /**
     * Projects all eight corners and draws the bounding rect of the result, so the overlay tracks
     * the real silhouette at any angle instead of assuming a fixed size.
     */
    private void draw2D(AxisAlignedBB box, int color) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        boolean anyVisible = false;

        for (int corner = 0; corner < 8; corner++) {
            float[] point = new float[3];

            if (!project(
                    (corner & 1) == 0 ? box.minX : box.maxX,
                    (corner & 2) == 0 ? box.minY : box.maxY,
                    (corner & 4) == 0 ? box.minZ : box.maxZ,
                    point
            )) {
                continue;
            }

            anyVisible = true;
            minX = Math.min(minX, point[0]);
            minY = Math.min(minY, point[1]);
            maxX = Math.max(maxX, point[0]);
            maxY = Math.max(maxY, point[1]);
        }

        if (!anyVisible) {
            return;
        }

        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);

        // Swap in an ortho matrix so the rectangle can be drawn in raw pixel coordinates.
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, mc.displayWidth, mc.displayHeight, 0.0, -1000.0, 1000.0);

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        float a = alphaOf(color);
        float r = redOf(color);
        float g = greenOf(color);
        float b = blueOf(color);

        if (fill.isToggled()) {
            GL11.glColor4f(r, g, b, a * 0.35F);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2f(minX, minY);
            GL11.glVertex2f(minX, maxY);
            GL11.glVertex2f(maxX, maxY);
            GL11.glVertex2f(maxX, minY);
            GL11.glEnd();
        }

        GL11.glColor4f(r, g, b, a);
        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glBegin(GL11.GL_LINE_LOOP);
        GL11.glVertex2f(minX, minY);
        GL11.glVertex2f(minX, maxY);
        GL11.glVertex2f(maxX, maxY);
        GL11.glVertex2f(maxX, minY);
        GL11.glEnd();

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }

    /**
     * Draws the item label above the box. The projection happens while the world matrices are still
     * current, then an ortho matrix is swapped in so the text can be placed in raw pixels.
     */
    private void drawName(ItemStack stack, AxisAlignedBB box, int color) {
        float[] projected = new float[3];

        if (!project(
                (box.minX + box.maxX) / 2.0,
                box.maxY + 0.15,
                (box.minZ + box.maxZ) / 2.0,
                projected
        )) {
            return;
        }

        String text = stack.stackSize > 1
                ? stack.getDisplayName() + " x" + stack.stackSize
                : stack.getDisplayName();

        // Keep the RGB from the resolved colour but draw the text opaque: the font renderer blends
        // its own shadow into the glyphs, so a translucent value just washes it out.
        int textColor = 0xFF000000 | (color & 0xFFFFFF);

        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, mc.displayWidth, mc.displayHeight, 0.0, -1000.0, 1000.0);

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_TEXTURE_2D);

        mc.fontRendererObj.drawString(
                text,
                projected[0] - mc.fontRendererObj.getStringWidth(text) / 2.0F,
                projected[1] - mc.fontRendererObj.FONT_HEIGHT - 2.0F,
                textColor,
                true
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

    private static boolean isTrivial(ItemStack stack) {
        String registryName = stack.getItem().getRegistryName();

        if (registryName == null) {
            return false;
        }

        int colon = registryName.indexOf(':');

        return TRIVIAL.contains(colon < 0 ? registryName : registryName.substring(colon + 1));
    }

    private static float alphaOf(int color) {
        return (color >> 24 & 255) / 255.0F;
    }

    private static float redOf(int color) {
        return (color >> 16 & 255) / 255.0F;
    }

    private static float greenOf(int color) {
        return (color >> 8 & 255) / 255.0F;
    }

    private static float blueOf(int color) {
        return (color & 255) / 255.0F;
    }

    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer RESULT = BufferUtils.createFloatBuffer(4);

    /**
     * Projects a point that is already relative to the camera into screen space.
     *
     * @return {@code false} when the point is behind the camera, where {@code gluProject} returns
     * mirrored coordinates and a rectangle or label built from them would be nonsense.
     */
    private static boolean project(double x, double y, double z, float[] out) {
        MODEL.clear();
        PROJECTION.clear();
        VIEWPORT.clear();
        RESULT.clear();

        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODEL);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);

        GLU.gluProject((float) x, (float) y, (float) z, MODEL, PROJECTION, VIEWPORT, RESULT);

        if (RESULT.get(2) < 0.0F) {
            return false;
        }

        out[0] = RESULT.get(0);
        out[1] = RESULT.get(1);
        return true;
    }
}