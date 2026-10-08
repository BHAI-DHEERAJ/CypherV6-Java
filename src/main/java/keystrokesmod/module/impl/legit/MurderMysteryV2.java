package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import org.lwjgl.input.Keyboard;

/**
 * TriggerBot's crosshair attack, wrapped in a 2 -> attack -> 9 key sequence.
 *
 * <p>The three steps are spread over separate ticks on purpose. Pressing 2 and hitting the attack
 * on the same tick would collapse into one input batch, which is the opposite of what the sequence
 * is for; each step waits for its own delay before the next one starts.</p>
 *
 * <p>Key presses go through {@link KeyBinding#setKeyBindState} + {@link KeyBinding#onTick} +
 * release, which is the same path a real keyboard event takes: it bumps the binding's press time
 * and lets vanilla move the held slot and emit the packet. Assigning
 * {@code mc.thePlayer.inventory.currentItem} directly would skip the press entirely, so this does
 * not do that.</p>
 */
public class MurderMysteryV2 extends Module {
    private enum Step {
        /** Waiting for a valid crosshair target before starting a sequence. */
        WAITING,
        /** 2 has been pressed, waiting out the pre-attack delay. */
        AFTER_KEY_TWO,
        /** The attack landed, waiting out the post-attack delay before pressing 9. */
        AFTER_ATTACK
    }

    private final ButtonSetting targetInvisible;
    private final ButtonSetting wallCheck;
    private final ButtonSetting ignoreFriends;
    private final ButtonSetting requireNotHolding;
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting reach;
    private final SliderSetting keyTwoDelay;
    private final SliderSetting attackDelay;
    private final SliderSetting keyNineDelay;

    private Step step = Step.WAITING;
    private long stepStartedAt;
    private long nextSequence;
    private long pendingCps;

    public MurderMysteryV2() {
        super("MurderMysteryV2", category.combat,
                "Crosshair attacks a player, pressing 2 before the hit and 9 after it.");

        this.registerSetting(minCps = new SliderSetting("Min CPS", 8, 1, 20, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 11, 1, 20, 1));
        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 3.0, 0.1, "Vanilla maximum is 3.0"));
        this.registerSetting(keyTwoDelay = new SliderSetting("2 delay", 0, 0, 500, 5, "ms before the attack"));
        this.registerSetting(attackDelay = new SliderSetting("Attack delay", 0, 0, 500, 5, "ms before 9"));
        this.registerSetting(keyNineDelay = new SliderSetting("9 delay", 0, 0, 500, 5, "ms after 9"));

        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true, "Ignores targets behind walls."));
        this.registerSetting(ignoreFriends = new ButtonSetting("Ignore friends", true));
        this.registerSetting(requireNotHolding = new ButtonSetting("Require empty hand", false,
                "Only fires on slot 9, so the hand must already be empty."));
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        reset();
    }

    @Override
    public String getInfo() {
        return this.step == Step.WAITING ? "idle" : this.step.name().toLowerCase();
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            reset();
            return;
        }

        long now = System.currentTimeMillis();
        EntityLivingBase target = findTarget();

        // Once a sequence has started it always runs to completion, even if the crosshair leaves
        // the target. Abandoning it halfway would leave the player holding slot 2 and never send 9.
        switch (this.step) {
            case WAITING:
                if (target == null || now < this.nextSequence || !handIsReady()) {
                    return;
                }
                pressKey(Keyboard.KEY_2);
                this.step = Step.AFTER_KEY_TWO;
                this.stepStartedAt = now;
                return;

            case AFTER_KEY_TWO:
                if (now - this.stepStartedAt < keyTwoDelay.getInput()) {
                    return;
                }
                if (target != null) {
                    Utils.attackEntity(target, true);
                }
                this.step = Step.AFTER_ATTACK;
                this.stepStartedAt = now;
                return;

            case AFTER_ATTACK:
                if (now - this.stepStartedAt < attackDelay.getInput()) {
                    return;
                }
                pressKey(Keyboard.KEY_9);
                this.step = Step.WAITING;
                this.pendingCps = (long) (1000.0 / Utils.randomizeDouble(minCps.getInput(), maxCps.getInput()));
                this.nextSequence = now + (long) keyNineDelay.getInput() + this.pendingCps;
                return;

            default:
                reset();
        }
    }

    /** TriggerBot's targeting: whatever the crosshair is on, if it passes the filters. */
    private EntityLivingBase findTarget() {
        MovingObjectPosition mouseOver = mc.objectMouseOver;

        if (mouseOver == null || mouseOver.typeOfHit != MovingObjectPosition.MovingObjectType.ENTITY) {
            return null;
        }
        if (!(mouseOver.entityHit instanceof EntityPlayer)) {
            return null;
        }

        EntityPlayer target = (EntityPlayer) mouseOver.entityHit;

        if (!isTargetValid(target)) {
            return null;
        }
        return mc.thePlayer.getDistanceToEntity(target) > reach.getInput() ? null : target;
    }

    private boolean isTargetValid(EntityPlayer target) {
        if (target == mc.thePlayer || target.deathTime != 0 || target.isDead || !target.isEntityAlive()) {
            return false;
        }
        if (target.isInvisible() && !targetInvisible.isToggled()) {
            return false;
        }
        if (ignoreFriends.isToggled() && Utils.isFriended(target)) {
            return false;
        }
        return !wallCheck.isToggled() || mc.thePlayer.canEntityBeSeen(target);
    }

    /**
     * {@code Require empty hand} gates on slot 9 because the sequence leaves you there. Without the
     * toggle that is never a problem; with it, holding something in slot 9 would make every sequence
     * pointless, so it is worth being able to check.
     */
    private boolean handIsReady() {
        return !requireNotHolding.isToggled() || mc.thePlayer.getHeldItem() == null;
    }

    /**
     * A real key press: set the state, tick the binding so vanilla observes it, then release.
     */
    private void pressKey(int keyCode) {
        KeyBinding.setKeyBindState(keyCode, true);
        KeyBinding.onTick(keyCode);
        KeyBinding.setKeyBindState(keyCode, false);
    }

    private void reset() {
        this.step = Step.WAITING;
        this.stepStartedAt = 0L;
        this.nextSequence = 0L;
        this.pendingCps = 0L;
    }
}
