package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.interact.moveable.Moveable;
import keystrokesmod.utility.interact.moveable.MoveableManager;
import keystrokesmod.utility.render.Glass;
import keystrokesmod.utility.render.RRectUtils;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * A curved scoreboard and an inventory book indicator.
 *
 * <p>Both exist for the same reason: information the client already had, shown in the wrong place.
 * Vanilla draws the sidebar as a flat black slab in vanilla's font, so it matches nothing else on
 * screen; this redraws it as a glass card in the client font with the theme's accent. The book chip
 * answers "am I carrying a book" without opening the inventory, which on a practice server is the
 * difference between noticing and not.</p>
 *
 * <p>Vanilla's sidebar is suppressed by an injection in {@code MixinGuiIngame}, and only while this
 * module is enabled — switching it off has to give the vanilla one back, not nothing.</p>
 */
public class HudLB extends Module implements Moveable {
    private static final int SCOREBOARD_SLOT = 1;

    /** Vanilla caps the sidebar at 15 rows; drawing more would invent room the server never sent. */
    private static final int MAX_ROWS = 15;

    /**
     * Default margin for the book chip when nothing above it was drawn.
     *
     * <p>Kept well below the usual FPS and ping readouts so the chip does not sit under the HUD
     * when the scoreboard is hidden, and above them so it is not clipped at the screen edge.</p>
     */
    private static final float FALLBACK_TOP = 64f;

    private final ButtonSetting scoreboard;
    private final ModeSetting scoreboardStyle;
    private final ButtonSetting numbers;
    private final ButtonSetting uppercaseTitle;
    private final SliderSetting scoreboardScale;
    private final ButtonSetting vanillaPlacement;
    private final SliderSetting vanillaGap;
    private final SliderSetting vanillaMargin;
    private final SliderSetting xOffset;
    private final SliderSetting yOffset;

    private final ButtonSetting bookIndicator;
    private final ModeSetting bookPlacement;
    private final ButtonSetting bookName;
    private final ButtonSetting bookCount;

    private int posX = 4;
    private int posY = 4;

    private int minX, minY, maxX, maxY;

    /** Bottom edge of the last scoreboard drawn, so the book chip can hang under it. */
    private float scoreboardBottom = FALLBACK_TOP;

    /** One sidebar entry: the formatted line, and the score vanilla would show beside it. */
    private static final class Row {
        private final String text;
        private final int score;

        private Row(String text, int score) {
            this.text = text;
            this.score = score;
        }
    }

    public HudLB() {
        super("HudLB", category.render,
                "Curved scoreboard in the client font, plus a chip that flags a book in your inventory.");

        this.registerSetting(scoreboard = new ButtonSetting("Scoreboard", true,
                "Redraws the sidebar as a curved glass card instead of vanilla's flat slab."));
        this.registerSetting(scoreboardStyle = new ModeSetting("Style", new String[]{"Glass", "Flat", "Minimal"}, 0,
                "Glass blurs the world behind it. Flat is a solid card with no blur pass. Minimal" +
                        " keeps only the outline and the text."));
        this.registerSetting(numbers = new ButtonSetting("Numbers", true,
                "Shows each row's score, right-aligned the way vanilla does."));
        this.registerSetting(uppercaseTitle = new ButtonSetting("Uppercase title", true,
                "Server titles are often lowercase; this only affects the header."));
        this.registerSetting(scoreboardScale = new SliderSetting("Scale", 1.0, 0.6, 1.6, 0.05));
        // Placed where vanilla puts it by default: the same right edge, the same height up, the
        // same width driven by the longest line. Only the font and the corners differ, which is the
        // point of the module.
        this.registerSetting(vanillaPlacement = new ButtonSetting("Vanilla position", true,
                "Right-align against the same edge and height vanilla uses, sized to its content."));
        // No unit argument in these constructors: the 7th parameter is the tooltip and the 8th is
        // the visibility check, so the order matters.
        this.registerSetting(vanillaGap = new SliderSetting("Right gap", 2, 0, 40, 1,
                "Vanilla's own margin from the right edge is 2.", () -> vanillaPlacement.isToggled()));
        this.registerSetting(vanillaMargin = new SliderSetting("Top gap", 2, 0, 40, 1,
                "Vanilla starts 2px below the top edge.", () -> vanillaPlacement.isToggled()));
        this.registerSetting(xOffset = new SliderSetting("X", 4.0, 0.0, 400.0, 1.0, "px",
                () -> !vanillaPlacement.isToggled()));
        this.registerSetting(yOffset = new SliderSetting("Y", 4.0, 0.0, 400.0, 1.0, "px",
                () -> !vanillaPlacement.isToggled()));

        this.registerSetting(bookIndicator = new ButtonSetting("Book indicator", true,
                "Shows a curved chip with the icon and name of a book you are carrying."));
        this.registerSetting(bookPlacement = new ModeSetting("Book position",
                new String[]{"Under scoreboard", "Above hotbar", "Top left"}, 0,
                "Under scoreboard keeps the two panels together. Above hotbar pins the chip to the" +
                        " bottom of the screen, which is where the eye already is mid-fight."));
        this.registerSetting(bookName = new ButtonSetting("Book name", true,
                "Shows the item's own name, so a written book reads as its title."));
        this.registerSetting(bookCount = new ButtonSetting("Count", true,
                "Adds x2 when you are carrying more than one."));
    }

