package keystrokesmod.module.impl.smp;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The parts every SMP module needs and none of them should implement twice.
 *
 * <p>Not a base class: the modules here share behaviour, not identity, and a base class would force a
 * single inheritance chain on things that have nothing to do with each other. These are the four
 * operations that were otherwise going to be copy-pasted five times each — reach, breaking, the attack
 * timer and the nearest-visible search — and each is written once so a fix to the reach convention
 * reaches all of them.</p>
 */
public final class SmpUtil {

    /** Vanilla block reach. The server measures this itself, so going beyond it only wastes swings. */
    public static final double BLOCK_REACH = 4.5D;
    /** Vanilla entity reach. */
    public static final double ENTITY_REACH = 3.0D;

    private static final Minecraft mc = Minecraft.getMinecraft();

    private SmpUtil() {
    }

    /**
     * Squared distance from the eye to the nearest point of a block, which is what a reach check means.
     *
     * <p>Measuring to the block's centre is the usual mistake: it makes the reach a sphere around the
     * centre and quietly refuses the corners of a block you are standing against. The nearest point of the
     * cube is the only origin that gives the same answer the server does.</p>
     */
    public static double eyeDistanceSq(@NotNull BlockPos pos) {
        final double eyeX = mc.thePlayer.posX;
        final double eyeY = mc.thePlayer.posY + mc.thePlayer.getEyeHeight();
        final double eyeZ = mc.thePlayer.posZ;

        final double dx = clampToBox(eyeX, pos.getX(), pos.getX() + 1);
        final double dy = clampToBox(eyeY, pos.getY(), pos.getY() + 1);
        final double dz = clampToBox(eyeZ, pos.getZ(), pos.getZ() + 1);

        return dx * dx + dy * dy + dz * dz;
    }

    private static double clampToBox(double value, double min, double max) {
        return value < min ? min - value : value > max ? value - max : 0.0D;
    }

    public static boolean inReach(@NotNull BlockPos pos, double reach) {
        return eyeDistanceSq(pos) <= reach * reach;
    }

    /**
     * The face of a block pointing at the player.
     *
     * <p>Used when the crosshair is not on the block being broken. The server only uses the face for
     * placement and for the direction of the break particles, so the nearest face is both correct and the
     * answer a player would produce.</p>
     */
    @NotNull
    public static EnumFacing faceTowards(@NotNull BlockPos pos) {
        final double dx = mc.thePlayer.posX - (pos.getX() + 0.5D);
        final double dy = mc.thePlayer.posY + mc.thePlayer.getEyeHeight() - (pos.getY() + 0.5D);
        final double dz = mc.thePlayer.posZ - (pos.getZ() + 0.5D);

        final double ax = Math.abs(dx);
        final double ay = Math.abs(dy);
        final double az = Math.abs(dz);

        if (ay >= ax && ay >= az) {
            return dy > 0 ? EnumFacing.UP : EnumFacing.DOWN;
        }
        if (ax >= az) {
            return dx > 0 ? EnumFacing.EAST : EnumFacing.WEST;
        }
        return dz > 0 ? EnumFacing.SOUTH : EnumFacing.NORTH;
    }

    /**
     * Breaks one block the way a held left button does.
     *
     * <p>Both calls, in this order. {@code clickBlock} tells the server to start tracking the position;
     * {@code onPlayerDamageBlock} is the tick of progress a held button contributes. Either alone is
     * inert on a survival server — the first sets up a break nothing advances, the second is ignored for a
     * position that was never started.</p>
     *
     * @return true when the block is something that can be broken
     */
    public static boolean breakBlock(@NotNull BlockPos pos) {
        final IBlockState state = mc.theWorld.getBlockState(pos);

        if (state.getBlock().getMaterial().isReplaceable()) {
            return false;
        }
        if (state.getBlock().getBlockHardness(mc.theWorld, pos) < 0.0F) {
            // Negative hardness is vanilla's marker for bedrock and barriers.
            return false;
        }

        final EnumFacing face = faceTowards(pos);

        mc.playerController.clickBlock(pos, face);
        mc.playerController.onPlayerDamageBlock(pos, face);
        mc.thePlayer.swingItem();
        return true;
    }

