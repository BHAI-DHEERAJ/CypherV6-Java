package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.other.anticheats.utils.phys.Vec2;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.Scaffold;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.utils.ModeOnly;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.ContainerUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C0APacketAnimation;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MovingObjectPosition;
import org.apache.commons.lang3.tuple.Triple;

import java.util.List;
import java.util.Optional;

public class GigaLB extends Module {
    private final ModeSetting mode = new ModeSetting("Rotation mode", new String[]{"None", "Block", "Strict"}, 2);
    private final SliderSetting aimSpeed = new SliderSetting("Aim speed", 20, 10, 50, 0.5, new ModeOnly(mode, 1, 2));
    private final ButtonSetting lookView = new ButtonSetting("Look view", false, new ModeOnly(mode, 1, 2));
    private final SliderSetting placeDelay = new SliderSetting("Place delay", 50, 0, 500, 1, "ms");
    private final SliderSetting placeRange = new SliderSetting("Place range", 4.5, 2.0, 4.5, 0.1,
            "Maximum distance to the support face.");
    private final SliderSetting searchRadius = new SliderSetting("Search radius", 5, 2, 8, 1,
            "Blocks searched around you for a safe placement.");
    private final ButtonSetting overVoid = new ButtonSetting("Over void", true);
    private final ButtonSetting beforeFall = new ButtonSetting("Before falling", true,
            "Clutch at an edge while grounded, before stepping into unsupported space.");
    private final SliderSetting edgeLookahead = new SliderSetting("Edge lookahead", 0.75, 0.25, 2.0, 0.25,
            "How far ahead to check for a missing floor block.", beforeFall::isToggled);
    private final ButtonSetting fallDistance = new ButtonSetting("Fall distance", false);
    private final SliderSetting minFallDistance = new SliderSetting("Min fall distance", 6, 0, 10, 1,
            fallDistance::isToggled);
    private final ButtonSetting autoSwitch = new ButtonSetting("Auto switch", true,
            "Switches to a safe placeable hotbar block when needed.");
    private final ButtonSetting silentSwing = new ButtonSetting("Silent swing", false);
    private Vec2 rot = null;
    private BlockPos predictedEdgeCell;
    private long lastPlace = -1;

    public GigaLB() {
        super("GigaLB", category.legit,
                "Block-only clutching while falling or just before stepping off an unsupported edge.");
        this.registerSetting(mode, aimSpeed, lookView, placeDelay, placeRange, searchRadius, overVoid,
                beforeFall, edgeLookahead, fallDistance, minFallDistance, autoSwitch, silentSwing);
    }

    @EventListener(priority = 1)
    public void onPreUpdate(PreUpdateEvent event) {
        if (!shouldClutch()) {
            rot = null;
            return;
        }
        if (autoSwitch.isToggled() && !hasPlaceableBlock(SlotHandler.getHeldItem())) {
            int slot = Scaffold.getSlot();
            if (slot >= 0) {
                SlotHandler.setCurrentSlot(slot);
            }
        }
        ItemStack heldBlock = SlotHandler.getHeldItem();
        if (!hasPlaceableBlock(heldBlock)) {
            rot = null;
            return;
        }

        if (rot == null) {
            rot = new Vec2(RotationHandler.getRotationYaw(), RotationHandler.getRotationPitch());
        }

        final Vec3 eyePos = Utils.getEyePos();
        final BlockPos position = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);
        final BlockPos desiredSupport = predictedEdgeCell != null
                ? predictedEdgeCell : position.down();
        final Vec3 groundPos = new Vec3(desiredSupport.getX() + 0.5, desiredSupport.getY() + 0.5,
                desiredSupport.getZ() + 0.5);
        final int radius = (int) searchRadius.getInput();
        final List<BlockPos> blocks = BlockUtils.getAllInBox(position.add(-radius, -radius, -radius),
                position.add(radius, 0, radius));

        double minDistance = Double.MAX_VALUE;
        Triple<BlockPos, EnumFacing, Vec3> bestPlace = null;
        for (BlockPos block : blocks) {
            if (!BlockUtils.replaceable(block) || BlockUtils.isSamePos(block, position) || BlockUtils.isSamePos(block, position.up()))
                continue;

            final Optional<Triple<BlockPos, EnumFacing, Vec3>> optional = RotationUtils.getPlaceSide(block);
            if (!optional.isPresent()) continue;
            final Triple<BlockPos, EnumFacing, Vec3> place = optional.get();

            final double placeDistance = place.getRight().distanceTo(eyePos);
            if (placeDistance > placeRange.getInput()) continue;

            final float yaw = PlayerRotation.getYaw(place.getRight());
            final float pitch = PlayerRotation.getPitch(place.getRight());
            if ((int) mode.getInput() == 2) {
                MovingObjectPosition hitResult = RotationUtils.rayCast(placeRange.getInput(), yaw, pitch);
                if (hitResult == null || !BlockUtils.isSamePos(hitResult.getBlockPos(), place.getLeft()))
                    continue;
            }

            final double blockDistance = place.getRight().distanceTo(groundPos);

            if (blockDistance < minDistance) {
                minDistance = blockDistance;
                bestPlace = place;
            }
        }