    @Override
    public void onEnable() {
        MoveableManager.register(this);
    }

    @Override
    public void onDisable() {
        MoveableManager.unregister(this);
    }

    /**
     * Whether the sidebar should be hidden from vanilla.
     *
     * <p>Both switches matter: the mixin cancels vanilla's draw, so it has to stay out of the way if
     * either the module or just the scoreboard part is off, otherwise the sidebar would vanish with
     * nothing drawn in its place.</p>
     */
    public boolean isScoreboardToggled() {
        return scoreboard.isToggled();
    }

    // ------------------------------------------------------------------ rendering

    @EventListener
    public void onRender2D(@NotNull Render2DEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        int left = Integer.MAX_VALUE;
        int top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE;
        int bottom = Integer.MIN_VALUE;

        if (scoreboard.isToggled()) {
            final int[] bounds = drawScoreboard();
            if (bounds != null) {
                left = bounds[0];
                top = bounds[1];
                right = bounds[2];
                bottom = bounds[3];
            }
        }

        if (bookIndicator.isToggled()) {
            final int[] bounds = drawBook();
            if (bounds != null) {
                left = Math.min(left, bounds[0]);
                top = Math.min(top, bounds[1]);
                right = Math.max(right, bounds[2]);
                bottom = Math.max(bottom, bounds[3]);
            }
        }

        if (right > left) {
            minX = left;
            minY = top;
            maxX = right;
            maxY = bottom;
        }
    }

