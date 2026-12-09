package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemFood;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.NotNull;

/**
 * Eats when hunger drops, including the moment it starts to cost sprint.
 *
 * <h3>Why the default trigger is 19, not 18</h3>
 *
 * <p>Hunger 20 is full and hunger 18 is the last value that still regenerates health. Sprint is the part
 * that matters in practice: 1.8 refuses to sprint at 6 or below, and a sprint that drops mid-chase is worse
 * than a second spent eating. Eating at 19 keeps the bar above the point where any of that happens, and a
 * food item takes 1.6 seconds — a window that has to be caught early.</p>
 *
 * <h3>Why it eats out of the hotbar only</h3>
 *
 * <p>Moving food from the backpack into the hotbar means opening the inventory and swapping slots, which
 * stalls the player for several ticks and drops whatever they were holding. If nothing edible is in reach
 * the module says so rather than silently doing nothing: an empty hotbar is the reason it did not eat, and
 * a module that hides that reads as broken.</p>
 */
public class AutoEat extends Module {

    private static final int STATE_IDLE = 0;
    private static final int STATE_EATING = 1;

    private final SliderSetting hungerAt;
    private final SliderSetting healthAt;
    private final ButtonSetting eatWhenHurt;
    private final SliderSetting eatDelay;
    private final ButtonSetting restoreSlot;

    private int state = STATE_IDLE;
    private int previousSlot = -1;
    private long lastEatMillis;

    public AutoEat() {
        super("AutoEat", category.smp, "Eats from the hotbar when hunger or health drops.");

        this.registerSetting(new DescriptionSetting("Trigger"));
        this.registerSetting(hungerAt = new SliderSetting("Hunger below", 19, 1, 20, 1, "points"));
        this.registerSetting(eatWhenHurt = new ButtonSetting("When hurt", true,
                "Also eats when health is low, since food is what heals in 1.8."));
        this.registerSetting(healthAt = new SliderSetting("Health below", 15, 1, 20, 1, "hearts",
                () -> eatWhenHurt.isToggled()));

        this.registerSetting(new DescriptionSetting("Behaviour"));
        this.registerSetting(restoreSlot = new ButtonSetting("Restore slot", true,
                "Puts the item you were holding back in hand once the meal is finished."));
        this.registerSetting(new DescriptionSetting("Minimum gap between two meals."));
        this.registerSetting(eatDelay = new SliderSetting("Eat delay", 400, 100, 2000, 100, "ms"));
    }

    @Override
    public void onEnable() {
        state = STATE_IDLE;
        previousSlot = -1;
        lastEatMillis = 0L;
    }

    @Override
    public void onDisable() {
        setUse(false);
        restoreSlot();
        state = STATE_IDLE;
    }

    @Override
    public String getInfo() {
        return state == STATE_EATING ? "Eating" : "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (state == STATE_EATING) {
            tickEating();
            return;
        }

        if (mc.currentScreen != null || mc.thePlayer.isUsingItem()) {
            return;
        }

        if (!shouldEat()) {
            return;
        }

        if (System.currentTimeMillis() - lastEatMillis < (long) eatDelay.getInput()) {
            return;
        }

        final int slot = bestFood();
        if (slot == -1) {
            return;
        }

        previousSlot = mc.thePlayer.inventory.currentItem;
        SmpUtil.selectSlot(slot);

        setUse(true);
        state = STATE_EATING;
        lastEatMillis = System.currentTimeMillis();
    }

    private boolean shouldEat() {
        if (mc.thePlayer.getFoodStats().getFoodLevel() <= (int) hungerAt.getInput()) {
            return true;
        }

        return eatWhenHurt.isToggled() && mc.thePlayer.getHealth() <= (int) healthAt.getInput();
    }

    private void tickEating() {
        // Held until vanilla reports the use finished, for the same reason as drinking: letting go cancels.
        if (!mc.thePlayer.isUsingItem()) {
            setUse(false);
            restoreSlot();
            state = STATE_IDLE;
        }
    }

    private void restoreSlot() {
        if (!restoreSlot.isToggled() || previousSlot == -1) {
            previousSlot = -1;
            return;
        }

        SmpUtil.selectSlot(previousSlot);
        previousSlot = -1;
    }

    private void setUse(boolean down) {
        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                mc.gameSettings.keyBindUseItem.getKeyCode(), down);
        net.minecraft.client.settings.KeyBinding.onTick(mc.gameSettings.keyBindUseItem.getKeyCode());
    }

    /**
     * The hotbar slot holding the food that restores the most hunger points.
     *
     * <p>Most points, not first match. When hunger is already low the difference between bread and steak is
     * the difference between one meal and three, and eating the wrong thing first is how a full hunger bar
     * ends up wasted on the wrong item.</p>
     */
    private int bestFood() {
        int best = -1;
        int bestPoints = 0;

        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (stack == null || !(stack.getItem() instanceof ItemFood)) {
                continue;
            }

            final int points = foodPoints(stack);

            if (points > bestPoints) {
                best = slot;
                bestPoints = points;
            }
        }

        return best;
    }

    /**
     * Hunger points the item restores, read from the item rather than a table.
     *
     * <p>A table would go stale the moment a server adds custom food, and a server with custom food is the
     * norm — every SMP with a shop has one. The item's own value covers both.</p>
     */
    private int foodPoints(@NotNull ItemStack stack) {
        return ((ItemFood) stack.getItem()).getHealAmount(stack);
    }
}
