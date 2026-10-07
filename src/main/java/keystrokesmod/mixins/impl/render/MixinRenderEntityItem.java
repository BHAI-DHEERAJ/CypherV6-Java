package keystrokesmod.mixins.impl.render;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.ItemPhysics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.entity.RenderEntityItem;
import net.minecraft.client.resources.model.IBakedModel;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MathHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RenderEntityItem.class)
public abstract class MixinRenderEntityItem {

    @Shadow
    protected abstract int func_177078_a(ItemStack stack);

    @Inject(method = "func_177077_a", at = @At("HEAD"), cancellable = true)
    private void cypher$itemPhysics(EntityItem itemIn, double x, double y, double z, float partialTicks,
                                    IBakedModel model, CallbackInfoReturnable<Integer> cir) {
        ItemPhysics physics = ModuleManager.itemPhysics;

        if (physics == null || !physics.isEnabled() || model == null) {
            return;
        }

        ItemStack stack = itemIn.getEntityItem();

        if (stack == null || stack.getItem() == null) {
            return;
        }

        boolean gui3d = model.isGui3d();
        int countIndex = this.func_177078_a(stack);
        boolean resting = itemIn.onGround;
        float time = (float) itemIn.getAge() + partialTicks;

        // vanilla shouldBob() is a constant true, so the bob is gated by the setting alone
        float bob = !physics.noHover.isToggled()
                ? MathHelper.sin(time / 10.0F + itemIn.hoverStart) * 0.1F + 0.1F
                : 0.0F;
        float groundScale = model.getItemCameraTransforms()
                .getTransform(ItemCameraTransforms.TransformType.GROUND).scale.y;

        GlStateManager.translate((float) x, (float) y + bob + 0.25F * groundScale, (float) z);

        if (physics.spin.isToggled()) {
            // settled items stop, falling items tumble on all three axes at once
            if (!resting) {
                float angle = time * (float) physics.speed.getInput();
                GlStateManager.rotate(angle * (float) physics.axisX.getInput(), 1.0F, 0.0F, 0.0F);
                GlStateManager.rotate(angle * (float) physics.axisY.getInput(), 0.0F, 1.0F, 0.0F);
                GlStateManager.rotate(angle * (float) physics.axisZ.getInput(), 0.0F, 0.0F, 1.0F);
            }
        } else if (gui3d || Minecraft.getMinecraft().gameSettings != null) {
            float yaw = (time / 20.0F + itemIn.hoverStart) * 57.295776F;
            GlStateManager.rotate(yaw, 0.0F, 1.0F, 0.0F);
        }

        if (!gui3d) {
            GlStateManager.translate(0.0F, 0.0F, -0.046875F * (float) (countIndex - 1) * 0.5F);

            // the same 180 degree flop the 1.8.9 item physics patches use to lay flat items down
            if (resting && physics.landFlat.isToggled()) {
                GlStateManager.rotate(180.0F, 0.0F, 1.0F, 1.0F);
            }
        }

        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        cir.setReturnValue(countIndex);
    }
}
