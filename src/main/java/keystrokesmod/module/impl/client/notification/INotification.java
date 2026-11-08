package keystrokesmod.module.impl.client.notification;

/**
 * A way of drawing notifications.
 *
 * <p>Takes the entry itself rather than the module's inner class, so a render mode can read the
 * measured size and the per-entry timing without reaching back into the module that owns the list.</p>
 */
public interface INotification {

    /**
     * Draws one notification and reports the size it needs.
     *
     * <p>The size is returned rather than computed separately by the layout, because the only thing
     * that knows how tall a card is with its text wrapped is the code that wrapped it. Two sources
     * of truth here caused the original overlap: the stack spaced entries by a constant while the
     * cards drew at whatever height their text needed.</p>
     */
    float[] render(Notification notification);
}
