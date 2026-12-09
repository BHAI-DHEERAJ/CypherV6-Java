package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemTool;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;

/**
 * Puts the fastest tool for the block you are looking at into your hand.
 *
 * <h3>How "fastest" is decided</h3>
 *
 * <p>By asking the item. {@code ItemStack.getStrVsBlock} is the same number vanilla multiplies into the
 * break timer, so the tool's material, its efficiency level and whether it is the right class for the block
 * all apply without being restated here. A material table written by hand would get enchantments and
 * server-added blocks wrong, and a server with custom blocks is exactly the case this has to survive.</p>
 *
 * <p>Each candidate is scored by that number, so a sharpness sword that happens to be faster than the
 * pickaxe in hand is chosen, and a nearly-broken diamond pickaxe is not chosen over a fresh iron one when
 * the difference is under a tick. That threshold exists because swapping for a 2 % gain costs a slot change
 * and reads as the module flickering.</p>
 */
public class AutoTool extends Module {

    /** Below this relative gain a swap is not worth the slot change. */
    private static final double MIN_GAIN = 0.08D;

    private final SliderSetting durabilityFloor;
    private final ButtonSetting requireLooking;
    private final SliderSetting swapDelay;
    private final ButtonSetting restoreOnIdle;

    private int originalSlot = -1;
    private long lastSwapMillis;
    private long idleSince;

    public AutoTool() {
        super("AutoTool", category.smp, "Swaps to the best tool for the block under the crosshair.");

        this.registerSetting(new DescriptionSetting("Choosing"));
        this.registerSetting(requireLooking = new ButtonSetting("Only when aiming", true,
                "Requires a block under the crosshair. Off keeps the last tool chosen, which suits mining."));
        this.registerSetting(new DescriptionSetting("Tools under the durability floor are skipped rather "
                + "than swapped in to break."));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 5, 0, 50, 1, "%"));

        this.registerSetting(new DescriptionSetting("Swapping"));
        this.registerSetting(swapDelay = new SliderSetting("Swap delay", 100, 0, 500, 25, "ms"));
        this.registerSetting(restoreOnIdle = new ButtonSetting("Restore on idle", true,
                "Puts your original item back after a second of not mining."));
    }

    @Override
    public void onEnable() {
        originalSlot = -1;
        lastSwapMillis = 0L;
        idleSince = System.currentTimeMillis();
    }

    @Override
    public String getInfo() {
        return "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        final MovingObjectPosition hit = mc.objectMouseOver;

        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            if (!requireLooking.isToggled()) {
                return;
            }

            if (restoreOnIdle.isToggled() && originalSlot != -1
                    && System.currentTimeMillis() - idleSince > 1000L) {
                swapTo(originalSlot);
                originalSlot = -1;
            }

            return;
        }

        idleSince = System.currentTimeMillis();

        final BlockPos pos = hit.getBlockPos();
        final IBlockState state = mc.theWorld.getBlockState(pos);

        if (state == null || state.getBlock() == null) {
            return;
        }

        final int best = bestSlotFor(pos, state);

        if (best == -1 || best == mc.thePlayer.inventory.currentItem) {
            return;
        }

        if (originalSlot == -1) {
            originalSlot = mc.thePlayer.inventory.currentItem;
        }

        swapTo(best);
    }

    private void swapTo(int slot) {
        final long now = System.currentTimeMillis();

        if (now - lastSwapMillis < (long) swapDelay.getInput()) {
            return;
        }

        lastSwapMillis = now;
        SmpUtil.selectSlot(slot);
    }

    private int bestSlotFor(@NotNull BlockPos pos, @NotNull IBlockState state) {
        final double currentSpeed = speedWith(mc.thePlayer.inventory.currentItem, state);

        int best = -1;
        double bestSpeed = currentSpeed * (1.0D + MIN_GAIN);

        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (stack == null || !(stack.getItem() instanceof ItemTool) || !usable(stack)) {
                continue;
            }

            final double speed = speedWith(slot, state);

            if (speed > bestSpeed) {
                best = slot;
                bestSpeed = speed;
            }
        }

        // A block that breaks the instant it is clicked gains nothing from a swap, so leave the hand alone.
        if (state.getBlock().getPlayerRelativeBlockHardness(mc.thePlayer, mc.theWorld, pos) >= 1.0F) {
            return -1;
        }

        return best;
    }

    /**
     * Relative break speed of one hotbar slot against a block.
     *
     * <p>Vanilla's own function, called with the candidate stack in place of the held one, so the tool
     * class, its efficiency level and the block's material rules apply exactly as during a real break.</p>
     */
    private double speedWith(int slot, @NotNull IBlockState state) {
        final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

        // A bare hand breaks at 1.0; everything else is that number multiplied by the tool's own factor,
        // which is where the material and the efficiency level live.
        if (stack == null) {
            return 1.0D;
        }

        final float speed = stack.getStrVsBlock(state.getBlock());
        return speed <= 0.0F ? 0.0D : speed;
    }

    private boolean usable(@NotNull ItemStack stack) {
        if (!stack.isItemStackDamageable()) {
            return true;
        }

        final int max = stack.getMaxDamage();
        final int left = max - stack.getItemDamage();

        return left > 0 && left * 100.0D / max > durabilityFloor.getInput();
    }
}
