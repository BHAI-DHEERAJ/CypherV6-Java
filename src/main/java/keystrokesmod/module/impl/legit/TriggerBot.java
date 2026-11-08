package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MovingObjectPosition;
import org.lwjgl.input.Keyboard;

public class TriggerBot extends Module {
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting wallCheck;
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final ButtonSetting doubleHit;
    private final SliderSetting doubleHitChance;
    private final SliderSetting reach;
    private final ButtonSetting randomKeySequence;
    private final SliderSetting randomKeyChance;

    private long nextAttack;

    /** Ticks of click budget still owed; see the comment in the attack block. */
    private double hitsOwed;
    private long nextKeySequenceCheck;
    private long keyOnePressAt;

    public TriggerBot() {
        super("TriggerBot", category.combat, "Attacks a target whenever your crosshair is on it.");
        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", true));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true, "Ignores enemies behind walls."));
        // Same ceiling as AuraLB: above 20 CPS the timer is shorter than a tick, so the budget has
        // to accrue per tick or the setting lies.
        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 50, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 50, 1));
        this.registerSetting(doubleHit = new ButtonSetting("Double hit", false,
                "Sends a second attack in the same tick as the first."));
        this.registerSetting(doubleHitChance = new SliderSetting("Double hit chance", 100, 0, 100, 5, "%",
                () -> doubleHit.isToggled()));
        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 3.0, 0.1, "Vanilla maximum is 3.0"));
        this.registerSetting(randomKeySequence = new ButtonSetting("2 then 1", true, "Occasionally presses 2, then 1 one second later."));
        this.registerSetting(randomKeyChance = new SliderSetting("2 then 1 chance", 5.0, 0.0, 100.0, 1.0, "Chance per second."));
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public void onDisable() {
        nextKeySequenceCheck = 0L;
        keyOnePressAt = 0L;
    }

    @Override
    public String getInfo() {
        return "CPS " + (int) minCps.getInput() + "-" + (int) maxCps.getInput();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) return;

        updateRandomKeySequence();

        MovingObjectPosition mouseOver = mc.objectMouseOver;
        if (mouseOver == null || mouseOver.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY) return;
        if (!(mouseOver.entityHit instanceof EntityLivingBase)) return;

        EntityLivingBase target = (EntityLivingBase) mouseOver.entityHit;
        if (!isTargetValid(target)) return;
        if (mc.thePlayer.getDistanceToEntity(target) > reach.getInput()) return;
        if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(target)) return;

        final double cps = Utils.randomizeDouble(minCps.getInput(), maxCps.getInput());

        // Budget accrues per tick, so settings above 20 actually produce more than one hit a tick
        // instead of silently capping at the tick rate.
        hitsOwed += cps / 20.0;

        if (System.currentTimeMillis() >= nextAttack && target.isEntityAlive()) {
            final int hits = Math.min(2, (int) hitsOwed);

            if (hits > 0) {
                hitsOwed -= hits;

                for (int i = 0; i < hits; i++) {
                    Utils.attackEntity(target, true);
                }

                if (doubleHit.isToggled() && Math.random() * 100 < doubleHitChance.getInput()) {
                    // Deliberately outside hitsOwed so the extra swing never eats the next budget.
                    Utils.attackEntity(target, true);
                }

                nextAttack = System.currentTimeMillis() + (long) (1000.0 / cps);
            }
        }

        // Never bank hits while nothing is under the crosshair, or the first trigger after looking
        // at someone arrives as a burst.
        hitsOwed = Math.min(hitsOwed, 2.0);
    }

    private void updateRandomKeySequence() {
        long now = System.currentTimeMillis();

        if (keyOnePressAt != 0L && now >= keyOnePressAt) {
            pressKeyboardKey(Keyboard.KEY_1);
            keyOnePressAt = 0L;
        }

        if (!randomKeySequence.isToggled() || keyOnePressAt != 0L || now < nextKeySequenceCheck) {
            return;
        }

        nextKeySequenceCheck = now + 1000L;
        if (randomKeyChance.getInput() <= 0.0 || Utils.random() * 100.0 >= randomKeyChance.getInput()) {
            return;
        }

        pressKeyboardKey(Keyboard.KEY_2);
        keyOnePressAt = now + 1000L;
    }

    private void pressKeyboardKey(int keyCode) {
        KeyBinding.setKeyBindState(keyCode, true);
        KeyBinding.onTick(keyCode);
        KeyBinding.setKeyBindState(keyCode, false);
    }

    private boolean isTargetValid(EntityLivingBase e) {
        if (e == mc.thePlayer || e.deathTime != 0 || e.isDead || e.getHealth() <= 0) return false;
        if (!targetInvisible.isToggled() && e.isInvisible()) return false;

        if (e instanceof EntityPlayer) {
            if (!targetPlayers.isToggled()) return false;
            return !Utils.isFriended((EntityPlayer) e);
        }

        if (e instanceof EntityMob || e instanceof EntityAnimal) {
            return targetMobs.isToggled();
        }

        return targetMobs.isToggled();
    }
}