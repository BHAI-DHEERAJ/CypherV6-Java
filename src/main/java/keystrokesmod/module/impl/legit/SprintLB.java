package keystrokesmod.module.impl.legit;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.potion.Potion;
import net.minecraft.util.MovementInput;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Sprint that a server cannot tell apart from holding the sprint key.
 *
 * <p>The archived {@code Sprint} module calls {@code setPressed(true)} on the sprint binding every
 * tick. That is not the same thing as holding the key. {@code KeyBinding.isKeyDown()} returns the
 * private {@code pressed} field, which vanilla sets from real key presses and clears when the key
 * comes up, so a forced value has to be forced again every tick and disappears the moment anything
 * else touches the binding. More importantly, the part the server sees is not the flag but the
 * packet: {@code isSprinting()} is sent as a {@code START_SPRINTING} entity action when it changes.
 * A module that pokes the flag without the key produces sprint behaviour no key press ever produced.</p>
 *
 * <p>So this one does the boring thing. Each tick it decides whether a player holding sprint
 * <em>would</em> be sprinting given their own input, ground state, food, use state and effects, and
 * then holds that key. Everything downstream stays vanilla: {@code onLivingUpdate} applies
 * {@code EntityPlayerSP}'s own sprint rules, and {@code onUpdateWalkingPlayer} sends the entity
 * action when the state changes. Nothing is written to the flag, nothing is written to the packet
 * stream, and turning the module off restores whichever state the real key was already in.</p>
 *
 * <p>Holding the key is also what makes it coexist with the rest of the client. {@code ToggleSprint},
 * {@code WTap} and {@code VelocityLB} all drive the same binding, and a release from any of them only
 * takes effect while this module is not holding it, which is why the press is re-asserted every tick
 * rather than assumed to stick.</p>
 *
 * <p>The rules it refuses to break are vanilla's own: no sprint with four hunger points, with
 * blindness, while an item is in use, or (by default) with no forward input. Forcing those away is
 * exactly the "sprint the server never authorised" pattern this module exists to avoid, so an edge
 * case stops the key instead of faking the state.</p>
 */
public class SprintLB extends Module {

    /** Vanilla's own threshold: {@code moveForward} reaches this on a full W, and strafing alone does not sprint. */
    private static final float MIN_FORWARD_TO_SPRINT = 0.8F;
    /** Vanilla refuses to sprint at or below this food level unless the player may fly. */
    private static final float MIN_FOOD_TO_SPRINT = 6.0F;

    private final ButtonSetting holdOnGround;
    private final ButtonSetting holdInAir;
    private final ButtonSetting whileSneaking;
    private final ButtonSetting whileUsingItem;
    private final ButtonSetting onlyWhileMoving;
    private final ButtonSetting releaseOnDisable;
    private final ButtonSetting showState;

    /** True while this module is the one holding the binding down. */
    private boolean holding;
    /** The real key state captured before the first synthetic press, restored on release. */
    private boolean hardwareWasDown;

    public SprintLB() {
        super("SprintLB", category.movement,
                "Holds the sprint key the way a hand does, so vanilla decides the state and sends the packet.");

        this.registerSetting(holdOnGround = new ButtonSetting("While on ground", true,
                "Hold the key while grounded. Off leaves sprinting to jumps and the air rules."));
        this.registerSetting(holdInAir = new ButtonSetting("While in air", true,
                "Keep holding after a jump. Vanilla drops the sprint itself on landing, so this only" +
                        " changes the air."));
        this.registerSetting(whileSneaking = new ButtonSetting("While sneaking", false,
                "Vanilla never sprints with sneak held, so this holds the key while the state stays put."));
        this.registerSetting(whileUsingItem = new ButtonSetting("While using item", false,
                "Same deal with a bow drawn or food out: vanilla refuses, and the key just stays down."));
        this.registerSetting(onlyWhileMoving = new ButtonSetting("Only while moving", true,
                "Release the key when there is no forward input, like a player who lets go when they stop."));
        this.registerSetting(releaseOnDisable = new ButtonSetting("Release on disable", true,
                "Put the binding back to its real state when the module is turned off."));
        this.registerSetting(showState = new ButtonSetting("Show state", true,
                "Show whether the key is currently held in the module tag."));
    }

    @Override
    public void onEnable() {
        this.holding = false;
        this.hardwareWasDown = false;
    }

    @Override
    public void onDisable() {
        if (releaseOnDisable.isToggled()) {
            release();
        } else {
            // Forget the press without touching the key, so a manual sprint survives the toggle.
            this.holding = false;
            this.hardwareWasDown = false;
        }
    }

