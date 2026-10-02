package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.SliderSetting;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.AxisAlignedBB;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.GL11.*;

/**
 * The old-style 2D box: two vertical rails either side of the entity plus a cap at the top, drawn
 * from the projected head and feet positions.
 *
 * <p>Deliberately not a rectangle. The rails sit at the projected width of the entity and only span
 * from the feet to the head, which is the shape 1.7-era ESP used and what players looking for that
 * silhouette expect.</p>
 */
public class EspLegacy2DMode extends EspMode {
    private final SliderSetting lineWidth;
    private final SliderSetting width;
    private final SliderSetting capWidth;

    public EspLegacy2DMode(ESP parent) {
        super("Legacy 2D", parent);

        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.0, 0.5, 5.0, 0.5));
        this.registerSetting(width = new SliderSetting("Rail spread", 1.0, 0.0, 6.0, 0.5, "x width"));
        this.registerSetting(capWidth = new SliderSetting("Cap width", 1.0, 0.0, 6.0, 0.5, "x width"));
    }

    @Override
    public void render(EntityLivingBase entity, int color) {
        double[] pos = relativePosition(entity);
        AxisAlignedBB box = entity.getEntityBoundingBox();

        float[] feet = new float[3];
        float[] head = new float[3];

        double x = pos[0];
        double y = pos[1] + box.minY - entity.posY;
        double z = pos[2];

        if (!project(x, y, z, feet)) {
            return;
        }
        if (!project(x, y + (box.maxY - box.minY), z, head)) {
            return;
        }

        // Project the body edges too so the rails widen with distance instead of being a fixed pixel offset.
        float[] left = new float[3];
        float[] right = new float[3];
        double half = (box.maxX - box.minX) / 2.0D;

        boolean hasLeft = project(x - half, y, z, left);
        boolean hasRight = project(x + half, y, z, right);

        float leftEdge = hasLeft ? left[0] : feet[0] - (float) width.getInput();
        float rightEdge = hasRight ? right[0] : feet[0] + (float) width.getInput();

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

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0D, mc.displayWidth, mc.displayHeight, 0.0D, -1000.0D, 1000.0D);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        GL11.glColor4f(r, g, b, a);
        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glBegin(GL_LINES);

        GL11.glVertex2f(leftEdge, feet[1]);
        GL11.glVertex2f(leftEdge, head[1]);

        GL11.glVertex2f(rightEdge, feet[1]);
        GL11.glVertex2f(rightEdge, head[1]);

        GL11.glEnd();

        if (capWidth.getInput() > 0) {
            float inset = Math.min(1.5F, (head[1] - feet[1]) / 8.0F);

            GL11.glBegin(GL_LINES);
            GL11.glVertex2f(leftEdge, head[1] - inset);
            GL11.glVertex2f(rightEdge, head[1] - inset);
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
}