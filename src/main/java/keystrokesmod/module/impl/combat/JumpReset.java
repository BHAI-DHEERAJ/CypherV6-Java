package keystrokesmod.module.impl.combat;

import keystrokesmod.event.player.DamageEvent;
import keystrokesmod.event.player.PostVelocityEvent;
import keystrokesmod.event.player.PreVelocityEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.function.Supplier;

/**
 * Jumps on the tick you get hit, which is the "jump reset" half of 1.8 PvP.
 *
 * <p>A knockback packet is authoritative: the server writes your motion and the client plays it
 * back. A jump does not cancel that, but it does overwrite the vertical component and, when the
 * sprint flag is still set, adds the sprint-jump impulse through the client's own jump path. The
 * practical effect is that you leave the hit already moving forward instead of sliding backwards,
 * so the next hit is in range and the sprint speed is kept.</p>
 *
 * <h3>Threading</h3>
 *
 * <p>{@link PostVelocityEvent} is posted from netty, on {@code handleEntityVelocity}. Calling
 * {@code jump()} there would touch the player from the wrong thread, so netty only stores the
 * packet's motion and raises a flag. {@link #onUpdate()} runs on the client thread at the head of
 * {@code runTick}, before the player's own update, which is exactly the window a real spacebar
 * press lands in. That is why the jump is injected there and nowhere else.</p>
 *
 * <h3>What it refuses to do</h3>
 *
 * <ul>
 *     <li>It never jumps in mid-air. A second jump is not a reset, it is a flag.</li>
 *     <li>It ignores the pure vertical impulse a fall produces, which is damage, not a player hit.</li>
 *     <li>It only fires while a live opponent is inside range, so a stray mob or a cactus does not
 *     make you bounce around.</li>
 * </ul>
 */
public class JumpReset extends Module {
    private static final int TRIGGER_VELOCITY = 0;
    private static final int TRIGGER_DAMAGE = 1;
    private static final int TRIGGER_BOTH = 2;

    private static final int PRESET_LEGIT = 0;
    private static final int PRESET_BALANCED = 1;
    private static final int PRESET_RAGE = 2;
    private static final int PRESET_CUSTOM = 3;

    /** Packet motion is in 1/8000 of a block per tick; this is a small but real horizontal hit. */
    private static final double MIN_HORIZONTAL = 100.0D;

    private final ModeSetting preset;
    private final ModeSetting trigger;
    private final ButtonSetting advanced;

    private final SliderSetting chance;
    private final SliderSetting delay;
    private final SliderSetting cooldown;
    private final SliderSetting range;
    private final SliderSetting keepKb;
    private final ButtonSetting sprintAfter;
    private final ButtonSetting requireOpponent;
    private final ButtonSetting ignoreFallImpulse;
    private final ButtonSetting hudSize;

    /** Packet components captured on the pre event; the post event classifies from these. */
    private volatile int packetX;
    private volatile int packetY;
    private volatile int packetZ;

    /** Written from netty, read from the client thread. */
    private volatile boolean pending;
    private volatile boolean pendingFallImpulse;
    private volatile int pendingTick;

    private int tick;
    private long lastJumpAt;

