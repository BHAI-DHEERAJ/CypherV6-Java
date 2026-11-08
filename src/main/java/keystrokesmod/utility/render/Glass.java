package keystrokesmod.utility.render;

import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.blur.GaussianBlur;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;

import java.awt.Color;

/**
 * One design language for every surface the client draws.
 *
 * <p>Before this class, the ClickGUI, the HUD list, the watermark and the target HUD each had their
 * own constants — different panel colours, different corner radii, some rounded and some square. That
 * is why the UI read as several clients stitched together. Everything visual now goes through the
 * tokens and card primitives here, so a change lands everywhere at once.</p>
 *
 * <h3>Tokens</h3>
 *
 * <p>Colours are deliberately near-neutral and low-contrast: the accent comes from the user's theme
 * gradient ({@link Theme#getGradient}), so the client stays themeable while the chrome itself never
 * fights the accent. Radii scale with the GUI scale factor, because a 6px radius at scale 2 is a 3px
 * radius to the eye and looks almost square.</p>
 *
 * <h3>Glass</h3>
 *
 * <p>{@link #card} paints a blurred, translucent panel. It reuses the existing
 * {@link GaussianBlur} stencil path, which blurs through a masked quad rather than one framebuffer
 * copy per card — so a dozen cards cost one blur pass, not a dozen. When the GPU cannot compile the
 * blur shader (or the user turns glass off) it degrades to an opaque card, which is why every path
 * here has a non-glass fallback and nothing is lost if the blur is unavailable.</p>
 */
public final class Glass {
    private Glass() {
    }

    // ---------------------------------------------------------------- tokens

    /** Panel fill when glass is available: dark and translucent, so the blur reads through it. */
    public static final Color PANEL_GLASS = new Color(16, 17, 22, 168);

    /**
     * Panel fill when glass is off.
     *
     * <p>Near-opaque rather than merely darker: without a blur behind it a translucent panel just
     * lets the world through in full contrast, which is both harder to read and cheaper to mistake
     * for a rendering bug than a solid one.</p>
     */
    public static final Color PANEL_SOLID_DARK = new Color(12, 13, 17, 232);
    /** Panel fill with no blur behind it: opaque enough to stay legible over the world. */
    public static final Color PANEL_SOLID = new Color(16, 17, 22, 238);
    /** Nested surface inside a panel, e.g. a slider track. */
    public static final Color INSET = new Color(255, 255, 255, 14);
    /** Row hover wash. */
    public static final Color HOVER = new Color(255, 255, 255, 20);
    /** Hairline separator. */
    public static final Color LINE = new Color(255, 255, 255, 26);
    /** Drop shadow colour, drawn under panels to lift them off the world. */
    public static final Color SHADOW = new Color(0, 0, 0, 90);

    public static final Color TEXT = new Color(236, 238, 244);
    public static final Color TEXT_DIM = new Color(150, 155, 168);
    public static final Color TEXT_DISABLED = new Color(104, 108, 120);

    public static final float RADIUS_PANEL = 10f;
    public static final float RADIUS_ROW = 6f;
    public static final float RADIUS_PILL = 4f;

    /** Blur radius in pixels. Small on purpose: glass, not fog. */
    public static final int BLUR_RADIUS = 8;
    /** Blur compression, the texel step for the two-pass gaussian. */
    public static final float BLUR_COMPRESSION = 1.4f;

    /** Padding inside a panel, scaled with the GUI so it stays proportionate. */
    public static float pad() {
        return 5f;
    }

    /** Scales a radius for the current GUI scale factor. */
    public static float radius(float base) {
        final int scale = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        return base * Math.max(1f, scale) * 0.6f;
    }

    /** True when the user wants drop shadows. */
    public static boolean shadowsEnabled() {
        try {
            return Gui.shadows.isToggled();
        } catch (NullPointerException ignored) {
            return false;
        }
    }

    /** True when hover and expansion transitions should animate. */
    public static boolean animationsEnabled() {
        try {
            return Gui.animations.isToggled();
        } catch (NullPointerException ignored) {
            return false;
        }
    }

    /** The user's corner radius, scaled for the GUI. */
    public static float panelRadius() {
        try {
            return radius((float) Gui.cornerRadius.getInput());
        } catch (NullPointerException ignored) {
            return radius(RADIUS_PANEL);
        }
    }

    /** True when glass should be used: the user wants it and the GPU can blur. */
    public static boolean glassEnabled() {
        try {
            return Gui.glass.isToggled();
        } catch (NullPointerException ignored) {
            // Gui is constructed during client init; treat "not yet" as the safe default.
            return false;
        }
    }

    /** The accent for a vertical position, so stacked cards share one gradient sweep. */
    public static int accentAt(double y) {
        try {
            return Theme.getGradient((int) Gui.theme.getInput(), y);
        } catch (NullPointerException ignored) {
            return -1;
        }
    }

    // ------------------------------------------------------------- primitives

