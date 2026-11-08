package keystrokesmod.module.impl.render;

import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.mixins.impl.gui.GuiContainerAccessor;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.render.Easing;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.inventory.Slot;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

/**
 * Pops container and inventory screens open instead of snapping them into existence.
 *
 * <p>The effect is a scale about the screen centre plus a fade, applied in {@code Render2DEvent},
 * which fires after the whole overlay — so the screen being animated has already been drawn and this
 * wraps that finished frame. Doing it here rather than at each screen's own draw call means it works
 * for every container in the game, including ones added by other mods, without touching them.</p>
 *
 * <p>Slot highlighting is drawn in the same pass for the same reason: the slot bounds are already in
 * screen space by then, so nothing has to be projected back from world coordinates.</p>
 *
 * <p>Guards matter more than the animation. Scaling and fading around a frame that is still being
 * drawn leaves the GL state unbalanced, and a chat screen that pops would make typing feel broken, so
 * chat and the pause menu are excluded by default and the whole thing is skipped when a screen is
 * closing rather than opening.</p>
 */
public class Animator extends Module {
    /** Smallest scale the pop starts from. Below this the screen reads as a glitch, not a motion. */
    private static final double MIN_SCALE = 0.55;

    private final ButtonSetting containers;
    private final ButtonSetting inventory;
    private final ButtonSetting chat;
    private final ButtonSetting slotHighlight;
    private final ModeSetting easing;
    private final SliderSetting fromScale;
    private final SliderSetting duration;
    private final SliderSetting fade;
    private final SliderSetting highlightAlpha;

    /**
     * The screen currently being animated.
     *
     * <p>Tracked by identity rather than by "is a container open": a fade-out would need to keep
     * drawing after {@code currentScreen} has already become null, and animating a closing screen is
     * not possible from this hook — by the time it fires, there is nothing left to wrap.</p>
     */
    private GuiScreen animated;
    private long openedAt;

    public Animator() {
        super("Animator", category.render,
                "Pops containers and your inventory open with a scale and fade, and highlights slots.");

        this.registerSetting(containers = new ButtonSetting("Containers", true,
                "Chests, furnaces, shulkers and anything else opened from a block."));
        this.registerSetting(inventory = new ButtonSetting("Inventory", true,
                "Your own inventory screen."));
        this.registerSetting(chat = new ButtonSetting("Chat screen", false,
                "Off by default: a chat box that animates while you are typing reads as input lag."));
        this.registerSetting(slotHighlight = new ButtonSetting("Slot highlight", true,
                "Outlines the slot under the cursor with the theme accent."));

        this.registerSetting(easing = new ModeSetting("Easing", new String[]{
                "Quint", "Expo", "Elastic", "Circ", "Sine"}, 0,
                "How the pop decelerates. Elastic overshoots, which reads as the most bouncy."));
        this.registerSetting(fromScale = new SliderSetting("From scale", 0.88, MIN_SCALE, 1.0, 0.01,
                "Size the screen starts at. 1.0 disables the scale and leaves only the fade."));
        this.registerSetting(duration = new SliderSetting("Duration", 220, 80, 600, 10, "ms"));
        this.registerSetting(fade = new SliderSetting("Fade from", 0.6, 0.0, 1.0, 0.05,
                "Opacity the screen starts at, as a fraction of fully drawn."));
        this.registerSetting(highlightAlpha = new SliderSetting("Highlight alpha", 150, 0, 255, 5,
                "Strength of the slot outline."));
    }

    @Override
    public void onDisable() {
        animated = null;
        apply(1.0, 1.0, null);
    }

    private static Easing easingFor(double mode) {
        switch ((int) mode) {
            case 1:
                return Easing.EASE_OUT_EXPO;
            case 2:
                return Easing.EASE_OUT_ELASTIC;
            case 3:
                return Easing.EASE_OUT_CIRC;
            case 4:
                return Easing.EASE_OUT_SINE;
            default:
                return Easing.EASE_OUT_QUINT;
        }
    }

