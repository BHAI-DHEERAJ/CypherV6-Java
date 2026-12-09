package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.gui.GuiGameOver;
import net.minecraft.network.play.client.C16PacketClientStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Clicks the respawn button for you, after a short wait.
 *
 * <h3>Why it sends the packet instead of pressing the button</h3>
 *
 * <p>{@code GuiGameOver} is only a screen; what actually respawns the player is
 * {@code C16PacketClientStatus(PERFORM_RESPAWN)} going to the server. Vanilla sends it from the button's
 * handler, and pressing that button from code means reaching into a screen's button list, which breaks the
 * moment a server replaces the death screen with its own. The packet is the same one either way and is what
 * the server is waiting for, so the module sends it directly and closes the screen itself.</p>
 *
 * <h3>Why the wait is configurable</h3>
 *
 * <p>A server that shows a respawn countdown is telling the player to wait; respawning instantly skips
 * whatever it is about to do — a spectator camera, a kill feed, a scoreboard update — and on some servers
 * respawning early desyncs the death screen so the player is stuck at it. The default is short because
 * most servers do not care, but the setting exists for the ones that do.</p>
 */
public class AutoRespawn extends Module {

    private final SliderSetting delay;
    private final SliderSetting giveUpAfter;

    private int waited;

    public AutoRespawn() {
        super("AutoRespawn", category.smp, "Sends the respawn packet when the death screen appears.");

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(delay = new SliderSetting("Delay", 10, 0, 100, 1, "ticks"));
        this.registerSetting(new DescriptionSetting("Stops trying if the server never puts you back in the "
                + "world."));
        this.registerSetting(giveUpAfter = new SliderSetting("Give up after", 200, 40, 600, 20, "ticks"));
    }

    @Override
    public void onEnable() {
        waited = 0;
    }

    @Override
    public String getInfo() {
        return mc != null && mc.currentScreen instanceof GuiGameOver ? "Dead" : "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        final boolean dead = mc.thePlayer.getHealth() <= 0.0F || mc.currentScreen instanceof GuiGameOver;

        if (!dead) {
            waited = 0;
            return;
        }

        waited++;

        if (waited < (int) delay.getInput()) {
            return;
        }

        if (waited > (int) giveUpAfter.getInput()) {
            return;
        }

        // Posted on the network thread's queue, which is what the game does with its own outgoing packets.
        mc.getNetHandler().addToSendQueue(
                new C16PacketClientStatus(C16PacketClientStatus.EnumState.PERFORM_RESPAWN));

        if (mc.currentScreen instanceof GuiGameOver) {
            mc.displayGuiScreen(null);
        }

        waited = 0;
    }
}
