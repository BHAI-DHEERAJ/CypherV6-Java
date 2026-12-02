package keystrokesmod.module.impl.client.notification;

import keystrokesmod.module.impl.client.Notifications;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SubMode;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.font.CenterMode;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.render.RRectUtils;
import org.jetbrains.annotations.NotNull;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The glass notification card.
 *
 * <p>Replaces a fixed 120x25 black box that could only ever hold one short line. Three things were
 * wrong with that shape, and each one is answered here:</p>
 *
 * <ul>
 *     <li><b>Messages were clipped, not wrapped.</b> Anything longer than the box ran off the edge
 *     and was simply lost. Text now wraps to the card's width and the card grows to fit.</li>
 *     <li><b>The stack overlapped.</b> Entries were spaced by a constant 30px while cards drew at a
 *     height their content decided, so two long messages collided. The card reports its size back and
 *     the module stacks by that.</li>
 *     <li><b>Every type looked identical.</b> An error and an info looked the same except for one
 *     letter. Each type now carries its own accent and icon, and a bar drains along the bottom edge
 *     so the remaining time is visible rather than guessed.</li>
 * </ul>
 *
 * <p>The card is drawn with the shared glass design system, so it matches the rest of the client
 * rather than being the one square black thing left on screen.</p>
 */
public class DefaultNotification extends SubMode<Notifications> implements INotification {
    /** Card width, and the point where the message wraps instead of running off the edge. */
    private static final float WIDTH = 150f;
    private static final float PADDING = 5f;
    private static final float ICON_COLUMN = 13f;
    private static final float TITLE_HEIGHT = 9f;
    private static final float LINE_HEIGHT = 9f;
    private static final float BAR_HEIGHT = 1.6f;
    private static final float MAX_TEXT_WIDTH = WIDTH - PADDING * 2f - ICON_COLUMN;

    private final ModeSetting font;

    public DefaultNotification(String name, @NotNull Notifications parent) {
        super(name, parent);
        this.registerSetting(font = new ModeSetting("Font",
                new String[]{"Minecraft", "Regular", "Product Sans", "Tenacity", "Poppins"}, 4));
    }

    private IFont getFont() {
        switch ((int) font.getInput()) {
            case 0:
                return FontManager.getMinecraft();
            case 1:
                return FontManager.regular16;
            case 2:
                return FontManager.productSans16;
            case 3:
                return FontManager.tenacity16;
            default:
            case 4:
                return FontManager.poppinsMedium16;
        }
    }

    @Override
    public float[] render(Notification notification) {
        final IFont renderer = getFont();
        final float x = (float) notification.getAnimationX().getValue();
        final float y = (float) notification.getAnimationY().getValue();
        final float alpha = notification.getAlpha();

        final List<String> lines = wrap(renderer, stripColours(notification.getMessage()));
        final float height = PADDING * 2f + TITLE_HEIGHT + lines.size() * LINE_HEIGHT + BAR_HEIGHT + 2f;

        final int accent = accentFor(notification.getType());

        // Card: the shared glass panel, so notifications match the HUD and the ClickGUI.
        Glass.card(x, y, WIDTH, height, Glass.radius(Glass.RADIUS_ROW), false);

        // Type accent down the left edge: colour is the fastest way to tell an error from an info at
        // a glance, and a full-width tint would fight the glass.
        RRectUtils.drawRound(x + 1.2f, y + 2.2f, 2f, height - 4.4f, 1f,
                new Color(withAlpha(accent, alpha), true));

        final float iconX = x + PADDING + 4.2f;
        final float iconY = y + PADDING + TITLE_HEIGHT / 2f;
        FontManager.icon20.drawString(iconFor(notification.getType()), iconX, iconY,
                CenterMode.XY, false, withAlpha(accent, alpha));

        final float textX = x + PADDING + ICON_COLUMN + 2f;
        final float titleY = y + PADDING - 1f;

        renderer.drawString(notification.getTitle(), textX, titleY, withAlpha(Glass.TEXT.getRGB(), alpha), true);

        float lineY = y + PADDING + TITLE_HEIGHT + 1f;
        for (String line : lines) {
            renderer.drawString(line, textX, lineY,
                    withAlpha(Glass.TEXT_DIM.getRGB(), alpha), false);
            lineY += LINE_HEIGHT;
        }

        // Time remaining, as a bar along the bottom edge. A notification that vanishes without
        // warning is worse than one that shows how long it has left.
        final float barY = y + height - BAR_HEIGHT - 1.4f;
        final float barWidth = WIDTH - PADDING * 2f;
        RRectUtils.drawRound(x + PADDING, barY, barWidth, BAR_HEIGHT, BAR_HEIGHT / 2f,
                new Color(withAlpha(Glass.LINE.getRGB(), alpha * 0.6f), true));

        final float remaining = 1f - notification.getProgress();
        if (remaining > 0.01f) {
            RRectUtils.drawRound(x + PADDING, barY, Math.max(BAR_HEIGHT, barWidth * remaining),
                    BAR_HEIGHT, BAR_HEIGHT / 2f, new Color(withAlpha(accent, alpha * 0.85f), true));
        }

        notification.setMeasured(WIDTH, height);
        return new float[]{WIDTH, height};
    }

