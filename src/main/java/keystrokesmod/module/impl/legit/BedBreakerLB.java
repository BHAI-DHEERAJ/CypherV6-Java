package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C07PacketPlayerDigging;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public class BedBreakerLB extends Module {
    private final SliderSetting range;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting breakSpeed;
    private final ButtonSetting autoSwitch;
    private final ButtonSetting autoPath;

    private BlockPos bedFoot;
    private BlockPos currentTarget;
    private double breakProgress;
    private boolean digging;
    private int lastSlot = -1;
    private long lastScan;

    public BedBreakerLB() {
        super("BedBreakerLB", category.world, "Path mines beds: clears surrounding defense blocks first, then breaks the bed legitimately.");
        this.registerSetting(range = new SliderSetting("Range", 4.5, 3.0, 6.0, 0.1));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 30, 1, 180, 1, "Head movement speed"));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 4, 1, 30, 1, "Degrees before breaking"));
        this.registerSetting(breakSpeed = new SliderSetting("Break speed", 1, 0.5, 2, 0.01, "x"));
        this.registerSetting(autoSwitch = new ButtonSetting("Auto switch tool", true));
        this.registerSetting(autoPath = new ButtonSetting("Path mine defenses", true));
    }

    @Override
    public void onDisable() {
        stopDigging();
        bedFoot = null;
        currentTarget = null;
        lastSlot = -1;
        breakProgress = 0;
    }

    @Override
    public String getInfo() {
        return currentTarget == null ? "No target" : "Mining";
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        if (bedFoot == null) {
            if (System.currentTimeMillis() - lastScan >= 250) {
                lastScan = System.currentTimeMillis();
                bedFoot = findNearestBed();
            }
            if (bedFoot == null) {
                stopDigging();
                return;
            }
        } else {
            if (!(BlockUtils.getBlock(bedFoot) instanceof BlockBed)) {
                bedFoot = null;
                stopDigging();
                return;
            }
            if (Utils.getEyePos().distanceTo(Vec3.convert(bedFoot)) > Math.max(6, range.getInput())) {
                bedFoot = null;
                stopDigging();
                return;
            }
        }

        BlockPos target = pickTarget();
        if (target == null || BlockUtils.replaceable(target)) {
            if (!(BlockUtils.getBlock(bedFoot) instanceof BlockBed)) {
                bedFoot = null;
            }
            stopDigging();
            return;
        }

        if (currentTarget == null || !currentTarget.equals(target)) {
            stopDigging();
            currentTarget = target;
        }

        Vec3 hit = Vec3.convert(currentTarget);
        float breakYaw = PlayerRotation.getYaw(hit);
        float breakPitch = PlayerRotation.getPitch(hit);

        mc.thePlayer.rotationYaw = (float) AimSimulator.rotMove(breakYaw, mc.thePlayer.rotationYaw, (float) aimSpeed.getInput());
        mc.thePlayer.rotationPitch = (float) AimSimulator.rotMove(breakPitch, mc.thePlayer.rotationPitch, (float) aimSpeed.getInput());

        double yawDiff = MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - breakYaw);
        double pitchDiff = mc.thePlayer.rotationPitch - breakPitch;
        if (Math.abs(yawDiff) > accuracy.getInput() || Math.abs(pitchDiff) > accuracy.getInput()) {
            return;
        }

        if (autoSwitch.isToggled()) {
            int tool = Utils.getTool(BlockUtils.getBlock(currentTarget));
            if (tool != -1 && tool != mc.thePlayer.inventory.currentItem) {
                if (lastSlot == -1) {
                    lastSlot = mc.thePlayer.inventory.currentItem;
                }
                SlotHandler.setCurrentSlot(tool);
            }
        }

        mine(currentTarget);
    }

    private void mine(@NotNull BlockPos pos) {
        mc.thePlayer.swingItem();

        if (!digging) {
            mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.START_DESTROY_BLOCK, pos, EnumFacing.UP));
            digging = true;
            breakProgress = 0;
        }

        Block block = BlockUtils.getBlock(pos);
        ItemStack held = SlotHandler.getHeldItem();
        double step = BlockUtils.getBlockHardness(block, held, false, false) * breakSpeed.getInput();
        breakProgress += step;

        if (breakProgress >= 1) {
            mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.STOP_DESTROY_BLOCK, pos, EnumFacing.UP));
            mc.playerController.onPlayerDestroyBlock(pos, EnumFacing.UP);
            digging = false;
            breakProgress = 0;
            currentTarget = null;
        }
    }

    private void stopDigging() {
        if (digging && currentTarget != null) {
            mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.STOP_DESTROY_BLOCK, currentTarget, EnumFacing.UP));
        }
        digging = false;
        breakProgress = 0;
        if (lastSlot != -1) {
            SlotHandler.setCurrentSlot(lastSlot);
            lastSlot = -1;
        }
    }

    private @Nullable BlockPos pickTarget() {
        if (bedFoot == null) {
            return null;
        }
        if (!autoPath.isToggled()) {
            return bedFoot;
        }

        BlockPos head = getBedHead(bedFoot);
        List<BlockPos> covering = new ArrayList<>();
        for (BlockPos bed : new BlockPos[]{bedFoot, head}) {
            if (bed == null) continue;
            for (EnumFacing facing : EnumFacing.values()) {
                if (facing == EnumFacing.DOWN) continue;
                BlockPos side = bed.offset(facing);
                if (side.equals(bedFoot) || side.equals(head)) continue;
                if (BlockUtils.replaceable(side)) continue;
                if (Utils.getEyePos().distanceTo(Vec3.convert(side)) > Math.max(6, range.getInput())) continue;
                covering.add(side);
            }
        }

        if (!covering.isEmpty()) {
            BlockPos closest = null;
            double best = Double.MAX_VALUE;
            for (BlockPos pos : covering) {
                double dist = mc.thePlayer.getDistanceSqToCenter(pos);
                if (dist < best) {
                    best = dist;
                    closest = pos;
                }
            }
            return closest;
        }

        return bedFoot;
    }

    private @Nullable BlockPos getBedHead(BlockPos foot) {
        IBlockState state = mc.theWorld.getBlockState(foot);
        if (state.getBlock() != Blocks.bed || state.getValue((IProperty<?>) BlockBed.PART) != BlockBed.EnumPartType.FOOT) {
            return null;
        }
        return foot.offset((EnumFacing) state.getValue((IProperty<?>) BlockBed.FACING));
    }

    private BlockPos findNearestBed() {
        final int r = (int) Math.round(range.getInput());
        final List<BlockPos> blocks = BlockUtils.getAllInBox(
                mc.thePlayer.getPosition().add(-r, -r, -r),
                mc.thePlayer.getPosition().add(r, r, r)
        );

        BlockPos nearest = null;
        double best = Double.MAX_VALUE;
        for (BlockPos blockPos : blocks) {
            final IBlockState state = mc.theWorld.getBlockState(blockPos);
            if (state.getBlock() == Blocks.bed && state.getValue((IProperty<?>) BlockBed.PART) == BlockBed.EnumPartType.FOOT) {
                double dist = mc.thePlayer.getDistanceSqToCenter(blockPos);
                if (dist < best) {
                    best = dist;
                    nearest = blockPos;
                }
            }
        }
        return nearest;
    }
}