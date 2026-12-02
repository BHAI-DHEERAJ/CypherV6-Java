package keystrokesmod.module.impl.client;

import keystrokesmod.Client;
import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.client.notification.DefaultNotification;
import keystrokesmod.module.impl.client.notification.INotification;
import keystrokesmod.module.impl.client.notification.Notification;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeValue;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.gui.ScaledResolution;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * On-screen notifications.
 *
 * <p>The old implementation had a few problems that compounded into the thing players actually
 * noticed — cards sitting on top of each other. It spaced entries by a hardcoded 30 pixels while the
 * card itself was a fixed 25 pixels and its text could overflow it, so any message longer than the
 * box pushed into its neighbour. It also removed entries by index while iterating, which is what
 * makes a stack jump when the middle one expires, and it created the animation for each entry from
 * the list size at the moment it was added, so a removal left every later entry animating toward a
 * slot it no longer had.</p>
 *
 * <p>This version keeps the list ordered and lets each entry own its own animation. Every frame the
 * stack is laid out from the bottom up using the height each card reported last frame, so cards of
 * different sizes stack without touching. Expiry is checked in one pass and removal happens in a
 * second, which avoids the index-shifting bug entirely.</p>
 *
 * <p>Notifications can also be sent from any thread. Chat-based features post from the netty thread,
 * and the original list was a plain {@code ArrayList} shared across both, which is a concurrent
 * modification waiting for the right timing.</p>
 */
public class Notifications extends Module {
    private static final float MARGIN = 4f;
    private static final float GAP = 3f;

    public static ModeValue mode;
    public static ButtonSetting chatNoti;
    public static ButtonSetting moduleToggled;

    /** Entries waiting to be laid out. Written from any thread, drained on render. */
    private static final ConcurrentLinkedDeque<Notification> PENDING = new ConcurrentLinkedDeque<>();

    /** Entries currently on screen, bottom of the stack first. Render thread only. */
    private static final List<Notification> SHOWN = new ArrayList<>();

    private final SliderSetting maxOnScreen;
    private final SliderSetting duration;
    private final ButtonSetting progressBar;

    public Notifications() {
        super("Notifications", category.trash,
                "Shows a glass card when something happens, with a bar for the time left.");

        this.registerSetting(mode = new ModeValue("Mode", this)
                .add(new DefaultNotification("Default", this)));

        this.registerSetting(chatNoti = new ButtonSetting("Show in chat", false,
                "Sends notifications to chat instead of drawing them."));
        this.registerSetting(moduleToggled = new ButtonSetting("Module toggled", true,
                "Notify when a module is switched on or off."));
        this.registerSetting(maxOnScreen = new SliderSetting("Max on screen", 5, 1, 12, 1,
                "Oldest is dismissed early when this is reached."));
        this.registerSetting(duration = new SliderSetting("Duration", 3000, 500, 10000, 100,
                "How long a card stays, in ms."));
        this.registerSetting(progressBar = new ButtonSetting("Time bar", true,
                "Drains a bar along the bottom edge to show the time left."));
    }

    @Override
    public void onDisable() {
        PENDING.clear();
        SHOWN.clear();
    }

    public boolean isProgressBar() {
        return progressBar.isToggled();
    }

    // ------------------------------------------------------------------ sending

    public static void sendNotification(NotificationTypes notificationType, String message) {
        sendNotification(notificationType, message, -1L);
    }

    /**
     * Queues a notification.
     *
     * <p>Safe to call from the netty thread: it only appends to a concurrent queue and returns.
     * An explicit duration of -1 means "use the configured one", so callers that care can override
     * it without reading a setting from the wrong thread.</p>
     */
    public static void sendNotification(NotificationTypes notificationType, String message, long duration) {
        if (ModuleManager.notifications == null || !ModuleManager.notifications.isEnabled()) {
            return;
        }

        if (chatNoti.isToggled()) {
            final String colour = notificationType == NotificationTypes.INFO ? "&b"
                    : notificationType == NotificationTypes.WARN ? "&e" : "&c";
            Utils.sendMessage("&7[&f" + colour + notificationType + "&7]&r " + message);
            return;
        }

        final long life = duration > 0
                ? duration
                : (long) ModuleManager.notifications.duration.getInput();

        final String title = splitTitle(message);
        final String body = splitBody(message);

        final ScaledResolution resolution = new ScaledResolution(mc);
        // Starts off the right edge and slides in; the y is a placeholder the layout replaces.
        PENDING.add(new Notification(notificationType, title, body, life,
                resolution.getScaledWidth() + 10, resolution.getScaledHeight() - 30));
    }

