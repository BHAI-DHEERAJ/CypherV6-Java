package keystrokesmod.module.impl.legit;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.awt.*;

import static org.lwjgl.opengl.GL11.*;

/**
 * Corner ESP drawn in world space during {@link Render3DEvent}, the same way
 * {@code MurderMystery} highlights roles: the entity box is expanded into an
 * {@link AxisAlignedBB} in render coordinates and stroked as plain lines with the depth test off,
 * so it shows through terrain. No matrix projection and no second HUD pass is involved.
 *
 * <p>Only the four corners are stroked. Each of the four vertical edges gets a short segment at the
 * top and one at the bottom, optionally with horizontal stubs, which reads as a box without the
 * solid outline and fill a full box ESP produces.</p>
 */
public class EspCorners extends Module {

    private final SliderSetting maxDistance;
    private final SliderSetting cornerLength;
    private final SliderSetting lineWidth;
    private final ButtonSetting stubs;
    private final ButtonSetting showInvis;
    private final ButtonSetting rainbow;
    private final SliderSetting red;
    private final SliderSetting green;
    private final SliderSetting blue;

    private int rgb = Color.RED.getRGB();

    public EspCorners() {
        super("EspCorners", category.render, "Corner-only player ESP drawn in world space, visible through walls.");

        this.registerSetting(maxDistance = new SliderSetting("Max distance", 128.0, 1.0, 256.0, 1.0));
        this.registerSetting(showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(cornerLength = new SliderSetting("Corner length", 0.3, 0.05, 1.0, 0.05, "blocks"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 2.0, 0.5, 5.0, 0.5));
        this.registerSetting(stubs = new ButtonSetting("Horizontal stubs", true, "Adds the short horizontal arms on each corner."));
        this.registerSetting(red = new SliderSetting("Red", 255.0, 0.0, 255.0, 1.0));
        this.registerSetting(green = new SliderSetting("Green", 0.0, 0.0, 255.0, 1.0));
        this.registerSetting(blue = new SliderSetting("Blue", 0.0, 0.0, 255.0, 1.0));
        this.registerSetting(rainbow = new ButtonSetting("Rainbow", false));
    }

    @Override
    public void guiUpdate() {
        this.rgb = new Color(
                (int) red.getInput(),
                (int) green.getInput(),
                (int) blue.getInput()
        ).getRGB();
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        int color = rainbow.isToggled() ? Utils.getChroma(2L, 0L) : this.rgb;

        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (isValid(player)) {
                renderCorners(player, color);
            }
        }
    }

    private void renderCorners(EntityPlayer player, int color) {
        double partial = Utils.getTimer().renderPartialTicks;

        double x = player.lastTickPosX + (player.posX - player.lastTickPosX) * partial - mc.getRenderManager().viewerPosX;
        double y = player.lastTickPosY + (player.posY - player.lastTickPosY) * partial - mc.getRenderManager().viewerPosY;
        double z = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * partial - mc.getRenderManager().viewerPosZ;

        AxisAlignedBB box = player.getEntityBoundingBox().expand(0.1D, 0.1D, 0.1D);

        double minX = box.minX - player.posX + x;
        double minY = box.minY - player.posY + y;
        double minZ = box.minZ - player.posZ + z;
        double maxX = box.maxX - player.posX + x;
        double maxY = box.maxY - player.posY + y;
        double maxZ = box.maxZ - player.posZ + z;

        float a = (color >> 24 & 255) / 255.0F;
        float r = (color >> 16 & 255) / 255.0F;
        float g = (color >> 8 & 255) / 255.0F;
        float b = (color & 255) / 255.0F;

        GL11.glPushMatrix();
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL_BLEND);
        GL11.glDisable(GL_TEXTURE_2D);
        GL11.glDisable(GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glColor4f(r, g, b, a);

        double length = cornerLength.getInput();
        boolean arms = stubs.isToggled();

        GL11.glBegin(GL_LINES);

        // Each of the four vertical edges gets one segment at the top and one at the bottom.
        // sx / sz point the horizontal arms inward along the box edges.
        verticalCorner(minX, maxY, minZ, maxY - length, 1, 1, arms, length);
        verticalCorner(minX, maxY, maxZ, maxY - length, 1, -1, arms, length);
        verticalCorner(maxX, maxY, minZ, maxY - length, -1, 1, arms, length);
        verticalCorner(maxX, maxY, maxZ, maxY - length, -1, -1, arms, length);

        verticalCorner(minX, minY, minZ, minY + length, 1, 1, arms, length);
        verticalCorner(minX, minY, maxZ, minY + length, 1, -1, arms, length);
        verticalCorner(maxX, minY, minZ, minY + length, -1, 1, arms, length);
        verticalCorner(maxX, minY, maxZ, minY + length, -1, -1, arms, length);

        GL11.glEnd();

        GL11.glEnable(GL_TEXTURE_2D);
        GL11.glEnable(GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);
        GL11.glPopMatrix();
    }

    /**
     * Emits the vertical segment for one corner and, when stubs are on, the two horizontal arms
     * that turn it into an L shape. {@code sx} and {@code sz} are the inward directions along the
     * two box edges meeting at that corner.
     */
    private static void verticalCorner(double x, double y, double z, double endY,
                                       int sx, int sz, boolean arms, double length) {
        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x, endY, z);

        if (!arms) {
            return;
        }

        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x + sx * length, y, z);

        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x, y, z + sz * length);
    }

    private boolean isValid(EntityPlayer player) {
        if (player == null || player == mc.thePlayer || player.isDead) {
            return false;
        }
        if (player.deathTime != 0 || AntiBot.isBot(player)) {
            return false;
        }
        if (player.isInvisible() && !showInvis.isToggled()) {
            return false;
        }
        return mc.thePlayer.getDistanceToEntity(player) <= maxDistance.getInput();
    }
}