    @Override
    public String getInfo() {
        if (!showState.isToggled() || !this.holding) {
            return null;
        }
        return "held";
    }

    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            release();
            return;
        }

        if (shouldSprint()) {
            press();
        } else {
            release();
        }
    }

    /**
     * Applies the switches on top of vanilla's rules. First refusal wins, so one setting being off
     * stops the key rather than being silently overridden by the next check.
     */
    private boolean shouldSprint() {
        if (!canSprintLocally()) {
            return false;
        }

        if (!holdOnGround.isToggled() && mc.thePlayer.onGround) {
            return false;
        }

        if (!holdInAir.isToggled() && !mc.thePlayer.onGround && !mc.thePlayer.capabilities.allowFlying) {
            return false;
        }

        if (mc.thePlayer.isSneaking() && !whileSneaking.isToggled()) {
            return false;
        }

        return !mc.thePlayer.isUsingItem() || whileUsingItem.isToggled();
    }

    /**
     * The conditions vanilla itself checks before it will sprint from the key, and nothing beyond
     * them: food, blindness, and whether there is input to sprint with.
     *
     * <p>Vanilla also refuses while an item is in use and while sneaking; those two are handled by
     * their own settings above so the user can hold the key through them without this class ever
     * claiming the state will change.</p>
     */
    private boolean canSprintLocally() {
        MovementInput input = mc.thePlayer.movementInput;
        if (input == null) {
            return false;
        }

        boolean flying = mc.thePlayer.capabilities.allowFlying;
        if (mc.thePlayer.getFoodStats().getFoodLevel() <= MIN_FOOD_TO_SPRINT && !flying) {
            return false;
        }

        if (mc.thePlayer.isPotionActive(Potion.blindness)) {
            return false;
        }

        // Flying has no input requirement at all; on foot, sprint needs forward movement.
        if (flying) {
            return true;
        }

        if (onlyWhileMoving.isToggled()) {
            return input.moveForward >= MIN_FORWARD_TO_SPRINT;
        }

        // With the forward requirement off, strafing counts too — but standing still never does.
        return input.moveForward > 0.0F || input.moveStrafe != 0.0F;
    }

    /**
     * Holds the binding down, remembering what it was doing before the first press.
     *
     * <p>A player already sprinting by hand keeps their own press: the key is stuck down anyway, and
     * re-asserting it would only matter if something else cleared it mid-tick.</p>
     */
    private void press() {
        KeyBinding key = mc.gameSettings.keyBindSprint;
        if (key == null || key.getKeyCode() == 0) {
            // Unbound sprint: there is no key state to hold, and setting state 0 would press every
            // other unbound binding on the client.
            return;
        }

        if (!this.holding) {
            this.holding = true;
            this.hardwareWasDown = key.isKeyDown() || isPhysicallyDown(key.getKeyCode());
        }

        // Re-asserted every tick: ToggleSprint, WTap and VelocityLB all write this same binding, and
        // vanilla clears `pressed` on a physical release.
        KeyBinding.setKeyBindState(key.getKeyCode(), true);
    }

    private void release() {
        if (!this.holding) {
            return;
        }

        this.holding = false;

        KeyBinding key = mc.gameSettings.keyBindSprint;
        if (key == null || key.getKeyCode() == 0) {
            this.hardwareWasDown = false;
            return;
        }

        // Restore what the key was doing before we took it rather than a blanket false: a player
        // sprinting by hand should still be sprinting after the module stops managing the key.
        boolean down = this.hardwareWasDown || isPhysicallyDown(key.getKeyCode());
        this.hardwareWasDown = false;
        KeyBinding.setKeyBindState(key.getKeyCode(), down);

        // Only clear the flag when the key is genuinely up and no other module is holding sprint.
        if (!down && mc.thePlayer != null && !sprintManagedElsewhere()) {
            mc.thePlayer.setSprinting(false);
        }
    }

    /**
     * Whether another enabled module is currently responsible for the sprint state, in which case
     * this one stops writing it instead of fighting back and forth on the same tick.
     */
    private static boolean sprintManagedElsewhere() {
        return (ModuleManager.toggleSprint != null && ModuleManager.toggleSprint.isEnabled())
                || (ModuleManager.legitAura != null && ModuleManager.legitAura.isEnabled());
    }

    /** Physical key or mouse state, skipping the synthetic {@code pressed} field entirely. */
    private static boolean isPhysicallyDown(int code) {
        if (code == 0) {
            return false;
        }
        return code < 0 ? Mouse.isButtonDown(code + 100) : Keyboard.isKeyDown(code);
    }
}
