package keystrokesmod.module.impl.world;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.utils.ModeOnly;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.ContainerUtils;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C07PacketPlayerDigging;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MovingObjectPosition;
import org.apache.commons.lang3.tuple.Triple;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

public class AutoTower extends Module {
    private final ModeSetting mode = new ModeSetting("Mode", new String[]{"Normal", "No trace"}, 0);
    private final ButtonSetting autoJump = new ButtonSetting("Auto jump", true);
    private final ButtonSetting holdSpace = new ButtonSetting("Hold space", false);
    private final ButtonSetting requireForward = new ButtonSetting("Require forward", false);
    private final ButtonSetting autoSwap = new ButtonSetting("Auto swap", true);
    private final ButtonSetting requireBlocks = new ButtonSetting("Require blocks", true);
    private final SliderSetting maxHeight = new SliderSetting("Max height", 254, 1, 254, 1);
    private final SliderSetting breakDelay = new SliderSetting("Break delay", 150, 0, 500, 10, "ms", new ModeOnly(mode, 1));

    private float placeYaw;
    private float placePitch;
    private MovingObjectPosition placeBlock;
    private final Set<BlockPos> placed = new HashSet<>();
    private BlockPos breaking;
    private long breakStartedAt = -1L;
    private int lastSlot = -1;

    public AutoTower() {
        super("AutoTower", category.world,
                "Auto jumps and places a block beneath your feet to climb up. No trace digs the tower out behind you.");
        this.registerSetting(mode, autoJump, holdSpace, requireForward, autoSwap, requireBlocks, maxHeight, breakDelay);
    }

    @Override
    public void onEnable() {
        lastSlot = -1;
        placed.clear();
        breaking = null;
    }

    @Override
    public void onDisable() {
        if (breaking != null) {
            stopDig(breaking);
            breaking = null;
        }
        placeBlock = null;
        placed.clear();
        if (lastSlot != -1) {
            SlotHandler.setCurrentSlot(lastSlot);
            lastSlot = -1;
        }
    }

    @EventListener
    public void onRotation(RotationEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }
        if (placeBlock != null) {
            event.setYaw(placeYaw);
            event.setPitch(placePitch);
            event.setMoveFix(RotationHandler.MoveFix.Silent);
        }
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || !mc.thePlayer.isEntityAlive()
                || mc.thePlayer.isInWater() || mc.thePlayer.isInLava()
                || mc.thePlayer.capabilities.isFlying) {
            return;
        }

        manageDig();

        if (canClimb()) {
            MoveUtil.jump();
        }

        if (lastSlot == -1) {
            lastSlot = SlotHandler.getCurrentSlot();
        }
        int slot = SlotHandler.getCurrentSlot();
        if (autoSwap.isToggled()) {
            slot = findBlockSlot();
            SlotHandler.setCurrentSlot(slot);
        }

        BlockPos support = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY - 1, mc.thePlayer.posZ);
        if (!BlockUtils.replaceable(support)
                || support.getY() >= 255
                || support.getY() > (int) maxHeight.getInput()) {
            placeBlock = null;
            return;
        }

        Optional<Triple<BlockPos, EnumFacing, Vec3>> side = RotationUtils.getPlaceSide(support);
        if (!side.isPresent()) {
            placeBlock = null;
            return;
        }

        ItemStack held = SlotHandler.getHeldItem();
        if (held == null || !(held.getItem() instanceof ItemBlock)
                || !ContainerUtils.canBePlaced((ItemBlock) held.getItem())) {
            placeBlock = null;
            return;
        }

        Triple<BlockPos, EnumFacing, Vec3> placeSide = side.get();
        placeBlock = new MovingObjectPosition(placeSide.getRight().toVec3(), placeSide.getMiddle(), placeSide.getLeft());
        placeYaw = PlayerRotation.getYaw(placeSide.getRight());
        placePitch = PlayerRotation.getPitch(placeSide.getRight());

        if (mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                placeBlock.getBlockPos(), placeBlock.sideHit, placeBlock.hitVec)) {
            placed.add(support);
            mc.thePlayer.swingItem();
        }
    }

    private boolean canClimb() {
        if (!autoJump.isToggled() || !mc.thePlayer.onGround) {
            return false;
        }
        if (holdSpace.isToggled() && !Utils.jumpDown()) {
            return false;
        }
        if (requireForward.isToggled() && mc.thePlayer.moveForward <= 0.0F) {
            return false;
        }
        if (requireBlocks.isToggled() && totalBlocks() == 0) {
            return false;
        }
        int playerBlockY = new BlockPos(mc.thePlayer).getY();
        return playerBlockY < 255 && playerBlockY <= (int) maxHeight.getInput();
    }

    private void manageDig() {
        if (breaking != null) {
            if (BlockUtils.replaceable(breaking) || System.currentTimeMillis() - breakStartedAt >= (long) breakDelay.getInput()) {
                stopDig(breaking);
                breaking = null;
            } else {
                mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.START_DESTROY_BLOCK, breaking, EnumFacing.UP));
            }
            return;
        }
        if (mode.getInput() != 1 || !mc.thePlayer.onGround) {
            return;
        }
        BlockPos target = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY - 2, mc.thePlayer.posZ);
        if (placed.contains(target) && !BlockUtils.replaceable(target)) {
            breaking = target;
            breakStartedAt = System.currentTimeMillis();
            mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.START_DESTROY_BLOCK, target, EnumFacing.UP));
            mc.thePlayer.swingItem();
        }
    }

    private void stopDig(BlockPos pos) {
        mc.thePlayer.sendQueue.addToSendQueue(new C07PacketPlayerDigging(C07PacketPlayerDigging.Action.STOP_DESTROY_BLOCK, pos, EnumFacing.UP));
        mc.playerController.onPlayerDestroyBlock(pos, EnumFacing.UP);
        placed.remove(pos);
        mc.thePlayer.swingItem();
    }

    private int findBlockSlot() {
        int slot = -1;
        int highest = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.thePlayer.inventory.mainInventory[i];
            if (stack != null && stack.getItem() instanceof ItemBlock
                    && ContainerUtils.canBePlaced((ItemBlock) stack.getItem()) && stack.stackSize > highest) {
                highest = stack.stackSize;
                slot = i;
            }
        }
        return slot;
    }

    private int totalBlocks() {
        int count = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.thePlayer.inventory.mainInventory[i];
            if (stack != null && stack.getItem() instanceof ItemBlock
                    && ContainerUtils.canBePlaced((ItemBlock) stack.getItem()) && stack.stackSize > 0) {
                count += stack.stackSize;
            }
        }
        return count;
    }

    @Override
    public String getInfo() {
        return mode.getInput() == 1 ? "No trace" : "Normal";
    }
}