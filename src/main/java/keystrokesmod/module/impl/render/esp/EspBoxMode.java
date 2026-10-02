package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.AxisAlignedBB;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.GL11.*;

/**
 * Full wireframe box in world space with an optional translucent fill, the default look.
 *
 * <p>Drawn with the depth test off so it shows through terrain, and the fill is a flat alpha rather
 * than face shading, which keeps every face the same brightness and avoids the sort artefacts you get
 * from blending six overlapping quads.</p>
 */
public class EspBoxMode extends EspMode {
    private final SliderSetting expand;
    private final SliderSetting fill;
    private final SliderSetting lineWidth;
    private final ButtonSetting outline;

    public EspBoxMode(ESP parent) {
        super("Box", parent);

        this.registerSetting(expand = new SliderSetting("Expand", 0.0, -0.3, 0.5, 0.05, "blocks"));
        this.registerSetting(fill = new SliderSetting("Fill", 40, 0, 255, 5, "%"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.5, 0.5, 5.0, 0.5));
        this.registerSetting(outline = new ButtonSetting("Outline", true, "Draws the twelve box edges."));
    }

    @Override
    public void render(EntityLivingBase entity, int color) {
        double[] pos = relativePosition(entity);
        AxisAlignedBB box = entity.getEntityBoundingBox().expand(expand.getInput(), expand.getInput(), expand.getInput());

        double minX = box.minX - entity.posX + pos[0];
        double minY = box.minY - entity.posY + pos[1];
        double minZ = box.minZ - entity.posZ + pos[2];
        double maxX = box.maxX - entity.posX + pos[0];
        double maxY = box.maxY - entity.posY + pos[1];
        double maxZ = box.maxZ - entity.posZ + pos[2];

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
        GL11.glColor4f(r, g, b, a);

        double fillAlpha = fill.getInput() / 255.0D;

        if (fillAlpha > 0) {
            GL11.glColor4f(r, g, b, (float) (a * fillAlpha));
            GL11.glBegin(GL_QUADS);

            // Six faces. Each spans two axes; the third is pinned to either its low or its high edge.
            face(minX, minY, minZ, maxX, maxY, maxZ, 0, 1, 2, false);
            face(minX, minY, minZ, maxX, maxY, maxZ, 0, 1, 2, true);
            face(minX, minY, minZ, maxX, maxY, maxZ, 0, 2, 1, false);
            face(minX, minY, minZ, maxX, maxY, maxZ, 0, 2, 1, true);
            face(minX, minY, minZ, maxX, maxY, maxZ, 2, 1, 0, false);
            face(minX, minY, minZ, maxX, maxY, maxZ, 2, 1, 0, true);

            GL11.glEnd();
            GL11.glColor4f(r, g, b, a);
        }

        if (outline.isToggled()) {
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
        }

        GL11.glEnable(GL_TEXTURE_2D);
        GL11.glEnable(GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);
        GL11.glPopMatrix();
    }

    /**
     * Emits one quad. {@code ax} and {@code az} are the axes the face spans, {@code fixed} is the
     * axis it is pinned to and {@code high} picks which edge of that axis the quad sits on.
     */
    private static void face(double minX, double minY, double minZ,
                             double maxX, double maxY, double maxZ,
                             int ax, int az, int fixed, boolean high) {
        double[] lo = {minX, minY, minZ};
        double[] hi = {maxX, maxY, maxZ};

        double edge = high ? hi[fixed] : lo[fixed];
        int[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};

        for (int[] corner : corners) {
            GL11.glVertex3d(
                    corner[0] == 0 ? lo[ax] : hi[ax],
                    corner[1] == 0 ? lo[az] : hi[az],
                    edge
            );
        }
    }

    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }
}