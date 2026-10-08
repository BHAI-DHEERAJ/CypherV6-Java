package keystrokesmod.module.impl.movement;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import net.minecraft.util.BlockPos;

/**
 * Jumps by itself when the floor runs out, so gaps are cleared without timing space yourself.
 * The probe follows the movement direction rather than the view, so strafing still jumps where
 * you are actually going.
 */
public class AutoParkour extends Module {
    private final SliderSetting lookahead;
    private final SliderSetting jumpDelay;
    private final ButtonSetting requireForward;
    private final ButtonSetting requireSprint;
    private final ButtonSetting ignoreStepDowns;
    private final ButtonSetting checkLanding;
    private final SliderSetting landingRange;
    private final ButtonSetting pauseWhileSneaking;
    private long nextJumpAtMillis;

    public AutoParkour() {
        super("AutoParkour", category.trash,
                "Jumps on its own when the floor runs out so you clear gaps without timing space yourself.");
        this.registerSetting(lookahead = new SliderSetting("Lookahead", 0.75, 0.25, 2.0, 0.25,
                "How far ahead to check for a missing floor block."));
        this.registerSetting(jumpDelay = new SliderSetting("Jump delay", 0, 0, 1000, 25,
                "Minimum time between jumps, in milliseconds."));
        this.registerSetting(requireForward = new ButtonSetting("Require forward", true,
                "Only jump while you are actually moving forward."));
        this.registerSetting(requireSprint = new ButtonSetting("Require sprint", false,
                "Only jump while sprinting."));
        this.registerSetting(ignoreStepDowns = new ButtonSetting("Ignore step downs", true,
                "Walk off one-block drops instead of jumping over them."));
        this.registerSetting(checkLanding = new ButtonSetting("Check landing", true,
                "Do not jump unless there is ground ahead to land on."));
        this.registerSetting(landingRange = new SliderSetting("Landing range", 3.0, 1.0, 5.0, 0.1,
                "How far ahead the landing block has to be.", checkLanding::isToggled));
        this.registerSetting(pauseWhileSneaking = new ButtonSetting("Pause while sneaking", true,
                "Stays out of the way while SafeWalk-style bridging."));
    }

    @Override
    public void onEnable() {
        nextJumpAtMillis = 0L;
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || !mc.thePlayer.isEntityAlive()
                || !mc.thePlayer.onGround || mc.thePlayer.isInWater()
                || (pauseWhileSneaking.isToggled() && mc.thePlayer.isSneaking())
                || (requireSprint.isToggled() && !mc.thePlayer.isSprinting())) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextJumpAtMillis) {
            return;
        }

        double forward = mc.thePlayer.moveForward;
        double strafe = mc.thePlayer.moveStrafing;
        if (requireForward.isToggled() && forward <= 0.0D) {
            return;
        }

        double magnitude = Math.sqrt(forward * forward + strafe * strafe);
        if (magnitude < 1.0E-3D) {
            return;
        }

        // Same decomposition the clutch logic uses, so a strafe jumps along the path actually taken.
        double yaw = Math.toRadians(RotationHandler.getMovementYaw(mc.thePlayer));
        double dx = (-Math.sin(yaw) * forward + Math.cos(yaw) * strafe) / magnitude;
        double dz = (Math.cos(yaw) * forward + Math.sin(yaw) * strafe) / magnitude;

        if (!gapAhead(dx, dz)) {
            return;
        }

        MoveUtil.jump();
        nextJumpAtMillis = now + (long) jumpDelay.getInput();
    }

    /**
     * Walks outward along the movement direction looking for the first cell with no floor at the
     * player's standing level, then confirms something solid is within jumping distance.
     */
    private boolean gapAhead(double dx, double dz) {
        final double step = 0.25D;
        final int supportY = (int) Math.floor(mc.thePlayer.posY - 0.01D);
        final double startX = mc.thePlayer.posX;
        final double startZ = mc.thePlayer.posZ;

        double gapStart = -1.0D;
        for (double distance = step; distance <= lookahead.getInput() + 1.0E-3D; distance += step) {
            BlockPos cell = new BlockPos(startX + dx * distance, supportY, startZ + dz * distance);
            if (!BlockUtils.replaceable(cell)) {
                continue;
            }

            BlockPos below = new BlockPos(startX + dx * distance, supportY - 1, startZ + dz * distance);
            if (ignoreStepDowns.isToggled() && !BlockUtils.replaceable(below)) {
                return false;
            }

            gapStart = distance;
            break;
        }

        if (gapStart < 0.0D) {
            return false;
        }
        if (!checkLanding.isToggled()) {
            return true;
        }

        for (double distance = gapStart + step; distance <= landingRange.getInput() + 1.0E-3D; distance += step) {
            if (!BlockUtils.replaceable(new BlockPos(startX + dx * distance, supportY, startZ + dz * distance))) {
                return true;
            }
        }
        return false;
    }
}
