package keystrokesmod.module.impl.combat;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.player.RotationEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.RotationHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import keystrokesmod.utility.aim.RotationData;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Aura in the LiquidBounce style, kept separate from {@link KillAura} so both can be compared.
 *
 * <p>The difference is in how the aim point is chosen and how the angle is walked to. LiquidBounce
 * computes the wanted rotation, subtracts a randomised offset so the aim never sits exactly on the
 * hitbox centre, then applies a GCD-corrected step toward it. The GCD step matters: Minecraft sends
 * whatever the client sets, but servers reconstruct the angle the mouse could physically have
 * produced from the sensitivity-derived granularity, so a rotation that is not a multiple of that
 * granularity is the single most obvious tell.</p>
 *
 * <p>Nothing here cancels packets or edits the hit result. Attacks go out through
 * {@link Utils#attackEntity} exactly like a manual click.</p>
 */
public class LBAura extends Module {
    private static final double HITBOX_PAD = 0.0;

    private final ModeSetting rotationMode;
    private final ModeSetting targetMode;
    private final ModeSetting aimPoint;
    private final ModeSetting rayCastMode;

    private final SliderSetting range;
    private final SliderSetting fov;
    private final SliderSetting minSpeed;
    private final SliderSetting maxSpeed;
    private final SliderSetting minAccuracy;
    private final SliderSetting maxAccuracy;
    private final SliderSetting offsetHorizontal;
    private final SliderSetting offsetVertical;
    private final SliderSetting attackDelay;
    private final SliderSetting switchDelay;

    private final ButtonSetting gcd;
    private final ButtonSetting jitter;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting targetEntities;
    private final ButtonSetting hitThroughBlocks;
    private final ButtonSetting ignoreFriends;
    private final ButtonSetting ignoreTeammates;
    private final ButtonSetting disableInInventory;
    private final ButtonSetting requireSword;

    private final List<EntityLivingBase> candidates = new ArrayList<>();

    private @Nullable EntityLivingBase target;
    private float[] rotations = new float[]{0.0F, 0.0F};
    private long lastAttack;
    private long lastSwitch;

    public LBAura() {
        super("LBAura", category.combat, "LiquidBounce-style aura: offset aim point, GCD-corrected rotation, separate from KillAura.");

        this.registerSetting(rotationMode = new ModeSetting("Rotation", new String[]{"Silent", "Lock view"}, 0));
        this.registerSetting(targetMode = new ModeSetting("Target", new String[]{"Nearest", "Lowest health", "Hurt time", "Yaw"}, 0));
        this.registerSetting(aimPoint = new ModeSetting("Aim point", new String[]{"Head", "Chest", "Legs"}, 0));
        this.registerSetting(rayCastMode = new ModeSetting("Ray cast", new String[]{"None", "Normal", "Strict"}, 1));

        this.registerSetting(range = new SliderSetting("Attack range", 3.2, 2.5, 5.0, 0.1, "blocks"));
        this.registerSetting(fov = new SliderSetting("FOV", 180.0, 10.0, 360.0, 5.0));
        this.registerSetting(minSpeed = new SliderSetting("Min rotation speed", 45, 0, 180, 1));
        this.registerSetting(maxSpeed = new SliderSetting("Max rotation speed", 120, 0, 180, 1));
        this.registerSetting(minAccuracy = new SliderSetting("Min rotation accuracy", 60, 0, 180, 1));
        this.registerSetting(maxAccuracy = new SliderSetting("Max rotation accuracy", 150, 0, 180, 1));
        this.registerSetting(offsetHorizontal = new SliderSetting("Offset horizontal", 0.35, 0.0, 1.5, 0.05));
        this.registerSetting(offsetVertical = new SliderSetting("Offset vertical", 0.25, 0.0, 1.5, 0.05));
        this.registerSetting(attackDelay = new SliderSetting("Attack delay", 0, 0, 200, 5, "ms"));
        this.registerSetting(switchDelay = new SliderSetting("Switch delay", 150, 0, 1000, 10, "ms"));

        this.registerSetting(gcd = new ButtonSetting("GCD", true, "Quantises the rotation to what the mouse could physically produce."));
        this.registerSetting(jitter = new ButtonSetting("Jitter", true, "Randomises the aim point inside the hitbox."));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", true));
        this.registerSetting(targetEntities = new ButtonSetting("Target entities", false, "Also targets non-player living entities."));
        this.registerSetting(hitThroughBlocks = new ButtonSetting("Hit through blocks", true));
        this.registerSetting(ignoreFriends = new ButtonSetting("Ignore friends", true));
        this.registerSetting(ignoreTeammates = new ButtonSetting("Ignore teammates", true));
        this.registerSetting(disableInInventory = new ButtonSetting("Disable in inventory", true));
        this.registerSetting(requireSword = new ButtonSetting("Require sword", false));
    }

    @Override
    public void onEnable() {
        this.rotations = Utils.nullCheck()
                ? new float[]{mc.thePlayer.rotationYaw, mc.thePlayer.rotationPitch}
                : new float[]{0.0F, 0.0F};
        this.candidates.clear();
        this.target = null;
    }

    @Override
    public void onDisable() {
        this.candidates.clear();
        this.target = null;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minSpeed, maxSpeed);
        Utils.correctValue(minAccuracy, maxAccuracy);
    }

    @Override
    public String getInfo() {
        return this.target == null ? "none" : String.valueOf((int) mc.thePlayer.getDistanceToEntity(this.target));
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (noAction()) {
            reset();
            return;
        }

        findTarget();

        if (this.target == null) {
            return;
        }

        this.rotations = computeRotations();

        if (rotationMode.getInput() == 1) {
            mc.thePlayer.rotationYaw = this.rotations[0];
            mc.thePlayer.rotationPitch = this.rotations[1];
        }

        attackIfPossible();
    }

    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        if (!noAction() && rotationMode.getInput() == 1) {
            mc.thePlayer.rotationYaw = this.rotations[0];
            mc.thePlayer.rotationPitch = this.rotations[1];
        }
    }

    /**
     * Silent rotations are applied here rather than to the player, so the camera keeps whatever the
     * mouse set while the server still sees the aura angle.
     */
    @EventListener(priority = -1)
    public void onRotation(@NotNull RotationEvent event) {
        if (noAction() || rotationMode.getInput() == 0 && this.target == null) {
            return;
        }

        RotationData data = new RotationData(this.rotations[0], this.rotations[1]);
        event.setYaw(data.getYaw());
        event.setPitch(data.getPitch());
        event.setMoveFix(RotationHandler.MoveFix.values()[0]);
        event.noSmoothBack();
    }

    private void attackIfPossible() {
        long now = System.currentTimeMillis();

        if (now - lastAttack < attackDelay.getInput()) {
            return;
        }
        if (mc.thePlayer.getDistanceToEntity(this.target) > range.getInput()) {
            return;
        }
        if (!canSee()) {
            return;
        }

        lastAttack = now;
        Utils.attackEntity(this.target, true);
    }

    /** Confirms the aura angle would actually land on the target before committing to a hit. */
    private boolean canSee() {
        switch ((int) rayCastMode.getInput()) {
            case 2:
                MovingObjectPosition hit = RotationUtils.rayCastStrict(RotationHandler.getRotationYaw(),
                        RotationHandler.getRotationPitch(), range.getInput());
                return hit.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY && hit.entityHit == this.target;
            case 1:
                return RotationUtils.rayCast(RotationUtils.getNearestPoint(this.target.getEntityBoundingBox(), Utils.getEyePos()).distanceTo(Utils.getEyePos()),
                        RotationHandler.getRotationYaw(), RotationHandler.getRotationPitch()) != null;
            default:
                return true;
        }
    }

    /**
     * Wanted angle, minus a random offset inside the hitbox, walked toward with the shared GCD step.
     * Keeping the offset non-zero is what stops the aura from sitting dead centre every single hit.
     */
    private float[] computeRotations() {
        double aimX = this.target.posX;
        double aimY = aimPointOffset();
        double aimZ = this.target.posZ;

        double dx = aimX - mc.thePlayer.posX;
        double dy = aimY - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
        double dz = aimZ - mc.thePlayer.posZ;

        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double distance = Math.sqrt(horizontal * horizontal + dy * dy);

        float wantedYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float wantedPitch = (float) -Math.toDegrees(Math.atan2(dy, distance));

        wantedYaw = RotationUtils.normalize(wantedYaw);

        if (jitter.isToggled()) {
            wantedYaw += (float) (Math.random() * offsetHorizontal.getInput());
            wantedPitch += (float) (Math.random() * offsetVertical.getInput());
        }

        double gcdValue = gcd.isToggled() ? AimSimulator.getGCD() : null;
        float speed = (float) Utils.randomizeDouble(minSpeed.getInput(), maxSpeed.getInput());
        double accuracy = Utils.randomizeDouble(minAccuracy.getInput(), maxAccuracy.getInput());

        return new float[]{
                AimSimulator.rotMove(wantedYaw, this.rotations[0], speed, gcdValue, accuracy),
                AimSimulator.rotMove(wantedPitch, this.rotations[1], speed, gcdValue, accuracy)
        };
    }

    /** Vertical offset applied to the target's centre, matching the aim point selection. */
    private double aimPointOffset() {
        double height = this.target.height - HITBOX_PAD;

        switch ((int) aimPoint.getInput()) {
            case 0:
                return this.target.posY + height * 0.85D;
            case 2:
                return this.target.posY + height * 0.25D;
            default:
                return this.target.posY + height * 0.55D;
        }
    }

    private void findTarget() {
        this.candidates.clear();

        for (net.minecraft.entity.Entity candidate : mc.theWorld.loadedEntityList) {
            if (!(candidate instanceof EntityLivingBase)) {
                continue;
            }

            EntityLivingBase entity = (EntityLivingBase) candidate;

            if (!isValid(entity)) {
                continue;
            }
            double distance = mc.thePlayer.getDistanceToEntity(entity);

            if (distance > range.getInput()) {
                continue;
            }
            this.candidates.add(entity);
        }

        if (this.candidates.isEmpty()) {
            this.target = null;
            return;
        }

        Comparator<EntityLivingBase> byHealth = Comparator.comparingDouble(EntityLivingBase::getHealth);
        Comparator<EntityLivingBase> byHurtTime = Comparator.comparingInt(entity -> entity.hurtTime);
        Comparator<EntityLivingBase> byDistance = Comparator.comparingDouble(mc.thePlayer::getDistanceToEntity);
        Comparator<EntityLivingBase> byYaw = Comparator.comparingDouble(entity -> RotationUtils.distanceFromYaw(entity, false));

        switch ((int) targetMode.getInput()) {
            case 1:
                this.candidates.sort(byHealth);
                break;
            case 2:
                this.candidates.sort(byHurtTime);
                break;
            case 3:
                this.candidates.sort(byYaw);
                break;
            default:
                this.candidates.sort(byDistance);
                break;
        }

        long now = System.currentTimeMillis();

        if (this.target != null && now - lastSwitch < switchDelay.getInput()) {
            return;
        }
        if (this.target == null || !this.candidates.contains(this.target) || !isValid(this.target)) {
            this.target = this.candidates.get(0);
            lastSwitch = now;
        }
    }

    private boolean isValid(EntityLivingBase entity) {
        if (entity == null || entity == mc.thePlayer || entity.isDead || !entity.isEntityAlive()) {
            return false;
        }
        if (entity instanceof EntityArmorStand || entity.hurtTime < 0) {
            return false;
        }
        if (entity instanceof EntityPlayer) {
            EntityPlayer player = (EntityPlayer) entity;

            if (player.deathTime != 0 || AntiBot.isBot(player)) {
                return false;
            }
            if (ignoreFriends.isToggled() && Utils.isFriended(player)) {
                return false;
            }
            if (ignoreTeammates.isToggled() && Utils.isTeamMate(player)) {
                return false;
            }
        } else if (!targetEntities.isToggled()) {
            return false;
        }
        if (entity.isInvisible() && !targetInvisible.isToggled()) {
            return false;
        }
        if (fov.getInput() < 360.0 && !Utils.inFov((float) fov.getInput(), entity)) {
            return false;
        }
        if (ModuleManager.bedAura != null && ModuleManager.bedAura.isEnabled() && !ModuleManager.bedAura.allowAura.isToggled()) {
            return false;
        }
        return true;
    }

    private boolean noAction() {
        if (!Utils.nullCheck()) {
            return true;
        }
        if (disableInInventory.isToggled() && mc.currentScreen != null) {
            return true;
        }
        if (requireSword.isToggled() && !Utils.holdingSword()) {
            return true;
        }
        return mc.thePlayer.isDead || mc.thePlayer.isSpectator();
    }

    private void reset() {
        this.candidates.clear();
        this.target = null;
    }
}