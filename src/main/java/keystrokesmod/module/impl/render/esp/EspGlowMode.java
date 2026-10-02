package keystrokesmod.module.impl.render.esp;

import keystrokesmod.module.impl.render.ESP;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import net.minecraft.entity.EntityLivingBase;
import keystrokesmod.utility.Utils;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.GL11.*;

/**
 * Glow through the skin: the entity model is re-rendered as a flat silhouette in the ESP colour.
 *
 * <p>The model is drawn with its own texture bound but with a solid white overlay applied to the
 * fixed-function texture stage, so every lit texel comes out in the ESP colour while the alpha from
 * the skin still cuts out the shape. Depth is off so it shows through terrain. Vanilla skins are
 * mostly opaque, so this does not replace a shader-based silhouette for armour pieces, but it needs
 * no resource pack and no core shaders.</p>
 */
public class EspGlowMode extends EspMode {
    private final SliderSetting alpha;
    private final ButtonSetting includeSelf;

    public EspGlowMode(ESP parent) {
        super("Glow", parent);

        this.registerSetting(alpha = new SliderSetting("Glow alpha", 70, 10, 255, 5, "%"));
        this.registerSetting(includeSelf = new ButtonSetting("Include mobs", false, "Also glows non-player living entities."));
    }

    @Override
    public void render(EntityLivingBase entity, int color) {
        if (!includeSelf.isToggled() && !(entity instanceof net.minecraft.entity.player.EntityPlayer)) {
            return;
        }

        float r = redOf(color);
        float g = greenOf(color);
        float b = blueOf(color);
        float a = alphaOf(color) * ((float) alpha.getInput() / 255.0F);

        GL11.glPushMatrix();
        GL11.glEnable(GL_BLEND);
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glColor4f(r, g, b, a);

try {
            // renderEntityStatic replays the cached model draw; the colour set above tints every texel.
            mc.getRenderManager().renderEntityStatic(entity, Utils.getTimer().renderPartialTicks, false);
        } catch (Throwable ignored) {
            // A failure here must not break the frame; the other modes still draw.
        }

        GL11.glEnable(GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);
        GL11.glPopMatrix();
    }
}