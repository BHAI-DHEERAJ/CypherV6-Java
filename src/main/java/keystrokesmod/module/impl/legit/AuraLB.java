package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.MathHelper;

public class AuraLB extends Module {
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final ButtonSetting doubleHit;
    private final SliderSetting doubleHitChance;
    private final ButtonSetting swingPerHit;
    private final SliderSetting reach;
    private final SliderSetting aimRange;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting onlyWhenHolding;
    private final ButtonSetting wTap;
    private final SliderSetting wTapChance;
    private final ButtonSetting wallCheck;

    private long nextAttack;
    private int wTapTicksLeft;

    /**
     * Ticks still owed from the previous second of clicking.
     *
     * <p>At 50 CPS the interval is 20ms, shorter than a tick, so a millisecond timer alone can only
     * ever fire once per tick and the setting would silently cap at 20. Carrying the remainder
     * forward lets more than one hit queued for the same tick go out, without inventing clicks on
     * a tick where the budget says zero.</p>
     */
    private double hitsOwed;

    public AuraLB() {
        super("AuraLB", category.legit, "Attacks whoever is in range with smooth head rotations. W-tap built in.");
        // Ceiling raised to 50: above ~20 the limiter stops being "clicks per second" and becomes
        // "clicks per tick", which is why the scheduler below counts ticks instead of using a
        // millisecond interval. A 50 CPS ceiling is one hit per tick, the most a single client can
        // legitimately put on the wire.
        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 50, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 50, 1));
        this.registerSetting(doubleHit = new ButtonSetting("Double hit", false,
                "Sends a second attack immediately after the first. The server sees one damage" +
                        " event per hit, so this reads as two swings in the same tick."));
        this.registerSetting(doubleHitChance = new SliderSetting("Double hit chance", 100, 0, 100, 5, "%",
                () -> doubleHit.isToggled()));
        this.registerSetting(swingPerHit = new ButtonSetting("Swing per hit", true,
                "Swings the arm for every attack, including the second of a double hit. Off sends the" +
                        " damage without the animation, which looks like a hit with no swing."));
        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 3.0, 0.1, "Vanilla maximum is 3.0"));
        this.registerSetting(aimRange = new SliderSetting("Aim range", 6.0, 3.0, 9.0, 0.5, "How far we look at targets. Attack still capped by Reach."));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 60, 5, 180, 1, "Head movement speed"));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 4, 1, 30, 1, "Degrees before attacking"));
        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", true));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", true));
        this.registerSetting(onlyWhenHolding = new ButtonSetting("Only when holding block", false));
        this.registerSetting(wTap = new ButtonSetting("W-tap", true, "Briefly retap W on hit for extra knockback."));
        this.registerSetting(wTapChance = new SliderSetting("W-tap chance", 60, 0, 100, 1, "%"));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true, "Ignores enemies behind walls."));
    }

    @Override
    public void onDisable() {
        wTapTicksLeft = 0;
        hitsOwed = 0;
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }
        if (onlyWhenHolding.isToggled()
                && !(mc.thePlayer.getHeldItem() != null && mc.thePlayer.getHeldItem().getItem() instanceof ItemBlock)) {
            return;
        }

        if (wTapTicksLeft > 0) {
            wTapTicksLeft--;
            if (wTapTicksLeft == 0) {
                KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), mc.gameSettings.keyBindForward.isKeyDown());
            }
        }

        EntityLivingBase target = getTarget();
        if (target == null || !isTargetAlive(target)) {
            return;
        }

        Vec3 targetPos = new Vec3(target.posX, target.posY + target.height / 2.0, target.posZ);
        float targetYaw = PlayerRotation.getYaw(targetPos);
        float targetPitch = PlayerRotation.getPitch(targetPos);

        mc.thePlayer.rotationYaw = (float) AimSimulator.rotMove(targetYaw, mc.thePlayer.rotationYaw, (float) aimSpeed.getInput());
        mc.thePlayer.rotationPitch = (float) AimSimulator.rotMove(targetPitch, mc.thePlayer.rotationPitch, (float) aimSpeed.getInput());

        double yawDiff = MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - targetYaw);
        double pitchDiff = mc.thePlayer.rotationPitch - targetPitch;
        if (Math.abs(yawDiff) > accuracy.getInput() || Math.abs(pitchDiff) > accuracy.getInput()) {
            return;
        }

        double reachDistance = reach.getInput() + (target.getEntityBoundingBox().maxX - target.getEntityBoundingBox().minX) / 2.0D;
        if (mc.thePlayer.getDistanceToEntity(target) > reachDistance) {
            return; // look at far targets but only attack inside reach
        }

        final double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());

        // Hits this tick: the budget accrues at cps/20 per tick, and anything the millisecond timer
        // has already cleared is spent. Capped at 2 because two is the most the packet stream will
        // carry in one tick before the server coalesces them into one damage event anyway.
        hitsOwed += cps / 20.0;

        if (System.currentTimeMillis() >= nextAttack) {
            int hits = Math.min(2, (int) hitsOwed);
            if (hits <= 0) {
                // Budget not ready yet; keep the accrual and try again next tick.
                hitsOwed = Math.min(hitsOwed, 2.0);
                return;
            }

            hitsOwed -= hits;

            for (int i = 0; i < hits; i++) {
                // The second hit of a pair only swings when asked to; vanilla plays the swing sound
                // and animation client-side, so suppressing it makes a fast double look like one.
                Utils.attackEntity(target, swingPerHit.isToggled() || i == 0);
            }

            if (doubleHit.isToggled() && Math.random() * 100 < doubleHitChance.getInput()) {
                // An extra attack in the same tick, after the scheduled ones. Kept out of hitsOwed
                // so it never eats the next tick's budget.
                Utils.attackEntity(target, swingPerHit.isToggled());
            }

            if (wTap.isToggled() && Math.random() * 100 < wTapChance.getInput()) {
                KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), false);
                wTapTicksLeft = 1 + Utils.randomizeInt(0, 1);
            }

            nextAttack = System.currentTimeMillis() + (long) (1000.0 / cps);
        }

        // Never let the budget grow while nothing is in range; otherwise the first hit after
        // walking up to someone would arrive as a burst.
        hitsOwed = Math.min(hitsOwed, 2.0);
    }

    private EntityLivingBase getTarget() {
        EntityLivingBase best = null;
        double bestDist = Double.MAX_VALUE;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity == null || entity == mc.thePlayer || !(entity instanceof EntityLivingBase)) continue;
            EntityLivingBase e = (EntityLivingBase) entity;

            if (!isTargetValid(e)) continue;

            double dist = mc.thePlayer.getDistanceToEntity(e);
            if (dist > aimRange.getInput()) continue;
            if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(e)) continue;

            if (dist < bestDist) {
                bestDist = dist;
                best = e;
            }
        }
        return best;
    }

    private boolean isTargetValid(EntityLivingBase e) {
        if (e.deathTime != 0 || e.isDead || e.getHealth() <= 0) return false;
        if (!targetInvisible.isToggled() && e.isInvisible()) return false;

        if (e instanceof EntityPlayer) {
            if (!targetPlayers.isToggled()) return false;
            if (Utils.isFriended((EntityPlayer) e)) return false;
            return !AntiBot.isBot(e);
        }

        if (e instanceof EntityMob || e instanceof EntityAnimal) {
            return targetMobs.isToggled();
        }

        return targetMobs.isToggled();
    }

    private boolean isTargetAlive(EntityLivingBase e) {
        return e.isEntityAlive() && e.hurtResistantTime <= 10 && mc.theWorld.loadedEntityList.contains(e);
    }
}