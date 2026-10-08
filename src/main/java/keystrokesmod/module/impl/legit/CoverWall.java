package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import org.apache.commons.lang3.tuple.Triple;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;

public class CoverWall extends Module {

    private final ButtonSetting rotate;
    private final ButtonSetting silent;
    private final SliderSetting height;
    private final SliderSetting range;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting placeDelay;

    private float targetYaw;
    private float targetPitch;
    private boolean hasRotation;
    private long nextPlace = 0L;

    private BlockPos pendingPos;
    private EnumFacing pendingFace;
    private Vec3 pendingVec;

    public CoverWall() {
        super("CoverWall", category.world,
                "Builds a wall of blocks in front of you and aims at each placement");

        this.registerSetting(rotate = new ButtonSetting("Rotate", true,
                "Aim at the block being placed"));
        this.registerSetting(silent = new ButtonSetting("Silent", false,
                "Aim server side only so your camera stays still"));
        this.registerSetting(height = new SliderSetting("Height", 2, 1, 3, 1));
        this.registerSetting(range = new SliderSetting("Range", 4.5, 3.0, 6.0, 0.1));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 60, 1, 180, 1));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 3, 1, 30, 1));
        this.registerSetting(placeDelay = new SliderSetting("Place delay", 100, 0, 1000, 10));
    }

    @Override
    public void onDisable() {
        this.hasRotation = false;
        clearPending();
    }

    @Override
    public String getInfo() {
        return (int) height.getInput() + " high";
    }

    @EventListener
    public void onRotation(@NotNull RotationEvent event) {
        if (!silent.isToggled() || !hasRotation || !rotate.isToggled()) {
            return;
        }

        if (!event.isSet()) {
            event.setYaw(targetYaw);
            event.setPitch(targetPitch);
        }
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        this.hasRotation = false;

        if (!Utils.nullCheck() || mc.currentScreen != null) {
            clearPending();
            return;
        }

        long now = System.currentTimeMillis();

        ItemStack heldItem = mc.thePlayer.getHeldItem();

        if (heldItem == null || !(heldItem.getItem() instanceof ItemBlock)) {
            clearPending();
            return;
        }

        // Deferred placement: by now the server already holds the rotation we sent last
        // tick, so a silent place arrives with the correct look and passes reach checks.
        if (this.pendingPos != null) {
            BlockPos pos = this.pendingPos;
            EnumFacing face = this.pendingFace;
            Vec3 vec = this.pendingVec;

            clearPending();

            if (now >= nextPlace
                    && mc.playerController.onPlayerRightClick(
                    mc.thePlayer, mc.theWorld, heldItem, pos, face, vec.toVec3())) {

                mc.thePlayer.swingItem();
                nextPlace = now + (long) placeDelay.getInput();
            }
        }

        if (now < nextPlace || this.pendingPos != null) {
            return;
        }

        BlockPos target = nextTarget();

        if (target == null) {
            return;
        }

        Optional<Triple<BlockPos, EnumFacing, Vec3>> side = RotationUtils.getPlaceSide(target);

        if (!side.isPresent()) {
            return;
        }

        Triple<BlockPos, EnumFacing, Vec3> hit = side.get();
        Vec3 eyePos = Utils.getEyePos();

        if (eyePos.distanceTo(hit.getRight()) > range.getInput()) {
            return;
        }

        float placeYaw = PlayerRotation.getYaw(hit.getRight());
        float placePitch = PlayerRotation.getPitch(hit.getRight());
        float speed = (float) aimSpeed.getInput();

        if (rotate.isToggled()) {
            targetYaw = placeYaw;
            targetPitch = placePitch;
            hasRotation = true;

            if (!silent.isToggled()) {
                mc.thePlayer.rotationYaw = (float) AimSimulator.rotMove(
                        placeYaw, mc.thePlayer.rotationYaw, speed);
                mc.thePlayer.rotationPitch = (float) AimSimulator.rotMove(
                        placePitch, mc.thePlayer.rotationPitch, speed);
            }
        }

        if (!silent.isToggled()) {
            // Visible rotation has to physically land on the block before placing.
            double yawDiff = MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - placeYaw);
            double pitchDiff = mc.thePlayer.rotationPitch - placePitch;

            if (Math.abs(yawDiff) > accuracy.getInput()
                    || Math.abs(pitchDiff) > accuracy.getInput()) {
                return;
            }
        }

        this.pendingPos = hit.getLeft();
        this.pendingFace = hit.getMiddle();
        this.pendingVec = hit.getRight();
    }

    private void clearPending() {
        this.pendingPos = null;
        this.pendingFace = null;
        this.pendingVec = null;
    }

    private BlockPos nextTarget() {
        BlockPos feet = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ)
                .offset(mc.thePlayer.getHorizontalFacing());
        int blocks = (int) height.getInput();

        for (int i = 0; i < blocks; i++) {
            BlockPos target = feet.offset(EnumFacing.UP, i);

            if (BlockUtils.replaceable(target)) {
                return target;
            }
        }

        return null;
    }
}