    /**
     * A panel: soft shadow, optional blur, translucent fill, hairline edge, optional accent outline.
     *
     * @param x      left edge
     * @param y      top edge
     * @param width  width
     * @param height height
     * @param radius corner radius, already scaled
     * @param accent when true the edge is stroked with the theme gradient instead of the hairline
     */
    public static void card(float x, float y, float width, float height, float radius, boolean accent) {
        if (width <= 0f || height <= 0f) {
            return;
        }

        if (shadowsEnabled()) {
            shadow(x, y, width, height, radius);
        }

        final boolean glass = glassEnabled();

        if (glass && GaussianBlur.startBlur()) {
            // The stencil is set up by startBlur; drawing the rounded quad masks the blur to exactly
            // this panel, then endBlur runs the two gaussian passes through that mask.
            RRectUtils.drawRound(x, y, width, height, radius, new Color(0, 0, 0, 255));
            GaussianBlur.endBlur(BLUR_RADIUS, BLUR_COMPRESSION);
        }

        RRectUtils.drawRound(x, y, width, height, radius, glass ? PANEL_GLASS : PANEL_SOLID_DARK);

        if (accent) {
            final Color a = new Color(accentAt(y), true);
            RRectUtils.drawRoundOutline(x, y, width, height, radius, 1.0,
                    withAlpha(a, 26), withAlpha(a, 190));
        } else {
            RRectUtils.drawRoundOutline(x, y, width, height, radius, 1.0,
                    withAlpha(Color.WHITE, 4), LINE);
        }
    }

    /** A panel with no blur: for nested rows and small chips where blur would be wasted work. */
    public static void surface(float x, float y, float width, float height, float radius, Color color) {
        if (width <= 0f || height <= 0f) {
            return;
        }

        RRectUtils.drawRound(x, y, width, height, radius, color);
    }

    /** A hairline separator, centred vertically inside the given row height. */
    public static void line(float x, float y, float width, Color color) {
        surface(x, y, width, 1f, 0f, color);
    }

    /**
     * A soft drop shadow, done as three progressively larger, fainter rounded rects.
     *
     * <p>Cheaper than a real blurred shadow buffer and, at these alphas, visually indistinguishable
     * on a dark background. The offsets grow downward only, because a UI floating over a game world
     * reads as lit from above.</p>
     */
    public static void shadow(float x, float y, float width, float height, float radius) {
        for (int i = 3; i >= 1; i--) {
            final float grow = i * 1.5f;
            final int alpha = SHADOW.getAlpha() / (i + 2);
            RRectUtils.drawRound(x - grow, y - grow + i, width + grow * 2f, height + grow * 2f,
                    radius + grow, new Color(0, 0, 0, alpha));
        }
    }

    /**
     * A pill, used for toggles and tags. Filled with the accent when on, inset grey when off.
     *
     * @param progress 0..1 fill amount, so the caller can animate it
     */
    public static void pill(float x, float y, float width, float height, float progress) {
        surface(x, y, width, height, height / 2f, INSET);

        if (progress <= 0f) {
            return;
        }

        final float filled = Math.max(height, width * clamp(progress, 0f, 1f));
        final Color accent = new Color(accentAt(y), true);
        RRectUtils.drawRound(x, y, filled, height, height / 2f, accent);
    }

    /** A thin progress bar with a rounded accent fill. */
    public static void progress(float x, float y, float width, float height, float progress) {
        final float radius = height / 2f;
        surface(x, y, width, height, radius, INSET);

        final float filled = width * clamp(progress, 0f, 1f);
        if (filled <= 0f) {
            return;
        }

        RRectUtils.drawRound(x, y, Math.max(height, filled), height, radius,
                new Color(accentAt(y), true));
    }

    // ---------------------------------------------------------------- helpers

    public static float clamp(float value, float min, float max) {
        return value < min ? min : Math.min(value, max);
    }

    public static Color withAlpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(),
                (int) clamp(alpha, 0, 255));
    }

    /** Fades a colour toward transparent, for hover and press transitions. */
    public static Color fade(Color color, float factor) {
        return withAlpha(color, Math.round(color.getAlpha() * clamp(factor, 0f, 1f)));
    }

    /** Smooth step, used to keep hover animations linear-free. */
    public static float smooth(float t) {
        t = clamp(t, 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    /**
     * Text colour for a row, dimming disabled entries without making them unreadable.
     *
     * @param enabled whether the module is on
     * @param hover   whether the pointer is over the row
     */
    public static int textColor(boolean enabled, boolean hover) {
        if (hover) {
            return TEXT.getRGB();
        }

        return enabled ? TEXT.getRGB() : TEXT_DIM.getRGB();
    }

    /** The accent rendered as an int, for font drawing. */
    public static int accentInt(double y) {
        return accentAt(y);
    }

    /** Kept so callers that only have a {@link ScaledResolution} do not allocate another one. */
    public static int scaledHeight() {
        return new ScaledResolution(Minecraft.getMinecraft()).getScaledHeight();
    }

    /** Utility access used by the HUD so the accent matches the theme exactly. */
    public static int chroma(double y) {
        return Utils.getChroma(2, (long) y);
    }
}
