package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.SwingAnimationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemSword;

/**
 * Slows the first-person swing animation down. Nothing else.
 *
 * <p>Vanilla advances {@code EntityLivingBase.swingProgressInt} one step per tick and asks
 * {@code getArmSwingAnimationEnd()} how many steps the whole swing should take. That second number
 * is what this module stretches, through the existing {@code SwingAnimationEvent} hook in
 * {@code MixinEntityLivingBase} — the same hook {@code Animations} uses. Twelve steps instead of six
 * means the arm takes twice as long to travel the same arc.</p>
 *
 * <p>No extra rendering code is needed, and that is the point. {@code ItemRenderer} draws the
 * first-person hand from {@code getSwingProgress(partialTicks)}, which is
 * {@code (swingProgressInt + partialTicks) / getArmSwingAnimationEnd()}. Stretching the duration
 * therefore slows the hand, the arc and the in-between frames together and keeps them in sync,
 * because they all read the same ratio.</p>
 *
 * <p>Strictly client side. {@code getArmSwingAnimationEnd()} only feeds rendering and the arm pose;
 * the {@code C0APacketAnimation} that goes to the server is untouched, so attack rate and knockback
 * are identical with this on. It cannot affect other players either: their swing speed is decided by
 * their own client.</p>
 *
 * <p>Item actions are skipped: eating, drinking, blocking and drawing a bow have their own animation
 * curves, and stretching those makes the item look stuck rather than slow.</p>
 */
public class SlowSwing extends Module {
    private final SliderSetting speed;
    private final ButtonSetting skipItemUse;
    private final ButtonSetting swordsOnly;

    public SlowSwing() {
        super("SlowSwing", category.render,
                "Renders your first-person swing slower. Visual only, nothing is sent to the server.");

        this.registerSetting(speed = new SliderSetting("Swing speed", 50, 10, 100, 5, "%"));
        this.registerSetting(skipItemUse = new ButtonSetting("Skip item use", true,
                "Leave eating, drinking, blocking and bows on the vanilla timing."));
        this.registerSetting(swordsOnly = new ButtonSetting("Swords only", false,
                "Slow the swing only while a sword is in hand, so mining and placing keep vanilla feel."));
    }

    /**
     * Priority -10: vanilla timing is the base, and anything that wants to override it on purpose
     * (like {@code Animations} with an explicit swing speed) still gets the last word.
     */
    @EventListener(priority = -10)
    public void onSwingAnimation(SwingAnimationEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        if (skipItemUse.isToggled() && (mc.thePlayer.isUsingItem() || mc.thePlayer.getItemInUseCount() > 0)) {
            return;
        }

        if (swordsOnly.isToggled()
                && (mc.thePlayer.getHeldItem() == null
                || !(mc.thePlayer.getHeldItem().getItem() instanceof ItemSword))) {
            return;
        }

        final double factor = 100.0 / Math.max(1.0, speed.getInput());
        event.setAnimationEnd((int) Math.round(event.getAnimationEnd() * factor));
    }
}
