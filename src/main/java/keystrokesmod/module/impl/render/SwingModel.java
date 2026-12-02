package keystrokesmod.module.impl.render;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.MathHelper;
import org.lwjgl.opengl.GL11;

/**
 * Adjusts the first-person hand: its size, position, and how the swing itself moves.
 *
 * <p>Two separate things are adjustable here, and they are easy to confuse:</p>
 *
 * <ul>
 *     <li><b>Scale</b> changes how big the hand is, not how it moves. Useful for a wider or narrower
 *     viewmodel without changing the animation.</li>
 *     <li><b>Swing strength</b> changes the arc of the animation. Below 1 the swing is damped, which
 *     is the "smooth" look; above 1 it is exaggerated, which is what most clients call a
 *     <i>swing effect</i>. This is the setting people actually mean when they ask for a custom
 *     swing.</li>
 * </ul>
 *
 * <p>Both are applied by scaling the two progress values vanilla feeds into its own transform, rather
 * than by writing a new transform. That matters: a hand-written transform is a frozen pose that only
 * matches vanilla at one moment of the animation, whereas scaling the input keeps vanilla's curve
 * intact and just changes how far along it the hand travels.</p>
 *
 * <p>The <b>swing effect</b> setting is the one place a real rotation is added, and it is applied
 * after vanilla's transform rather than before it. That ordering is the whole trick: the transform
 * leaves the matrix sitting on the hand's pivot, so rotating there banks the hand in place. Rotating
 * a step earlier would spin it about the middle of the screen and throw it off the edge, which is why
 * the client's own animation branches all rotate after calling the transform too.</p>
 */
public class SwingModel extends Module {
    private final ButtonSetting hideHand;
    private final SliderSetting scale;

    private final SliderSetting swingStrength;
    private final SliderSetting equipStrength;
    private final ModeSetting swingEffect;
    private final SliderSetting effectStrength;
    private final ModeSetting smoothing;
    private final ButtonSetting onlyWhenAttacking;

    public SwingModel() {
        super("SwingModel", category.render,
                "Adjusts the first-person hand: size, swing strength and smoothing.");

        this.registerSetting(hideHand = new ButtonSetting("Hide hand", false,
                "Skips the first-person item render entirely."));

        this.registerSetting(scale = new SliderSetting("Scale", 1.0, 0.4, 2.0, 0.05,
                "Viewmodel size. This changes how big the hand is, not how it swings."));

        this.registerSetting(swingStrength = new SliderSetting("Swing strength", 1.0, 0.0, 2.5, 0.05,
                "Multiplier on the swing arc. 1.0 is vanilla, below 1 dampens the swing, above 1 makes" +
                        " it travel further."));

        this.registerSetting(equipStrength = new SliderSetting("Equip strength", 1.0, 0.0, 2.5, 0.05,
                "Multiplier on the raise animation played when switching to the item."));

        this.registerSetting(swingEffect = new ModeSetting("Swing effect",
                new String[]{"None", "Tilt", "Spin", "Drop", "Flick"}, 0,
                "Extra motion layered on the swing once vanilla has positioned the hand: Tilt banks it" +
                        " sideways, Spin turns it, Drop pushes it down, Flick snaps it on the forward" +
                        " stroke."));

        this.registerSetting(effectStrength = new SliderSetting("Effect strength", 1.0, 0.0, 2.0, 0.05,
                "How far the swing effect travels. Only matters when an effect is chosen.",
                () -> swingEffect.getInput() != 0));

        this.registerSetting(smoothing = new ModeSetting("Smoothing", new String[]{"None", "Soft", "Heavy"}, 0,
                "Applies a curve to the swing progress so it accelerates and settles instead of" +
                        " running at a constant rate. Soft and Heavy are the difference between a" +
                        " crisp swing and a floaty one."));

        this.registerSetting(onlyWhenAttacking = new ButtonSetting("Only when attacking", false,
                "Leave the equip animation untouched and only adjust the swing itself."));
    }

    /**
     * Applies the viewmodel scale to the current model matrix.
     *
     * <p>Called from {@code transformFirstPersonItem}, i.e. after vanilla has positioned the hand but
     * before the item is drawn. Scaling here therefore scales the hand alone and leaves the rest of
     * the first-person pass untouched.</p>
     */
    public void applyScale() {
        final double size = scale.getInput();
        if (Math.abs(size - 1.0) < 0.001) {
            return;
        }

        GL11.glScaled(size, size, size);
    }

    /** True when the module wants the whole first-person pass skipped. */
    public boolean hidesHand() {
        return hideHand.isToggled();
    }

