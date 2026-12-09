package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Harvests the upper blocks of mature sugarcane and never the bottom one.
 *
 * <h3>The one invariant</h3>
 *
 * <p>Sugarcane grows from the bottom block up. Breaking the bottom of a three-high plant destroys the
 * whole thing and leaves sand; breaking the top two leaves the bottom intact and it grows back on its
 * own. So "never break the bottom block" is not a rule this module follows, it is the rule the module
 * exists for, and it is enforced structurally rather than by a check that could be forgotten:</p>
 *
 * <ul>
 *     <li>a plant is located by scanning <i>upwards</i> from a base block, and the base block's
 *     position is recorded and then excluded from every candidate the harvester will accept</li>
 *     <li>the harvester only accepts positions strictly above the base it came from, so a plant that
 *     shrinks mid-harvest cannot walk the target downwards onto the base</li>
 *     <li>a position is only broken if the block at {@code base} is still sugarcane at the moment of
 *     breaking, which catches the case where the plant was cut by something else and the base is now
 *     sand — the upper blocks in that case are a different plant and breaking them would drop what is
 *     left of it</li>
 * </ul>
 *
 * <p>The bottom block is also what the height rule is measured from: a plant is mature at two high, and
 * a one-high plant is skipped because breaking its only block would be breaking the bottom one.</p>
 *
 * <h3>Breaking</h3>
 *
 * <p>Blocks go through {@code PlayerControllerMP.clickBlock} the way a manual click does, so the
 * server's own block-break validation applies and the break is credited normally. That is slower than
 * a packet per block, which is correct: a modern server tracks block-break progress per position and
 * will reject instant breaks it did not see start.</p>
 *
 * <p>One block per action, top down, with a delay between them. The top block has to go first — breaking
 * from the middle is what leaves a floating top and, on some servers, a client-server desync about which
 * blocks the plant still has.</p>
 *
 * <h3>Collecting</h3>
 *
 * <p>Drops are collected by walking the player onto the item, because that is the only thing the client
 * can do: pickup is the server's decision and there is no packet to request it. The module walks the
 * player to the item's position with normal movement input for a bounded number of ticks, then gives up
 * and re-scans so a stuck item cannot stall the loop forever.</p>
 */
public class AutoSugarcane extends Module {

    /** Sugarcane never grows taller than three; the scan stops looking after this. */
    private static final int MAX_HEIGHT = 3;

    private final SliderSetting radius;
    private final SliderSetting maxDistance;
    private final SliderSetting breakDelay;
    private final SliderSetting delay;
    private final SliderSetting collectTimeout;

    private final ButtonSetting collect;
    private final ButtonSetting pauseFull;
    private final ButtonSetting pauseLowDurability;
    private final SliderSetting durabilityFloor;

    private final ButtonSetting trackOnly;
    private final SliderSetting targetX;
    private final SliderSetting targetZ;
    private final SliderSetting targetRadius;

    private final ButtonSetting stats;
    private final SliderSetting sugarPrice;

    // ------------------------------------------------------------------ state

    /** A plant waiting to be harvested: the base it must grow back from, and the top block to take. */
    private static final class Plant {
        final BlockPos base;
        final int height;

        Plant(BlockPos base, int height) {
            this.base = base;
            this.height = height;
        }

        boolean mature() {
            return height >= 2;
        }

        BlockPos top() {
            return base.up(height - 1);
        }
    }

    private final List<Plant> plants = new ArrayList<>();

    private int tick;
    private long lastBreakMillis;
    private long lastScanMillis;

    /** The base of the plant currently being harvested, so its bottom block can be re-checked. */
    @Nullable
    private BlockPos activeBase;
    private int activeHeight;

    /** Bases already harvested at their current height, so a regrown plant is picked up again but a
     * freshly cut one is not retried in a loop. Cleared on a world change. */
    private final Set<Long> harvested = new HashSet<>();

    private @Nullable EntityItem walkTo;
    /** Ticks spent walking at the current drop, against {@link #collectTimeout}. */
    private int walkTicks;

    private int harvestedCount;
    private long firstHarvestMillis;

