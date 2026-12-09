package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemSeeds;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Harvests fully-grown crops and replants them.
 *
 * <h3>Replanting is the part that needs care</h3>
 *
 * <p>Breaking a mature wheat leaves a seed item on the ground, but the seed is not in the inventory when
 * the break happens — which is why a module that breaks and immediately replants replants from a stale
 * count, or from nothing at all, and leaves the farm half bare. The order that works is break, wait for
 * the drop to be picked up, then replant, and only replant a position whose drop has been collected.</p>
 *
 * <p>So harvested positions go on a queue with the tick they were cut. A position is replanted only once
 * the inventory actually holds a seed for it, and the queue is bounded so a farm the player walks away
 * from does not grow forever.</p>
 *
 * <h3>What counts as mature</h3>
 *
 * <p>The block's own state, not a height or a timer. Wheat, carrots and potatoes carry an age property
 * that goes 0..7; nether wart goes 0..3. Reading the property rather than assuming a maximum is what keeps
 * the module from cutting a half-grown crop and wasting the grow time. Pumpkins and melons
 * have no age — their block only exists once grown — so they are always harvestable and never replanted,
 * because replanting is the stem's job and the stem is a different block.</p>
 */
public class AutoFarm extends Module {

    private static final int MAX_QUEUE = 64;
    /** Ticks to wait for a harvested crop's drop to be picked up before giving up on replanting it. */
    private static final int REPLANT_TIMEOUT = 100;

    private final SliderSetting radius;
    private final SliderSetting delay;
    private final ButtonSetting replant;
    private final ButtonSetting wheat;
    private final ButtonSetting carrots;
    private final ButtonSetting potatoes;
    private final ButtonSetting netherWart;
    private final ButtonSetting pumpkinMelon;
    private final ButtonSetting pauseFull;

    private int tick;
    private long lastBreakMillis;

    /** Positions cut and waiting for their drop, with the tick they were cut on. */
    private final Deque<Cut> harvested = new ArrayDeque<>();

    private static final class Cut {
        final BlockPos pos;
        final Block crop;
        final int tick;

        Cut(BlockPos pos, Block crop, int tick) {
            this.pos = pos;
            this.crop = crop;
            this.tick = tick;
        }
    }

    public AutoFarm() {
        super("AutoFarm", category.smp, "Harvests grown crops and replants them once the seed is back.");

        this.registerSetting(new DescriptionSetting("Crops"));
        this.registerSetting(wheat = new ButtonSetting("Wheat", true));
        this.registerSetting(carrots = new ButtonSetting("Carrots", true));
        this.registerSetting(potatoes = new ButtonSetting("Potatoes", true));
        this.registerSetting(netherWart = new ButtonSetting("Nether wart", false));
        this.registerSetting(pumpkinMelon = new ButtonSetting("Pumpkin + melon", true,
                "These are never replanted: the stem is a separate block and stays where it is."));

        this.registerSetting(new DescriptionSetting("Behaviour"));
        this.registerSetting(radius = new SliderSetting("Radius", 4, 2, 8, 1, "blocks"));
        this.registerSetting(delay = new SliderSetting("Break delay", 120, 50, 500, 10, "ms"));
        this.registerSetting(replant = new ButtonSetting("Replant", true,
                "Puts a seed back once it has been picked up. Off leaves the farm to be replanted by hand."));
        this.registerSetting(pauseFull = new ButtonSetting("Pause when full", true));
    }

    @Override
    public void onEnable() {
        tick = 0;
        lastBreakMillis = 0L;
        harvested.clear();
    }

    @Override
    public void onDisable() {
        harvested.clear();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        harvested.clear();
    }

    @Override
    public String getInfo() {
        return harvested.isEmpty() ? "Scanning" : harvested.size() + " pending";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;

        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (pauseFull.isToggled() && SmpUtil.freeSlots() == 0) {
            return;
        }

        if (replant.isToggled() && replantStep()) {
            return;
        }

        harvestStep();
    }

    // ------------------------------------------------------------------ harvest

    private void harvestStep() {
        final long now = System.currentTimeMillis();
        if (now - lastBreakMillis < (long) delay.getInput()) {
            return;
        }

        final BlockPos target = findMature();
        if (target == null || !SmpUtil.inReach(target, SmpUtil.BLOCK_REACH)) {
            return;
        }

        final Block crop = mc.theWorld.getBlockState(target).getBlock();

        if (!SmpUtil.breakBlock(target)) {
            return;
        }

        lastBreakMillis = now;

        if (needsReplant(crop)) {
            harvested.addLast(new Cut(target, crop, tick));
            while (harvested.size() > MAX_QUEUE) {
                harvested.removeFirst();
            }
        }
    }

