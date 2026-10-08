package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PrePlayerInputEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.other.anticheats.utils.phys.Vec2;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.utils.ModeOnly;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Auto-attacking Killaura with smooth, visible rotations. Attacks use the game's current crosshair
 * hit and a hard survival-reach cap; this module never extends reach or fabricates an entity hit.
 * Rotation mode picks whose view the angles are written to: View turns your camera, Silent only
 * tells the server and leaves the mouse alone.
 */
public class AuraLB extends Module {
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting reach;
    private final SliderSetting aimRange;
    private final SliderSetting aimFov;
    private final SliderSetting aimSpeed;
    private final ModeSetting rotationMode;
    private final ButtonSetting lookView;
    private final ModeSetting moveFixMode;
    private final SliderSetting accuracy;
    private final SliderSetting switchDelay;
    private final ModeSetting aimPoint;
    private final ModeSetting attackRhythm;
    private final ModeSetting strafeMode;
    private final SliderSetting strafeRadius;
    private final SliderSetting strafeSwitchDelay;
    private final ButtonSetting autoStrafe;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting onlyWhenHolding;
    private final ButtonSetting attackKeyOnly;
    private final ButtonSetting ignoreTeammates;
    private final ButtonSetting wTap;
    private final SliderSetting wTapChance;
    private final ButtonSetting wallCheck;

    private EntityLivingBase target;
    /** Accumulated facing angle, seeded from the shared rotation pipeline and eased each tick. */
    private Vec2 rot;
    private long nextAttackAtNanos;
    private long targetLockedUntilMillis;
    private int wTapTicksLeft;
    private int wTapKeyCode;
    private int orbitDirection = 1;
    private int burstAttackCount;
    private int burstSize = 4;
    private long nextOrbitChangeAt;
    private boolean wasHorizontallyCollided;

