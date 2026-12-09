package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Wears the best armour in the inventory, and puts it on by itself on respawn.
 *
 * <h3>Why it clicks slots instead of writing to the armour slots</h3>
 *
 * <p>The client's armour slots are a prediction. The server keeps its own copy and reconciles it against
 * clicks it receives — {@code CPacketClickWindow}. Writing to {@code inventory.armorInventory} directly
 * changes only the prediction, which the next server update overwrites; the armour visually flickers on
 * and then comes back off. Going through {@code windowClick} means the server does the move, so the
 * armour stays on.</p>
 *
 * <p>Each move is a single shift-click from a main-inventory slot. That is not a shortcut: vanilla's own
 * {@code ContainerPlayer.transferStackInSlot} handles a shift-clicked piece of armour by placing it into
 * its empty armour slot, so one click is exactly what a player does by hand.</p>
 */
public class AutoArmor extends Module {

    /** Container slot ids of the four armour slots, in helmet-to-boots order. */
    private static final int HELMET_SLOT = 5;

    private final SliderSetting actionDelay;
    private final SliderSetting durabilityFloor;
    private final ButtonSetting equipOnly;

    private long lastActionMillis;

    public AutoArmor() {
        super("AutoArmor", category.smp,
                "Finds the best armour you are carrying and wears it, including after a death.");

        this.registerSetting(new DescriptionSetting("Behaviour"));
        this.registerSetting(equipOnly = new ButtonSetting("Never unequip", true,
                "Only upgrades. Off takes off worse armour first, which is needed when every slot is full."));
        this.registerSetting(new DescriptionSetting("Items under the durability floor are skipped rather "
                + "than swapped in to break."));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 5, 0, 50, 1, "%"));

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(actionDelay = new SliderSetting("Action delay", 150, 50, 1000, 50, "ms"));
    }

    @Override
    public void onEnable() {
        lastActionMillis = 0L;
    }

    @Override
    public String getInfo() {
        return "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0 || mc.thePlayer.capabilities.isCreativeMode) {
            return;
        }

        // A chest, furnace or shop GUI has its own slot ids. Clicking the player's numbers there would hit
        // whatever happens to sit at that index in the open container — a way to lose items, not just a bug.
        if (mc.currentScreen instanceof GuiContainer) {
            return;
        }

        if (!(mc.thePlayer.openContainer instanceof ContainerPlayer)) {
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastActionMillis < (long) actionDelay.getInput()) {
            return;
        }

        final int move = nextMove();
        if (move == -1) {
            return;
        }

        lastActionMillis = now;
        mc.playerController.windowClick(mc.thePlayer.openContainer.windowId, move, 0, 1, mc.thePlayer);
    }

    /**
     * The container slot to shift-click next, or {@code -1} when nothing is worth changing.
     *
     * <p>Takes off before it puts on: an armour slot that is occupied has to be emptied before a new piece
     * can go in, so when the existing piece is worse the click is on the armour slot itself and the better
     * piece goes in on a later tick.</p>
     */
    private int nextMove() {
        for (int type = 0; type < 4; type++) {
            final int armorSlot = HELMET_SLOT + type;
            final ItemStack worn = mc.thePlayer.inventory.armorInventory[3 - type];

            if (worn != null && !(worn.getItem() instanceof ItemArmor)) {
                continue;
            }

            final int best = bestSlotFor(type, worn);

            if (best == -1) {
                continue;
            }

            if (worn == null) {
                // Container slot of main-inventory index i is 9 + i.
                return 9 + best;
            }

            if (equipOnly.isToggled()) {
                continue;
            }

            // Empty the armour slot first; the candidate goes in on a later tick.
            return armorSlot;
        }

        return -1;
    }

    /**
     * The main-inventory index of the best piece for one armour slot, or {@code -1}.
     *
     * <p>Scored on armour points first, then on remaining durability. Armour points are what reduces
     * damage in 1.8; enchantments are not read here because a protection level is not visible from the
     * client's item stack without the enchantment table, and guessing would pick the wrong piece.</p>
     */
    private int bestSlotFor(int type, @Nullable ItemStack worn) {
        final int wornScore = worn == null ? Integer.MIN_VALUE : score(worn);

        int best = -1;
        int bestScore = wornScore;

        for (int slot = 0; slot < 36; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (stack == null || !(stack.getItem() instanceof ItemArmor)) {
                continue;
            }

            final ItemArmor armor = (ItemArmor) stack.getItem();

            if (armor.armorType != type) {
                continue;
            }

            if (!usable(stack)) {
                continue;
            }

            final int score = score(stack);

            if (score > bestScore) {
                best = slot;
                bestScore = score;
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
        final double percent = left * 100.0D / max;

        return percent > 0.0D && percent >= durabilityFloor.getInput();
    }

    private int score(@NotNull ItemStack stack) {
        final ItemArmor armor = (ItemArmor) stack.getItem();
        final int points = armor.damageReduceAmount;

        if (!stack.isItemStackDamageable()) {
            return points * 1000;
        }

        final int left = stack.getMaxDamage() - stack.getItemDamage();
        final int percent = (int) (left * 100L / stack.getMaxDamage());

        // Points dominate; durability only breaks ties, so a nearly-broken diamond chestplate still beats
        // a fresh leather one, but a fresh diamond chestplate beats a nearly-broken one.
        return points * 1000 + percent;
    }
}