    /**
     * Paints the sidebar and reports what it painted, or null when there is no sidebar.
     *
     * <p>Rows come from the scoreboard directly rather than {@code Utils.getSidebarLines}, because
     * that helper flattens everything to plain strings and drops the team colours that make a server
     * sidebar readable. Formatting each row in place keeps them.</p>
     */
    @Nullable
    private int[] drawScoreboard() {
        final Scoreboard board = mc.theWorld.getScoreboard();
        if (board == null) {
            return null;
        }

        final ScoreObjective objective = board.getObjectiveInDisplaySlot(SCOREBOARD_SLOT);
        if (objective == null) {
            return null;
        }

        final List<Row> rows = readRows(board, objective);
        final String title = uppercaseTitle.isToggled()
                ? objective.getDisplayName().toUpperCase()
                : objective.getDisplayName();

        final IFont font = FontManager.poppinsMedium16;
        final float scale = (float) scoreboardScale.getInput();

        float widest = measure(font, title);
        for (Row row : rows) {
            widest = Math.max(widest, measure(font, row.text));
        }
        if (numbers.isToggled()) {
            // Room for the widest score plus a gutter, so the numbers never crowd the names.
            widest += 14f;
        }
        widest *= scale;

        final float pad = 5f * scale;
        final float lineHeight = (float) (font.height() + 1.0) * scale;
        final float headerHeight = lineHeight + 4f * scale;

        // Vanilla's height formula: three rows minimum, nine maximum, at nine pixels a row plus
        // the title. Reproducing it here is what keeps the panel the same size as the one it
        // replaces, so nothing on screen shifts when the module is toggled.
        final int vanillaRows = Math.max(3, Math.min(rows.size() + 1, 9));
        final float vanillaHeight = (float) vanillaRows * 9f + 1f;

        final float boxWidth = widest + pad * 2f;
        final float boxHeight = vanillaPlacement.isToggled()
                ? Math.max(vanillaHeight, headerHeight + rows.size() * lineHeight + pad)
                : headerHeight + rows.size() * lineHeight + pad;

        final float x;
        final float y;
        if (vanillaPlacement.isToggled()) {
            final float margin = (float) vanillaGap.getInput();
            x = new ScaledResolution(mc).getScaledWidth() - boxWidth - margin;
            y = (float) vanillaMargin.getInput();
        } else {
            x = (float) xOffset.getInput();
            y = (float) yOffset.getInput();
        }

        drawPanel(x, y, boxWidth, boxHeight);

        final float textX = x + pad;
        float textY = y + pad * 0.6f;

        font.drawString(title, textX, textY, Glass.TEXT.getRGB(), true);

        // A theme hairline instead of a second background colour: it separates the header from the
        // rows without doubling the palette.
        final int accent = Theme.getGradient((int) Gui.theme.getInput(), 0);
        RRectUtils.drawRound(textX, y + headerHeight - 1f, boxWidth - pad * 2f, 1f, 0.5f,
                Glass.withAlpha(new Color(accent), 150));

        textY = y + headerHeight + 1f;

        int index = 0;
        for (Row row : rows) {
            // Every other row gets a faint band, which is what makes a long sidebar scannable.
            if (index % 2 == 1) {
                RRectUtils.drawRound(textX - 2f, textY - 1f, boxWidth - pad * 2f + 4f, lineHeight,
                        Glass.radius(Glass.RADIUS_ROW), Glass.HOVER);
            }

            font.drawString(row.text, textX, textY, Glass.TEXT.getRGB(), true);

            if (numbers.isToggled()) {
                final String value = String.valueOf(row.score);
                final float valueX = x + boxWidth - pad - measure(font, value) * scale;
                font.drawString(value, valueX, textY, Glass.TEXT_DIM.getRGB(), true);
            }

            textY += lineHeight;
            index++;
        }

        scoreboardBottom = y + boxHeight;

        return new int[]{(int) x, (int) y, (int) (x + boxWidth), (int) (y + boxHeight)};
    }

    private List<Row> readRows(@NotNull Scoreboard board, @NotNull ScoreObjective objective) {
        final List<Row> rows = new ArrayList<>(MAX_ROWS);

        final Collection<Score> sorted = board.getSortedScores(objective);
        int taken = 0;

        for (Score score : sorted) {
            if (taken++ >= MAX_ROWS) {
                break;
            }

            final String playerName = score.getPlayerName();
            if (playerName == null || playerName.startsWith("#")) {
                // "#" rows are server-side counters for health and team size, not lines of text.
                continue;
            }

            final ScorePlayerTeam team = board.getPlayersTeam(playerName);
            rows.add(new Row(ScorePlayerTeam.formatPlayerName(team, playerName), score.getScorePoints()));
        }

        return rows;
    }

