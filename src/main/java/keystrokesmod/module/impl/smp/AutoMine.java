package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;

/**
 * Keeps breaking whatever block is under the crosshair.
 *
 * <h3>How a break actually completes</h3>
 *
 * <p>Not with a packet per block. {@code PlayerControllerMP.clickBlock} starts a break by telling the
 * server the position and face, and then the progress is accumulated by repeated calls to
 * {@code onPlayerDamageBlock} — which is what a held left button produces, one per tick. Only when the
 * accumulated damage reaches one does the controller send the stop-digging packet that removes the
 * block.</p>
 *
 * <p>So a module that calls {@code clickBlock} once and moves on breaks nothing at all on a survival
 * server, and one that calls {@code onPlayerDamageBlock} for a block it never started is ignored. This
 * does both, in the right order, and keeps doing the second one until the block is gone — which is
 * exactly the held-button behaviour, minus the holding.</p>
 *
 * <h3>Why it waits instead of skipping ahead</h3>
 *
 * <p>A modern server checks that the time spent breaking matches the block's hardness. Breaking two
 * blocks in one tick is the classic way to be flagged, so there is a floor on how often the module will
 * move to a new position, and a block that is still being broken keeps the module on it even when the
 * crosshair has drifted. Drifting is the player's aim, not a reason to abandon a half-broken block.</p>
 */
public class AutoMine extends Module {

    private final SliderSetting range;
    private final SliderSetting delay;
    private final ButtonSetting ignoreBedrock;
    private final ButtonSetting ignoreLiquids;
    private final ButtonSetting onlyWhileStill;
    private final ButtonSetting pauseLowDurability;
    private final SliderSetting durabilityFloor;
    private final ButtonSetting stopAtTarget;

    /** The block currently mid-break, so progress is not thrown away when the crosshair wobbles. */
    private BlockPos active;

    private long lastStartMillis;

    public AutoMine() {
        super("AutoMine", category.smp, "Mines the block under the crosshair, one break at a time.");

        this.registerSetting(new DescriptionSetting("Mining"));
        this.registerSetting(range = new SliderSetting("Range", 4.5, 1.0, 4.5, 0.1, "blocks",
                "Vanilla allows 4.5. The server measures this itself, so a longer value only wastes swings."));
        this.registerSetting(delay = new SliderSetting("Block delay", 50, 0, 500, 10, "ms",
                "Minimum time between starting two blocks. A server checks break timing, so this cannot" +
                        " be zero."));
        this.registerSetting(ignoreBedrock = new ButtonSetting("Skip unbreakable", true,
                "Leaves bedrock, barriers, end portal frames and anything else with no hardness."));
        this.registerSetting(ignoreLiquids = new ButtonSetting("Skip liquids", true));

        this.registerSetting(new DescriptionSetting("Conditions"));
        this.registerSetting(onlyWhileStill = new ButtonSetting("Only while still", false,
                "Stops mining while you are moving, for servers that dislike a moving break."));
        this.registerSetting(pauseLowDurability = new ButtonSetting("Pause at low durability", true));
        this.registerSetting(durabilityFloor = new SliderSetting("Durability floor", 10, 1, 100, 1, "%",
                () -> pauseLowDurability.isToggled()));
        this.registerSetting(stopAtTarget = new ButtonSetting("Start only on click", false,
                "Only begins a block when you click, then finishes it. Off mines continuously."));
    }

    @Override
    public void onEnable() {
        active = null;
        lastStartMillis = 0L;
    }

    @Override
    public void onDisable() {
        if (active != null) {
            mc.playerController.resetBlockRemoving();
            active = null;
        }
    }

    @Override
    public String getInfo() {
        return active == null ? "Idle" : "Mining";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (paused()) {
            return;
        }

        final MovingObjectPosition over = mc.objectMouseOver;

        // A block already being broken keeps the module on it while it is still there and still in
        // reach, even if the crosshair has moved. Half a break is worth more than a fresh start.
        if (active != null) {
            if (!validBlock(active) || !inRange(active)) {
                active = null;
                mc.playerController.resetBlockRemoving();
            } else {
                mc.playerController.onPlayerDamageBlock(active, faceOf(active, over));
                mc.thePlayer.swingItem();
                return;
            }
        }

        if (over == null || over.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return;
        }

        final BlockPos pos = over.getBlockPos();
        if (!validBlock(pos) || !inRange(pos)) {
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastStartMillis < (long) delay.getInput()) {
            return;
        }

        if (stopAtTarget.isToggled() && !mc.gameSettings.keyBindAttack.isKeyDown()) {
            // "Start only on click": a block already started is still finished above, but a new one is
            // only begun while the button is actually held.
            return;
        }

        lastStartMillis = now;
        active = pos;

        // Both calls, in this order. The first tells the server to start tracking; the second is the
        // tick's worth of damage that a held button would have produced.
        mc.playerController.clickBlock(pos, over.sideHit);
        mc.playerController.onPlayerDamageBlock(pos, over.sideHit);
        mc.thePlayer.swingItem();
    }

    private boolean validBlock(@NotNull BlockPos pos) {
        final IBlockState state = mc.theWorld.getBlockState(pos);
        final Block block = state.getBlock();

        if (block.getMaterial().isReplaceable()) {
            return false;
        }
        if (ignoreLiquids.isToggled() && block.getMaterial().isLiquid()) {
            return false;
        }
        if (ignoreBedrock.isToggled() && block.getBlockHardness(mc.theWorld, pos) < 0.0F) {
            // Negative hardness is how vanilla marks bedrock and barriers. Breaking them is not a
            // timing problem, it is impossible, and the loop would spin on them forever.
            return false;
        }
        return true;
    }

    private boolean inRange(@NotNull BlockPos pos) {
        final double dx = pos.getX() + 0.5D - mc.thePlayer.posX;
        final double dy = pos.getY() + 0.5D - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        final double dz = pos.getZ() + 0.5D - mc.thePlayer.posZ;

        return dx * dx + dy * dy + dz * dz <= range.getInput() * range.getInput();
    }

    private EnumFacing faceOf(@NotNull BlockPos pos, MovingObjectPosition over) {
        if (over != null && over.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                && pos.equals(over.getBlockPos()) && over.sideHit != null) {
            return over.sideHit;
        }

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
        if (onlyWhileStill.isToggled()
                && (mc.thePlayer.moveForward != 0.0F || mc.thePlayer.moveStrafing != 0.0F)) {
            return true;
        }

        if (!pauseLowDurability.isToggled()) {
            return false;
        }

        final net.minecraft.item.ItemStack held = mc.thePlayer.getHeldItem();
        if (held == null || !held.isItemStackDamageable()) {
            return false;
        }

        final double remaining = 100.0D * (held.getMaxDamage() - held.getItemDamage()) / held.getMaxDamage();
        return remaining <= durabilityFloor.getInput();
    }
}
