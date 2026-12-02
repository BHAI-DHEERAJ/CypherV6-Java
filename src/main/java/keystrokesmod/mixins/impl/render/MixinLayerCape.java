package keystrokesmod.mixins.impl.render;

import keystrokesmod.utility.RotationUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.entity.layers.LayerCape;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EnumPlayerModelParts;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws the cape with the client's own render yaw instead of {@code renderYawOffset}, so the cape
 * follows smoothed rotations rather than snapping.
 *
 * <p>This used to be an {@code @Overwrite} of {@code doRenderLayer}. That wiped the original method
 * body, and any other mod injecting into the same method lost its target: Patcher's
 * {@code LayerCapeMixin_NaturalCapes} targets a constant inside that body, so it failed to apply
 * and spammed {@code InvalidInjectionException} at boot. Injecting at HEAD and cancelling keeps the
 * vanilla body in place for everyone else to patch, while the cape is still drawn by this branch.</p>
 */
@Mixin(priority = 1001, value = LayerCape.class)
public abstract class MixinLayerCape {
    @Mutable
    @Final
    @Shadow
    private final RenderPlayer playerRenderer;

    public MixinLayerCape(RenderPlayer playerRendererIn) {
        this.playerRenderer = playerRendererIn;
    }

    @Inject(method = "doRenderLayer", at = @At("HEAD"), cancellable = true)
    private void cypher$renderCape(AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
                                   float partialTicks, float ageInTicks, float netHeadYaw, float headPitch,
                                   float scale, @NotNull CallbackInfo ci) {
        if (!player.hasPlayerInfo() || player.isInvisible() || !player.isWearing(EnumPlayerModelParts.CAPE)
                || player.getLocationCape() == null) {
            // Vanilla does nothing here either, and skipping the cancel leaves Patcher's version of
            // the method in charge for players who are not showing a cape at all.
            return;
        }

        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        this.playerRenderer.bindTexture(player.getLocationCape());
        GlStateManager.pushMatrix();
        GlStateManager.translate(0.0F, 0.0F, 0.125F);

        double dx = player.prevChasingPosX + (player.chasingPosX - player.prevChasingPosX) * (double) partialTicks
                - (player.prevPosX + (player.posX - player.prevPosX) * (double) partialTicks);
        double dy = player.prevChasingPosY + (player.chasingPosY - player.prevChasingPosY) * (double) partialTicks
                - (player.prevPosY + (player.posY - player.prevPosY) * (double) partialTicks);
        double dz = player.prevChasingPosZ + (player.chasingPosZ - player.prevChasingPosZ) * (double) partialTicks
                - (player.prevPosZ + (player.posZ - player.prevPosZ) * (double) partialTicks);

        float yaw;
        if (player instanceof EntityPlayer && player.equals(Minecraft.getMinecraft().thePlayer)) {
            yaw = RotationUtils.prevRenderYaw + (RotationUtils.renderYaw - RotationUtils.prevRenderYaw) * partialTicks;
        } else {
            yaw = player.prevRenderYawOffset + (player.renderYawOffset - player.prevRenderYawOffset) * partialTicks;
        }

        double sin = (double) MathHelper.sin(yaw * 3.1415927F / 180.0F);
        double cos = (double) (-MathHelper.cos(yaw * 3.1415927F / 180.0F));
        float pitchOffset = (float) dy * 10.0F;
        pitchOffset = MathHelper.clamp_float(pitchOffset, -6.0F, 32.0F);
        float roll = (float) (dx * sin + dz * cos) * 100.0F;
        float yawOffset = (float) (dx * cos - dz * sin) * 100.0F;
        if (roll < 0.0F) {
            roll = 0.0F;
        }

        float cameraYaw = player.prevCameraYaw + (player.cameraYaw - player.prevCameraYaw) * partialTicks;
        pitchOffset += MathHelper.sin((player.prevDistanceWalkedModified
                + (player.distanceWalkedModified - player.prevDistanceWalkedModified) * partialTicks) * 6.0F)
                * 32.0F * cameraYaw;
        if (player.isSneaking()) {
            pitchOffset += 25.0F;
        }

        GlStateManager.rotate(6.0F + roll / 2.0F + pitchOffset, 1.0F, 0.0F, 0.0F);
        GlStateManager.rotate(yawOffset / 2.0F, 0.0F, 0.0F, 1.0F);
        GlStateManager.rotate(-yawOffset / 2.0F, 0.0F, 1.0F, 0.0F);
        GlStateManager.rotate(180.0F, 0.0F, 1.0F, 0.0F);
        this.playerRenderer.getMainModel().renderCape(0.0625F);
        GlStateManager.popMatrix();

        ci.cancel();
    }
}
