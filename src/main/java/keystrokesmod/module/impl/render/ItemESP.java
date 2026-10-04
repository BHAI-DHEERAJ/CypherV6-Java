package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.Item;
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
import java.util.HashSet;
import java.util.Set;

import static org.lwjgl.opengl.GL11.GL_BLEND;
import static org.lwjgl.opengl.GL11.GL_LINES;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;

/**
 * Blue box around dropped item entities, with an optional item name label.
 *
 * <p>This is deliberately separate from {@link ESP}: that module only walks {@code playerEntities}
 * and draws {@code EntityLivingBase}, so it has no way to reach items. Item boxes are drawn in world
 * space with the depth test off, so a drop behind a wall is still visible — that is the whole point,
 * and it is why the fill is a flat alpha rather than shaded faces.</p>
 *
 * <p>Every item entity is highlighted, including ones thrown by players. {@code Trivial items} is
 * off by default, which is what keeps bones, string and seeds out of the way until you ask for
 * them.</p>
 */
public class ItemESP extends Module {
    private final ColorSetting color;
    private final SliderSetting maximumDistance;
    private final SliderSetting expand;
    private final SliderSetting fill;
    private final SliderSetting lineWidth;
    private final ButtonSetting showName;
    private final ButtonSetting trivialItems;

    /**
     * Drops that are noise more often than loot. Matched on the unlocalised registry name so the set
     * works regardless of the language the client is running in.
     */
    private static final Set<String> TRIVIAL = new HashSet<>(Arrays.asList(
            "bone", "string", "rotten_flesh", "gunpowder", "wheat_seeds", "melon_seeds",
            "pumpkin_seeds", "beetroot_seeds", "poisonous_potato", "feather", "leather",
            "spider_eye", "fermented_spider_eye", "egg", "saddle", "stick", "flint",
            "coal", "dye", "clay_ball", "clay", "brick"
    ));

    private int visible;