    /**
     * True when anything would actually change the pose.
     *
     * <p>Lets the mixin skip the per-frame work entirely while the module is on but every slider is
     * still at its default, which is the common case for a module that is enabled and then left
     * alone. The check is three comparisons, against two float multiplies and a GL call.</p>
     */
    public boolean affectsPose() {
        return swingEffect.getInput() != 0
                || smoothing.getInput() != 0
                || Math.abs(swingStrength.getInput() - 1.0) > 0.001
                || Math.abs(equipStrength.getInput() - 1.0) > 0.001;
    }

    /**
     * Layers the chosen swing effect on top of the pose vanilla has just built.
     *
     * <p>Called immediately after {@code transformFirstPersonItem}, i.e. with the matrix on the hand's
     * pivot, so these are bankings of the hand rather than movements of it across the screen.</p>
     *
     * <p>Driven by the same {@code sin(sqrt(p) * PI)} arc vanilla uses for its own flourish rotations:
     * zero at the start and end of the swing, peaking in the middle. A linear driver would leave the
     * hand permanently offset, which looks like a broken pose rather than an animation.</p>
     */
    public void applySwingEffect(float swingProgress) {
        final int mode = (int) swingEffect.getInput();
        if (mode == 0) {
            return;
        }

        final float progress = Utils.limit(swingProgress, 0f, 1f);
        if (progress <= 0f) {
            // Not swinging: the hand must sit exactly where vanilla left it.
            return;
        }

        final float arc = MathHelper.sin(MathHelper.sqrt_float(progress) * (float) Math.PI);
        final float amount = (float) effectStrength.getInput() * arc;

        switch (mode) {
            case 1:
                // Tilt: roll about the hand, so the blade banks through the stroke.
                GlStateManager.rotate(amount * 22f, 0f, 0f, 1f);
                break;
            case 2:
                // Spin: yaw through the swing, the classic exaggerated client flourish.
                GlStateManager.rotate(amount * 70f, 0f, 1f, 0f);
                break;
            case 3:
                // Drop: pushes the hand down and back on the stroke instead of rotating it.
                GlStateManager.translate(0f, amount * -0.12f, amount * -0.04f);
                break;
            case 4:
                // Flick: pitch about the wrist, a short snap rather than a full rotation.
                GlStateManager.rotate(amount * 25f, 1f, 0f, 0f);
                break;
            default:
                break;
        }
    }

    /**
     * Rewrites the swing progress vanilla is about to use.
     *
     * <p>Clamped below 1 because vanilla's transform divides by {@code (1 - progress)} in one place;
     * a value that reaches exactly 1 there produces a division by zero and the hand vanishes for a
     * frame.</p>
     */
    public float scaleSwingProgress(float swingProgress) {
        if (onlyWhenAttacking.isToggled() && mc.thePlayer != null && mc.thePlayer.getSwingProgress(1f) <= 0f) {
            // Nothing is swinging, so this is the equip motion rather than an attack.
            return swingProgress;
        }

        final double strength = swingStrength.getInput();
        final boolean curve = smoothing.getInput() != 0;

        // Smoothing is its own setting, so it still applies at the default strength of 1.0. Returning
        // early there would have made the curve look broken until the slider was moved.
        if (!curve && Math.abs(strength - 1.0) < 0.001) {
            return swingProgress;
        }

        float scaled = (float) (swingProgress * strength);
        if (curve) {
            scaled = applySmoothing(scaled);
        }

        // Never exactly 1.0: vanilla divides by (1 - progress) and would produce an infinity.
        return Utils.limit(scaled, 0f, 0.999f);
    }

    /**
     * Rewrites the equip progress, which controls the raise and lower motion.
     *
     * <p>Left alone when {@code Only when attacking} is on, since that animation plays on every slot
     * change rather than during combat.</p>
     */
    public float scaleEquipProgress(float equipProgress) {
        if (onlyWhenAttacking.isToggled()) {
            return equipProgress;
        }

        final double strength = equipStrength.getInput();
        if (Math.abs(strength - 1.0) < 0.001) {
            return equipProgress;
        }

        return Utils.limit((float) (equipProgress * strength), 0f, 0.999f);
    }

    /**
     * Applies a curve to the swing so it does not travel at a constant rate.
     *
     * <p>Vanilla's swing is linear in progress. A sine curve makes it start and finish gently, which
     * is what reads as "soft"; the cubic version pushes the weight to the middle of the motion, which
     * is what reads as "heavy".</p>
     */
    private float applySmoothing(float progress) {
        // The curve is only defined on 0..1 and the caller has not clamped yet when strength is above
        // 1, so clamp here too: feeding sin() a value past a quarter turn bends the curve backwards.
        progress = Utils.limit(progress, 0f, 1f);

        switch ((int) smoothing.getInput()) {
            case 1:
                return (float) Math.sin(progress * Math.PI / 2.0);
            case 2:
                // Cubic ease-out: fast start, long settle, which reads as a heavier hand.
                return 1f - (float) Math.pow(1f - progress, 3);
            default:
                return progress;
        }
    }
}