    /**
     * Draws the book chip, if a book is carried.
     *
     * <p>Scanned every frame rather than cached: 36 reference compares is nothing, and a cache would
     * go stale the moment a plugin hands over a book without a change the client notices.</p>
     */
    @Nullable
    private int[] drawBook() {
        final ItemStack book = findBook();
        if (book == null) {
            return null;
        }

        final IFont font = FontManager.poppinsMedium16;
        final String label = bookName.isToggled() ? stripCodes(book.getDisplayName()) : "Book";

        String countText = "";
        if (bookCount.isToggled()) {
            final int total = countBooks();
            if (total > 1) {
                countText = " x" + total;
            }
        }

        final String text = label + countText;

        final float pad = 4f;
        final float icon = 16f;
        final float width = pad * 2f + icon + 4f + measure(font, text);
        final float height = 20f;

        final float x;
        final float y;

        switch ((int) bookPlacement.getInput()) {
            case 1: // Above hotbar
                x = (new ScaledResolution(mc).getScaledWidth() - width) / 2f;
                y = Glass.scaledHeight() - 60f;
                break;
            case 2: // Top left
                x = (float) xOffset.getInput();
                y = (float) yOffset.getInput();
                break;
            default: // Under scoreboard
                x = (float) xOffset.getInput();
                y = scoreboardBottom + 4f;
                break;
        }

        Glass.card(x, y, width, height, Glass.radius(Glass.RADIUS_ROW), false);

        // Accent nub on the left edge marks it as ours without needing a label.
        final int accent = Theme.getGradient((int) Gui.theme.getInput(), 0);
        RRectUtils.drawRound(x + 1.5f, y + 3f, 2f, height - 6f, 1f, new Color(accent));

        RenderUtils.renderItemIcon(x + pad, y + 2, book);

        font.drawString(text, x + pad + icon + 4f, y + (height - (float) font.height()) / 2f + 1f,
                Glass.TEXT.getRGB(), true);

        return new int[]{(int) x, (int) y, (int) (x + width), (int) (y + height)};
    }

    private void drawPanel(float x, float y, float width, float height) {
        final float radius = Glass.radius(Glass.RADIUS_PANEL);

        switch ((int) scoreboardStyle.getInput()) {
            case 1: // Flat
                RRectUtils.drawRound(x, y, width, height, radius, new Color(14, 15, 20, 180));
                RRectUtils.drawRoundOutline(x, y, width, height, radius, 1.0,
                        Glass.withAlpha(Color.WHITE, 4), Glass.LINE);
                break;

            case 2: // Minimal
                RRectUtils.drawRoundOutline(x, y, width, height, radius, 1.0,
                        Glass.withAlpha(Color.WHITE, 4), Glass.withAlpha(Color.WHITE, 40));
                break;

            default: // Glass
                Glass.card(x, y, width, height, radius, true);
                break;
        }
    }

    /**
     * Width of a line with formatting codes removed.
     *
     * <p>The vector font measures the codes as glyphs, so measuring a formatted line directly
     * overstates it and the panel comes out wider than its text. Stripping first is exact enough:
     * no line ends up narrower than what is drawn.</p>
     */
    private static float measure(@NotNull IFont font, String text) {
        return (float) font.width(stripCodes(text));
    }

    private static String stripCodes(@Nullable String text) {
        if (text == null || text.indexOf('§') < 0) {
            return text == null ? "" : text;
        }

        final StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '§') {
                i++; // skip the code character too
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static @Nullable ItemStack findBook() {
        if (mc.thePlayer == null) {
            return null;
        }
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (isBook(stack)) {
                return stack;
            }
        }
        return null;
    }

    private static int countBooks() {
        int count = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (isBook(stack)) {
                count += stack.stackSize;
            }
        }
        return count;
    }

    private static boolean isBook(@Nullable ItemStack stack) {
        return stack != null && (stack.getItem() == Items.writable_book
                || stack.getItem() == Items.written_book
                || stack.getItem() == Items.book);
    }

    // ------------------------------------------------------------------ Moveable

    @Override
    public void render() {
        // Painting happens on Render2D; the drag handler only needs the bounds below.
    }

    @Override
    public int getMinX() {
        return minX;
    }

    @Override
    public int getMaxX() {
        return maxX;
    }

    @Override
    public int getMinY() {
        return minY;
    }

    @Override
    public int getMaxY() {
        return maxY;
    }

    @Override
    public void moveX(int amount) {
        posX += amount;
        xOffset.setValue(Math.max(0.0, xOffset.getInput() + amount));
    }

    @Override
    public void moveY(int amount) {
        posY += amount;
        yOffset.setValue(Math.max(0.0, yOffset.getInput() + amount));
        // The chip follows the scoreboard, so dragging the panel has to move the chip's anchor
        // too or it would snap back to where the panel used to end.
        scoreboardBottom += amount;
    }
}
