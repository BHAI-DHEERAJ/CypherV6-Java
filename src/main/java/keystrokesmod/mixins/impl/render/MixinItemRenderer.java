package keystrokesmod.mixins.impl.render;

import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.render.SwingModel;
import net.minecraft.client.renderer.ItemRenderer;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks the first-person item render so {@link SwingModel} can resize the hand and re-shape its swing.
 *
 * <p>Both hooks deliberately hang off the handful of instructions vanilla already runs, instead of
 * reproducing the first-person render. That render is a long sequence of translates, rotations and
 * item-specific branches, and a copy of it would have to be kept in sync with vanilla forever; worse,
 * it would be a hand-written pose that only matches vanilla at one instant instead of a curve. So the
 * hand is left to vanilla, and only the inputs it is about to use are adjusted.</p>
 *
 * <ul>
 *     <li>{@code renderItemInFirstPerson} is cancelled outright when the module hides the hand. This
 *     is the one case that has to skip the real work, because there is no cheaper way to not draw
 *     something.</li>
 *     <li>The two progress values passed to {@code transformFirstPersonItem} drive the animation —
 *     one the vertical lift of the equip motion, the other the sideways arc of the swing — so scaling
 *     them is exactly "how strong is the swing", with vanilla's own maths still doing the drawing.</li>
 *     <li>A matrix scale at the head of {@code transformFirstPersonItem} changes the size of the hand
 *     without touching the animation, because vanilla has already positioned and rotated there.</li>
 * </ul>
 *
 * <p>Every injection uses {@code require = 0}. If a signature ever shifts under a Minecraft update
 * these hooks quietly disappear and the module becomes inert, rather than failing to apply and
 * taking the client down with them.</p>
 *
 * <p>Note on {@code RenderItemEvent}: it is intentionally not posted from here. Its only listener,
 * the {@code Animations} module, applies its own GL transform and then cancels the event without ever
 * drawing the item — it expects something else to have already positioned the hand. Posting it from
 * this class would stack a second transform on top of vanilla's and visibly break the hand for anyone
 * with {@code Animations} enabled.</p>
 */
@SuppressWarnings("UnresolvedMixinReference")
@Mixin(ItemRenderer.class)
public abstract class MixinItemRenderer {

    /**
     * Hides the hand, which is the only case that cannot be expressed by tweaking inputs.
     *
     * <p>Cancelling here is safe in a way that re-implementing the method would not be: the method
     * exists purely to draw the held item and the bare arm, so skipping it leaves the rest of the
     * world pass untouched.</p>
     */
    @Inject(method = "renderItemInFirstPerson(F)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void cypher$hideHand(float partialTicks, @NotNull CallbackInfo ci) {
        final SwingModel module = ModuleManager.swingModel;
        if (module == null || !module.isEnabled()) {
            return;
        }
        if (module.hidesHand()) {
            ci.cancel();
        }
    }

    /**
     * Rewrites the progress values on their way into vanilla's transform.
     *
     * <p>A redirect at the call site rather than {@code @ModifyVariable} on the parameters: on a
     * method argument, {@code @ModifyVariable} depends on where the argument has been copied into the
     * local variable table, which is a silent no-op if the injection point lands before that. At the
     * call site the value is unambiguously the one being passed.</p>
     *
     * <p>The original is reached through {@link ItemRendererAccessor}, so vanilla's transform still
     * runs — only its inputs changed.</p>
     */
    @Redirect(method = "renderItemInFirstPerson(F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ItemRenderer;transformFirstPersonItem(FF)V"),
            require = 0)
    private void cypher$scaleSwing(ItemRenderer renderer, float animationProgression, float swingProgress) {
        final SwingModel module = ModuleManager.swingModel;

        float equip = animationProgression;
        float swing = swingProgress;

        if (module != null && module.isEnabled() && module.affectsPose()) {
            equip = module.scaleEquipProgress(animationProgression);
            swing = module.scaleSwingProgress(swingProgress);
        }

        ((ItemRendererAccessor) renderer).transformFirstPersonItem(equip, swing);

        // Layered on afterwards, while the matrix is still on the hand's pivot: that is what makes
        // the effect a banking of the hand instead of a swing across the screen.
        if (module != null && module.isEnabled()) {
            module.applySwingEffect(swing);
        }
    }

    /**
     * Applies the viewmodel scale once vanilla has laid the hand out.
     *
     * <p>At the head of the transform the matrix is already at the hand's pivot, so a uniform scale
     * here grows or shrinks the hand about that pivot and leaves the rest of the pass alone. The scale
     * lives in this hook rather than in the redirect above so that it applies to every caller —
     * including the manual {@code transformFirstPersonItem} calls the animation modules make — and
     * cannot be applied twice for the same draw.</p>
     */
    @Inject(method = "transformFirstPersonItem", at = @At("HEAD"), require = 0)
    private void cypher$applyScale(float animationProgression, float swingProgress, @NotNull CallbackInfo ci) {
        final SwingModel module = ModuleManager.swingModel;
        if (module != null && module.isEnabled()) {
            module.applyScale();
        }
    }
}
