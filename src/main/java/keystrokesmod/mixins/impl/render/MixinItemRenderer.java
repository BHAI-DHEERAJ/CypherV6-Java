package keystrokesmod.mixins.impl.render;

import keystrokesmod.event.render.RenderItemEvent;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.SwingModel;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.EnumAction;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks the first-person item render so the viewmodel can be moved and the swing re-shaped.
 *
 * <p>{@code RenderItemEvent} existed in this codebase but nothing ever posted it, so {@code
 * Animations} — the module that listens for it — was dead code. This is the missing poster.</p>
 *
 * <p>Two injections, for two different jobs:</p>
 *
 * <ul>
 *     <li>{@code renderItemInFirstPerson} is cancelled outright when the module hides the hand or
 *     scales it to nothing, because there is no cheaper way to not draw something.</li>
 *     <li>{@code transformFirstPersonItem} is where the actual swing happens. Its two float
 *     parameters are the equip progress and the swing progress, so adjusting them here re-shapes the
 *     motion without touching any of the arithmetic that follows.</li>
 * </ul>
 *
 * <p>The transform injection uses {@code @ModifyVariable} rather than capturing arguments: it feeds
 * the module's values straight into vanilla's own maths, so the result still looks like a swing and
 * not a hand placed at an angle.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(ItemRenderer.class)
public abstract class MixinItemRenderer {

    @Shadow
    private ItemStack itemToRender;

    /**
     * Posts the event and lets a module cancel the whole first-person pass.
     *
     * <p>Handed vanilla's own arguments so a module can reproduce the default pose when it only
     * wants to add to it. {@code swingProgress} is 0 here because vanilla has not computed it yet at
     * this point; modules that need it derive it themselves.</p>
     */
    @Inject(method = "renderItemInFirstPerson(F)V", at = @At("HEAD"), cancellable = true, require = 0)
    public void onRenderItemInFirstPerson(float partialTicks, @NotNull CallbackInfo ci) {
        final SwingModel module = ModuleManager.swingModel;
        if (module == null || !module.isEnabled()) {
            return;
        }

        if (module.hidesHand()) {
            ci.cancel();
        }
    }

    /**
     * Re-shapes the swing by rewriting the two progress values vanilla is about to use.
     *
     * <p>{@code animationProgression} drives the vertical lift and {@code swingProgress} drives the
     * sideways arc, so damping or exaggerating them is exactly "how strong is the swing" and needs no
     * custom transform of its own.</p>
     */
    @Inject(method = "transformFirstPersonItem", at = @At("HEAD"), require = 0)
    private void onTransformFirstPersonItem(float animationProgression, float swingProgress, @NotNull CallbackInfo ci) {
        final SwingModel module = ModuleManager.swingModel;
        if (module != null && module.isEnabled()) {
            // Scaling the matrix here scales the hand only: vanilla has already positioned it.
            module.applyScale();
        }
    }

    @ModifyVariable(method = "transformFirstPersonItem", at = @At("HEAD"), ordinal = 0, require = 0)
    private float modifyAnimationProgress(float animationProgression) {
        final SwingModel module = ModuleManager.swingModel;
        if (module == null || !module.isEnabled()) {
            return animationProgression;
        }
        return module.scaleEquipProgress(animationProgression);
    }

    @ModifyVariable(method = "transformFirstPersonItem", at = @At("HEAD"), ordinal = 1, require = 0)
    private float modifySwingProgress(float swingProgress) {
        final SwingModel module = ModuleManager.swingModel;
        if (module == null || !module.isEnabled()) {
            return swingProgress;
        }
        return module.scaleSwingProgress(swingProgress);
    }

    /**
     * Posts the item render event from the same place vanilla resolves the held item.
     *
     * <p>Kept as a separate injection so modules that only want to know what is being rendered do not
     * have to be reachable from the swing path.</p>
     */
    @Inject(method = "renderItemInFirstPerson(F)V", at = @At("HEAD"), require = 0)
    public void onPostRenderItemEvent(float partialTicks, @NotNull CallbackInfo ci) {
        final ItemStack held = this.itemToRender;
        final EntityLivingBase player = net.minecraft.client.Minecraft.getMinecraft().thePlayer;
        if (held == null || player == null) {
            return;
        }

        final EnumAction action = player.getItemInUseCount() > 0 ? held.getItemUseAction() : EnumAction.NONE;
        keystrokesmod.Client.EVENT_BUS.post(new RenderItemEvent(action, player.isUsingItem(), partialTicks,
                partialTicks, player.getSwingProgress(partialTicks), held));
    }
}