    /** Type accent, taken from fixed colours rather than the theme: an error must stay red. */
    private static int accentFor(Notifications.NotificationTypes type) {
        switch (type) {
            case WARN:
                return new Color(241, 196, 15).getRGB();
            case ERROR:
                return new Color(231, 76, 60).getRGB();
            default:
                return Theme.getGradient(0, 0);
        }
    }

    /**
     * Icon glyph for the type.
     *
     * <p>These are the same three characters the icon font already uses elsewhere in the client; the
     * old code drew "R" for everything that was not INFO, which is why an error and a warning were
     * indistinguishable.</p>
     */
    private static String iconFor(Notifications.NotificationTypes type) {
        switch (type) {
            case WARN:
                return "!";
            case ERROR:
                return "x";
            default:
                return "i";
        }
    }

    /**
     * Wraps by measuring, not by character count.
     *
     * <p>A proportional font makes a character count wrong: "WWW" and "iii" are the same length and
     * nothing like the same width. Words are packed until the next one would overflow, and a single
     * word longer than the card is cut rather than allowed to run past the edge.</p>
     */
    private static List<String> wrap(@NotNull IFont font, @NotNull String text) {
        final List<String> lines = new ArrayList<>(3);
        if (text.isEmpty()) {
            return lines;
        }

        final StringBuilder current = new StringBuilder();

        for (String word : text.split(" ")) {
            final String candidate = current.length() == 0 ? word : current + " " + word;

            if (font.width(candidate) <= MAX_TEXT_WIDTH) {
                current.setLength(0);
                current.append(candidate);
                continue;
            }

            if (current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
            }

            // A single word wider than the card: hard-split it so the tail is still readable
            // instead of being clipped away.
            String rest = word;
            while (font.width(rest) > MAX_TEXT_WIDTH && rest.length() > 1) {
                int cut = rest.length();
                while (cut > 1 && font.width(rest.substring(0, cut)) > MAX_TEXT_WIDTH) {
                    cut--;
                }
                lines.add(rest.substring(0, cut));
                rest = rest.substring(cut);
            }
            current.append(rest);

            // Three lines is the cap; a notification is a glance, not a paragraph.
            if (lines.size() >= 3) {
                return lines;
            }
        }

        if (current.length() > 0 && lines.size() < 3) {
            lines.add(current.toString());
        }

        return lines;
    }

    /** Removes legacy colour codes: the vector font draws them as glyphs rather than applying them. */
    private static String stripColours(@NotNull String text) {
        final StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '\u00a7' && i + 1 < text.length()) {
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Packs an RGB with a computed alpha.
     *
     * <p>Returns an int rather than a Color because every consumer here is a packed-ARGB drawing
     * call: the font renderer and the rounded-rect primitives both take ints, and converting at each
     * call site is where the previous version went wrong.</p>
     */
    private static int withAlpha(int rgb, float alpha) {
        final int a = (int) (Math.max(0f, Math.min(1f, alpha)) * 255f);
        return (a << 24) | (rgb & 0x00FFFFFF);
    }
}