    public ItemESP() {
        super("ItemESP", category.render, "Blue highlight and name over dropped item entities.");

        this.registerSetting(color = new ColorSetting("Color", new Color(0, 170, 255, 255).getRGB()));
        this.registerSetting(maximumDistance = new SliderSetting("MaximumDistance", 64.0, 1.0, 256.0, 1.0));
        this.registerSetting(expand = new SliderSetting("Expand", 0.0, -0.2, 0.4, 0.05, "blocks"));
        this.registerSetting(fill = new SliderSetting("Fill", 30, 0, 255, 5, "%"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.5, 0.5, 5.0, 0.5));
        this.registerSetting(showName = new ButtonSetting("Name", true, "Draws the item name and stack size above the box."));
        this.registerSetting(trivialItems = new ButtonSetting("Trivial items", false,
                "Also highlights junk drops: bones, string, seeds, flint and similar."));
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (Utils.nullCheck()) {
            return;
        }

        visible = 0;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityItem)) {
                continue;
            }

            EntityItem item = (EntityItem) entity;
            ItemStack stack = item.getEntityItem();

            if (stack == null || item.isDead) {
                continue;
            }
            if (item.getDistanceToEntity(mc.thePlayer) > maximumDistance.getInput()) {
                continue;
            }
            if (!trivialItems.isToggled() && isTrivial(stack)) {
                continue;
            }

            visible++;
            render(item, stack);
        }
    }

    private static boolean isTrivial(ItemStack stack) {
        return TRIVIAL.contains(Item.itemRegistry.getNameForObject(stack.getItem()));
    }

    private void render(EntityItem item, ItemStack stack) {
        int argb = color.getValue();
        float a = (argb >> 24 & 255) / 255.0F;
        float r = (argb >> 16 & 255) / 255.0F;
        float g = (argb >> 8 & 255) / 255.0F;
        float b = (argb & 255) / 255.0F;

        double partial = Utils.getTimer().renderPartialTicks;
        double x = item.lastTickPosX + (item.posX - item.lastTickPosX) * partial - mc.getRenderManager().viewerPosX;
        double y = item.lastTickPosY + (item.posY - item.lastTickPosY) * partial - mc.getRenderManager().viewerPosY;
        double z = item.lastTickPosZ + (item.posZ - item.lastTickPosZ) * partial - mc.getRenderManager().viewerPosZ;

        AxisAlignedBB box = item.getEntityBoundingBox().expand(expand.getInput(), expand.getInput(), expand.getInput());

        double minX = box.minX - item.posX + x;
        double minY = box.minY - item.posY + y;
        double minZ = box.minZ - item.posZ + z;
        double maxX = box.maxX - item.posX + x;
        double maxY = box.maxY - item.posY + y;
        double maxZ = box.maxZ - item.posZ + z;

        GL11.glPushMatrix();
        GL11.glEnable(GL_BLEND);
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glColor4f(r, g, b, a);

        float fillAlpha = (float) fill.getInput() / 255.0F;

        if (fillAlpha > 0) {
            GL11.glColor4f(r, g, b, a * fillAlpha);
            GL11.glBegin(GL_QUADS);

            quad(minX, minY, minZ, maxX, maxY, maxZ, 0, 1, 2, false);
            quad(minX, minY, minZ, maxX, maxY, maxZ, 0, 1, 2, true);
            quad(minX, minY, minZ, maxX, maxY, maxZ, 0, 2, 1, false);
            quad(minX, minY, minZ, maxX, maxY, maxZ, 0, 2, 1, true);
            quad(minX, minY, minZ, maxX, maxY, maxZ, 2, 1, 0, false);
            quad(minX, minY, minZ, maxX, maxY, maxZ, 2, 1, 0, true);

            GL11.glEnd();
            GL11.glColor4f(r, g, b, a);
        }

        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glBegin(GL_LINES);

        edge(minX, minY, minZ, maxX, minY, minZ);
        edge(minX, maxY, minZ, maxX, maxY, minZ);
        edge(minX, minY, maxZ, maxX, minY, maxZ);
        edge(minX, maxY, maxZ, maxX, maxY, maxZ);
        edge(minX, minY, minZ, minX, maxY, minZ);
        edge(maxX, minY, minZ, maxX, maxY, minZ);
        edge(minX, minY, maxZ, minX, maxY, maxZ);
        edge(maxX, minY, maxZ, maxX, maxY, maxZ);
        edge(minX, minY, minZ, minX, minY, maxZ);
        edge(minX, maxY, minZ, minX, maxY, maxZ);
        edge(maxX, minY, minZ, maxX, minY, maxZ);
        edge(maxX, maxY, minZ, maxX, maxY, maxZ);

        GL11.glEnd();

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);

        if (showName.isToggled()) {
            drawName(stack, (minX + maxX) / 2.0, maxY, (minZ + maxZ) / 2.0, argb);
        }

        GL11.glPopMatrix();
    }

    /** One quad, spanning {@code ax}/{@code az} and pinned to either edge of {@code fixed}. */
    private static void quad(double minX, double minY, double minZ,
                             double maxX, double maxY, double maxZ,
                             int ax, int az, int fixed, boolean high) {
        double[] lo = {minX, minY, minZ};
        double[] hi = {maxX, maxY, maxZ};

        double at = high ? hi[fixed] : lo[fixed];
        int[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};

        for (int[] corner : corners) {
            GL11.glVertex3d(
                    corner[0] == 0 ? lo[ax] : hi[ax],
                    corner[1] == 0 ? lo[az] : hi[az],
                    at
            );
        }
    }

    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }

    /**
     * Draws the name centred above the box. Alpha from the colour setting is dropped: the font
     * renderer blends its own shadow and text together, and a translucent value would just wash it
     * out against the box behind it.
     */
    private void drawName(ItemStack stack, double x, double y, double z, int argb) {
        float[] point = new float[2];

        if (!project(x, y + 0.2, z, point)) {
            return;
        }

        GL11.glEnable(GL11.GL_TEXTURE_2D);

        String name = stack.getDisplayName();
        int count = stack.stackSize;

        if (count > 1) {
            name = name + " x" + count;
        }

        mc.fontRendererObj.drawStringWithShadow(name, (int) point[0] - mc.fontRendererObj.getStringWidth(name) / 2, (int) point[1], argb & 0x00FFFFFF);
    }

    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer RESULT = BufferUtils.createFloatBuffer(4);

    /** Projects a camera-relative point to screen space, skipping anything behind the camera. */
    private boolean project(double x, double y, double z, float[] out) {
        MODEL.clear();
        PROJECTION.clear();
        VIEWPORT.clear();

        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODEL);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);

        RESULT.clear();
        GLU.gluProject((float) x, (float) y, (float) z, MODEL, PROJECTION, VIEWPORT, RESULT);

        if (RESULT.get(2) < 0.0F) {
            return false;
        }

        out[0] = RESULT.get(0);
        out[1] = RESULT.get(1);
        return true;
    }

    @Override
    public String getInfo() {
        return visible + " items";
    }
}