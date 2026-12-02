package keystrokesmod.module.impl.movement;

import keystrokesmod.event.player.MoveEvent;
import keystrokesmod.event.player.PreMoveEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import org.jetbrains.annotations.NotNull;

/**
 * Walks through solid blocks.
 *
 * <p>1.8.9 makes this awkward on purpose. {@code noClip} is a plain public field on {@code Entity},
 * and {@code moveEntity} honours it by moving the box without testing collision at all — but
 * {@code EntityPlayer.onUpdate} opens with {@code this.noClip = this.isSpectator()} on every tick, so
 * a value set once and forgotten is gone before movement is ever considered. The usable window is
 * the one that reset leaves open: raise the flag after {@code onUpdate} has cleared it, and before
 * {@code moveEntity} reads it.</p>
 *
 * <p>{@link PreMoveEvent} is posted at the head of {@code moveEntityWithHeading}, which sits exactly
 * in that window — every movement branch in that method calls {@code moveFlying} and then
 * {@code moveEntity}, so the hook is upstream of both. Raising the flag there gives one tick of
 * genuine collision-free movement, using vanilla's own code path: the client integrates the position
 * it will send, no packet is rewritten, and nothing is teleported. The flag is dropped again on
 * disable, and the next vanilla tick would drop it anyway.</p>
 *
 * <p>Gravity is left alone on purpose. {@code noClip} only skips collision — the motion maths, the
 * drag and the fall are all unchanged — so walking into a wall phases while walking off a ledge still
 * drops, and falling into the void still kills. {@code Gravity} exists only to turn that drop into a
 * hold, which is the one setting that makes this behave like a fly module, and it is off by default
 * so turning this on does not silently become one.</p>
 *
 * <p>{@code Vclip} is the honest fallback for servers where the movement path itself is not worth
 * touching: it teleports the player vertically by a set number of blocks, once per invocation. It
 * does not pretend to be undetectable — a vertical jump through a floor is visible in the packet
 * stream by construction — but it is deterministic, and it is the only mode here that does not
 * depend on a tick-order assumption holding on the server's side.</p>
 */
public class Phase extends Module {

    private static final int MODE_SOLID = 0;
    private static final int MODE_VCLIP = 1;

    private final ModeSetting mode;
    private final SliderSetting clipDistance;
    private final ButtonSetting gravity;
    private final ButtonSetting stopOnDisable;
    private final ButtonSetting showState;

    public Phase() {
        super("Phase", category.movement,
                "Walks through solid blocks by moving without collision, or teleports straight up with Vclip.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Solid", "Vclip"}, MODE_SOLID,
                "Solid disables collision for the tick movement happens, using vanilla's own noClip" +
                        " path. Vclip teleports up a fixed distance instead."));
        this.registerSetting(clipDistance = new SliderSetting("Clip distance", 2.0, 0.5, 8.0, 0.5,
                "blocks moved per Vclip.", () -> mode.getInput() == MODE_VCLIP));
        this.registerSetting(gravity = new ButtonSetting("Gravity", true,
                "Off holds height while phasing. On keeps the fall, so this stays a phase and not a fly."));
        this.registerSetting(stopOnDisable = new ButtonSetting("Stop when disabled", true,
                "Kill horizontal motion on disable rather than carrying the last tick into the wall."));
        this.registerSetting(showState = new ButtonSetting("Show state", true,
                "Show whether collision is currently off in the module tag."));
    }

    @Override
    public void onEnable() {
        if (!Utils.nullCheck()) {
            return;
        }

        if (mode.getInput() == MODE_VCLIP) {
            // One teleport per enable. Repeating it every tick would be a vertical fly, not a clip.
            mc.thePlayer.setPosition(mc.thePlayer.posX,
                    mc.thePlayer.posY + clipDistance.getInput(), mc.thePlayer.posZ);
        }
    }

    @Override
    public void onDisable() {
        if (Utils.nullCheck()) {
            mc.thePlayer.noClip = false;
        }

        if (stopOnDisable.isToggled() && mc.thePlayer != null) {
            MoveUtil.stop();
        }
    }

    @Override
    public String getInfo() {
        if (!showState.isToggled() || !solid() || !Utils.nullCheck() || !mc.thePlayer.noClip) {
            return null;
        }
        return "phasing";
    }

    private boolean solid() {
        return mode.getInput() == MODE_SOLID;
    }

    /**
     * Raised at the head of {@code moveEntityWithHeading}: after the per-tick reset in
     * {@code onUpdate}, before {@code moveEntity} consults the flag. The ordering is the mechanism.
     */
    @EventListener
    public void onPreMove(@NotNull PreMoveEvent event) {
        if (!canPhase()) {
            return;
        }

        mc.thePlayer.noClip = true;

        if (!gravity.isToggled()) {
            // Cancel the fall without adding lift: the drag below would otherwise drift downwards.
            mc.thePlayer.motionY = 0.0D;
        }
    }

    /**
     * Re-asserts the flag on the movement path itself.
     *
     * <p>{@code moveEntityWithHeading} is not the only caller of {@code moveEntity} — a jump, a
     * knock-back or a riding update can arrive through another route — so the flag is set where the
     * displacement is applied as well. Between the two hooks, every move the player makes on foot in
     * a tick sees it.</p>
     */
    @EventListener
    public void onMove(@NotNull MoveEvent event) {
        if (!canPhase()) {
            return;
        }

        mc.thePlayer.noClip = true;

        if (!gravity.isToggled()) {
            mc.thePlayer.motionY = 0.0D;
        }
    }

    /**
     * Catches the ticks where neither movement hook fires.
     *
     * <p>Both of the hooks above live on the movement path, so a player standing perfectly still
     * inside a wall — no input, no motion — never reaches either one, and the vanilla reset would
     * quietly put collision back on. This tick is cheap and closes that gap.</p>
     */
    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!canPhase()) {
            return;
        }

        mc.thePlayer.noClip = true;

        if (!gravity.isToggled()) {
            mc.thePlayer.motionY = 0.0D;
        }
    }

    /** Shared guard: one place for the null, screen and mode checks the three hooks all need. */
    private boolean canPhase() {
        if (!solid() || !Utils.nullCheck() || mc.currentScreen != null) {
            return false;
        }
        return !mc.thePlayer.isSpectator() && !mc.thePlayer.isDead && mc.thePlayer.deathTime == 0;
    }
}
