package keystrokesmod.module.impl.combat;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.potion.Potion;
import org.jetbrains.annotations.NotNull;

import java.util.function.Supplier;

/**
 * Turns ordinary hits into critical hits.
 *
 * <p>Vanilla only crits when the attacker is genuinely falling: {@code fallDistance > 0},
 * not on the ground, not on a ladder, not in a liquid, not riding, and not blind. Two behaviours
 * cover the two ways a player normally misses that window:</p>
 *
 * <ul>
 *     <li><b>Auto jump</b> — attack while standing and the module jumps, so the <i>next</i> hit is
 *     falling even if the player never jumps themselves.</li>
 *     <li><b>Wait for crit</b> — attack before the fall has started and the module holds the hit
 *     (cancelling {@link AttackEntityEvent}) and replays it on the first tick that satisfies the
 *     crit condition, or after {@code Max wait} ms so a hit is never eaten.</li>
 * </ul>
 *
 * <p>The replay goes through {@link Utils#attackEntityNoSwing} rather than a raw controller call:
 * the click that was cancelled has already swung on the client, so replaying with a second swing
 * would send two animations for one hit. {@code AttackEntityEvent} is the gate because every attack
 * path — the player's mouse and every aura in this client — passes through
 * {@code PlayerControllerMP.attackEntity}, which is where that event is posted.</p>
 */
public class Critz extends Module {
    private static final int MODE_AUTO = 0;
    private static final int MODE_JUMP = 1;
    private static final int MODE_WAIT = 2;

    private static final int PRESET_LEGIT = 0;
    private static final int PRESET_BALANCED = 1;
    private static final int PRESET_RAGE = 2;
    private static final int PRESET_CUSTOM = 3;

    private final ModeSetting mode;
    private final ModeSetting preset;
    private final ButtonSetting advanced;

    private final SliderSetting chance;
    private final SliderSetting maxWait;
    private final SliderSetting range;
    private final ButtonSetting playersOnly;
    private final ButtonSetting sprintReset;
    private final ButtonSetting hudSize;

    private final SliderSetting minFall;
    private final ButtonSetting onlyGroundJump;
    private final ButtonSetting ignoreLiquids;

    private Entity pending;
    private long pendingAt;
    /** True only for the synthetic replay, so the module never cancels its own attack. */
    private boolean replaying;