    /**
     * Seconds per block for the item in hand, from vanilla's own formula.
     *
     * <p>Absolute rather than relative, because the two things that need it — the miner's timing and the
     * nuker's ordering — need a number they can compare against the server's tick counter. The formula is
     * {@code hardness * (canHarvest ? 1.5 : 5) / speed}, and the tool multiplier comes from the block's
     * own {@code getPlayerRelativeBlockHardness} so no material table has to be maintained here.</p>
     */
    public static double breakTimeSeconds(@NotNull BlockPos pos) {
        final IBlockState state = mc.theWorld.getBlockState(pos);
        final ItemStack held = mc.thePlayer.getHeldItem();

        final float relative = state.getBlock().getPlayerRelativeBlockHardness(mc.thePlayer, mc.theWorld, pos);

        // Vanilla returns a negative value for a block that cannot be broken at all.
        if (relative < 0.0F) {
            return Double.MAX_VALUE;
        }
        if (relative >= 1.0F) {
            // Instant-break blocks: one tick is the floor, not zero.
            return 0.05D;
        }

        final double ticks = relative / (double) (held == null ? 1.0F : held.getItem().getStrVsBlock(held, state));
        return ticks / 20.0D;
    }

    /**
     * The nearest position a movement key press should send the player towards.
     *
     * <p>Used by the auto-sell and pickup walks. Returns the yaw in the 1.8 convention — yaw zero faces
     * positive Z, the look vector is {@code (-sin, cos)} — so {@code atan2(-dx, dz)} rather than the
     * {@code atan2(dx, dz)} that is ninety degrees out.</p>
     */
    public static float yawTowards(double x, double z) {
        final double dx = x - mc.thePlayer.posX;
        final double dz = z - mc.thePlayer.posZ;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** Whether the block at a position is one of the ones worth treating as a container. */
    public static boolean isContainer(@NotNull BlockPos pos) {
        final Block block = mc.theWorld.getBlockState(pos).getBlock();
        return block == Blocks.chest || block == Blocks.trapped_chest || block == Blocks.ender_chest
                || block == Blocks.furnace || block == Blocks.lit_furnace
                || block == Blocks.crafting_table || block == Blocks.anvil
                || block == Blocks.brewing_stand || block == Blocks.enchanting_table
                || block == Blocks.dropper || block == Blocks.dispenser || block == Blocks.hopper
                || block == Blocks.beacon || block == Blocks.bed || block instanceof net.minecraft.block.BlockWorkbench;
    }

    /** Free slots left, counting the hotbar and the main inventory. */
    public static int freeSlots() {
        int free = 0;
        for (int slot = 0; slot < mc.thePlayer.inventory.mainInventory.length; slot++) {
            if (mc.thePlayer.inventory.mainInventory[slot] == null) {
                free++;
            }
        }
        return free;
    }

    /** Remaining durability of the held item as a percentage, or 100 when it has none. */
    public static double heldDurabilityPercent() {
        final ItemStack held = mc.thePlayer.getHeldItem();

        if (held == null || !held.isItemStackDamageable()) {
            return 100.0D;
        }

        return 100.0D * (held.getMaxDamage() - held.getItemDamage()) / held.getMaxDamage();
    }

    @Nullable
    public static Block blockAt(int x, int y, int z) {
        final BlockPos pos = new BlockPos(x, y, z);
        return mc.theWorld.isBlockLoaded(pos) ? mc.theWorld.getBlockState(pos).getBlock() : null;
    }

    /**
     * Puts one hotbar slot in hand and tells the server.
     *
     * <p>Both halves are needed. Writing {@code inventory.currentItem} changes what the client renders and
     * what it swings, but the server keeps its own idea of the held slot and rejects a break or a use aimed
     * with an item it does not think is in hand. {@code syncCurrentPlayItem} is what sends the change, and it
     * has to be called after the write, not before.</p>
     *
     * <p>The change goes out and comes back on the same tick. A slot left switched while the action lands is
     * a slot the server has seen, and a slot switched back before the action is a slot the action will be
     * credited to incorrectly — which is the failure the module shows as "it just does nothing".</p>
     */
    public static void selectSlot(int slot) {
        if (slot < 0 || slot > 8 || slot == mc.thePlayer.inventory.currentItem) {
            return;
        }

        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.syncCurrentPlayItem();
    }
}
