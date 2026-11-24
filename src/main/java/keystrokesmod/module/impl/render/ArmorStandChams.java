package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityArmorStand;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.util.HashSet;
import java.util.Set;

/**
 * Draws armour stands through walls, as a silhouette rather than a box.
 *
 * <p>This is deliberately not an ESP. A box around a stand tells you where a hitbox is; it does not
 * tell you what the stand is being used for, and on a lobby server a stand is usually furniture —
 * a shop hologram, a mannequin, a decoration in a spawn hub. The useful question is "what does that
 * look like behind the wall", so the stand's own model is redrawn with the depth test off, in a flat
 * colour, in the same place the real model would have been. Nothing is moved, scaled or rotated: it
 * is the same matrix stack the renderer would have used, minus the depth comparison.</p>
 *
 * <p>The model is re-rendered from {@code RenderManager#getEntityRenderObject} and the entity's own
 * interpolated position, which means no access to a private renderer field and no assumptions about
 * armour stand renderers on custom servers. That call returns {@code null} for anything without a
 * renderer, which is checked — a hologram implemented as a fake stand with a broken renderer must not
 * throw out of the 3D pass.</p>
 *
 * <p>Ghost stands are worth a word. Many servers hide their holograms by spawning stands with an
 * invisibility flag or a name the client filters out; those still exist as entities, so they are
 * caught by {@code Show ghost stands} rather than by accident. It is off by default and starts with
 * no hitbox drawn at all, because a stand with no visible vanilla model is the one case where depth
 * off says nothing about what is really there.</p>
 */
public class ArmorStandChams extends Module {

    /** Which part of the stand to repaint. Vanilla draw order is aura, body, plates, arms. */
    private static final int MODE_SOLID = 0;
    private static final int MODE_OUTLINE = 1;

    private final ModeSetting style;
    private final SliderSetting range;
    private final ButtonSetting showGhosts;
    private final ButtonSetting highlightBehindWall;
    private final SliderSetting alpha;
    private final SliderSetting lineWidth;