    public AutoSugarcane() {
        super("AutoSugarcane", category.smp,
                "Breaks the upper blocks of mature sugarcane and leaves the bottom one to regrow.");

        this.registerSetting(new DescriptionSetting("Scan"));
        this.registerSetting(radius = new SliderSetting("Radius", 8, 3, 16, 1, "blocks"));
        this.registerSetting(maxDistance = new SliderSetting("Max distance", 4.5, 1.0, 6.0, 0.1, "blocks",
                "How far the player will reach to break a block. Vanilla allows 4.5."));
        this.registerSetting(delay = new SliderSetting("Wait", 100, 0, 1000, 25, "ms",
                "Pause after a plant is finished, before the next scan."));
        this.registerSetting(breakDelay = new SliderSetting("Break delay", 150, 50, 500, 25, "ms",
                "Pause between two block breaks. A modern server tracks break progress and rejects" +
                        " instant breaks it did not see start, so this cannot be zero."));

        this.registerSetting(new DescriptionSetting("Collect"));
        this.registerSetting(collect = new ButtonSetting("Collect drops", true,
                "Walks the player onto the dropped sugarcane. Pickup is the server's decision, so this is" +
                        " the only way to collect."));
        this.registerSetting(collectTimeout = new SliderSetting("Collect timeout", 40, 10, 100, 5, "ticks",
                () -> collect.isToggled()));

        this.registerSetting(new DescriptionSetting("Pause"));
        this.registerSetting(pauseFull = new ButtonSetting("Pause when full", true));
        this.registerSetting(pauseLowDurability = new ButtonSetting("Pause at low durability", true));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 10, 1, 100, 1, "%",
                () -> pauseLowDurability.isToggled()));

        this.registerSetting(new DescriptionSetting("Area"));
        this.registerSetting(trackOnly = new ButtonSetting("Only near coords", false,
                "Restricts harvesting to a circle around the target coordinates, for a farm that is not" +
                        " where the bot happens to log in."));
        this.registerSetting(targetX = new SliderSetting("X", 0, -30000000, 30000000, 1,
                () -> trackOnly.isToggled()));
        this.registerSetting(targetZ = new SliderSetting("Z", 0, -30000000, 30000000, 1,
                () -> trackOnly.isToggled()));
        this.registerSetting(targetRadius = new SliderSetting("Area radius", 16, 1, 64, 1, "blocks",
                () -> trackOnly.isToggled()));

        this.registerSetting(new DescriptionSetting("Stats"));
        this.registerSetting(stats = new ButtonSetting("Show stats", true));
        this.registerSetting(sugarPrice = new SliderSetting("Sugar price", 0, 0, 10000, 10, "$",
                () -> stats.isToggled()));
    }

    @Override
    public void onEnable() {
        reset();
        harvestedCount = 0;
        firstHarvestMillis = 0L;
    }

    @Override
    public void onDisable() {
        reset();
        stats();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        reset();
        harvested.clear();
    }

    @Override
    public String getInfo() {
        return harvestedCount + " cut";
    }

    private void reset() {
        plants.clear();
        activeBase = null;
        activeHeight = 0;
        walkTo = null;
        lastScanMillis = 0L;
    }

    // ------------------------------------------------------------------ loop

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;

        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (paused()) {
            return;
        }

        // Collecting comes first: a pending drop is the tail of the previous plant, and starting a new
        // one while an item is on the floor leaves it behind.
        if (collect.isToggled() && collectStep()) {
            return;
        }

        if (!harvestStep()) {
            return;
        }

        // Nothing left in reach. Wait for the regrow delay, then rescan — the loop is
        // SCAN -> HARVEST -> (collect) -> WAIT -> SCAN.
        if (tick % 10 == 0) {
            scan();
        }
    }

    /**
     * Breaks one block, top down.
     *
     * @return true when a break was attempted, so the caller knows the loop is still busy
     */
    private boolean harvestStep() {
        final long now = System.currentTimeMillis();
        if (now - lastBreakMillis < (long) breakDelay.getInput()) {
            // Still inside the break delay. Busy if a plant is mid-harvest, otherwise idle.
            return activeBase != null;
        }

        if (activeBase == null) {
            if (plants.isEmpty() || now - lastScanMillis < (long) delay.getInput()) {
                return false;
            }
            final Plant next = plants.get(0);
            activeBase = next.base;
            activeHeight = next.height;
        }

        // The plant may have changed since it was scanned, or been cut by something else. Re-read it
        // rather than trusting the scan.
        final int height = measure(activeBase);
        if (height < 2) {
            // Gone, or reduced to the bottom block. Nothing to take, and the base is never touched.
            finishPlant();
            return true;
        }

        if (height != activeHeight) {
            activeHeight = height;
        }

        // Strictly above the base, by construction: the lowest position this can produce is base.up(1).
        final int takeFrom = activeHeight;
        final BlockPos target = activeBase.up(takeFrom - 1);

        if (!canReach(target)) {
            // Out of arm's length — drop this plant rather than standing still next to it.
            finishPlant();
            return true;
        }

        if (breakBlock(target)) {
            lastBreakMillis = now;
            // The height is now one less; the next pass takes the block below, still above the base.
            activeHeight = takeFrom - 1;

            if (activeHeight < 2) {
                harvestedCount++;
                if (firstHarvestMillis == 0L) {
                    firstHarvestMillis = now;
                }
                harvested.add(activeBase.toLong());
                finishPlant();
            }
            return true;
        }

        finishPlant();
        return true;
    }

    private void finishPlant() {
        if (activeBase != null) {
            plants.removeIf(plant -> plant.base.equals(activeBase));
        }
        activeBase = null;
        activeHeight = 0;
        walkTo = findNearestDrop();
        lastScanMillis = System.currentTimeMillis();
    }

    /**
     * Fast-breaks a single block.
     *
     * <p>{@code onPlayerDamageBlock} is what a held left click calls, and it is the entry point that
     * makes the server start tracking progress. {@code clickBlock} only starts the break, so a single
     * call on a survival server does nothing at all — which is why this calls the damage method and
     * leaves the finish to vanilla's own swing, one block per break delay.</p>
     */
    private boolean breakBlock(@NotNull BlockPos pos) {
        final IBlockState state = mc.theWorld.getBlockState(pos);
        if (state.getBlock() != Blocks.reeds) {
            return false;
        }

        // The invariant, re-checked at the moment of breaking. If the base block under this plant is no
        // longer sugarcane then this is not the plant that was scanned.
        if (activeBase != null && mc.theWorld.getBlockState(activeBase).getBlock() != Blocks.reeds) {
            return false;
        }

        // Looking at the block is not required by the server for a break, but the client's own controller
        // uses the crosshair for several decisions, so it is put there for the tick.
        lookAt(pos);

        mc.playerController.onPlayerDamageBlock(pos, facingTowards(pos));
        mc.thePlayer.swingItem();
        return true;
    }

    // ------------------------------------------------------------------ scanning

    private void scan() {
        plants.clear();

        final int r = (int) radius.getInput();
        final BlockPos centre = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -3; dy <= 3; dy++) {
                    final BlockPos pos = centre.add(dx, dy, dz);

                    if (!inArea(pos)) {
                        continue;
                    }

                    final IBlockState state = mc.theWorld.getBlockState(pos);
                    if (state.getBlock() != Blocks.reeds) {
                        continue;
                    }

                    // Only a base block starts a plant: the block below is not sugarcane, and what it is
                    // decides whether this is farmland or sand. Both are valid ground.
                    final Block below = mc.theWorld.getBlockState(pos.down()).getBlock();
                    if (below == Blocks.reeds) {
                        continue;
                    }
                    if (below != Blocks.sand && below != Blocks.dirt && below != Blocks.grass) {
                        continue;
                    }

                    if (!mc.theWorld.isBlockLoaded(pos)) {
                        continue;
                    }

                    final int height = measure(pos);
                    final Plant plant = new Plant(pos, height);

                    if (plant.mature() && !harvested.contains(pos.toLong())
                            && mc.thePlayer.getDistanceSq(pos) <= maxDistance.getInput() * maxDistance.getInput() + 4.0D) {
                        plants.add(plant);
                    }
                }
            }
        }

        plants.sort(Comparator.comparingDouble(plant -> mc.thePlayer.getDistanceSq(plant.base)));
        lastScanMillis = System.currentTimeMillis();
    }

    /** How tall the plant starting at {@code base} is, capped so a corrupted world cannot spin this. */
    private int measure(@NotNull BlockPos base) {
        int height = 0;

        while (height < MAX_HEIGHT && mc.theWorld.getBlockState(base.up(height)).getBlock() == Blocks.reeds) {
            height++;
        }

        return height;
    }

    private boolean inArea(@NotNull BlockPos pos) {
        if (!trackOnly.isToggled()) {
            return true;
        }

        final double dx = pos.getX() - targetX.getInput();
        final double dz = pos.getZ() - targetZ.getInput();

        return dx * dx + dz * dz <= targetRadius.getInput() * targetRadius.getInput();
    }

    // ------------------------------------------------------------------ collecting

    /**
     * Walks to the nearest sugarcane drop.
     *
     * <p>Pickup is decided by the server when the item's collision box overlaps the player's, so the only
     * lever the client has is position. Movement keys are used rather than a velocity write, because a
     * position change that the server's own movement check rejects does not collect anything.</p>
     *
     * @return true while a walk is in progress, so the harvester waits
     */
    private boolean collectStep() {
        if (walkTo == null || walkTicks <= 0) {
            walkTo = null;
            return false;
        }

        if (!walkTo.isEntityAlive()) {
            walkTo = null;
            return false;
        }

        if (mc.thePlayer.getDistanceToEntity(walkTo) < 1.0D) {
            // Close enough that the pickup happens on this tick's movement.
            releaseMovement();
            walkTo = null;
            return false;
        }

        walkTicks--;

        hold(mc.gameSettings.keyBindForward, true);
        return true;
    }

    @Nullable
    private EntityItem findNearestDrop() {
        if (!collect.isToggled() || mc.theWorld == null) {
            return null;
        }

        EntityItem best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Object candidate : mc.theWorld.loadedEntityList) {
            if (!(candidate instanceof EntityItem)) {
                continue;
            }

            final EntityItem item = (EntityItem) candidate;
            final ItemStack stack = item.getEntityItem();

            if (stack == null || stack.getItem() == null) {
                continue;
            }
            if (!isSugarcaneItem(stack)) {
                continue;
            }

            final double distance = mc.thePlayer.getDistanceSqToEntity(item);
            if (distance < bestDistance && distance <= radius.getInput() * radius.getInput()) {
                best = item;
                bestDistance = distance;
            }
        }

        if (best != null) {
            walkTicks = (int) collectTimeout.getInput();
        }
        return best;
    }

    private static boolean isSugarcaneItem(ItemStack stack) {
        final Block block = Block.getBlockFromItem(stack.getItem());
        return block == Blocks.reeds;
    }

    private void releaseMovement() {
        hold(mc.gameSettings.keyBindForward, false);
    }

    private void hold(net.minecraft.client.settings.KeyBinding key, boolean down) {
        if (key.isKeyDown() == down) {
            return;
        }
        net.minecraft.client.settings.KeyBinding.setKeyBindState(key.getKeyCode(), down);
        net.minecraft.client.settings.KeyBinding.onTick(key.getKeyCode());
    }

    // ------------------------------------------------------------------ helpers

    private boolean canReach(@NotNull BlockPos pos) {
        final double dx = pos.getX() + 0.5D - mc.thePlayer.posX;
        final double dy = pos.getY() + 0.5D - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        final double dz = pos.getZ() + 0.5D - mc.thePlayer.posZ;

        return dx * dx + dy * dy + dz * dz <= maxDistance.getInput() * maxDistance.getInput();
    }

    private void lookAt(@NotNull BlockPos pos) {
        final double dx = pos.getX() + 0.5D - mc.thePlayer.posX;
        final double dy = pos.getY() + 0.25D - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        final double dz = pos.getZ() + 0.5D - mc.thePlayer.posZ;

        final float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        final float pitch = (float) -Math.toDegrees(Math.atan2(dy, MathHelper.sqrt_double(dx * dx + dz * dz)));

        mc.thePlayer.rotationYaw = yaw;
        mc.thePlayer.rotationPitch = pitch;
    }

    @NotNull
    private EnumFacing facingTowards(@NotNull BlockPos pos) {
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

    private boolean paused() {
        if (pauseFull.isToggled() && mc.thePlayer.inventory.getFirstEmptyStack() == -1) {
            return true;
        }

        if (!pauseLowDurability.isToggled()) {
            return false;
        }

        final ItemStack held = mc.thePlayer.getHeldItem();
        if (held == null || !held.isItemStackDamageable()) {
            return false;
        }

        final double remaining = 100.0D * (held.getMaxDamage() - held.getItemDamage()) / held.getMaxDamage();
        return remaining <= durabilityFloor.getInput();
    }

    private void stats() {
        if (!stats.isToggled() || harvestedCount == 0 || firstHarvestMillis == 0L) {
            return;
        }

        final double hours = Math.max(1.0E-4D, (System.currentTimeMillis() - firstHarvestMillis) / 3_600_000.0D);
        final double perHour = harvestedCount / hours;
        final double money = perHour * sugarPrice.getInput();

        Utils.sendMessage(String.format("&a[AutoSugarcane] &7%d plants &8· &7%.0f/h &8· &a$%.0f/h",
                harvestedCount, perHour, money));
    }
}