        if (bestPlace != null) {
            final BlockPos pos = bestPlace.getLeft();
            final EnumFacing facing = bestPlace.getMiddle();
            final Vec3 hitPos = bestPlace.getRight();

            if (mode.getInput() != 0) {  // need rotation
                final float yaw = PlayerRotation.getYaw(hitPos);
                final float pitch = PlayerRotation.getPitch(hitPos);

                if (aimSpeed.getInput() == aimSpeed.getMax()) {
                    rot.x = yaw;
                    rot.y = pitch;
                } else {
                    rot.x = AimSimulator.rotMove(yaw, rot.x, (float) aimSpeed.getInput());
                    rot.y = AimSimulator.rotMove(pitch, rot.y, (float) aimSpeed.getInput());
                }
                RotationHandler.setRotationYaw(rot.x);
                RotationHandler.setRotationPitch(rot.y);
                if (lookView.isToggled()) {
                    mc.thePlayer.rotationYaw = rot.x;
                    mc.thePlayer.rotationPitch = rot.y;
                }

                switch ((int) mode.getInput()) {
                    case 1:
                        if (rot.x != yaw || rot.y != pitch) return;
                        break;
                    case 2:
                        MovingObjectPosition hitResult = RotationUtils.rayCast(placeRange.getInput(), rot.x, rot.y);
                        if (hitResult == null || !BlockUtils.isSamePos(hitResult.getBlockPos(), pos))
                            return;
                        break;
                }
            }

            long time = System.currentTimeMillis();
            if (time - lastPlace < placeDelay.getInput()) return;

            if (mc.playerController.onPlayerRightClick(
                    mc.thePlayer, mc.theWorld,
                    heldBlock,
                    pos, facing,
                    hitPos.toVec3()
            )) {
                if (silentSwing.isToggled()) {
                    mc.thePlayer.sendQueue.addToSendQueue(new C0APacketAnimation());
                } else {
                    mc.thePlayer.swingItem();
                    mc.getItemRenderer().resetEquippedProgress();
                }
                lastPlace = time;
            }
        }
    }

    private boolean shouldClutch() {
        predictedEdgeCell = null;
        if (mc.thePlayer == null || mc.theWorld == null || mc.currentScreen != null
                || !mc.thePlayer.isEntityAlive() || mc.thePlayer.isSpectator()) return false;

        if (beforeFall.isToggled() && mc.thePlayer.onGround) {
            predictedEdgeCell = findUnsupportedStepAhead();
            if (predictedEdgeCell != null) return true;
        }

        if (mc.thePlayer.onGround) return false;
        if (overVoid.isToggled() && Utils.overVoid()) return true;
        return fallDistance.isToggled() && mc.thePlayer.fallDistance >= minFallDistance.getInput();
    }

    private BlockPos findUnsupportedStepAhead() {
        final double forward = mc.thePlayer.moveForward;
        final double strafe = mc.thePlayer.moveStrafing;
        final double yaw = Math.toRadians(RotationHandler.getMovementYaw(mc.thePlayer));
        double dx = -Math.sin(yaw) * forward + Math.cos(yaw) * strafe;
        double dz = Math.cos(yaw) * forward + Math.sin(yaw) * strafe;
        final double magnitude = Math.sqrt(dx * dx + dz * dz);
        if (magnitude < 0.01D) return null;

        dx /= magnitude;
        dz /= magnitude;
        final int supportY = (int) Math.floor(mc.thePlayer.posY - 0.01D);
        final double lookahead = edgeLookahead.getInput();
        for (double distance = 0.25D; distance <= lookahead + 0.001D; distance += 0.25D) {
            final BlockPos supportCell = new BlockPos(mc.thePlayer.posX + dx * distance, supportY,
                    mc.thePlayer.posZ + dz * distance);
            if (BlockUtils.replaceable(supportCell)) return supportCell;
        }
        return null;
    }

    private boolean hasPlaceableBlock(ItemStack item) {
        return item != null && item.getItem() instanceof ItemBlock
                && ContainerUtils.canBePlaced((ItemBlock) item.getItem());
    }
}