    /**
     * A leading "Name:" or "Name " block becomes the card title.
     *
     * <p>Module toggles read as "KillAura enabled", which is far easier to scan with the subject on
     * its own line and the state underneath than as one run of text.</p>
     */
    private static String splitTitle(String message) {
        final int space = message.indexOf(' ');
        if (space > 0 && space <= 18) {
            return message.substring(0, space);
        }
        return "";
    }

    private static String splitBody(String message) {
        final String title = splitTitle(message);
        if (title.isEmpty()) {
            return message;
        }
        final String rest = message.substring(title.length()).trim();
        return rest.isEmpty() ? message : rest;
    }

    // ------------------------------------------------------------------ rendering

    @EventListener
    public void onRender2D(Render2DEvent event) {
        if (!isEnabled() || mc.thePlayer == null) {
            return;
        }

        drainPending();
        final INotification renderer = (INotification) mode.getSelected();
        final ScaledResolution resolution = new ScaledResolution(mc);

        final float screenWidth = resolution.getScaledWidth();
        final float screenHeight = resolution.getScaledHeight();

        // Expired entries are collected first and removed after, so nothing shifts mid-loop.
        Notification toRemove = null;

        float bottom = screenHeight - MARGIN;

        for (Notification notification : SHOWN) {
            if (notification.isExpired()) {
                toRemove = notification;
                continue;
            }

            // Dismissal starts before expiry so the slide-out has time to play, and a short
            // remaining time is what triggers it.
            if (!notification.isDismissing() && notification.getRemainingMs() < 140L) {
                notification.setDismissing(true);
            }

            // Size comes from the previous frame's render. On the very first frame it is unknown,
            // so a sensible minimum is used and the layout settles on frame two — invisible at any
            // normal frame rate, and far better than guessing a constant that later turns out wrong.
            final float width = notification.getMeasuredWidth() > 0f ? notification.getMeasuredWidth() : 150f;
            final float height = notification.getMeasuredHeight() > 0f ? notification.getMeasuredHeight() : 24f;

            // Cards are right-aligned, so the target is the left edge that puts the right edge at
            // the margin.
            final float targetX = notification.isDismissing()
                    ? screenWidth + 10
                    : screenWidth - MARGIN - width;

            notification.getAnimationX().setAnimation(targetX, 18);
            notification.getAnimationY().setAnimation(bottom - height, 20);

            final float[] size = renderer.render(notification);
            notification.setMeasured(size[0], size[1]);

            // Move up by what was actually drawn, so the gap is real spacing rather than a constant
            // that only happens to be right for one card height.
            bottom -= size[1] + GAP;
        }

        if (toRemove != null) {
            SHOWN.remove(toRemove);
        }
    }

    /** Moves queued entries onto the screen, enforcing the on-screen cap by dismissing the oldest. */
    private void drainPending() {
        while (!PENDING.isEmpty()) {
            final Notification next = PENDING.poll();
            if (next == null) {
                break;
            }

            if (SHOWN.size() >= (int) maxOnScreen.getInput()) {
                // Over the cap: dismiss the oldest early rather than dropping the new one, so a
                // burst of events cannot silently swallow the most recent and most relevant message.
                final Notification oldest = SHOWN.get(0);
                oldest.setDismissing(true);
                SHOWN.remove(oldest);
            }

            SHOWN.add(next);
        }
    }

    public enum NotificationTypes {
        INFO,
        WARN,
        ERROR
    }
}