    public Critz() {
        super("Critz", category.combat,
                "Makes your hits crits: jumps into the falling window and holds a hit until it will crit.");

        this.registerSetting(preset = new ModeSetting("Preset", new String[]{"Legit", "Balanced", "Rage", "Custom"}, 0,
                "One-knob setup. Legit waits briefly and jumps normally; Rage holds longer and accepts more" +
                        " reach. Custom leaves every value alone."));
        this.registerSetting(advanced = new ButtonSetting("Advanced", false,
                "Reveal the fine-grained settings. Leave it off and the preset is all you need."));

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Auto", "Jump only", "Wait only"}, MODE_AUTO,
                "Auto: jump on a grounded hit and hold it until falling. Jump only: just jump, swing now." +
                        " Wait only: never jump, just hold the hit for the fall you already started."));
        this.registerSetting(chance = new SliderSetting("Chance", 100, 0, 100, 5,
                "How often the module interferes, in percent. 100 means every eligible hit."));
        this.registerSetting(maxWait = new SliderSetting("Max wait", 350, 100, 1000, 25,
                "Longest a held hit waits for the crit window before it is released anyway, in ms."));
        this.registerSetting(range = new SliderSetting("Range", 4.0, 2.0, 6.0, 0.5,
                "Only hold hits on targets inside this distance, in blocks."));
        this.registerSetting(playersOnly = new ButtonSetting("Players only", true,
                "Ignore mobs. Turn off to crit farm animals too."));
        this.registerSetting(sprintReset = new ButtonSetting("Sprint reset", false,
                "Drop the sprint flag on the replayed hit. Vanilla crits while sprinting, but some" +
                        " servers move the knockback window; this is the fallback if crits feel weak."));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Show the module state (READY / WAIT / CRIT) in the HUD entry."));

        this.registerSetting(minFall = new SliderSetting("Min fall", 0.0, 0.0, 1.0, 0.05,
                "Blocks of fall distance required before a hit counts as crittable. Raise it if you" +
                        " want a wider margin than vanilla asks for."));
        this.registerSetting(onlyGroundJump = new ButtonSetting("Jump only on ground", true,
                "Do not inject a jump while already airborne."));
        this.registerSetting(ignoreLiquids = new ButtonSetting("Ignore liquids", true,
                "Do not queue or jump while standing in water or lava, where a crit is impossible."));

        gate(chance, maxWait, range, playersOnly, sprintReset, minFall, onlyGroundJump, ignoreLiquids);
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
            maxWait.setValue(350);
            range.setValue(4.0);
            playersOnly.setEnabled(true);
            sprintReset.setEnabled(false);
            minFall.setValue(0.0);
            onlyGroundJump.setEnabled(true);
            ignoreLiquids.setEnabled(true);
        } else if (selected == 1) {
            chance.setValue(100);
            maxWait.setValue(500);
            range.setValue(5.0);
            playersOnly.setEnabled(true);
            sprintReset.setEnabled(false);
            minFall.setValue(0.0);
            onlyGroundJump.setEnabled(true);
            ignoreLiquids.setEnabled(true);
        } else if (selected == 2) {
            chance.setValue(100);
            maxWait.setValue(800);
            range.setValue(6.0);
            playersOnly.setEnabled(false);
            sprintReset.setEnabled(true);
            minFall.setValue(0.0);
            onlyGroundJump.setEnabled(false);
            ignoreLiquids.setEnabled(false);
        }
    }

    @Override
    public void onEnable() {
        pending = null;
        replaying = false;
    }

    @Override
    public void onDisable() {
        pending = null;
        replaying = false;
    }

    @Override
    public void onUpdate() {
        if (!Utils.nullCheck() || pending == null) {
            return;
        }

        final long now = System.currentTimeMillis();
        final Entity target = pending;

        if (!isEligible(target)) {
            pending = null;
            return;
        }

        if (canCrit() || now - pendingAt >= maxWait.getInput()) {
            pending = null;
            replay(target);
        }
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled()) {
            return "";
        }
        if (pending != null) {
            return "WAIT";
        }
        return canCrit() ? "CRIT" : "READY";
    }

    @EventListener
    public void onAttack(@NotNull AttackEntityEvent event) {
        if (replaying || !Utils.nullCheck()) {
            return;
        }

        final Entity target = event.getTarget();
        if (!isEligible(target)) {
            return;
        }

        // Already falling: this hit crits on its own. Only the sprint reset (if enabled) has anything
        // left to do, and that is done on the tick before the replay for queued hits, not here.
        if (canCrit()) {
            return;
        }

        // A held hit is already waiting. Dropping the extra click keeps Max wait honest: without
        // this, holding the mouse would reset the timer every tick and the hit would never release.
        if (pending != null) {
            event.cancel();
            return;
        }

        if (Math.random() * 100.0 >= chance.getInput()) {
            return;
        }

        if (ignoreLiquids.isToggled() && (mc.thePlayer.isInWater() || mc.thePlayer.isInLava())) {
            return;
        }

        if (mode.getInput() != MODE_WAIT) {
            tryJump();
        }

        if (mode.getInput() == MODE_JUMP) {
            // Jump only: let the swing through now. The jump sets up the *next* hit.
            return;
        }

        pending = target;
        pendingAt = System.currentTimeMillis();
        event.cancel();
    }

    /**
     * Vanilla's crit predicate, plus the optional minimum fall.
     *
     * <p>Kept in one place so the HUD, the gate and the replay all agree on what "crittable" means.
     * If they ever disagreed, the module would hold a hit and then replay it in the same non-crit
     * state, which is the worst of both.</p>
     */
    private boolean canCrit() {
        if (!Utils.nullCheck()) {
            return false;
        }

        return mc.thePlayer.fallDistance > 0.0F
                && mc.thePlayer.fallDistance >= minFall.getInput()
                && !mc.thePlayer.onGround
                && !mc.thePlayer.isOnLadder()
                && !mc.thePlayer.isInWater()
                && !mc.thePlayer.isInLava()
                && mc.thePlayer.ridingEntity == null
                && !mc.thePlayer.isPotionActive(Potion.blindness);
    }

    private boolean isEligible(Entity target) {
        if (target == null || target == mc.thePlayer || target.isDead) {
            return false;
        }
        if (!(target instanceof EntityLivingBase)) {
            return false;
        }
        if (playersOnly.isToggled() && !(target instanceof EntityPlayer)) {
            return false;
        }
        return mc.thePlayer.getDistanceToEntity(target) <= range.getInput();
    }

    private void tryJump() {
        if (onlyGroundJump.isToggled() && !mc.thePlayer.onGround) {
            return;
        }
        if (!mc.thePlayer.onGround || mc.thePlayer.isOnLadder() || mc.thePlayer.isInWater() || mc.thePlayer.isInLava()) {
            return;
        }
        mc.thePlayer.jump();
    }

    /**
     * Sends the held attack without a second swing.
     *
     * <p>{@code replaying} is the guard that makes this terminate: the replay re-enters
     * {@link AttackEntityEvent}, and without the flag the module would cancel its own attack and
     * queue it again forever.</p>
     */
    private void replay(Entity target) {
        if (sprintReset.isToggled()) {
            mc.thePlayer.setSprinting(false);
        }

        replaying = true;
        try {
            Utils.attackEntityNoSwing(target);
        } finally {
            replaying = false;
        }
    }
}