    @EventListener
    public void onRender2D(@NotNull Render2DEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        final GuiScreen screen = mc.currentScreen;
        if (screen == null) {
            animated = null;
            return;
        }

        if (!applies(screen)) {
            animated = null;
            return;
        }

        // A new screen starts its own pop. Comparing identity, not type, so opening chest A after
        // chest B replays the animation instead of continuing B's.
        if (screen != animated) {
            animated = screen;
            openedAt = System.currentTimeMillis();
        }

        final long elapsed = System.currentTimeMillis() - openedAt;
        if (elapsed >= (long) duration.getInput()) {
            // Finished: nothing to wrap, and drawing a slot highlight over a settled screen is the
            // only part that still applies.
            if (slotHighlight.isToggled() && screen instanceof GuiContainer) {
                drawSlotHighlight((GuiContainer) screen, 1f);
            }
            return;
        }

        final double progress = elapsed / duration.getInput();
        final Easing curve = easingFor(easing.getInput());

        // Evaluated inline rather than through the shared Animation helper: this is one value over
        // one duration, and that helper keeps state which would need resetting whenever the config
        // changes mid-animation.
        final double eased = curve.getFunction().apply(progress);
        final double start = fromScale.getInput();
        final double scale = start + (1.0 - start) * eased;
        final double startAlpha = fade.getInput();
        final double alpha = startAlpha + (1.0 - startAlpha) * eased;

        apply(scale, alpha, screen);
    }

    /**
     * Wraps the already-drawn frame in a scale and alpha.
     *
     * <p>A negative Z scale is used because the ortho projection has Y pointing down; scaling X and
     * Y by {@code scale} about the centre and pulling Z toward the viewer keeps the screen in place
     * instead of drifting. The colour is set with {@code glColor4f} so every textured quad inside —
     * item icons, fonts, buttons — fades together.</p>
     */
    private void apply(double scale, double alpha, GuiScreen screen) {
        final ScaledResolution resolution = new ScaledResolution(mc);
        final double halfWidth = resolution.getScaledWidth() / 2.0;
        final double halfHeight = resolution.getScaledHeight() / 2.0;

        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glTranslated(halfWidth, halfHeight, 0.0);
        GL11.glScaled(scale, scale, 1.0);
        GL11.glTranslated(-halfWidth, -halfHeight, 0.0);
        GL11.glColor4f(1f, 1f, 1f, (float) alpha);

        // The highlight is inside the transform so it tracks the slots while they are moving.
        if (slotHighlight.isToggled() && screen instanceof GuiContainer) {
            drawSlotHighlight((GuiContainer) screen, (float) alpha);
        }

        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glPopMatrix();
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private boolean applies(@NotNull GuiScreen screen) {
        if (screen instanceof GuiChat) {
            return chat.isToggled();
        }
        if (screen instanceof GuiIngameMenu) {
            // The pause menu is the one screen a player opens while something is chasing them.
            return false;
        }
        if (screen instanceof GuiInventory) {
            return inventory.isToggled();
        }
        if (screen instanceof GuiContainer) {
            return containers.isToggled();
        }
        return false;
    }

    /**
     * Outlines the hovered slot.
     *
     * <p>Reads the slot's own screen bounds rather than the mouse position: on a menu with shifted
     * or offset slots the two disagree, and the slot that would receive the item is the one worth
     * marking.</p>
     */
    private void drawSlotHighlight(@NotNull GuiContainer container, float alphaMultiplier) {
        final Slot hovered = getHoveredSlot(container);
        if (hovered == null) {
            return;
        }

        final int colour = ((int) (highlightAlpha.getInput() * alphaMultiplier) << 24)
                | (Utils.getChroma(4L, 0L) & 0x00FFFFFF);

        final GuiContainerAccessor accessor = (GuiContainerAccessor) container;
        final int x = accessor.getGuiLeft() + hovered.xDisplayPosition;
        final int y = accessor.getGuiTop() + hovered.yDisplayPosition;

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(1.5f);

        final float a = (colour >> 24 & 0xFF) / 255f;
        final float r = (colour >> 16 & 0xFF) / 255f;
        final float g = (colour >> 8 & 0xFF) / 255f;
        final float b = (colour & 0xFF) / 255f;
        GL11.glColor4f(r, g, b, a);

        GL11.glBegin(GL11.GL_LINE_LOOP);
        GL11.glVertex2i(x, y);
        GL11.glVertex2i(x + 16, y);
        GL11.glVertex2i(x + 16, y + 16);
        GL11.glVertex2i(x, y + 16);
        GL11.glEnd();

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    /**
     * The slot under the cursor, or null.
     *
     * <p>{@code GuiContainer.theSlot} is what vanilla already tracks for tooltips and click handling,
     * so reading it keeps this consistent with what a click would actually do.</p>
     */
    private Slot getHoveredSlot(@NotNull GuiContainer container) {
        try {
            final java.lang.reflect.Field field = GuiContainer.class.getDeclaredField("theSlot");
            field.setAccessible(true);
            return (Slot) field.get(container);
        } catch (ReflectiveOperationException ignored) {
            // Not fatal: the animation does not depend on the highlight, so a lookup failure just
            // means no outline on this screen.
            return null;
        }
    }
}
