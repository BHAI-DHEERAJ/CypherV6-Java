package keystrokesmod.module.impl.render;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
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
 * <p>No rotation or translation offsets are offered on purpose. Vanilla's swing is a rotation about a
 * pivot; adding an offset on top of it moves the hand out of the screen at the extremes of the
 * animation, and the result reads as a bug rather than a style.</p>
 */
public class SwingModel extends Module {
    private final ButtonSetting hideHand;
    private final SliderSetting scale;

    private final SliderSetting swingStrength;
    private final SliderSetting equipStrength;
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
     * Rewrites the swing progress vanilla is about to use.
     *
     * <p>Clamped below 1 because vanilla's transform divides by {@code (1 - progress)} in one place;
     * a value that reaches exactly 1 there produces a division by zero and the hand vanishes for a
     * frame.</p>
     */
    public float scaleSwingProgress(float swingProgress) {
        if (onlyWhenAttacking.isToggled() && mc.thePlayer != null && mc.thePlayer.getSwingProgress(1f) <= 0f) {
            // Nothing is swinging, so leave the equip animation at whatever it was.
            return swingProgress;
        }

        final double strength = swingStrength.getInput();
        if (Math.abs(strength - 1.0) < 0.001) {
            return swingProgress;
        }

        float scaled = (float) (swingProgress * strength);
        scaled = applySmoothing(scaled);

        // Never exactly 1.0: vanilla divides by (1 - progress) and would produce an infinity.
        if (scaled >= 1f) {
            scaled = 0.999f;
        }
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
