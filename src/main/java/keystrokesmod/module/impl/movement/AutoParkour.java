package keystrokesmod.module.impl.movement;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockSlab;
import net.minecraft.util.BlockPos;
import org.lwjgl.opengl.GL11;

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
    private final ButtonSetting stepUp;
    private final ButtonSetting slabs;
    private final ButtonSetting checkLanding;
    private final SliderSetting landingRange;
    private final ButtonSetting pauseWhileSneaking;
    private final ButtonSetting renderVisual;
    private long nextJumpAtMillis;
    private BlockPos jumpStart;
    private BlockPos jumpTarget;
    private long visualExpireAtMillis;

    public AutoParkour() {
        super("AutoParkour", category.world,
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
        this.registerSetting(stepUp = new ButtonSetting("Step up", true,
                "Jump to climb one-block-high ledges in front of you."));
        this.registerSetting(slabs = new ButtonSetting("Slabs", true,
                "Jump to climb slab ledges in front of you."));
        this.registerSetting(checkLanding = new ButtonSetting("Check landing", true,
                "Do not jump unless there is ground ahead to land on."));
        this.registerSetting(landingRange = new SliderSetting("Landing range", 3.0, 1.0, 5.0, 0.1,
                "How far ahead the landing block has to be.", checkLanding::isToggled));
        this.registerSetting(pauseWhileSneaking = new ButtonSetting("Pause while sneaking", true,
                "Stays out of the way while SafeWalk-style bridging."));
        this.registerSetting(renderVisual = new ButtonSetting("Render visual", true,
                "Highlights where the jump starts and where it lands."));
    }

    @Override
    public void onEnable() {
        nextJumpAtMillis = 0L;
        jumpStart = null;
        jumpTarget = null;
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

        BlockPos target = gapTarget(dx, dz);
        if (target == null) {
            target = stepUpTarget(dx, dz);
        }
        if (target == null) {
            return;
        }

        MoveUtil.jump();
        jumpStart = new BlockPos(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);
        jumpTarget = target;
        visualExpireAtMillis = now + 2500L + (long) jumpDelay.getInput();
        nextJumpAtMillis = now + (long) jumpDelay.getInput();
    }

    /**
     * Walks outward along the movement direction looking for the first cell with no floor at the
     * player's standing level, then confirms something solid is within jumping distance. Returns
     * the landing block when a gap jump is usable, or null when there is nothing to jump.
     */
    private BlockPos gapTarget(double dx, double dz) {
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
                return null;
            }

            gapStart = distance;
            break;
        }

        if (gapStart < 0.0D) {
            return null;
        }
        if (!checkLanding.isToggled()) {
            return new BlockPos(startX + dx * gapStart, supportY, startZ + dz * gapStart);
        }

        for (double distance = gapStart + step; distance <= landingRange.getInput() + 1.0E-3D; distance += step) {
            BlockPos landing = new BlockPos(startX + dx * distance, supportY, startZ + dz * distance);
            if (!BlockUtils.replaceable(landing)) {
                return landing;
            }
        }
        return null;
    }

    /**
     * Peeks at the block at the player's feet level one cell ahead along the movement direction.
     * A solid full block there is a one-block-high ledge you clear by jumping; a slab there is a
     * slab ledge (used to climb slab stairs one step at a time). The block two above the standing
     * level has to stay clear so the jump does not collide with a two-block wall. Returns the
     * ledge block when a climb is possible, or null otherwise.
     */
    private BlockPos stepUpTarget(double dx, double dz) {
        if (!stepUp.isToggled() && !slabs.isToggled()) {
            return null;
        }

        final int supportY = (int) Math.floor(mc.thePlayer.posY - 0.01D);
        final double startX = mc.thePlayer.posX;
        final double startZ = mc.thePlayer.posZ;

        BlockPos feetAhead = new BlockPos(startX + dx, supportY + 1, startZ + dz);
        Block ledge = BlockUtils.getBlock(feetAhead);
        if (ledge instanceof BlockAir || ledge.isReplaceable(mc.theWorld, feetAhead)) {
            return null;
        }
        if (!BlockUtils.replaceable(feetAhead.up())) {
            return null;
        }

        if (ledge instanceof BlockSlab) {
            return slabs.isToggled() ? feetAhead : null;
        }
        return stepUp.isToggled() && ledge.isFullBlock() ? feetAhead : null;
    }

    @EventListener
    public void onRender3D(Render3DEvent event) {
        if (!renderVisual.isToggled() || !Utils.nullCheck() || jumpStart == null || jumpTarget == null) {
            return;
        }
        if (System.currentTimeMillis() > visualExpireAtMillis) {
            jumpStart = null;
            jumpTarget = null;
            return;
        }

        RenderUtils.renderBlock(jumpStart, 0xFFFF8C00, true, false);
        RenderUtils.renderBlock(jumpTarget, 0xFF00FF00, true, false);
        drawJumpLine(jumpStart, jumpTarget);
    }

    private void drawJumpLine(BlockPos from, BlockPos to) {
        double rvx = mc.getRenderManager().viewerPosX;
        double rvy = mc.getRenderManager().viewerPosY;
        double rvz = mc.getRenderManager().viewerPosZ;

        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glLineWidth(2.0f);
        GL11.glColor4f(1.0f, 0.9f, 0.1f, 1.0f);
        GL11.glBegin(GL11.GL_LINE_STRIP);
        GL11.glVertex3d(from.getX() + 0.5 - rvx, from.getY() + 0.5 - rvy, from.getZ() + 0.5 - rvz);
        GL11.glVertex3d(from.getX() + 0.5 - rvx, (from.getY() + to.getY()) / 2.0 + 1.0 - rvy, from.getZ() + 0.5 - rvz);
        GL11.glVertex3d(to.getX() + 0.5 - rvx, to.getY() + 0.5 - rvy, to.getZ() + 0.5 - rvz);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glPopMatrix();
    }
}
