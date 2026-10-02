package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.SubMode;
import net.minecraft.entity.EntityLivingBase;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.glu.GLU;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Base for the ways the ESP can be drawn. Sub-modes keep their own settings and are attached to the
 * parent through a {@link keystrokesmod.module.setting.impl.ModeValue}, so switching mode in the GUI
 * swaps the visible settings too.
 */
public abstract class EspMode extends SubMode<ESP> {

    public EspMode(String name, ESP parent) {
        super(name, parent);
    }

    /** Draws one entity. Colour is already resolved by the parent, including the hurt and friend overrides. */
    public abstract void render(EntityLivingBase entity, int color);

    protected ESP esp() {
        return parent;
    }

    /** Interpolated eye position minus the camera offset, which is the space the 3D pass draws in. */
    protected static double[] relativePosition(EntityLivingBase entity) {
        double partial = keystrokesmod.utility.Utils.getTimer().renderPartialTicks;

        return new double[]{
                entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partial - mc.getRenderManager().viewerPosX,
                entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partial - mc.getRenderManager().viewerPosY,
                entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partial - mc.getRenderManager().viewerPosZ
        };
    }

    private static final FloatBuffer MODEL = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(4);
    private static final FloatBuffer RESULT = BufferUtils.createFloatBuffer(4);

    /**
     * Projects a point that is already relative to the camera into screen space.
     *
     * @return {@code false} when the point is behind the camera, where {@code gluProject} returns
     * mirrored coordinates and any box built from them would be nonsense.
     */
    protected static boolean project(double x, double y, double z, float[] out) {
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

    /** Switches the projection matrix to screen space so screen coordinates can be drawn directly. */
    protected static void pushScreenProjection(int width, int height) {
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, width, height, 0, -1000.0D, 1000.0D);

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
    }

    protected static void popScreenProjection() {
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
    }

    protected static float alphaOf(int color) {
        return (color >> 24 & 255) / 255.0F;
    }

    protected static float redOf(int color) {
        return (color >> 16 & 255) / 255.0F;
    }

    protected static float greenOf(int color) {
        return (color >> 8 & 255) / 255.0F;
    }

    protected static float blueOf(int color) {
        return (color & 255) / 255.0F;
    }
}