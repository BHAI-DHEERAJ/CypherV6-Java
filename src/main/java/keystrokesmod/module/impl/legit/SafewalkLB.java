package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.SafeWalkEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;

public class SafewalkLB extends Module {

    private final ButtonSetting shift;
    private final ButtonSetting voidRescue;
    private final ButtonSetting placeBlocks;
    private final SliderSetting voidHeight;
    private final SliderSetting placeDelay;
    private final ButtonSetting freelook;

    private boolean sneaking;
    private boolean freelookState;
    private long lastPlace = 0L;

    public SafewalkLB() {
        super(
            "SafewalkLB",
            category.movement,
            "Stops at block edges and pulls you back out of the void."
        );

        registerSetting(shift =
            new ButtonSetting("Shift", false,
                "Sneak to stop at edges. Off brakes locally and sends nothing."));

        registerSetting(voidRescue =
            new ButtonSetting("Void rescue", true,
                "Cancel the fall and walk back to the last solid ground."));

        registerSetting(placeBlocks =
            new ButtonSetting("Place blocks", false,
                "Backfill the block behind you when the rescue triggers."));

        registerSetting(voidHeight =
            new SliderSetting("Void height", 4.0, 1.0, 20.0, 1.0,
                "Fall distance below y=0 before the rescue activates."));

        registerSetting(placeDelay =
            new SliderSetting("Place delay", 250.0, 0.0, 2000.0, 50.0,
                "Milliseconds between backfill placements."));

        registerSetting(freelook =
            new ButtonSetting("Freelook", false,
                "Switches FreeLook on for as long as SafewalkLB is on, so you can look "
                    + "around while walking. FreeLook's own 'Only if pressed' key still "
                    + "applies when you give it one."));
    }

    @Override
    public void onDisable() {
        if (sneaking) {
            setSneakState(false);
        }

        if (freelookState) {
            freelookState = false;

            if (ModuleManager.freeLook != null) {
                ModuleManager.freeLook.disable();
            }
        }
    }

    private void syncFreelook() {
        if (ModuleManager.freeLook == null) {
            return;
        }

        if (!freelook.isToggled()) {
            if (freelookState) {
                freelookState = false;
                ModuleManager.freeLook.disable();
            }

            return;
        }

        if (!ModuleManager.freeLook.isEnabled()) {
            ModuleManager.freeLook.enable();
        }

        freelookState = ModuleManager.freeLook.isEnabled();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        syncFreelook();

        if (!Utils.nullCheck() || mc.currentScreen != null) {
            if (sneaking) {
                setSneakState(false);
            }
            return;
        }

        boolean edge = mc.thePlayer.onGround && Utils.overAir();

        if (edge) {
            if (shift.isToggled()
                && !Keyboard.isKeyDown(mc.gameSettings.keyBindSneak.getKeyCode())) {

                setSneakState(true);
            } else if (!shift.isToggled()) {
                mc.thePlayer.motionX = 0.0;
                mc.thePlayer.motionZ = 0.0;
            }
        } else if (sneaking) {
            setSneakState(false);
        }

        if (!voidRescue.isToggled()
            || !inVoid()
            || mc.thePlayer.onGround) {

            return;
        }

        BlockPos safe = lastSafePos();

        if (safe == null) {
            return;
        }

        mc.thePlayer.motionY = 0.0;
        mc.thePlayer.fallDistance = 0.0F;

        if (edge && shift.isToggled()) {
            return;
        }

        if (Keyboard.isKeyDown(mc.gameSettings.keyBindForward.getKeyCode())) {
            mc.thePlayer.motionX = 0.0;
            mc.thePlayer.motionZ = 0.0;
        } else if (Keyboard.isKeyDown(mc.gameSettings.keyBindBack.getKeyCode())) {
            double dx = safe.getX() + 0.5 - mc.thePlayer.posX;
            double dz = safe.getZ() + 0.5 - mc.thePlayer.posZ;
            double length = Math.sqrt(dx * dx + dz * dz);

            if (length > 0.01) {
                mc.thePlayer.motionX = dx / length * 0.1;
                mc.thePlayer.motionZ = dz / length * 0.1;
            }
        }

        if (placeBlocks.isToggled()) {
            placeBehind(safe);
        }
    }

    @EventListener
    public void onSafeWalk(@NotNull SafeWalkEvent event) {
        if (isEnabled()) {
            event.setSafeWalk(true);
        }
    }

    private boolean inVoid() {
        return mc.thePlayer.posY < 0.0
            && mc.thePlayer.posY < -voidHeight.getInput()
            && Utils.overVoid();
    }

    private BlockPos lastSafePos() {
        BlockPos player = new BlockPos(
            mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ
        );

        for (int dy = 0; dy > -64; dy--) {
            BlockPos floor = player.offset(EnumFacing.UP, dy);

            if (!mc.theWorld.isAirBlock(floor)
                && mc.theWorld.isAirBlock(floor.offset(EnumFacing.UP))
                && mc.theWorld.isAirBlock(floor.offset(EnumFacing.UP, 2))) {

                return floor;
            }
        }

        return null;
    }

    private void placeBehind(BlockPos safe) {
        long now = System.currentTimeMillis();

        if (now - lastPlace < placeDelay.getInput()) {
            return;
        }

        lastPlace = now;

        EnumFacing behind = mc.thePlayer.getHorizontalFacing().getOpposite();
        BlockPos target = safe.offset(behind);

        if (mc.theWorld.isAirBlock(target)) {
            mc.playerController.onPlayerRightClick(
                mc.thePlayer,
                mc.theWorld,
                mc.thePlayer.getHeldItem(),
                target,
                EnumFacing.UP,
                new Vec3(0.5, 1.0, 0.5)
            );
        }
    }

    private void setSneakState(boolean down) {
        if (sneaking == down) {
            return;
        }

        sneaking = down;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), down);
    }
}
