package keystrokesmod.mixins.impl.render;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelBiped.class)
public abstract class MixinModelBiped {

    @Shadow
    public ModelRenderer bipedRightArm;

    @Shadow
    public int heldItemRight;

    @Shadow
    public ModelRenderer bipedHead;

    @Inject(method = "setRotationAngles", at = @At(value = "FIELD", target = "Lnet/minecraft/client/model/ModelBiped;swingProgress:F"))
    private void revertSwordAnimation(float p_setRotationAngles_1_, float p_setRotationAngles_2_, float p_setRotationAngles_3_, float p_setRotationAngles_4_, float p_setRotationAngles_5_, float p_setRotationAngles_6_, Entity p_setRotationAngles_7_, CallbackInfo callbackInfo) {
        if (heldItemRight == 3)
            this.bipedRightArm.rotateAngleY = 0F;

        if (p_setRotationAngles_7_ instanceof EntityPlayer
                && p_setRotationAngles_7_.equals(Minecraft.getMinecraft().thePlayer)) {
            this.bipedHead.rotateAngleX = (float) Math.toRadians(RotationUtils.interpolateValue(Utils.getTimer().renderPartialTicks, RotationUtils.prevRenderPitch, RotationUtils.renderPitch));
        }
    }

    /**
     * Poses the local player model for the Derp module.
     *
     * <p>Placed at {@code RETURN}, i.e. after vanilla has computed the whole walk and swing cycle, so
     * the poses are the final word on every angle they touch. Injecting at the head instead would let
     * vanilla's own arm and leg maths overwrite the pose a few lines later, and the result would be a
     * pose that only survives while standing perfectly still.</p>
     *
     * <p>This is a second injection on the same method as the one above rather than an extension of
     * it, for the mundane reason that the one above fires midway through the method at the
     * {@code swingProgress} field read, which is not where a final pose belongs.</p>
     *
     * <p>The entity is passed through untouched and filtered inside the module: a mixin should not
     * grow a set of guards that duplicate the ones the module already needs for its settings.</p>
     */
    @Inject(method = "setRotationAngles", at = @At("RETURN"))
    private void cypher$derpPose(float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw,
                                 float headPitch, float scaleFactor, Entity entity, CallbackInfo ci) {
        if (ModuleManager.derp == null || !ModuleManager.derp.isEnabled()) {
            return;
        }

        ModuleManager.derp.poseModel((ModelBiped) (Object) this, entity, Utils.getTimer().renderPartialTicks);
    }
}
