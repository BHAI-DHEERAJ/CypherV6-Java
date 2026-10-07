package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PrePlayerInputEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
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
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Auto-attacking Killaura with smooth, visible rotations. Attacks use the game's current crosshair
 * hit and a hard survival-reach cap; this module never extends reach or fabricates an entity hit.
 * Unlike the combat LBAura, rotations are written to the player's view.
 */
public class AuraLB extends Module {
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting reach;
    private final SliderSetting aimRange;
    private final SliderSetting aimFov;
    private final SliderSetting aimSpeed;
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
        super("AuraLB", category.legit,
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
            return;
        }

        long now = System.currentTimeMillis();
        EntityLivingBase previousTarget = target;
        target = selectTarget(now);
        if (target != previousTarget) {
            resetStrafeState(now);
        }
        if (target == null) {
            return;
        }

        float[] wanted = getRotations(target);
        mc.thePlayer.rotationYaw = stepRotation(mc.thePlayer.rotationYaw, wanted[0], aimSpeed.getInput(), true);
        mc.thePlayer.rotationPitch = MathHelper.clamp_float(
                stepRotation(mc.thePlayer.rotationPitch, wanted[1], aimSpeed.getInput(), false), -90.0F, 90.0F);

        attackIfReady(target, wanted);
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
            double yawError = Math.abs(MathHelper.wrapAngleTo180_float(rotations[0] - mc.thePlayer.rotationYaw));
            if (yawError > aimFov.getInput() * 0.5D) {
                continue;
            }

            double pitchError = Math.abs(rotations[1] - mc.thePlayer.rotationPitch);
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
                && Math.abs(MathHelper.wrapAngleTo180_float(getRotations(target)[0] - mc.thePlayer.rotationYaw))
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

    /**
     * Moves by a sensitivity-sized mouse step without the wrap-around and overshoot edge cases in
     * the older generic rotMove helper.
     */
    private float stepRotation(float current, float wanted, double maxStep, boolean wrap) {
        double delta = wrap ? MathHelper.wrapAngleTo180_float(wanted - current) : wanted - current;
        double distance = Math.abs(delta);
        if (distance < 1.0E-4D) {
            return current;
        }

        double step = Math.min(distance, Math.max(0.0D, maxStep));
        double gcd = AimSimulator.getGCD();
        if (gcd > 0.0D) {
            double steps = Math.floor(step / gcd);
            if (steps < 1.0D) {
                if (distance < gcd) {
                    return current;
                }
                steps = 1.0D;
            }
            // Keep the final increment quantised too; do not snap the last fraction of a step.
            step = steps * gcd;
        }

        float next = (float) (current + Math.copySign(step, delta));
        return wrap ? MathHelper.wrapAngleTo180_float(next) : next;
    }

    private void attackIfReady(EntityLivingBase entity, float[] wanted) {
        if (System.nanoTime() < nextAttackAtNanos) {
            return;
        }
        if (attackKeyOnly.isToggled() && !mc.gameSettings.keyBindAttack.isKeyDown()) {
            return;
        }
        if (entity.hurtResistantTime > 10 || !isWithinReach(entity)) {
            return;
        }

        float yawError = Math.abs(MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - wanted[0]));
        float pitchError = Math.abs(mc.thePlayer.rotationPitch - wanted[1]);
        if (yawError > accuracy.getInput() || pitchError > accuracy.getInput()) {
            return;
        }

        // Use the game's already-computed crosshair result; do not issue an attack merely because
        // a custom client-side distance test says the target is close enough.
        Utils.attackEntity(entity, true);
        nextAttackAtNanos = System.nanoTime() + getAttackDelayNanos();
        startForwardTap();
    }

    private boolean isWithinReach(EntityLivingBase entity) {
        MovingObjectPosition hit = mc.objectMouseOver;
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