    /**
     * Replants the oldest position whose seed is back in the inventory.
     *
     * @return true when a replant happened, so the caller waits a tick for it to register
     */
    private boolean replantStep() {
        if (harvested.isEmpty()) {
            return false;
        }

        final Cut oldest = harvested.peekFirst();

        if (tick - oldest.tick > REPLANT_TIMEOUT) {
            // The drop is gone — picked up by someone else, or despawned. Stop waiting for it.
            harvested.removeFirst();
            return false;
        }

        final BlockPos pos = oldest.pos;

        if (!mc.theWorld.isAirBlock(pos)) {
            // Something already occupies it: another crop, or the player built there.
            harvested.removeFirst();
            return false;
        }

        if (!SmpUtil.inReach(pos, SmpUtil.BLOCK_REACH)) {
            return false;
        }

        final int slot = seedSlotFor(oldest.crop);
        if (slot == -1) {
            // Seed not back yet. Wait — this is the whole reason for the queue.
            return false;
        }

        harvested.removeFirst();

        final int previous = mc.thePlayer.inventory.currentItem;
        SmpUtil.selectSlot(slot);

        lookAt(pos);
        mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, mc.thePlayer.getHeldItem(),
                pos, SmpUtil.faceTowards(pos), new net.minecraft.util.Vec3(
                        pos.getX() + 0.5D, pos.getY() + 1.0D, pos.getZ() + 0.5D));

        SmpUtil.selectSlot(previous);

        return true;
    }

    // ------------------------------------------------------------------ crops

    /** A mature crop within reach, nearest first. */
    private BlockPos findMature() {
        final int r = (int) radius.getInput();
        final int px = (int) mc.thePlayer.posX;
        final int py = (int) mc.thePlayer.posY;
        final int pz = (int) mc.thePlayer.posZ;

        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    final BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);

                    if (!mc.theWorld.isBlockLoaded(pos)) {
                        continue;
                    }

                    final IBlockState state = mc.theWorld.getBlockState(pos);
                    if (!mature(state)) {
                        continue;
                    }

                    final double distance = SmpUtil.eyeDistanceSq(pos);
                    if (distance < bestDistance) {
                        best = pos;
                        bestDistance = distance;
                    }
                }
            }
        }

        return best;
    }

    /**
     * Whether a block state is a fully-grown crop of a type that is switched on.
     *
     * <p>The age property is read from the state rather than from a per-block maximum table, because the
     * maximum is what differs between crops and the property is the thing that actually encodes it.</p>
     */
    private boolean mature(@NotNull IBlockState state) {
        final Block block = state.getBlock();

        if (block == Blocks.pumpkin || block == Blocks.melon_block) {
            return pumpkinMelon.isToggled();
        }

        if (block == Blocks.nether_wart) {
            return netherWart.isToggled()
                    && ((Integer) state.getValue(net.minecraft.block.BlockNetherWart.AGE)) >= 3;
        }

        if (block == Blocks.wheat || block == Blocks.carrots || block == Blocks.potatoes) {
            final boolean enabled = block == Blocks.wheat ? wheat.isToggled()
                    : block == Blocks.carrots ? carrots.isToggled()
                    : potatoes.isToggled();

            return enabled && ((Integer) state.getValue(net.minecraft.block.BlockCrops.AGE)) >= 7;
        }

        return false;
    }

    private static boolean needsReplant(Block crop) {
        return crop != Blocks.pumpkin && crop != Blocks.melon_block;
    }

    /** The hotbar slot holding a seed that replants this crop, or -1. */
    private int seedSlotFor(@NotNull Block crop) {
        final net.minecraft.item.Item seedItem = seedItemFor(crop);

        if (seedItem == null) {
            return -1;
        }

        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (stack != null && stack.getItem() == seedItem) {
                return slot;
            }
        }

        return -1;
    }

    private static net.minecraft.item.Item seedItemFor(@NotNull Block crop) {
        if (crop == Blocks.wheat) {
            return net.minecraft.init.Items.wheat_seeds;
        }
        if (crop == Blocks.carrots) {
            return net.minecraft.init.Items.carrot;
        }
        if (crop == Blocks.potatoes) {
            return net.minecraft.init.Items.potato;
        }
        if (crop == Blocks.nether_wart) {
            return net.minecraft.init.Items.nether_wart;
        }
        return null;
    }

    private void lookAt(@NotNull BlockPos pos) {
        final double dx = pos.getX() + 0.5D - mc.thePlayer.posX;
        final double dy = pos.getY() + 0.5D - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        final double dz = pos.getZ() + 0.5D - mc.thePlayer.posZ;

        mc.thePlayer.rotationYaw = SmpUtil.yawTowards(pos.getX() + 0.5D, pos.getZ() + 0.5D);
        mc.thePlayer.rotationPitch = (float) -Math.toDegrees(Math.atan2(dy,
                net.minecraft.util.MathHelper.sqrt_double(dx * dx + dz * dz)));
    }
}
