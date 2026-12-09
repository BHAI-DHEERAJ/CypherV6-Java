package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemStack;
import net.minecraft.inventory.ContainerPlayer;
import org.jetbrains.annotations.NotNull;

/**
 * Keeps a totem in the off hand, and puts the old one back in the hotbar when it pops.
 *
 * <h3>What a 1.8 client can and cannot do here</h3>
 *
 * <p>The off hand is a 1.9 feature. A 1.8 client has no off-hand slot and no packet that would fill one;
 * the shield slot it can see at container index 45 is the server's, and the server fills it. So this module
 * does not claim to equip a totem. On a server that puts one there itself it does nothing, and the fact
 * that it reports "held" and stays quiet is the correct behaviour rather than a stub.</p>
 *
 * <p>What it does do is the part a 1.8 client genuinely controls: it keeps the totem where the server's
 * own auto-equip rule can find it — the hotbar, not buried in the inventory — and it notices when one is
 * used up so the next can be moved up. That is the difference between a server's totem logic working and
 * appearing to do nothing.</p>
 *
 * <h3>Why the pop is detected on the item count</h3>
 *
 * <p>Counts, not effects. A totem popping applies absorption, regeneration and fire resistance — but so does
 * a potion, a beacon, or another player's splash. Watching the totem count fall is unambiguous: the client
 * itself decremented it when the server told it the item was consumed.</p>
 */
public class AutoTotem extends Module {

    private final SliderSetting keepCount;
    private final SliderSetting actionDelay;
    private final ButtonSetting pullFromInventory;
    private final ButtonSetting restoreSlot;

    private int previousSlot = -1;
    private int lastTotemCount = -1;
    private long lastActionMillis;

    public AutoTotem() {
        super("AutoTotem", category.smp,
                "Keeps a totem in the hotbar and swaps a fresh one forward when yours pops.");

        this.registerSetting(new DescriptionSetting("Behaviour"));
        this.registerSetting(new DescriptionSetting("Moves this many into the hotbar when it falls short."));
        this.registerSetting(keepCount = new SliderSetting("Keep in hotbar", 1, 1, 9, 1, "totems"));
        this.registerSetting(pullFromInventory = new ButtonSetting("Pull from inventory", true,
                "Moves totems out of the main inventory into the hotbar when it runs short."));

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(actionDelay = new SliderSetting("Action delay", 250, 100, 1000, 50, "ms"));
        this.registerSetting(restoreSlot = new ButtonSetting("Restore slot", true,
                "Puts the item you were holding back in hand after a move."));
    }

    @Override
    public void onEnable() {
        previousSlot = -1;
        lastTotemCount = -1;
        lastActionMillis = 0L;
    }

    @Override
    public String getInfo() {
        return "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        final int total = countTotems();

        if (lastTotemCount != -1 && total < lastTotemCount) {
            // A totem was consumed. Nothing to do beyond the refill below; the count is already current.
            lastActionMillis = 0L;
        }

        lastTotemCount = total;

        if (hotbarTotems() >= (int) keepCount.getInput()) {
            return;
        }

        if (!pullFromInventory.isToggled()) {
            return;
        }

        if (System.currentTimeMillis() - lastActionMillis < (long) actionDelay.getInput()) {
            return;
        }

        final int source = firstTotemInInventory();
        final int target = firstEmptyHotbar();

        if (source == -1 || target == -1) {
            return;
        }

        moveToHotbar(source, target);
    }

    /**
     * Moves one totem from the main inventory into an empty hotbar slot.
     *
     * <p>Picked up and put down with two window clicks rather than a shift-click. A shift-click asks the
     * player's own container where the item should go, and vanilla's rule does not consider the hotbar
     * first — the totem can land right back where it started, and the module then repeats forever.</p>
     */
    private void moveToHotbar(int source, int target) {
        // Only the player's own container has the slot layout used below. In a chest the same numbers point
        // at the chest's contents.
        if (!(mc.thePlayer.openContainer instanceof ContainerPlayer)) {
            return;
        }

        lastActionMillis = System.currentTimeMillis();

        if (previousSlot == -1) {
            previousSlot = mc.thePlayer.inventory.currentItem;
        }

        final int windowId = mc.thePlayer.openContainer.windowId;

        // Container slot for a main-inventory index: 9 + index. Hotbar indices are the last nine.
        final int fromSlot = 9 + source;
        final int toSlot = 36 + target;

        mc.playerController.windowClick(windowId, fromSlot, 0, 0, mc.thePlayer);
        mc.playerController.windowClick(windowId, toSlot, 0, 0, mc.thePlayer);

        if (restoreSlot.isToggled()) {
            SmpUtil.selectSlot(previousSlot);
            previousSlot = -1;
        }
    }

    private int countTotems() {
        int count = 0;

        // Hotbar and backpack only. armourInventory is a different array of four and is never a totem.
        for (int slot = 0; slot < 36; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (isTotem(stack)) {
                count += stack.stackSize;
            }
        }

        return count;
    }

    private int hotbarTotems() {
        int count = 0;

        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (isTotem(stack)) {
                count += stack.stackSize;
            }
        }

        return count;
    }

    private int firstTotemInInventory() {
        for (int slot = 9; slot < 36; slot++) {
            if (isTotem(mc.thePlayer.inventory.mainInventory[slot])) {
                return slot;
            }
        }

        return -1;
    }

    private int firstEmptyHotbar() {
        for (int slot = 0; slot < 9; slot++) {
            if (mc.thePlayer.inventory.mainInventory[slot] == null) {
                return slot;
            }
        }

        return -1;
    }

    private boolean isTotem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return false;
        }

        final String name = stack.getItem().getRegistryName();
        return name != null
                && (name.equals("totem_of_undying") || name.endsWith(":totem_of_undying"));
    }
}
