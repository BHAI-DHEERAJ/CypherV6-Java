package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.block.BlockSapling;
import net.minecraft.init.Blocks;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * Breaks a whole tree from one block, which is what the player meant when they hit the bottom log.
 *
 * <h3>Why this needs a queue and not a scan</h3>
 *
 * <p>Cutting the bottom log of a tree disconnects everything above it. A module that re-scans after each
 * break therefore loses the rest of the tree on the first swing: the trunk it was going to walk up is now
 * floating, and if the server applies gravity to the remaining logs they are gone before the next scan
 * runs.</p>
 *
 * <p>So the tree is walked <i>once</i>, at the moment the player starts cutting, and every log in it is
 * queued before the first break. The queue is then consumed bottom-up, which keeps each log in reach for
 * as long as possible — taking the top first would leave the middle logs out of arm's length and the run
 * would stall half way down.</p>
 *
 * <h3>How a tree is recognised</h3>
 *
 * <p>Flood fill from the starting log through adjacent logs, bounded by a maximum size. Bounded because
 * an unbounded fill on a modded server with a 200-block structure made of logs would walk the entire
 * thing; the bound turns that into "the tree you are looking at" rather than "the forest".</p>
 *
 * <p>Leaves are not required to match, deliberately. On a modern server leaves decay on their own, and
 * requiring them means a tree being felled by two players at once is not recognised by either.</p>
 */
public class AutoLog extends Module {

    private static final int[][] NEIGHBOURS = {
            {0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private final SliderSetting radius;
    private final SliderSetting maxLogs;
    private final SliderSetting delay;
    private final ButtonSetting replant;
    private final ButtonSetting pauseLowDurability;

    private int tick;
    private long lastBreakMillis;

    /** Logs still to take, ordered so the bottom comes off first. */
    private final Deque<BlockPos> queue = new ArrayDeque<>();

    /** The bottom log of the tree being felled, which is where a sapling goes back. */
    private net.minecraft.util.BlockPos base;

    public AutoLog() {
        super("AutoLog", category.smp,
                "Fells a whole tree from one log, bottom up, so nothing is stranded.");

        this.registerSetting(new DescriptionSetting("Tree"));
        this.registerSetting(radius = new SliderSetting("Search radius", 6, 2, 12, 1, "blocks"));
        this.registerSetting(maxLogs = new SliderSetting("Max logs", 64, 8, 256, 8,
                "Stops the fill at this many logs, so a structure made of logs is not walked entirely."));
        this.registerSetting(delay = new SliderSetting("Break delay", 120, 50, 500, 10, "ms"));
        this.registerSetting(replant = new ButtonSetting("Replant sapling", false,
                "Puts a sapling back where the bottom log was, once it is gone."));
        this.registerSetting(pauseLowDurability = new ButtonSetting("Pause at low durability", true));
    }

    @Override
    public void onEnable() {
        queue.clear();
        tick = 0;
    }

    @Override
    public void onDisable() {
        queue.clear();
    }

    @Override
    public String getInfo() {
        return queue.isEmpty() ? "Idle" : queue.size() + " left";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;

        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (pauseLowDurability.isToggled() && SmpUtil.heldDurabilityPercent() <= 10.0D) {
            return;
        }

        if (queue.isEmpty()) {
            final BlockPos start = lookedAtLog();
            if (start != null) {
                base = start;
                fillFrom(start);
            }
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastBreakMillis < (long) delay.getInput()) {
            return;
        }

        // Skip anything already gone — another player, or fire.
        while (!queue.isEmpty() && !isLog(queue.peekFirst())) {
            queue.removeFirst();
        }

        if (queue.isEmpty()) {
            return;
        }

        final BlockPos pos = queue.peekFirst();

        if (!SmpUtil.inReach(pos, SmpUtil.BLOCK_REACH)) {
            // Walking off mid-tree: drop the far logs rather than standing still swinging at air.
            queue.clear();
            return;
        }

        if (SmpUtil.breakBlock(pos)) {
            final boolean wasBase = pos.equals(base);
            queue.removeFirst();
            lastBreakMillis = now;

            if (replant.isToggled() && wasBase && queue.isEmpty()) {
                replantAt(pos);
            }
        }
    }

    /**
     * Queues every log connected to {@code start}, bottom-up.
     *
     * <p>Sorted by height after the fill rather than during it, because the fill has to follow adjacency
     * to find the shape of the tree and the order it discovers logs in has nothing to do with the order
     * they should come off in.</p>
     */
    private void fillFrom(@NotNull BlockPos start) {
        final Set<BlockPos> seen = new HashSet<>();
        final Deque<BlockPos> open = new ArrayDeque<>();
        final int limit = (int) maxLogs.getInput();
        final double rangeSq = Math.pow(radius.getInput(), 2.0D);

        open.add(start);

        while (!open.isEmpty() && seen.size() < limit) {
            final BlockPos pos = open.removeFirst();

            if (!seen.add(pos)) {
                continue;
            }

            if (!isLog(pos) || start.distanceSq(pos) > rangeSq) {
                continue;
            }

            for (int[] offset : NEIGHBOURS) {
                final BlockPos next = pos.add(offset[0], offset[1], offset[2]);
                if (!seen.contains(next) && isLog(next)) {
                    open.addLast(next);
                }
            }
        }

        seen.removeIf(pos -> !isLog(pos));

        // Bottom first: each log stays in arm's reach until the moment it is taken.
        seen.stream()
                .sorted((a, b) -> Integer.compare(a.getY(), b.getY()))
                .forEach(queue::addLast);
    }

    /**
     * Puts a sapling back where the tree's bottom log was.
     *
     * <p>Only once, and only after the base is actually gone. Placing at the base while a log is still
     * there would put it inside the trunk, and the server would reject it — which reads as the module
     * doing nothing.</p>
     */
    private void replantAt(@NotNull BlockPos pos) {
        if (!mc.theWorld.isAirBlock(pos) || !SmpUtil.inReach(pos, SmpUtil.BLOCK_REACH)) {
            return;
        }

        final int slot = saplingSlot();
        if (slot == -1) {
            return;
        }

        final int previous = mc.thePlayer.inventory.currentItem;
        SmpUtil.selectSlot(slot);

        mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, mc.thePlayer.getHeldItem(),
                pos, EnumFacing.UP, new net.minecraft.util.Vec3(
                        pos.getX() + 0.5D, pos.getY() + 1.0D, pos.getZ() + 0.5D));

        SmpUtil.selectSlot(previous);
    }

    private int saplingSlot() {
        for (int slot = 0; slot < 9; slot++) {
            final net.minecraft.item.ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];
            if (stack == null) {
                continue;
            }
            if (net.minecraft.block.Block.getBlockFromItem(stack.getItem()) instanceof
                    BlockSapling) {
                return slot;
            }
        }
        return -1;
    }

    private boolean isLog(@NotNull BlockPos pos) {
        if (!mc.theWorld.isBlockLoaded(pos)) {
            return false;
        }
        return isLogBlock(mc.theWorld.getBlockState(pos).getBlock());
    }

    private boolean isLogBlock(@NotNull Block block) {
        return block == Blocks.log || block == Blocks.log2;
    }

    private BlockPos lookedAtLog() {
        if (mc.objectMouseOver == null
                || mc.objectMouseOver.typeOfHit != net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }

        final BlockPos pos = mc.objectMouseOver.getBlockPos();

        if (!mc.gameSettings.keyBindAttack.isKeyDown() || !isLog(pos)) {
            return null;
        }
        return SmpUtil.inReach(pos, SmpUtil.BLOCK_REACH) ? pos : null;
    }
}
