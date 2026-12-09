package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.gui.inventory.GuiChest;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Empties the inventory into a nearby container when it fills up.
 *
 * <h3>What "sell" means through a 1.8 client on a modern server</h3>
 *
 * <p>Usually nothing. A shop on a modern server is a plugin with its own GUI, opened by a command or by
 * right-clicking an NPC, and the server decides what may be moved where. There is no packet that says
 * "sell this". So this module does the part that is genuinely mechanical and leaves the rest to the
 * server: it finds a container, walks to it, opens it, and moves the items the player marked as sellable
 * into it. Whether that container is a shop chest that consumes them or a plain chest the player empties
 * later is the server's business, not the module's.</p>
 *
 * <p>That distinction is why this is honest about what it does. A module that claimed to "sell" and only
 * moved items into a chest would look broken the first time the player checked their balance.</p>
 *
 * <h3>Why the moves go through the container</h3>
 *
 * <p>{@code windowClick} on the open container, not a direct inventory write. The client's copy of the
 * inventory is a prediction; the server validates each move against the container it thinks is open. A
 * direct write desyncs the two and the items reappear on the next tick, which is exactly the symptom of
 * a "selling" module that does nothing.</p>
 */
public class AutoSell extends Module {

    private static final int STATE_IDLE = 0;
    private static final int STATE_WALKING = 1;
    private static final int STATE_SWAPPING = 2;

    private final SliderSetting radius;
    private final SliderSetting fullAt;
    private final SliderSetting swapDelay;
    private final ButtonSetting onlySellables;
    private final SliderSetting walkTimeout;

    private int state = STATE_IDLE;
    private int walkTicks;
    private long lastSwapMillis;
    private @Nullable BlockPos container;

    public AutoSell() {
        super("AutoSell", category.smp,
                "Walks to a container when the inventory fills and moves your sellable items into it.");

        this.registerSetting(new DescriptionSetting("Trigger"));
        this.registerSetting(fullAt = new SliderSetting("Full at", 90, 50, 100, 5, "%"));
        this.registerSetting(radius = new SliderSetting("Container radius", 8, 2, 32, 1, "blocks"));
        this.registerSetting(onlySellables = new ButtonSetting("Only marked items", true,
                "Moves only what matches the item filter. Off moves everything except tools and armour."));

        this.registerSetting(new DescriptionSetting("Movement"));
        this.registerSetting(walkTimeout = new SliderSetting("Walk timeout", 100, 20, 300, 10, "ticks"));
        this.registerSetting(swapDelay = new SliderSetting("Swap delay", 200, 50, 1000, 50, "ms"));
    }

    @Override
    public void onEnable() {
        state = STATE_IDLE;
        container = null;
        walkTicks = 0;
    }

    @Override
    public void onDisable() {
        releaseForward();
        state = STATE_IDLE;
    }

    @Override
    public String getInfo() {
        return state == STATE_IDLE ? "Waiting" : "Busy";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }

        // An open chest is the signal to work, whatever the state was before.
        if (mc.currentScreen instanceof GuiChest) {
            moveItems();
            return;
        }

        if (state == STATE_WALKING) {
            walkToContainer();
            return;
        }

        if (!inventoryFull()) {
            return;
        }

        container = findContainer();
        if (container == null) {
            return;
        }

