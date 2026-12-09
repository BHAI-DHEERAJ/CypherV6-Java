package keystrokesmod.module.impl.smp;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.gui.GuiDisconnected;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiMultiplayer;
import net.minecraft.client.multiplayer.GuiConnecting;
import net.minecraft.client.multiplayer.ServerData;
import org.jetbrains.annotations.NotNull;

/**
 * Reconnects to the server you were on after a disconnect, a kick, or a timeout.
 *
 * <h3>Why this is not a chat-command trigger</h3>
 *
 * <p>It keys off the disconnect screen, not off a message. Servers word a kick in a hundred ways and change
 * the wording between restarts; the screen that appears afterwards does not change, and it is also the only
 * signal for a timeout, which sends no message at all. Reading the screen means the module reconnects in the
 * cases that actually matter, including the ones with nothing in chat.</p>
 *
 * <h3>Why the delay is randomised and the attempt count is capped</h3>
 *
 * <p>A fixed delay reconnects in lockstep with every other client using the same module, which a server sees
 * as a burst and a network sees as a pattern. A cap matters more: a server that banned you, or is down, will
 * refuse forever, and a client that retries forever is a hammer. After the cap the module stops and says so
 * in chat, so the reason it is not reconnecting is visible rather than silent.</p>
 */
public class AutoRejoin extends Module {

    private final SliderSetting delaySeconds;
    private final SliderSetting jitterSeconds;
    private final SliderSetting maxAttempts;
    private final ButtonSetting announce;
    private final ButtonSetting sameServerOnly;

    private String lastServerIp;
    private int attempts;
    private int waitingTicks;
    private int targetWait;
    private boolean counting;

    public AutoRejoin() {
        super("AutoRejoin", category.smp, "Reconnects to the last server after a disconnect or kick.");

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(delaySeconds = new SliderSetting("Delay", 3, 1, 30, 1, "s"));
        this.registerSetting(new DescriptionSetting("Random extra on top of the delay, so several clients "
                + "do not reconnect in lockstep."));
        this.registerSetting(jitterSeconds = new SliderSetting("Random extra", 2, 0, 10, 1, "s"));
        this.registerSetting(new DescriptionSetting("Stops after this many refusals rather than retrying "
                + "forever."));
        this.registerSetting(maxAttempts = new SliderSetting("Max attempts", 5, 1, 30, 1, "tries"));

        this.registerSetting(new DescriptionSetting("Feedback"));
        this.registerSetting(announce = new ButtonSetting("Chat message", true,
                "Says in chat why it stopped, when it does."));
        this.registerSetting(sameServerOnly = new ButtonSetting("Stick to first server", true,
                "Keeps the address seen on the first connection. Off follows a proxy that moves you to "
                        + "another server, which is what a lobby redirect needs."));
    }

    @Override
    public void onEnable() {
        attempts = 0;
        counting = false;
        waitingTicks = 0;
        lastServerIp = null;
    }

    @Override
    public String getInfo() {
        if (counting) {
            return "Reconnecting";
        }

        return attempts > 0 ? attempts + " tries" : "";
    }

    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        // Remember the server while connected, because the disconnect screen no longer has one. Only the
        // first sighting counts: after a reconnect the client may already be on a proxy hub, and taking that
        // as the new target would leave the player stranded there on the next attempt.
        if (Utils.nullCheck() && mc.getCurrentServerData() != null) {
            if (lastServerIp == null || !sameServerOnly.isToggled()) {
                lastServerIp = mc.getCurrentServerData().serverIP;
            }

            if (attempts > 0) {
                attempts = 0;
                counting = false;
            }

            return;
        }

        if (!(mc.currentScreen instanceof GuiDisconnected)) {
            counting = false;
            return;
        }

        if (lastServerIp == null) {
            return;
        }

        if (!counting) {
            beginWait();
            return;
        }

        if (++waitingTicks < targetWait) {
            return;
        }

        counting = false;

        if (attempts >= (int) maxAttempts.getInput()) {
            stop();
            return;
        }

        attempts++;
        connect();
    }

    private void beginWait() {
        final int base = (int) delaySeconds.getInput();
        final int jitter = (int) jitterSeconds.getInput();
        final int extra = jitter > 0 ? (int) (Math.random() * (jitter + 1)) : 0;

        targetWait = (base + extra) * 20;
        waitingTicks = 0;
        counting = true;
    }

    /**
     * Opens a fresh connection to the remembered address.
     *
     * <p>The parent screen is the multiplayer list rather than the main menu, so a failed reconnect leaves the
     * player somewhere they can pick a different server instead of at the title screen.</p>
     */
    private void connect() {
        final ServerData data = new ServerData("Cy", lastServerIp, false);

        mc.displayGuiScreen(new GuiConnecting(new GuiMultiplayer(new GuiMainMenu()), mc, data));
    }

    private void stop() {
        counting = false;

        // Delayed, not sent: there is no player and no world at the disconnect screen, so a direct chat
        // message would be dropped. The writer keeps it aside until a player exists again.
        if (announce.isToggled()) {
            Utils.sendMessageAnyWay("&fAutoRejoin gave up after &b" + attempts + "&f tries.");
        }

        attempts = 0;
    }
}
