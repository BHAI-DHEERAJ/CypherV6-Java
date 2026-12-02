package keystrokesmod.module.impl.movement;

import keystrokesmod.event.render.PreRenderPlayerEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.MoveUtil;
import keystrokesmod.utility.Utils;
import net.minecraft.client.renderer.GlStateManager;
import org.jetbrains.annotations.NotNull;

/**
 * Renders the local player with a bhop bounce. Movement is untouched.
 *
 * <p>Nothing is written to motion, position, input or the packet stream. The only hook is
 * {@code RenderPlayerEvent.Pre}, and inside it a translate/rotate on the model when — and only when
 * — the entity being drawn is {@code mc.thePlayer}. Every other player keeps their vanilla pose,
 * and the server never learns this module exists.</p>
 *
 * <p>The value is read every frame rather than stepped once per tick, because "offset should follow
 * speed" is a curve, not a state machine: translate gets a sine of the accumulated distance
 * travelled and rotate gets a smaller sine at half that frequency, which fakes the crouch-and-rise
 * of a bunny hop without ever leaving the ground physically.</p>
 *
 * <p>Two things keep it honest:</p>
 * <ul>
 *     <li><b>Only while airborne or moving</b> — standing still has no hop, so the illusion does not
 *     turn into a wobble while the player is answering a chat message.</li>
 *     <li><b>Own player only</b> — the event is filtered to {@code mc.thePlayer}, so the bounce can
 *     never appear on somebody else's model.</li>
 * </ul>
 *
 * <p>{@code RenderPlayer} is not called for the first-person view at all, so the bounce is only ever
 * seen with a third-person camera out. That is inherent to drawing a body rather than the camera, and
 * it is also why this cannot be mistaken for a movement change: the crosshair and the camera height
 * stay exactly where vanilla puts them.</p>
 */
public class BHop extends Module {
    private final SliderSetting height;
    private final SliderSetting speed;
    private final SliderSetting roll;
    private final ButtonSetting onlyAirborne;

    private double phase;
    private long lastFrame;

    public BHop() {
        super("BHop", category.movement,
                "Bops your own player model as if you were bunny hopping. Visual only, movement stays vanilla.");

        this.registerSetting(height = new SliderSetting("Height", 0.12, 0.01, 0.5, 0.01, "blocks"));
        this.registerSetting(speed = new SliderSetting("Speed", 1.0, 0.2, 5.0, 0.1, "x"));
        this.registerSetting(roll = new SliderSetting("Roll", 4.0, 0.0, 20.0, 0.5, "deg"));
        this.registerSetting(onlyAirborne = new ButtonSetting("Only airborne", false,
                "Bounce only while off the ground, which reads closer to a real bunny hop."));
    }

    @Override
    public void onDisable() {
        phase = 0.0D;
        lastFrame = 0L;
    }

    @EventListener
    public void onPreRenderPlayer(@NotNull PreRenderPlayerEvent event) {
        if (!Utils.nullCheck() || event.isCancelled()) {
            return;
        }

        // Only ever the local player: other players' bodies are not ours to bend.
        if (event.getEntity() != mc.thePlayer) {
            return;
        }

        if (onlyAirborne.isToggled() && mc.thePlayer.onGround) {
            return;
        }

        if (!MoveUtil.isMoving() && mc.thePlayer.onGround) {
            return;
        }

        // Frame delta in seconds, clamped so a lag spike does not teleport the phase.
        final long now = System.nanoTime();
        final float delta = lastFrame == 0L ? 0.05F : Math.min((now - lastFrame) / 1.0E9F, 0.1F);
        lastFrame = now;

        phase += delta * speed.getInput() * Math.PI;

        // Wrap rather than let the phase grow without bound; sine loses resolution on huge inputs.
        if (phase > Math.PI * 2.0D) {
            phase -= Math.PI * 2.0D;
        }

        final double bounce = Math.sin(phase) * height.getInput();
        final double lean = Math.sin(phase * 0.5D) * roll.getInput();

        GlStateManager.translate(0.0D, Math.abs(bounce), 0.0D);
        GlStateManager.rotate((float) lean, 0.0F, 0.0F, 1.0F);
    }
}