    public JumpReset() {
        super("JumpReset", category.combat,
                "Jumps the instant you take knockback, keeping your sprint and staying in range.");

        this.registerSetting(preset = new ModeSetting("Preset", new String[]{"Legit", "Balanced", "Rage", "Custom"}, 0,
                "One-knob setup. Legit does not touch the packet; Rage scales knockback down and" +
                        " fires without needing an opponent nearby."));
        this.registerSetting(trigger = new ModeSetting("Trigger", new String[]{"Velocity", "Damage", "Both"}, 0,
                "Velocity fires on the knockback packet, which is the normal hit. Damage fires on the" +
                        " hurt animation instead. Both accepts either."));
        this.registerSetting(advanced = new ButtonSetting("Advanced", false,
                "Reveal the fine-grained settings. Leave it off and the preset is all you need."));

        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 5,
                "How often a hit triggers the jump, in percent."));
        this.registerSetting(delay = new SliderSetting("Delay", 0, 0, 3, 1,
                "Ticks to wait after the hit before jumping. 0 is the next client tick."));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 150, 0, 1000, 25,
                "Minimum ms between jumps, so a burst of hits does not turn into a pogo stick."));
        this.registerSetting(range = new SliderSetting("Range", 6.0, 1.0, 16.0, 0.5,
                "An opponent must be inside this distance for the jump to fire."));
        this.registerSetting(keepKb = new SliderSetting("Keep KB", 100, 0, 100, 5,
                "Percent of horizontal knockback kept. 100 leaves the packet untouched; lower values" +
                        " scale it before it is applied, which is real velocity reduction."));
        this.registerSetting(sprintAfter = new ButtonSetting("Sprint", true,
                "Re-assert sprint before the jump, so the sprint-jump impulse is applied."));
        this.registerSetting(requireOpponent = new ButtonSetting("Require opponent", true,
                "Only jump when a living player is in range. Turn off to also reset against mobs."));
        this.registerSetting(ignoreFallImpulse = new ButtonSetting("Ignore fall impulse", true,
                "Skip the pure vertical knockback a fall produces; that is damage, not a hit."));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Show READY / JUMP in the HUD entry."));

        gate(keepKb, sprintAfter, ignoreFallImpulse, cooldown, delay);
    }

    @Override
    public void guiUpdate() {
        final int selected = (int) preset.getInput();
        if (selected == PRESET_LEGIT) {
            applyPreset(PRESET_LEGIT);
        } else if (selected == PRESET_BALANCED) {
            applyPreset(PRESET_BALANCED);
        } else if (selected == PRESET_RAGE) {
            applyPreset(PRESET_RAGE);
        }
    }

    private void applyPreset(int selected) {
        if (selected == PRESET_LEGIT) {
            chance.setValue(100);
            delay.setValue(0);
            cooldown.setValue(150);
            keepKb.setValue(100);
            sprintAfter.setEnabled(true);
            requireOpponent.setEnabled(true);
            ignoreFallImpulse.setEnabled(true);
        } else if (selected == PRESET_BALANCED) {
            chance.setValue(100);
            delay.setValue(0);
            cooldown.setValue(100);
            keepKb.setValue(90);
            sprintAfter.setEnabled(true);
            requireOpponent.setEnabled(true);
            ignoreFallImpulse.setEnabled(true);
        } else if (selected == PRESET_RAGE) {
            chance.setValue(100);
            delay.setValue(0);
            cooldown.setValue(0);
            keepKb.setValue(70);
            sprintAfter.setEnabled(true);
            requireOpponent.setEnabled(false);
            ignoreFallImpulse.setEnabled(true);
        }
    }

    /** Hides the tuning settings unless Advanced is on or the preset is Custom. */
    private void gate(Setting... settings) {
        for (Setting s : settings) {
            final Supplier<Boolean> original = s.visibleCheck;
            s.visibleCheck = () -> (advanced.isToggled() || (int) preset.getInput() == PRESET_CUSTOM)
                    && original.get();
        }
    }

    @Override
    public void onEnable() {
        pending = false;
        pendingFallImpulse = false;
        tick = 0;
        lastJumpAt = 0L;
    }

    @Override
    public void onDisable() {
        pending = false;
        pendingFallImpulse = false;
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled()) {
            return "";
        }
        return pending ? "JUMP" : "READY";
    }

    /**
     * Netty thread. Only the packet's own numbers are touched here.
     *
     * <p>The optional reduction runs before the packet is applied, which is why it lives on the pre
     * event rather than the post one. It is left at 100 in the Legit preset, so by default this
     * module changes nothing about the knockback the server sent.</p>
     */
    @EventListener
    public void onPreVelocity(@NotNull PreVelocityEvent event) {
        packetX = event.getMotionX();
        packetY = event.getMotionY();
        packetZ = event.getMotionZ();

        final double horizontal = Math.hypot(packetX, packetZ);
        if (horizontal < MIN_HORIZONTAL) {
            return;
        }

        if (ignoreFallImpulse.isToggled() && packetX == 0 && packetZ == 0 && packetY < 0) {
            return;
        }

        if (keepKb.getInput() >= 100.0D) {
            return;
        }

        final double factor = keepKb.getInput() / 100.0D;
        event.setMotionX((int) Math.round(packetX * factor));
        event.setMotionZ((int) Math.round(packetZ * factor));
    }

    /** Netty thread. Classifies the packet and raises the flag; the decision is on the client thread. */
    @EventListener
    public void onPostVelocity(@NotNull PostVelocityEvent event) {
        if (trigger.getInput() == TRIGGER_DAMAGE) {
            return;
        }

        if (Math.hypot(packetX, packetZ) < MIN_HORIZONTAL) {
            return;
        }

        pendingFallImpulse = packetX == 0 && packetZ == 0 && packetY < 0;
        pendingTick = tick;
        pending = true;
    }

    /** Client thread, hurt animation: a second, packet-independent way to notice the same hit. */
    @EventListener
    public void onDamage(@NotNull DamageEvent event) {
        if (trigger.getInput() == TRIGGER_VELOCITY) {
            return;
        }

        pendingFallImpulse = false;
        pendingTick = tick;
        pending = true;
    }

    @Override
    public void onUpdate() {
        tick++;

        if (!pending) {
            return;
        }

        // The delay is measured in ticks from the tick the flag was raised. A flag raised mid-tick by
        // the hurt animation is therefore handled on the next tick, the earliest a jump can be sent.
        if (tick - pendingTick < (int) delay.getInput()) {
            return;
        }

        // Consumed here rather than after the guards: a hit that cannot be answered this tick should
        // not linger and jump a few ticks late, which is worse than not jumping at all.
        pending = false;

        if (!Utils.nullCheck()) {
            return;
        }

        if (pendingFallImpulse && ignoreFallImpulse.isToggled()) {
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastJumpAt < (long) cooldown.getInput()) {
            return;
        }

        if (Math.random() * 100.0 >= chance.getInput()) {
            return;
        }

        if (requireOpponent.isToggled() && !opponentNearby()) {
            return;
        }

        if (!canJump()) {
            return;
        }

        if (sprintAfter.isToggled() && mc.thePlayer.moveForward > 0.0F && !mc.thePlayer.isSneaking()) {
            // Before the jump, not after: the client's own jump path adds the sprint impulse only
            // while the sprint flag is already set.
            mc.thePlayer.setSprinting(true);
        }

        mc.thePlayer.jump();
        lastJumpAt = now;
    }

    private boolean canJump() {
        return mc.thePlayer.onGround
                && !mc.thePlayer.isOnLadder()
                && !mc.thePlayer.isInWater()
                && !mc.thePlayer.isInLava()
                && mc.thePlayer.ridingEntity == null;
    }

    private boolean opponentNearby() {
        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (player == mc.thePlayer || player.isDead || Utils.isTeamMate(player)) {
                continue;
            }
            if (mc.thePlayer.getDistanceToEntity(player) <= range.getInput()) {
                return true;
            }
        }
        return false;
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        pending = false;
        pendingFallImpulse = false;
    }
}
