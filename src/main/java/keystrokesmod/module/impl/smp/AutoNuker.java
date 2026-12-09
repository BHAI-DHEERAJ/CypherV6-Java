package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.util.BlockPos;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Breaks blocks in a radius rather than only the one under the crosshair.
 *
 * <h3>The difference from AutoMine, and why it is not just "more"</h3>
 *
 * <p>AutoMine repeats the button on whatever is already being looked at. This one chooses, which brings
 * two problems a single-target module does not have: which of several blocks to break first, and how to
 * break a block the crosshair is not on without the break being rejected.</p>
 *
 * <p>The second is the real constraint. A server validates a break against the block the player is
 * looking at, or at least against a reach the player can plausibly have. So this does not fire at a
 * hundred blocks at once — it aims at each one in turn, breaks it with the two calls a held button
 * makes, and waits. That is slower, and it is the only version that does not get the account flagged on
 * the first swing.</p>
 *
 * <h3>Ordering</h3>
 *
 * <p>Hardest first, by the time the held tool actually needs. Nearest-first sounds right and is not: it
 * spends the module's early ticks on dirt while the ore the player came for stays in the ground, and it
 * leaves the expensive blocks for the moment the player is most likely to be interrupted. Hardest first
 * has the same total cost and gets the blocks worth having out of the way.</p>
 *
 * <p>{@code Instant only} flips that: it breaks only blocks the tool can clear in one hit, which on a
 * modern server is the set the server never has to reason about the timing of.</p>
 */
public class AutoNuker extends Module {

    private static final int SORT_HARDEST = 0;
    private static final int SORT_NEAREST = 1;

    private final SliderSetting radius;
    private final SliderSetting blocksPerTick;
    private final SliderSetting delay;
    private final ModeSetting order;

    private final ButtonSetting instantOnly;
    private final ButtonSetting ignoreOres;
    private final ButtonSetting ignoreUnbreakable;
    private final ButtonSetting pauseLowDurability;
    private final SliderSetting durabilityFloor;

    private int tick;
    private long lastBreakMillis;

    public AutoNuker() {
        super("AutoNuker", category.smp,
                "Breaks blocks in a radius, aimed one at a time so no swing is rejected.");

        this.registerSetting(new DescriptionSetting("Area"));
        this.registerSetting(radius = new SliderSetting("Radius", 3, 1, 6, 1, "blocks"));
        this.registerSetting(blocksPerTick = new SliderSetting("Blocks per tick", 1, 1, 4, 1));
        this.registerSetting(delay = new SliderSetting("Break delay", 100, 50, 500, 10, "ms"));
        this.registerSetting(order = new ModeSetting("Order", new String[]{"Hardest first", "Nearest"}, 0,
                "Hardest first clears the blocks worth having before anything interrupts the run."));

        this.registerSetting(new DescriptionSetting("Filter"));
        this.registerSetting(instantOnly = new ButtonSetting("Instant only", false,
                "Only blocks the held tool clears in one hit, which is the set a server never has to" +
                        " reason about the timing of."));
        this.registerSetting(ignoreOres = new ButtonSetting("Ignore ores", false,
                "Skips ore blocks. For clearing a room without taking what the server may be watching for."));
        this.registerSetting(ignoreUnbreakable = new ButtonSetting("Skip unbreakable", true));
        this.registerSetting(pauseLowDurability = new ButtonSetting("Pause at low durability", true));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 10, 1, 100, 1, "%",
                () -> pauseLowDurability.isToggled()));
    }

    @Override
    public void onEnable() {
        tick = 0;
        lastBreakMillis = 0L;
    }

    @Override
    public String getInfo() {
        return (int) radius.getInput() + "r";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;

        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (pauseLowDurability.isToggled() && SmpUtil.heldDurabilityPercent() <= durabilityFloor.getInput()) {
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastBreakMillis < (long) delay.getInput()) {
            return;
        }

        final List<BlockPos> candidates = collect();
        if (candidates.isEmpty()) {
            return;
        }

        int broken = 0;

        for (BlockPos pos : candidates) {
            if (broken >= (int) blocksPerTick.getInput()) {
                break;
            }
            if (SmpUtil.breakBlock(pos)) {
                broken++;
            }
        }

        if (broken > 0) {
            lastBreakMillis = now;
        }
    }

    /**
     * Everything in range worth breaking, in the chosen order.
     *
     * <p>Sorted before anything is broken rather than while breaking, so the order is a property of the
     * scan and not of how many blocks happened to disappear on the way through.</p>
     */
    private List<BlockPos> collect() {
        final int r = (int) radius.getInput();
        final int px = (int) mc.thePlayer.posX;
        final int py = (int) mc.thePlayer.posY;
        final int pz = (int) mc.thePlayer.posZ;

        final List<BlockPos> found = new ArrayList<>();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    final BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);

                    if (!acceptable(pos)) {
                        continue;
                    }

                    found.add(pos);
                }
            }
        }

        final boolean hardestFirst = (int) order.getInput() == SORT_HARDEST;

        found.sort(hardestFirst
                ? Comparator.comparingDouble((BlockPos pos) -> -SmpUtil.breakTimeSeconds(pos))
                : Comparator.comparingDouble(SmpUtil::eyeDistanceSq));

        return found;
    }

    private boolean acceptable(@NotNull BlockPos pos) {
        if (!mc.theWorld.isBlockLoaded(pos) || !SmpUtil.inReach(pos, SmpUtil.BLOCK_REACH)) {
            return false;
        }

        final Block block = mc.theWorld.getBlockState(pos).getBlock();

        if (block.getMaterial().isReplaceable()) {
            return false;
        }
        if (ignoreUnbreakable.isToggled() && block.getBlockHardness(mc.theWorld, pos) < 0.0F) {
            return false;
        }
        if (ignoreOres.isToggled() && isOre(block)) {
            return false;
        }
        if (instantOnly.isToggled() && SmpUtil.breakTimeSeconds(pos) > 0.05D) {
            return false;
        }

        // Never the block the player is standing on: breaking the floor under yourself is how a nuker
        // turns a mining trip into a fall.
        final BlockPos feet = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY - 1.0D, mc.thePlayer.posZ);
        return !pos.equals(feet);
    }

    private static boolean isOre(@NotNull Block block) {
        return block == Blocks.coal_ore || block == Blocks.iron_ore || block == Blocks.gold_ore
                || block == Blocks.diamond_ore || block == Blocks.emerald_ore
                || block == Blocks.lapis_ore || block == Blocks.redstone_ore
                || block == Blocks.lit_redstone_ore || block == Blocks.quartz_ore;
    }
}
