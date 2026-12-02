package keystrokesmod.module.impl.client.notification;

import keystrokesmod.module.impl.client.Notifications;
import keystrokesmod.utility.render.AnimationUtils;
import org.jetbrains.annotations.NotNull;

/**
 * One notification on screen.
 *
 * <p>Lives outside {@code Notifications} because the render mode needs it and the module should not
 * have to be aware of how a notification is drawn. Timing is kept here and derived from a start
 * timestamp rather than a countdown object: a countdown that only advances when it is ticked drifts
 * when the frame rate drops, and a notification that lingers twice as long as configured is a bug
 * players notice.</p>
 *
 * <p>Position is animated, and the animation is owned by the entry rather than by a parallel list —
 * an index-based list breaks the moment an entry is removed from the middle, because the entries
 * after it keep animating toward the index they no longer have.</p>
 *
 * <p>{@code slot} is the index this entry currently occupies, written by the module each frame. It
 * is a field rather than a constructor argument for exactly that reason.</p>
 */
public class Notification {
    private final Notifications.NotificationTypes type;
    private final String title;
    private final String message;
    private final long createdAt;
    private final long durationMs;
    private final long totalLifetimeMs;

    private final AnimationUtils animationX;
    private final AnimationUtils animationY;

    /** Where this entry sits in the stack, 0 at the bottom. Updated every frame. */
    private int slot;

    /** True once the dismissal has started, so the slide-out plays exactly once. */
    private boolean dismissing;

    /** Cached measured height, so the layout and the draw agree on the same number. */
    private float measuredHeight = -1f;
    private float measuredWidth = -1f;

    public Notification(@NotNull Notifications.NotificationTypes type, @NotNull String title,
                        @NotNull String message, long durationMs, double startX, double startY) {
        this.type = type;
        this.title = title;
        this.message = message;
        this.createdAt = System.currentTimeMillis();
        this.durationMs = durationMs;
        // A little longer than the visible time so the slide-out is not cut off mid-motion.
        this.totalLifetimeMs = durationMs + 260L;

        this.animationX = new AnimationUtils(startX);
        this.animationY = new AnimationUtils(startY);
    }

    public Notifications.NotificationTypes getType() {
        return type;
    }

    public String getTitle() {
        return title;
    }

    public String getMessage() {
        return message;
    }

    public AnimationUtils getAnimationX() {
        return animationX;
    }

    public AnimationUtils getAnimationY() {
        return animationY;
    }

    public int getSlot() {
        return slot;
    }

    public void setSlot(int slot) {
        this.slot = slot;
    }

    public boolean isDismissing() {
        return dismissing;
    }

    public void setDismissing(boolean dismissing) {
        this.dismissing = dismissing;
    }

    /** 0 at arrival, 1 at expiry. Used for the draining progress bar. */
    public float getProgress() {
        return Math.min(1f, (float) (System.currentTimeMillis() - createdAt) / (float) durationMs);
    }

    public long getRemainingMs() {
        return Math.max(0L, durationMs - (System.currentTimeMillis() - createdAt));
    }

    /** True once it has been on screen for its whole lifetime, including the slide-out. */
    public boolean isExpired() {
        return System.currentTimeMillis() - createdAt >= totalLifetimeMs;
    }

    /**
     * Fade at the very end of the lifetime.
     *
     * <p>Without it the card snaps from fully opaque to gone the instant the timer runs out, which
     * reads as a glitch rather than a dismissal.</p>
     */
    public float getAlpha() {
        final long elapsed = System.currentTimeMillis() - createdAt;
        final long fadeStart = totalLifetimeMs - 200L;
        if (elapsed <= fadeStart) {
            return 1f;
        }
        return Math.max(0f, 1f - (float) (elapsed - fadeStart) / 200f);
    }

    public void setMeasured(float width, float height) {
        this.measuredWidth = width;
        this.measuredHeight = height;
    }

    public float getMeasuredWidth() {
        return measuredWidth;
    }

    public float getMeasuredHeight() {
        return measuredHeight;
    }
}