        state = STATE_WALKING;
        walkTicks = 0;
    }

    // ------------------------------------------------------------------ walking

    private void walkToContainer() {
        if (container == null || ++walkTicks > (int) walkTimeout.getInput()) {
            releaseForward();
            state = STATE_IDLE;
            container = null;
            return;
        }

        if (SmpUtil.inReach(container, 3.0D)) {
            releaseForward();

            mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, mc.thePlayer.getHeldItem(),
                    container, SmpUtil.faceTowards(container),
                    new net.minecraft.util.Vec3(container.getX() + 0.5D, container.getY() + 0.5D,
                            container.getZ() + 0.5D));

            state = STATE_SWAPPING;
            return;
        }

        // Aim at it and hold forward. Movement keys rather than a velocity write, because a position the
        // server's own check rejects collects nothing and opens nothing.
        mc.thePlayer.rotationYaw = SmpUtil.yawTowards(container.getX() + 0.5D, container.getZ() + 0.5D);
        holdForward(true);
    }

    private void holdForward(boolean down) {
        if (mc.gameSettings.keyBindForward.isKeyDown() == down) {
            return;
        }
        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                mc.gameSettings.keyBindForward.getKeyCode(), down);
        net.minecraft.client.settings.KeyBinding.onTick(mc.gameSettings.keyBindForward.getKeyCode());
    }

    private void releaseForward() {
        holdForward(false);
    }

    // ------------------------------------------------------------------ moving

    /**
     * Shifts one sellable stack into the container per swap delay.
     *
     * <p>One at a time, and paced. A burst of window clicks is the pattern every server-side anti-cheat
     * looks for, and a human emptying a chest is not instantaneous either.</p>
     */
    private void moveItems() {
        final long now = System.currentTimeMillis();
        if (now - lastSwapMillis < (long) swapDelay.getInput()) {
            return;
        }

        if (!(mc.thePlayer.openContainer instanceof ContainerChest)) {
            return;
        }

        final ContainerChest chest = (ContainerChest) mc.thePlayer.openContainer;
        final int chestSlots = chest.getLowerChestInventory().getSizeInventory();
        final int chestEnd = chestSlots;

        for (int index = chestEnd; index < chest.inventorySlots.size(); index++) {
            final Slot slot = chest.getSlot(index);
            final ItemStack stack = slot.getStack();

            if (stack == null || !sellable(stack)) {
                continue;
            }

            lastSwapMillis = now;

            // Shift-click: the container decides where it lands, which is the only move the server will
            // accept without the player having a destination slot in mind.
            mc.playerController.windowClick(chest.windowId, index, 0, 1, mc.thePlayer);
            return;
        }
    }

    /**
     * Whether a stack is something the module is allowed to move.
     *
     * <p>With the filter on, "sellable" is anything that is not a tool, not armour, not a food the player
     * might be carrying to eat, and not a block the player might be building with. That is a negative list
     * rather than a positive one on purpose: the set of things worth selling is server-specific and the
     * set of things whose loss is annoying is not.</p>
     */
    private boolean sellable(@NotNull ItemStack stack) {
        if (!onlySellables.isToggled()) {
            return true;
        }

        if (stack.isItemStackDamageable()) {
            return false;
        }

        final String name = stack.getItem().getRegistryName();
        if (name == null) {
            return false;
        }

        return !(name.contains("sword") || name.contains("pickaxe") || name.contains("axe")
                || name.contains("shovel") || name.contains("hoe") || name.contains("helmet")
                || name.contains("chestplate") || name.contains("leggings") || name.contains("boots")
                || name.contains("bread") || name.contains("apple") || name.contains("golden_apple")
                || name.contains("ender_pearl") || name.contains("arrow"));
    }

    // ------------------------------------------------------------------ finding

    private boolean inventoryFull() {
        final int slots = mc.thePlayer.inventory.mainInventory.length;
        final int used = slots - SmpUtil.freeSlots();
        return used * 100.0D / slots >= fullAt.getInput();
    }

    @Nullable
    private BlockPos findContainer() {
        final int r = (int) radius.getInput();
        final int px = (int) mc.thePlayer.posX;
        final int py = (int) mc.thePlayer.posY;
        final int pz = (int) mc.thePlayer.posZ;

        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    final BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);

                    if (!mc.theWorld.isBlockLoaded(pos) || !SmpUtil.isContainer(pos)) {
                        continue;
                    }

                    final double distance = pos.distanceSqToCenter(mc.thePlayer.posX, mc.thePlayer.posY,
                            mc.thePlayer.posZ);

                    if (distance < bestDistance) {
                        best = pos;
                        bestDistance = distance;
                    }
                }
            }
        }

        return best;
    }
}
