package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ColorSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.EnchantUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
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
 * Highlights dropped item entities.
 *
 * <p>This is a separate module rather than another ESP draw mode. {@code ESP} walks
 * {@code playerEntities} and hands its result to an {@code EspMode}, so reaching an item would mean
 * bending its entity filter and forcing every draw mode to handle a non-{@code EntityLivingBase}.
 * A standalone module keeps that untouched.</p>
 *
 * <p>The box is drawn in world space with the depth test off, the same approach
 * {@code EspCorners} and {@code BedESP} use, so an item behind a wall still shows. The fill is flat
 * rather than shaded: blending six overlapping quads at a fixed sort order washes out the far
 * faces, which reads as uneven alpha rather than a clean highlight.</p>
 *
 * <p>The name label is optional and projects the top of the box into screen space. It takes the
 * colour setting's RGB but forces the alpha to opaque, because the font renderer blends its own
 * shadow into the glyphs and a translucent value just washes the text out against the box behind
 * it.</p>
 *
 * <p>Every item entity is highlighted, including ones the local player threw. {@code Trivial} is off
 * by default, which keeps bones, string, seeds and similar mob-farm spam out of the way until it is
 * asked for. That set is matched against registry names rather than display names so it holds in
 * any language.</p>
 */
public class ItemESP extends Module {
    /**
     * Junk that clutters a highlight without being worth a label. Bare registry paths, so a modded
     * item with a different domain is not swept in by accident.
     */
    private static final Set<String> TRIVIAL = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "bone", "string", "flint", "wheat_seeds", "rotten_egg", "spider_eye", "clay_ball"
    )));

    private final ColorSetting color;
    private final ButtonSetting outline;
    private final ButtonSetting fill;
    private final SliderSetting expand;
    private final SliderSetting range;
    private final ButtonSetting name;
    private final ButtonSetting enchantNames;
    private final ButtonSetting compactEnchants;
    private final ButtonSetting shadow;
    private final ButtonSetting trivial;

    private int drawn;

    public ItemESP() {
        super("ItemESP", category.render, "Highlights dropped items, so you can spot them through walls.");

        this.registerSetting(color = new ColorSetting("Color", new Color(80, 170, 255, 140).getRGB()));
        this.registerSetting(outline = new ButtonSetting("Outline", true, "Strokes the edges of the box."));
        this.registerSetting(fill = new ButtonSetting("Fill", true, "Fills the box with the colour."));
        this.registerSetting(expand = new SliderSetting("Expand", 0.0, 0.0, 1.0, 0.05, "Grows the box on every axis."));
        this.registerSetting(range = new SliderSetting("Range", 64.0, 1.0, 256.0, 1.0, "Ignores items further away than this."));
        this.registerSetting(name = new ButtonSetting("Name", false, "Draws the item name above the box."));
        this.registerSetting(shadow = new ButtonSetting("Shadow", true, () -> name.isToggled(), "Drops a shadow behind the name."));
        this.registerSetting(enchantNames = new ButtonSetting("Enchant names", false,
                () -> name.isToggled(),
                "Adds the item's enchantments under its name, e.g. \"Sharpness V\". Uses the item's" +
                        " own translated names, so it follows the game language."));
        this.registerSetting(compactEnchants = new ButtonSetting("Compact", true,
                () -> name.isToggled() && enchantNames.isToggled(),
                "Shorthand instead of full names (S5 P4) so a heavily enchanted drop stays legible" +
                        " at a distance. Only the combat-relevant ones are listed."));
        this.registerSetting(trivial = new ButtonSetting("Trivial", false, "Also highlights bones, string, seeds and similar junk."));
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        drawn = 0;
        float partialTicks = event.getPartialTicks();

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityItem)) {
                continue;
            }

            EntityItem itemEntity = (EntityItem) entity;
            ItemStack stack = itemEntity.getEntityItem();

            if (stack == null || stack.stackSize <= 0) {
                continue;
            }
            if (!trivial.isToggled() && isTrivial(stack)) {
                continue;
            }
            if (mc.thePlayer.getDistanceToEntity(itemEntity) > range.getInput()) {
                continue;
            }

            draw(itemEntity, stack, partialTicks);
            drawn++;
        }
    }

    @Override
    public void onDisable() {
        drawn = 0;
    }

    @Override
    public String getInfo() {
        return drawn > 0 ? String.valueOf(drawn) : "";
    }

    private void draw(EntityItem entity, ItemStack stack, float partialTicks) {
        double x = entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks - mc.getRenderManager().viewerPosX;
        double y = entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partialTicks - mc.getRenderManager().viewerPosY;
        double z = entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partialTicks - mc.getRenderManager().viewerPosZ;

        double grow = expand.getInput();
        AxisAlignedBB bounds = entity.getEntityBoundingBox();

        if (grow > 0.0) {
            bounds = bounds.expand(grow, grow, grow);
        }

        // The bounding box is in world space, so shift it by the interpolated position instead of
        // the tick position, or the box lags the entity by up to one tick while it is moving.
        AxisAlignedBB box = new AxisAlignedBB(
                bounds.minX - entity.posX + x, bounds.minY - entity.posY + y, bounds.minZ - entity.posZ + z,
                bounds.maxX - entity.posX + x, bounds.maxY - entity.posY + y, bounds.maxZ - entity.posZ + z
        );

        int argb = color.getValue();

        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);

        if (fill.isToggled()) {
            RenderUtils.drawFilledBox(box, argb);
        }

        if (outline.isToggled()) {
            RenderUtils.glColor(argb);
            GL11.glLineWidth(2.0F);
            RenderGlobal.drawSelectionBoundingBox(box);
        }

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();

        if (name.isToggled()) {
            drawName(stack, box, argb);
        }
    }

    /**
     * Draws the label above the box. The projection happens while the world matrices are still
     * current, then an ortho matrix is swapped in so the text can be placed in raw pixels.
     */
    private void drawName(ItemStack stack, AxisAlignedBB box, int argb) {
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

        // The enchantments go on their own line under the name: appended to it, a name plus three
        // enchantments runs far wider than the box it is supposed to label.
        final String enchants;
        if (enchantNames.isToggled()) {
            enchants = compactEnchants.isToggled()
                    ? EnchantUtils.abbreviate(stack)
                    : EnchantUtils.format(stack, 3);
        } else {
            enchants = "";
        }

        // Keep the RGB from the colour setting, but always draw the text opaque.
        int textColor = 0xFF000000 | (argb & 0xFFFFFF);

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

        final float nameY = projected[1] - mc.fontRendererObj.FONT_HEIGHT - 2.0F
                - (enchants.isEmpty() ? 0 : mc.fontRendererObj.FONT_HEIGHT);

        mc.fontRendererObj.drawString(
                text,
                projected[0] - mc.fontRendererObj.getStringWidth(text) / 2.0F,
                nameY,
                textColor,
                shadow.isToggled()
        );

        if (!enchants.isEmpty()) {
            // Same RGB as the name but at reduced brightness: the enchantments are a detail, and
            // full-strength text under the name competes with it for the same glance.
            final int enchantColor = 0xFF000000 | ((argb & 0xFFFFFF) & 0xBFBFBF);
            mc.fontRendererObj.drawString(
                    enchants,
                    projected[0] - mc.fontRendererObj.getStringWidth(enchants) / 2.0F,
                    nameY + mc.fontRendererObj.FONT_HEIGHT,
                    enchantColor,
                    shadow.isToggled()
            );
        }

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

    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer RESULT = BufferUtils.createFloatBuffer(4);

    /**
     * Projects a point that is already relative to the camera into screen space.
     *
     * @return {@code false} when the point is behind the camera, where {@code gluProject} returns
     * mirrored coordinates and a label built from them would land in the wrong place.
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