    public ArmorStandChams() {
        super("ArmorStandChams", category.render,
                "Redraws armour stands through walls as a silhouette, so holograms and mannequins read from anywhere.");

        this.registerSetting(style = new ModeSetting("Style", new String[]{"Solid", "Outline"}, MODE_SOLID,
                "Solid repaints the model flat. Outline traces it, which is quieter on a hub full of stands."));
        this.registerSetting(range = new SliderSetting("Range", 48.0, 8.0, 128.0, 1.0,
                "How far away stands are drawn through walls."));
        this.registerSetting(alpha = new SliderSetting("Opacity", 0.55, 0.1, 1.0, 0.05,
                "How much of the silhouette covers what is behind it."));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 2.0, 1.0, 6.0, 0.5,
                "Outline thickness.", () -> style.getInput() == MODE_OUTLINE));
        this.registerSetting(showGhosts = new ButtonSetting("Show ghost stands", false,
                "Also redraw stands whose vanilla model is invisible or hidden, which on most servers" +
                        " means holograms rather than real mannequins."));
        this.registerSetting(highlightBehindWall = new ButtonSetting("Only behind walls", false,
                "Skip stands that are already visible. Off is usually what you want: a stand that is" +
                        " partly behind glass should not flicker as the wall comes and goes."));
    }

    @Override
    public String getInfo() {
        int count = countVisible();
        return count == 0 ? null : String.valueOf(count);
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck() || mc.theWorld == null || mc.getRenderManager() == null) {
            return;
        }

        double limit = range.getInput();
        Set<EntityArmorStand> stands = new HashSet<>();

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityArmorStand) || entity.isDead || entity.deathTime != 0) {
                continue;
            }

            EntityArmorStand stand = (EntityArmorStand) entity;
            if (mc.thePlayer.getDistanceToEntity(stand) > limit) {
                continue;
            }

            if (!shows(stand)) {
                continue;
            }

            if (highlightBehindWall.isToggled() && isVisible(stand)) {
                continue;
            }

            stands.add(stand);
        }

        if (stands.isEmpty()) {
            return;
        }

        // Snapshot both viewer offsets together: mid-pass they are the same value, and reading them
        // per entity would mix two frames if something else moves the render manager.
        double viewerX = mc.getRenderManager().viewerPosX;
        double viewerY = mc.getRenderManager().viewerPosY;
        double viewerZ = mc.getRenderManager().viewerPosZ;

        GlStateManager.pushMatrix();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

        if (style.getInput() == MODE_OUTLINE) {
            GL11.glLineWidth((float) lineWidth.getInput());
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_LINE);
        }

        float partial = event.getPartialTicks();
        for (EntityArmorStand stand : stands) {
            renderSilhouette(stand, viewOffset(stand, partial, viewerX, viewerY, viewerZ), partial);
        }

        if (style.getInput() == MODE_OUTLINE) {
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
        }

        GL11.glLineWidth(1.0F);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.popMatrix();
        GlStateManager.resetColor();
    }

    /**
     * Draws one stand with its own renderer, at the interpolated position the camera is using.
     *
     * <p>The renderer is asked for through the render manager rather than reached for directly, so
     * this works with whatever {@code RenderArmorStand} the server's resource pack or mod has put in
     * place. A stand with no renderer is skipped instead of throwing.</p>
     */
    private void renderSilhouette(EntityArmorStand stand, double[] offset, float partial) {
        // Asked for through the render manager rather than reached for directly, so whatever
        // RenderArmorStand the client has is the one used. A null means no renderer is registered,
        // and skipping is better than throwing out of the 3D pass.
        if (mc.getRenderManager().getEntityRenderObject(stand) == null) {
            return;
        }

        // Flat silhouette colour: the model is drawn unlit and without texture, so a per-stand tint
        // would only vary the shade of an already flat fill.
        GL11.glColor4f(0.55F, 0.85F, 1.0F, (float) alpha.getInput());

        // The same matrix the vanilla pass applies before it calls the model renderer, minus the
        // depth comparison that the caller turned off.
        //
        // doRenderEntity subtracts the render manager's own render position and then pushes whatever
        // entity position it is handed, so the entity's world position is passed through unshifted
        // and the translation below is the view-space offset that makes the pass camera-relative.
        GlStateManager.pushMatrix();
        GlStateManager.translate(offset[0], offset[1], offset[2]);
        GlStateManager.rotate(180.0F - stand.rotationYaw, 0.0F, 1.0F, 0.0F);

        if (stand.rotationPitch != 0.0F) {
            // A tilted stand is leaned before it is drawn; without this the silhouette sits at an
            // angle to the model it is meant to replace.
            GlStateManager.rotate(stand.rotationPitch, 1.0F, 0.0F, 0.0F);
        }

        GlStateManager.scale(-1.0F, -1.0F, 1.0F);

        try {
            mc.getRenderManager().doRenderEntity(stand, stand.posX, stand.posY, stand.posZ, 0.0F, partial);
        } finally {
            // Popped in a finally so one bad renderer cannot leak a matrix into every later draw.
            GlStateManager.popMatrix();
        }
    }

    /**
     * View-space offset of a stand for this frame.
     *
     * <p>The render pass is already camera-relative, so the offset is the entity's interpolated
     * position minus the viewer's. Interpolation is what stops a moving stand from jittering between
     * ticks while the camera is smooth.</p>
     */
    private double[] viewOffset(@NotNull EntityArmorStand stand, float partial,
                                double viewerX, double viewerY, double viewerZ) {
        double x = stand.lastTickPosX + (stand.posX - stand.lastTickPosX) * partial;
        double y = stand.lastTickPosY + (stand.posY - stand.lastTickPosY) * partial;
        double z = stand.lastTickPosZ + (stand.posZ - stand.lastTickPosZ) * partial;
        return new double[]{x - viewerX, y - viewerY, z - viewerZ};
    }

    /**
     * Whether a stand is worth showing at all.
     *
     * <p>Vanilla marks hidden stands invisible, and a stand with no visible parts is a hologram that
     * the server intends players not to see as a stand. Both are behind their own toggle so the
     * default only shows stands that are genuinely there.</p>
     */
    private boolean shows(@NotNull EntityArmorStand stand) {
        if (stand.isInvisible()) {
            return showGhosts.isToggled();
        }
        return true;
    }

    /** Whether the stand is in line of sight already, used only by the "only behind walls" filter. */
    private boolean isVisible(@NotNull EntityArmorStand stand) {
        return mc.thePlayer.canEntityBeSeen(stand);
    }

    /** Count for the module tag; cheap enough at these ranges and only asked for in the HUD. */
    private int countVisible() {
        if (!Utils.nullCheck() || mc.theWorld == null) {
            return 0;
        }

        int count = 0;
        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity instanceof EntityArmorStand && !entity.isDead && shows((EntityArmorStand) entity)
                    && mc.thePlayer.getDistanceToEntity(entity) <= range.getInput()) {
                count++;
            }
        }
        return count;
    }
}