    public AuraLB() {
        super("AuraLB", category.combat,
                "Smooth visible aim and bounded attacks with FOV, line-of-sight, and target filters.");
        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 20, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 20, 1));
        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 3.0, 0.1,
                "Maximum vanilla survival reach. No reach extension; measured against the real crosshair hit."));
        this.registerSetting(aimRange = new SliderSetting("Aim range", 3.0, 1.0, 3.0, 0.1,
                "Maximum vanilla-range target selection. Attacks still require a real crosshair hit."));
        this.registerSetting(aimFov = new SliderSetting("Aim FOV", 100, 30, 360, 5,
                "Full horizontal selection angle."));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 9, 1, 45, 1,
                "Maximum rotation change per tick, in degrees."));
        this.registerSetting(rotationMode = new ModeSetting("Rotation mode", new String[]{"View", "Silent"}, 0,
                "View turns your camera at the target; Silent only tells the server."));
        this.registerSetting(lookView = new ButtonSetting("Look view", false, new ModeOnly(rotationMode, 1),
                "Also turn the camera while rotating silently."));
        this.registerSetting(moveFixMode = new ModeSetting("Move fix", RotationHandler.MoveFix.MODES, 1,
                new ModeOnly(rotationMode, 1),
                "Keeps movement relative to the camera while the server rotation points at the target."));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 2.0, 0.5, 10.0, 0.5,
                "Maximum angle error before attempting an attack."));
        this.registerSetting(switchDelay = new SliderSetting("Target switch delay", 250, 0, 1000, 25,
                "Keeps a valid target selected for this long, in milliseconds."));
        this.registerSetting(aimPoint = new ModeSetting("Aim point",
                new String[]{"Upper chest", "Neck", "Torso center"}, 0,
                "Visible aim point inside the target's hitbox."));
        this.registerSetting(attackRhythm = new ModeSetting("Attack rhythm",
                new String[]{"Random CPS", "Humanized", "Burst"}, 1,
                "Varies click intervals instead of using one fixed cadence."));
        this.registerSetting(strafeMode = new ModeSetting("Strafe mode",
                new String[]{"Off", "Circle", "Left", "Right", "Adaptive", "Zigzag", "Keep distance"}, 1,
                "Changes movement direction while the camera keeps aiming at the target."));
        this.registerSetting(strafeRadius = new SliderSetting("Strafe radius", 2.4, 1.5, 4.0, 0.1,
                "Preferred distance for Keep distance mode."));
        this.registerSetting(strafeSwitchDelay = new SliderSetting("Strafe switch delay", 700, 250, 2000, 50,
                "Direction-change timing for Zigzag mode."));
        this.registerSetting(autoStrafe = new ButtonSetting("Auto strafe", false,
                "Move around the target even when no movement key is held."));
        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", false));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", false));
        this.registerSetting(onlyWhenHolding = new ButtonSetting("Only when holding block", false,
                "Only aim and attack while a block item is held."));
        this.registerSetting(attackKeyOnly = new ButtonSetting("Require attack key", false,
                "If enabled, aim continues but attacks wait for your normal attack binding."));
        this.registerSetting(ignoreTeammates = new ButtonSetting("Ignore teammates", true));
        this.registerSetting(wTap = new ButtonSetting("W-tap", false,
                "Briefly releases forward after an attack. The standalone WTap module has more options."));
        this.registerSetting(wTapChance = new SliderSetting("W-tap chance", 60, 0, 100, 1, "%"));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Do not select or attack targets hidden behind blocks."));
    }

    @Override
    public void onEnable() {
        resetState();
    }

    @Override
    public void onDisable() {
        restoreForwardKey();
        resetState();
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput()
                + " | " + strafeMode.getSelected();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        updateForwardTap();

        if (shouldPause() || !canUseCurrentItem()) {
            target = null;
            targetLockedUntilMillis = 0L;
            rot = null;
            return;
        }

        long now = System.currentTimeMillis();
        EntityLivingBase previousTarget = target;
        target = selectTarget(now);
        if (target != previousTarget) {
            resetStrafeState(now);
        }
        if (target == null) {
            rot = null;
            return;
        }

        float[] wanted = getRotations(target);
        if (rot == null) {
            rot = new Vec2(RotationHandler.getRotationYaw(), RotationHandler.getRotationPitch());
        }
        if (aimSpeed.getInput() == aimSpeed.getMax()) {
            rot.x = wanted[0];
            rot.y = wanted[1];
        } else {
            rot.x = AimSimulator.rotMove(wanted[0], rot.x, aimSpeed.getInput());
            rot.y = AimSimulator.rotMove(wanted[1], rot.y, aimSpeed.getInput());
        }

        if (rotationMode.getInput() == 0 || lookView.isToggled()) {
            mc.thePlayer.rotationYaw = rot.x;
            mc.thePlayer.rotationPitch = MathHelper.clamp_float(rot.y, -90.0F, 90.0F);
        }

        attackIfReady(target, wanted);
    }

    /**
     * Silent rotations are handed to the shared rotation pipeline here instead of being written to
     * the player, so the camera keeps whatever the mouse set while the server still sees the aura
     * angle. Move fix then keeps movement laid out against the camera rather than that angle.
     */
    @EventListener(priority = -1)
    public void onRotation(@NotNull RotationEvent event) {
        if (rotationMode.getInput() != 1 || target == null || rot == null) {
            return;
        }

        event.setYaw(rot.x);
        event.setPitch(rot.y);
        event.setMoveFix(RotationHandler.MoveFix.values()[(int) moveFixMode.getInput()]);
    }

    @EventListener(priority = 1)
    public void onPlayerInput(PrePlayerInputEvent event) {
        int mode = (int) strafeMode.getInput();
        if (mode == 0 || target == null || shouldPause()) {
            return;
        }

        double forward = event.getForward();
        double strafe = event.getStrafe();
        double inputMagnitude = Math.min(1.0D, Math.sqrt(forward * forward + strafe * strafe));
        if (inputMagnitude < 1.0E-3D) {
            if (!autoStrafe.isToggled()) {
                return;
            }
            inputMagnitude = 1.0D;
        }

        long now = System.currentTimeMillis();
        float targetYaw = PlayerRotation.getYaw(new Vec3(target));
        float movementYaw;
        double distance = mc.thePlayer.getDistanceToEntity(target);

        if (mode == 6 && distance > strafeRadius.getInput() + 0.25D) {
            movementYaw = targetYaw;
        } else if (mode == 6 && distance < strafeRadius.getInput() - 0.25D) {
            movementYaw = targetYaw + 180.0F;
        } else {
            movementYaw = targetYaw + 90.0F * getOrbitDirection(mode, now);
        }

        // Only the movement vector is redirected. Player yaw/pitch stay on the torso aim point.
        event.setForward((float) inputMagnitude);
        event.setStrafe(0.0F);
        event.setYaw(movementYaw);
    }

    private int getOrbitDirection(int mode, long now) {
        if (mode == 2) return -1; // Left
        if (mode == 3) return 1;  // Right

        if (mode == 4) { // Adaptive: reverse when movement hits a wall.
            boolean collided = mc.thePlayer.isCollidedHorizontally;
            if (collided && !wasHorizontallyCollided) {
                orbitDirection = -orbitDirection;
            }
            wasHorizontallyCollided = collided;
            return orbitDirection;
        }

        if (mode == 5 && now >= nextOrbitChangeAt) { // Zigzag with a non-fixed interval.
            orbitDirection = -orbitDirection;
            int baseDelay = (int) strafeSwitchDelay.getInput();
            int minDelay = Math.max(100, (int) (baseDelay * 0.65D));
            int maxDelay = Math.max(minDelay + 1, (int) (baseDelay * 1.35D));
            nextOrbitChangeAt = now + Utils.randomizeInt(minDelay, maxDelay + 1);
        }
        return orbitDirection;
    }

    private void resetStrafeState(long now) {
        orbitDirection = Utils.randomizeBoolean() ? 1 : -1;
        nextOrbitChangeAt = now + (long) strafeSwitchDelay.getInput();
        wasHorizontallyCollided = false;
    }

    private boolean shouldPause() {
        if (!Utils.nullCheck() || mc.thePlayer.isDead || mc.thePlayer.deathTime != 0
                || !mc.thePlayer.isEntityAlive() || mc.thePlayer.isSpectator() || mc.currentScreen != null) {
            return true;
        }

        // Avoid two independent combat modules selecting targets and sending attacks on the same tick.
        if (isModuleEnabled("KillAura") || isModuleEnabled("LBAura")) {
            return true;
        }

        return ModuleManager.bedAura != null
                && ModuleManager.bedAura.isEnabled()
                && !ModuleManager.bedAura.allowAura.isToggled()
                && ModuleManager.bedAura.currentBlock != null;
    }

    private boolean canUseCurrentItem() {
        return !onlyWhenHolding.isToggled()
                || (mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof ItemBlock);
    }

    private EntityLivingBase selectTarget(long now) {
        EntityLivingBase best = null;
        double bestScore = Double.MAX_VALUE;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase)) {
                continue;
            }

            EntityLivingBase candidate = (EntityLivingBase) entity;
            if (!isSelectable(candidate)) {
                continue;
            }

            double distance = mc.thePlayer.getDistanceToEntity(candidate);
            if (distance > aimRange.getInput()) {
                continue;
            }

            if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(candidate)) {
                continue;
            }

            float[] rotations = getRotations(candidate);
            double yawError = Math.abs(MathHelper.wrapAngleTo180_float(
                    rotations[0] - RotationHandler.getRotationYaw()));
            if (yawError > aimFov.getInput() * 0.5D) {
                continue;
            }

            double pitchError = Math.abs(rotations[1] - RotationHandler.getRotationPitch());
            double score = yawError + pitchError * 0.35D + distance * 0.25D;
            if (candidate == target) {
                score -= 1.5D;
            }
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }

        if (target != null && mc.theWorld.loadedEntityList.contains(target) && isSelectable(target)
                && mc.thePlayer.getDistanceToEntity(target) <= aimRange.getInput()
                && (!wallCheck.isToggled() || mc.thePlayer.canEntityBeSeen(target))
                && Math.abs(MathHelper.wrapAngleTo180_float(
                getRotations(target)[0] - RotationHandler.getRotationYaw()))
                <= aimFov.getInput() * 0.5D
                && now < targetLockedUntilMillis) {
            return target;
        }

        if (best != target) {
            target = best;
            targetLockedUntilMillis = target == null
                    ? 0L
                    : now + (long) switchDelay.getInput();
        }
        return target;
    }

    private boolean isSelectable(EntityLivingBase entity) {
        if (entity == null || entity == mc.thePlayer || entity.isDead || !entity.isEntityAlive()
                || entity.deathTime != 0 || entity.getHealth() <= 0.0F
                || entity instanceof EntityArmorStand || !entity.canBeCollidedWith()) {
            return false;
        }

        if (!targetInvisible.isToggled() && entity.isInvisible()) {
            return false;
        }

        if (entity instanceof EntityPlayer) {
            EntityPlayer player = (EntityPlayer) entity;
            if (!targetPlayers.isToggled() || player.isSpectator() || AntiBot.isBot(player)) {
                return false;
            }
            if (Utils.isFriended(player)) {
                return false;
            }
            return !ignoreTeammates.isToggled() || !Utils.isTeamMate(player);
        }

        return targetMobs.isToggled();
    }

    private float[] getRotations(EntityLivingBase entity) {
        // Aim at a fixed point in the torso rather than repeatedly switching between box edges.
        AxisAlignedBB box = entity.getEntityBoundingBox();
        double heightFraction;
        switch ((int) aimPoint.getInput()) {
            case 1:
                heightFraction = 0.86D;
                break;
            case 2:
                heightFraction = 0.58D;
                break;
            default:
                heightFraction = 0.74D;
                break;
        }
        double boxHeight = box.maxY - box.minY;
        Vec3 point = new Vec3(
                (box.minX + box.maxX) * 0.5D,
                box.minY + boxHeight * heightFraction,
                (box.minZ + box.maxZ) * 0.5D);
        return new float[]{PlayerRotation.getYaw(point), PlayerRotation.getPitch(point)};
    }

    private void attackIfReady(EntityLivingBase entity, float[] wanted) {
        if (rot == null || System.nanoTime() < nextAttackAtNanos) {
            return;
        }
        if (attackKeyOnly.isToggled() && !mc.gameSettings.keyBindAttack.isKeyDown()) {
            return;
        }
        if (entity.hurtResistantTime > 10 || !isWithinReach(entity)) {
            return;
        }

        float yawError = Math.abs(MathHelper.wrapAngleTo180_float(rot.x - wanted[0]));
        float pitchError = Math.abs(rot.y - wanted[1]);
        if (yawError > accuracy.getInput() || pitchError > accuracy.getInput()) {
            return;
        }

        // Confirm against a real ray trace of the angle the server is being sent, so a hit is never
        // issued off a client-side distance test alone.
        Utils.attackEntity(entity, true);
        nextAttackAtNanos = System.nanoTime() + getAttackDelayNanos();
        startForwardTap();
    }

    private boolean isWithinReach(EntityLivingBase entity) {
        MovingObjectPosition hit = rotationMode.getInput() == 1
                ? RotationUtils.rayCast(reach.getInput(), rot.x, rot.y)
                : mc.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY
                || hit.entityHit != entity || hit.hitVec == null) {
            return false;
        }

        // Vanilla has already ray-traced the actual player view to this entity. Keep the measured
        // hit point inside a conservative range, with the setting itself capped at 3 blocks.
        return Utils.getEyePos().distanceTo(hit.hitVec) <= reach.getInput();
    }

    private long getAttackDelayNanos() {
        double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());
        double delayNanos = 1_000_000_000.0D / cps;

        switch ((int) attackRhythm.getInput()) {
            case 1: // Humanized: small interval variation with an occasional longer pause.
                delayNanos *= Utils.randomizeDouble(0.85D, 1.20D);
                if (Utils.random() < 0.08D) {
                    delayNanos += Utils.randomizeDouble(80_000_000.0D, 240_000_000.0D);
                }
                break;
            case 2: // Burst: several varied taps followed by a short rest.
                if (++burstAttackCount >= burstSize) {
                    burstAttackCount = 0;
                    burstSize = Utils.randomizeInt(3, 7);
                    delayNanos += Utils.randomizeDouble(220_000_000.0D, 420_000_000.0D);
                } else {
                    delayNanos *= Utils.randomizeDouble(0.85D, 1.15D);
                }
                break;
            default: // Random CPS
                break;
        }

        // Keep the user-configured maximum CPS meaningful even when a rhythm applies shorter jitter.
        delayNanos = Math.max(delayNanos, 1_000_000_000.0D / maxCps.getInput());
        return Math.max(1L, Math.round(delayNanos));
    }

    private void startForwardTap() {
        if (!wTap.isToggled() || isModuleEnabled("WTap")
                || wTapTicksLeft > 0 || wTapChance.getInput() <= 0.0D
                || Math.random() * 100.0D >= wTapChance.getInput()) {
            return;
        }

        int keyCode = mc.gameSettings.keyBindForward.getKeyCode();
        if (!isPhysicallyDown(keyCode)) {
            return;
        }

        wTapKeyCode = keyCode;
        wTapTicksLeft = Utils.randomizeInt(1, 3);
        KeyBinding.setKeyBindState(wTapKeyCode, false);
    }

    private void updateForwardTap() {
        if (wTapTicksLeft <= 0 || wTapKeyCode == 0) {
            return;
        }

        if (--wTapTicksLeft <= 0) {
            restoreForwardKey();
        }
    }

    private void restoreForwardKey() {
        if (wTapKeyCode != 0) {
            KeyBinding.setKeyBindState(wTapKeyCode, isPhysicallyDown(wTapKeyCode));
        }
        wTapKeyCode = 0;
        wTapTicksLeft = 0;
    }

    private boolean isPhysicallyDown(int keyCode) {
        if (keyCode == 0) {
            return false;
        }
        return keyCode < 0
                ? Mouse.isButtonDown(keyCode + 100)
                : Keyboard.isKeyDown(keyCode);
    }

    private boolean isModuleEnabled(String name) {
        for (Module module : ModuleManager.allModules()) {
            if (module != this && module.isEnabled() && name.equals(module.getName())) {
                return true;
            }
        }
        return false;
    }

    private void resetState() {
        target = null;
        rot = null;
        nextAttackAtNanos = 0L;
        targetLockedUntilMillis = 0L;
        wTapTicksLeft = 0;
        wTapKeyCode = 0;
        orbitDirection = 1;
        burstAttackCount = 0;
        burstSize = 4;
        nextOrbitChangeAt = 0L;
        wasHorizontallyCollided = false;
    }
}
