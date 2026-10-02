package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.AxisAlignedBB;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.GL11.*;

/**
 * Flat rectangle drawn in screen space around the projected entity box.
 *
 * <p>All eight corners of the bounding box are projected and the rectangle is the bounding rect of
 * those points, so the overlay tracks the entity's real silhouette at any angle instead of assuming a
 * fixed size. The projection happens in the 3D pass, then the matrices are swapped for an ortho
 * screen-space one so the rectangle can be drawn in pixels.</p>
 */
public class Esp2DMode extends EspMode {
    private final SliderSetting expand;
    private final SliderSetting lineWidth;
    private final ButtonSetting fill;
    private final ButtonSetting roundedCorners;

    public Esp2DMode(ESP parent) {
        super("2D", parent);

        this.registerSetting(expand = new SliderSetting("Expand", 0.0, -4.0, 20.0, 1.0, "px"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.0, 0.5, 5.0, 0.5));
        this.registerSetting(fill = new ButtonSetting("Fill", false, "Fills the rectangle with a dim version of the colour."));
        this.registerSetting(roundedCorners = new ButtonSetting("Rounded corners", true));
    }

    @Override
    public void render(EntityLivingBase entity, int color) {
        double[] pos = relativePosition(entity);
        AxisAlignedBB box = entity.getEntityBoundingBox();

        float[] point = new float[3];
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        boolean visible = false;

        for (int corner = 0; corner < 8; corner++) {
            double x = (corner & 1) == 0 ? box.minX : box.maxX;
            double y = (corner & 2) == 0 ? box.minY : box.maxY;
            double z = (corner & 4) == 0 ? box.minZ : box.maxZ;

            if (!project(x - entity.posX + pos[0], y - entity.posY + pos[1], z - entity.posZ + pos[2], point)) {
                continue;
            }

            visible = true;
            minX = Math.min(minX, point[0]);
            minY = Math.min(minY, point[1]);
            maxX = Math.max(maxX, point[0]);
            maxY = Math.max(maxY, point[1]);
        }

        if (!visible) {
            return;
        }

        float offset = (float) expand.getInput();
        minX -= offset;
        minY -= offset;
        maxX += offset;
        maxY += offset;

        float a = alphaOf(color);
        float r = redOf(color);
        float g = greenOf(color);
        float b = blueOf(color);

        GL11.glPushMatrix();
        GL11.glEnable(GL_BLEND);
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL_TEXTURE_2D);
        GL11.glDisable(GL_DEPTH_TEST);
        GL11.glDepthMask(false);

        // Swap in an ortho matrix so the rectangle can be drawn in raw pixel coordinates.
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0D, mc.displayWidth, mc.displayHeight, 0.0D, -1000.0D, 1000.0D);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        if (fill.isToggled()) {
            GL11.glColor4f(r, g, b, a * 0.35F);
            GL11.glBegin(GL_QUADS);
            GL11.glVertex2f(minX, minY);
            GL11.glVertex2f(minX, maxY);
            GL11.glVertex2f(maxX, maxY);
            GL11.glVertex2f(maxX, minY);
            GL11.glEnd();
        }

        GL11.glColor4f(r, g, b, a);
        GL11.glLineWidth((float) lineWidth.getInput());

        if (roundedCorners.isToggled()) {
            rectangle(minX, minY, maxX, maxY);
        } else {
            GL11.glBegin(GL_LINE_LOOP);
            GL11.glVertex2f(minX, minY);
            GL11.glVertex2f(minX, maxY);
            GL11.glVertex2f(maxX, maxY);
            GL11.glVertex2f(maxX, minY);
            GL11.glEnd();
        }

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);

        GL11.glEnable(GL_TEXTURE_2D);
        GL11.glEnable(GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);
        GL11.glPopMatrix();
    }

    private static void rectangle(float x1, float y1, float x2, float y2) {
        float radius = Math.min(3.0F, Math.min(x2 - x1, y2 - y1) / 3.0F);

        GL11.glBegin(GL_LINE_STRIP);

        arc(x2 - radius, y1, radius, -90.0F, 0.0F);
        arc(x2, y1 + radius, radius, 0.0F, 90.0F);
        arc(x2 - radius, y2, radius, 90.0F, 180.0F);
        arc(x1, y2 - radius, radius, 180.0F, 270.0F);
        arc(x1, y1 + radius, radius, 270.0F, 360.0F);

        GL11.glEnd();
    }

    private static void arc(float centreX, float centreY, float radius, float from, float to) {
        int steps = 4;

        for (int step = 0; step <= steps; step++) {
            double angle = Math.toRadians(from + (to - from) * step / steps);
            GL11.glVertex2f(
                    centreX + (float) (Math.cos(angle) * radius),
                    centreY + (float) (Math.sin(angle) * radius)
            );
        }
    }
}