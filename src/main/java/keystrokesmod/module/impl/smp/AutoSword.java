package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import org.jetbrains.annotations.NotNull;

/**
 * Puts your sword in hand when a player comes close, and your pickaxe back when they leave.
 *
 * <h3>Why this exists next to AutoTool</h3>
 *
 * <p>AutoTool answers "what is under the crosshair", which during a fight is often a wall or the ground.
 * This answers "is someone about to hit me", which is the other question and fires on a different signal.
 * Keeping them separate also means the two never fight over the hand: AutoTool is told to leave the slot
 * alone while this module is holding a sword.</p>
 *
 * <h3>Why the trigger is distance, not an attack</h3>
 *
 * <p>By the time an attack lands the fight has started and the first hit is already lost — swapping after
 * taking damage is a hit taken with a pickaxe. Distance ahead of time is the only version that helps. The
 * threshold is a setting because a server's reach differs, and the check runs on the player's own position,
 * so it is the same information the client uses to render the other player.</p>
 */
public class AutoSword extends Module {

    private final SliderSetting range;
    private final SliderSetting durabilityFloor;
    private final ButtonSetting restoreSlot;
    private final SliderSetting swapDelay;

    private int previousSlot = -1;
    private int lastSwordSlot = -1;
    private long lastSwapMillis;

    public AutoSword() {
        super("AutoSword", category.smp, "Swaps to a sword when a player comes within range.");

        this.registerSetting(new DescriptionSetting("Trigger"));
        this.registerSetting(new DescriptionSetting("A player nearer than the range makes the sword come "
                + "out."));
        this.registerSetting(range = new SliderSetting("Range", 6, 2, 12, 1, "blocks"));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 5, 0, 50, 1, "%"));

        this.registerSetting(new DescriptionSetting("Swapping"));
        this.registerSetting(swapDelay = new SliderSetting("Swap delay", 80, 0, 400, 20, "ms"));
        this.registerSetting(restoreSlot = new ButtonSetting("Restore slot", true,
                "Puts the item you had before back once nobody is close."));
    }

    @Override
    public void onEnable() {
        previousSlot = -1;
        lastSwordSlot = -1;
        lastSwapMillis = 0L;
    }

    @Override
    public void onDisable() {
        if (restoreSlot.isToggled()) {
            restoreSlot();
        }
    }

    @Override
    public String getInfo() {
        return lastSwordSlot != -1 ? "Armed" : "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        final boolean threatened = playerNearby();

        if (threatened) {
            final int sword = bestSword();

            if (sword != -1 && sword != mc.thePlayer.inventory.currentItem) {
                if (previousSlot == -1) {
                    previousSlot = mc.thePlayer.inventory.currentItem;
                }

                swapTo(sword);
                lastSwordSlot = sword;
            }

            return;
        }

        // Nobody close: hand the previous slot back, but only if what is in hand is the sword this module
        // put there. Otherwise a player who deliberately switched weapons would have it taken away.
        if (restoreSlot.isToggled() && lastSwordSlot != -1
                && mc.thePlayer.inventory.currentItem == lastSwordSlot) {
            restoreSlot();
            lastSwordSlot = -1;
        }
    }

    private boolean playerNearby() {
        final double limit = range.getInput();
        final double limitSq = limit * limit;

        for (Object entry : mc.theWorld.playerEntities) {
            final net.minecraft.entity.player.EntityPlayer other =
                    (net.minecraft.entity.player.EntityPlayer) entry;

            if (other == mc.thePlayer || !other.isEntityAlive()) {
                continue;
            }

            if (mc.thePlayer.getDistanceSqToEntity(other) <= limitSq) {
                return true;
            }
        }

        return false;
    }

    private int bestSword() {
        int best = -1;
        float bestDamage = -1.0F;

        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (stack == null || !(stack.getItem() instanceof ItemSword) || !usable(stack)) {
                continue;
            }

            // Attack damage is what decides a hit in 1.8; a wooden sword with sharpness is still read here
            // as worse than diamond, which is the right order for an automatic choice.
            final float damage = ((ItemSword) stack.getItem()).getDamageVsEntity();

            if (damage > bestDamage) {
                best = slot;
                bestDamage = damage;
            }
        }

        return best;
    }

    private boolean usable(@NotNull ItemStack stack) {
        if (!stack.isItemStackDamageable()) {
            return true;
        }

        final int max = stack.getMaxDamage();
        final int left = max - stack.getItemDamage();

        return left > 0 && left * 100.0D / max > durabilityFloor.getInput();
    }

    private void swapTo(int slot) {
        final long now = System.currentTimeMillis();

        if (now - lastSwapMillis < (long) swapDelay.getInput()) {
            return;
        }

        lastSwapMillis = now;
        SmpUtil.selectSlot(slot);
    }

    private void restoreSlot() {
        if (previousSlot == -1) {
            return;
        }

        SmpUtil.selectSlot(previousSlot);
        previousSlot = -1;
    }
}
