package keystrokesmod.module.impl.render;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.render.RRectUtils;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.mixins.impl.gui.GuiNewChatAccessor;
import net.minecraft.client.gui.ChatLine;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.util.MathHelper;

import org.jetbrains.annotations.NotNull;

import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Replaces the vanilla HUD chat with a glass transcript.
 *
 * <p>The vanilla log is drawn by {@code GuiIngame#renderGameOverlay} before this class runs, so the
 * panel is painted over it and sized to cover it — the old text must never peek out from behind the
 * glass. The transcript is not scraped off the screen, it is rebuilt from {@code GuiNewChat}'s own
 * backing list, so wrapping and colour codes are exactly what the server sent.</p>
 *
 * <p>Arrival times are stamped here rather than read from {@code ChatLine}: the vanilla counter is a
 * tick counter, and using it for the fade would tie how long a line lingers to the tick rate.</p>
 */
public class HudChat extends Module {
    /**
     * How many messages are kept for scrolling.
     *
     * <p>Vanilla keeps 100; matching it means opening the chat shows the same depth of history a
     * vanilla client would, including after a long quiet period.</p>
     */
    private static final int SCROLLBACK_LINES = 100;

    private final ModeSetting style;
    private final SliderSetting xOffset;
    private final SliderSetting yOffset;
    private final SliderSetting widthSetting;
    private final SliderSetting visibleLines;
    private final SliderSetting fadeTime;
    private final ButtonSetting shadow;
    private final ButtonSetting timestamp;
    private final ButtonSetting hideWhenOpen;

    /** Newest first, so the oldest can be evicted without scanning. */
    private final Deque<Entry> entries = new ConcurrentLinkedDeque<>();

    /** Highest vanilla message counter already recorded; anything above it is new. */
    private int lastCounter = Integer.MIN_VALUE;

    private static final class Entry {
        private final String text;
        private final long millis;

        private Entry(String text, long millis) {
            this.text = text;
            this.millis = millis;
        }
    }

    public HudChat() {
        super("HudChat", category.render);

        this.registerSetting(style = new ModeSetting("Style", new String[]{"Glass", "Minimal", "Flat"}, 0,
                "Glass blurs the world behind the panel. Minimal keeps the blur but drops the plate." +
                        " Flat is a plain rounded plate with no blur pass, for low-end machines."));
        this.registerSetting(xOffset = new SliderSetting("X offset", 4.0, 0.0, 400.0, 1.0, "px"));
        this.registerSetting(yOffset = new SliderSetting("Y offset", 50.0, 0.0, 500.0, 1.0, "px from bottom"));
        this.registerSetting(widthSetting = new SliderSetting("Width", 300.0, 120.0, 600.0, 5.0, "px"));
        this.registerSetting(visibleLines = new SliderSetting("Lines", 10.0, 1.0, 30.0, 1.0));
        this.registerSetting(fadeTime = new SliderSetting("Fade", 10.0, 0.0, 60.0, 1.0,
                "seconds, 0 keeps lines on screen"));
        this.registerSetting(timestamp = new ButtonSetting("Timestamp", false,
                "Prefixes each line with the local time it arrived."));
        this.registerSetting(shadow = new ButtonSetting("Text shadow", true));
        this.registerSetting(hideWhenOpen = new ButtonSetting("Hide when chat is open", false,
                "Off by default: the open chat screen has no log of its own, so hiding this would leave" +
                        " a blank screen to type into."));
    }

    /**
     * Whether vanilla's chat log should stand down this frame.
     *
     * <p>True only when this module will actually paint. The mixin cancels vanilla's draw outright,
     * so answering "yes" while this module is skipping its own draw would leave no chat at all —
     * which is exactly the case when the module is set to hide while chat is open.</p>
     */
    public boolean isRendering() {
        return !hideWhenOpen.isToggled() || mc.currentScreen == null;
    }

    @EventListener
    public void onRender2D(@NotNull Render2DEvent event) {
        if (mc.thePlayer == null || mc.theWorld == null || mc.ingameGUI == null) {
            return;
        }

        if (hideWhenOpen.isToggled() && mc.currentScreen != null) {
            return;
        }

        final GuiNewChat chat = mc.ingameGUI.getChatGUI();
        if (chat == null) {
            return;
        }

        sync(((GuiNewChatAccessor) chat).getAllChatLines());

        final IFont font = FontManager.poppinsMedium16;
        if (font == null) {
            return;
        }

        final long now = System.currentTimeMillis();
        final long fadeMs = (long) (fadeTime.getInput() * 1000.0);

        // Opening the chat stops the fade, the way vanilla does. A log you are trying to read should
        // not fade out from under you while you read it.
        final boolean reading = mc.currentScreen instanceof GuiChat;

        // While reading, show the whole scrollback; closed, only the configured number of lines.
        final int maxLines = reading
                ? Math.min(SCROLLBACK_LINES, entries.size() < 1 ? 1 : entries.size())
                : (int) visibleLines.getInput();

        // Faded lines are NO LONGER deleted. Deleting them on a timer is exactly why there was no
        // history to scroll back through: by the time the chat was opened, everything older than the
        // fade time had already been destroyed. The list is capped by size instead (see sync), so
        // memory is still bounded without losing anything the player might want to read.
        final List<Entry> shown = new ArrayList<>(maxLines);
        int taken = 0;
        for (Entry entry : entries) {
            if (taken++ >= maxLines) {
                break;
            }
            shown.add(entry);
        }

        if (shown.isEmpty()) {
            return;
        }

        final int lineHeight = MathHelper.ceiling_double_int(font.height() + 2.0);
        final float width = (float) widthSetting.getInput();

        // Vanilla draws its log above the input box regardless of how few lines this panel shows, so
        // the plate is never shorter than that strip. Without this the vanilla lines peeked out
        // below the glass whenever "Lines" was set low.
        final int vanillaLines = 10;
        final float height = Math.max(maxLines, vanillaLines) * lineHeight + 10f;
        final float x = (float) xOffset.getInput();
        final float y = Glass.scaledHeight() - (float) yOffset.getInput() - height;

        drawPanel(x, y, width, height);

        // Ends with a reset so the timestamp's grey does not run on into the message, and with a
        // separator because the two are concatenated into one coloured run sequence below.
        final String stamp = timestamp.isToggled()
                ? "§7" + new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(now)) + "§8 > §r"
                : "";

        // The newest line sits nearest the input box in both cases. When reading, the plate is tall
        // enough for the whole scrollback, so the text starts at the same place and simply runs
        // further up inside it.
        float textY = y + 5f + (maxLines - 1) * lineHeight;

        for (Entry entry : shown) {
            int alpha = 255;
            if (fadeMs > 0 && !reading) {
                final float t = Glass.clamp(1f - (float) (now - entry.millis) / (float) fadeMs, 0f, 1f);
                alpha = (int) (255 * t);
            }

            if (alpha > 4) {
                drawColoured(font, stamp + entry.text, x + 5f, textY, width - 10f, alpha);
            }

            textY -= lineHeight;
        }
    }

    /**
     * Draws a line with its section codes applied, one coloured run at a time.
     *
     * <p>The vector font does not parse {@code §}; it draws the character. So the colour is tracked
     * here as the string is walked and each run is drawn with the colour that was in effect for it.
     * This also makes the width clipping correct, because the codes are not counted as glyphs.</p>
     */
    private void drawColoured(@NotNull IFont font, @NotNull String text, float x, float y,
                              float maxWidth, int alpha) {
        int colour = 0xECEEF4;
        boolean bold = false;

        final StringBuilder run = new StringBuilder();
        float cursor = x;

        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);

            if (c == '§' && i + 1 < text.length()) {
                // Flush what has been collected under the previous colour first.
                cursor = flush(font, run, cursor, y, colour, alpha, bold, x + maxWidth);

                final char code = Character.toLowerCase(text.charAt(++i));

                if (code == 'r') {
                    colour = 0xECEEF4;
                    bold = false;
                } else if (code == 'l') {
                    bold = true;
                } else {
                    final int mapped = minecraftColour(code);
                    if (mapped != -1) {
                        colour = mapped;
                        bold = false;
                    }
                }
                continue;
            }

            run.append(c);
        }

        flush(font, run, cursor, y, colour, alpha, bold, x + maxWidth);
    }

    /** Draws and clears the pending run, returning the new cursor position. */
    private float flush(@NotNull IFont font, @NotNull StringBuilder run, float cursor, float y,
                        int colour, int alpha, boolean bold, float limit) {
        if (run.length() == 0) {
            return cursor;
        }

        String text = run.toString();
        run.setLength(0);

        // Clip at the panel edge rather than letting a long coloured line run past it.
        final float remaining = limit - cursor;
        if (remaining <= 4f) {
            return cursor;
        }
        if (font.width(text) > remaining) {
            text = trim(font, text, remaining);
        }

        final int argb = (alpha << 24) | (colour & 0x00FFFFFF);
        font.drawString(text, cursor, y, argb, shadow.isToggled());

        // Bold is faked with a one-pixel overdraw: the vector font has no bold variant per colour.
        if (bold) {
            font.drawString(text, cursor + 0.6f, y, argb, false);
        }

        return cursor + (float) font.width(text);
    }

    /** Standard Minecraft section colours. Returns -1 for a code that is not a colour. */
    private static int minecraftColour(char code) {
        switch (code) {
            case '0': return 0x000000;
            case '1': return 0x0000AA;
            case '2': return 0x00AA00;
            case '3': return 0x00AAAA;
            case '4': return 0xAA0000;
            case '5': return 0xAA00AA;
            case '6': return 0xFFAA00;
            case '7': return 0xAAAAAA;
            case '8': return 0x555555;
            case '9': return 0x5555FF;
            case 'a': return 0x55FF55;
            case 'b': return 0x55FFFF;
            case 'c': return 0xFF5555;
            case 'd': return 0xFF55FF;
            case 'e': return 0xFFFF55;
            case 'f': return 0xFFFFFF;
            default: return -1;
        }
    }

    private void drawPanel(float x, float y, float width, float height) {
        final float radius = Glass.radius(Glass.RADIUS_PANEL);

        switch ((int) style.getInput()) {
            case 1:
                // Minimal: a hint of a plate, the world still shows through it.
                if (Glass.glassEnabled()) {
                    RRectUtils.drawRound(x, y, width, height, radius, new Color(0, 0, 0, 46));
                } else {
                    // With glass off there is no blur behind the text, and a nearly transparent plate
                    // over bright terrain is unreadable. Fall back to the same dark fill the other
                    // surfaces use rather than to nothing, which is what "minimal" would otherwise
                    // draw once the blur it depended on is gone.
                    Glass.card(x, y, width, height, radius, false);
                }
                break;

            case 2:
                // Flat: opaque enough to read against bright terrain, no blur pass.
                RRectUtils.drawRound(x, y, width, height, radius, new Color(14, 15, 20, 178));
                RRectUtils.drawRoundOutline(x, y, width, height, radius, 1.0,
                        Glass.withAlpha(Color.WHITE, 4), Glass.LINE);
                break;

            default:
                Glass.card(x, y, width, height, radius, false);
                break;
        }
    }

    /** Clips with an ellipsis instead of letting a long line run past the panel edge. */
    private String trim(@NotNull IFont font, String text, float maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }

        final float ellipsisWidth = (float) font.width("...");

        int end = text.length();
        while (end > 0 && font.width(text.substring(0, end)) + ellipsisWidth > maxWidth) {
            end--;
        }

        return text.substring(0, end) + "...";
    }

    /**
     * Copies anything newer than {@link #lastCounter} out of the vanilla list.
     *
     * <p>Watching the list size would miss every message once the list is full, because an append
     * evicts an entry and the size never changes. The per-message counter always increases, so it
     * catches appends and evictions alike.</p>
     */
    private void sync(List<ChatLine> all) {
        if (all == null || all.isEmpty()) {
            return;
        }

        // The counter restarts when the chat is cleared or the world is rejoined. Without this the
        // filter below would reject every new message forever, because they would all look older
        // than the high-water mark left over from the previous session.
        final int newestInList = all.get(0) == null ? 0 : all.get(0).getUpdatedCounter();
        if (newestInList < lastCounter) {
            lastCounter = Integer.MIN_VALUE;
        }

        final long now = System.currentTimeMillis();
        int highest = lastCounter;

        // The backing list is newest-first, so walk it backwards to record in arrival order.
        for (int i = all.size() - 1; i >= 0; i--) {
            final ChatLine line = all.get(i);
            if (line == null) {
                continue;
            }

            final int counter = line.getUpdatedCounter();
            if (counter <= lastCounter) {
                continue;
            }

            if (line.getChatComponent() != null) {
                // Formatted, not unformatted: getUnformattedText() strips every section code, which
                // is why the custom chat had no colours at all. The codes are carried through and
                // drawn per-segment below.
                final String text = line.getChatComponent().getFormattedText();
                if (text != null && !text.trim().isEmpty()) {
                    entries.addFirst(new Entry(text, now));
                }
            }

            highest = Math.max(highest, counter);
        }

        if (highest != lastCounter) {
            lastCounter = highest;
        }

        // Hard cap so a chat flood cannot pin memory. This is the only place entries are dropped
        // now, which is what keeps the history intact while the panel is closed.
        while (entries.size() > SCROLLBACK_LINES) {
            entries.pollLast();
        }
    }
}
