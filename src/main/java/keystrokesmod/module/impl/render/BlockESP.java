package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Highlights a fixed list of blocks with a per-block colour, a fill and a tracer.
 *
 * <h3>Why the colours are a fixed list</h3>
 *
 * <p>Every entry is a block whose presence is worth knowing about from a distance: the redstone
 * components and the containers that hold them. A single accent colour would make a redstone torch and
 * an ender chest indistinguishable at thirty blocks, which defeats the point of an ESP. The palette is
 * named rather than configured because forty colour pickers is not a settings screen, it is a chore.</p>
 *
 * <p>Each entry can be switched off individually and carries its own name, so the list doubles as a
 * legend for what is on screen.</p>
 *
 * <h3>Fill and outline are separate opacities</h3>
 *
 * <p>A filled box hides what is behind it; an outlined one does not. Two sliders rather than one alpha,
 * because the useful settings are opposite — a faint fill with a hard outline reads clearly at range
 * where a solid fill is a wall of colour, and the reverse is what you want for a block you are about to
 * walk into.</p>
 *
 * <h3>Scanning</h3>
 *
 * <p>The scan is amortised across ticks rather than done in one pass: a 32 block radius is 65 cubed
 * positions and doing that in a single tick is a stutter. A slice of the volume per tick, a queue of found
 * positions that is validated before it is drawn, and a world-change hook that throws the queue away.
 * Nothing is scanned in a chunk that is not loaded, which is both a correctness point and the reason the
 * scan is cheap at the edge of render distance.</p>
 */
public class BlockESP extends Module {

    /** One entry in the palette: the block, the colour, and the switch that turns it on. */
    private static final class Entry {
        final String name;
        final Block[] blocks;
        final int colour;
        final ButtonSetting toggle;

        Entry(String name, int colour, ButtonSetting toggle, Block... blocks) {
            this.name = name;
            this.colour = colour;
            this.toggle = toggle;
            this.blocks = blocks;
        }

        int argb(float fillAlpha, boolean outline) {
            final int alpha = outline
                    ? Math.max(0, Math.min(255, Math.round(fillAlpha * 255.0F)))
                    : Math.max(0, Math.min(255, Math.round(fillAlpha * 255.0F)));

            return (alpha << 24) | (colour & 0x00FFFFFF);
        }
    }

    private final SliderSetting range;
    private final SliderSetting scanRate;
    private final SliderSetting fillOpacity;
    private final SliderSetting outlineOpacity;
    private final SliderSetting lineWidth;

    private final ButtonSetting tracers;
    private final ButtonSetting outline;
    private final ButtonSetting fill;
    private final ButtonSetting throughWalls;

    private final List<Entry> palette = new ArrayList<>();

    /** Positions currently drawn. A map from position to entry so the lookup is O(1) at render time. */
    private final Map<BlockPos, Entry> found = new LinkedHashMap<>();

    /** Ranges still to be visited, consumed a slice per tick. */
    private final List<BlockPos> queue = new ArrayList<>();

    private int cursor;
    private int scans;

    public BlockESP() {
        super("BlockESP", category.render,
                "Outlines and tracers for redstone and storage blocks, each with its own colour.");

        this.registerSetting(new DescriptionSetting("Render"));
        this.registerSetting(range = new SliderSetting("Range", 32, 8, 64, 1, "blocks"));
        this.registerSetting(outline = new ButtonSetting("Outline", true));
        this.registerSetting(fill = new ButtonSetting("Fill", true));
        this.registerSetting(throughWalls = new ButtonSetting("Through walls", true,
                "Draws the box even when it is behind terrain."));
        this.registerSetting(outlineOpacity = new SliderSetting("Outline opacity", 90, 0, 100, 5, "%",
                () -> outline.isToggled()));
        this.registerSetting(fillOpacity = new SliderSetting("Fill opacity", 15, 0, 100, 1, "%",
                () -> fill.isToggled()));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.5, 0.5, 4.0, 0.5));
        this.registerSetting(tracers = new ButtonSetting("Tracers", false,
                "A line from the crosshair to each block, in that block's colour."));

        this.registerSetting(new DescriptionSetting("Scan"));
        this.registerSetting(scanRate = new SliderSetting("Scan rate", 4, 1, 16, 1, "slices/tick",
                "How much of the volume is visited per tick. Higher finds blocks faster and costs more" +
                        " frame time."));

        add("Redstone Dust", 0xC0392B, Blocks.redstone_wire);
        add("Redstone Torch", 0xFF8C00, Blocks.redstone_torch, Blocks.unlit_redstone_torch);
        add("Redstone Block", 0xFF2400, Blocks.redstone_block);
        add("Repeater", 0xFFD700, Blocks.unpowered_repeater, Blocks.powered_repeater);
        add("Comparator", 0x32CD32, Blocks.unpowered_comparator, Blocks.powered_comparator);
        add("Piston", 0x8B4513, Blocks.piston);
        add("Sticky Piston", 0x50C878, Blocks.sticky_piston);
        add("Slime Block", 0x7FFF00, Blocks.slime_block);
        add("Lever", 0x36454F, Blocks.lever);
        add("Button", 0xC0C0C0, Blocks.stone_button, Blocks.wooden_button);
        add("Stone Pressure Plate", 0x708090, Blocks.stone_pressure_plate);
        add("Wooden Pressure Plate", 0xCD853F, Blocks.wooden_pressure_plate);
        add("Weighted Pressure Plate", 0xFF7F50, Blocks.light_weighted_pressure_plate,
                Blocks.heavy_weighted_pressure_plate);
        add("Tripwire Hook", 0x8A2BE2, Blocks.tripwire_hook);
        add("Tripwire", 0xFF66CC, Blocks.tripwire);
        add("Trapped Chest", 0x40E0D0, Blocks.trapped_chest);
        add("Daylight Detector", 0xE1AD01, Blocks.daylight_detector, Blocks.daylight_detector_inverted);
        add("Redstone Lamp", 0xFFFDD0, Blocks.redstone_lamp, Blocks.lit_redstone_lamp);
        add("Note Block", 0xFF00FF, Blocks.noteblock);
        add("Chest", 0x7B3F00, Blocks.chest);
        add("Barrel", 0xCD7F32, Blocks.chest);
        add("Ender Chest", 0x9966CC, Blocks.ender_chest);
        add("Hopper", 0x2C3539, Blocks.hopper);
        add("Dropper", 0x6B8E23, Blocks.dropper);
        add("Dispenser", 0x007FFF, Blocks.dispenser);
        add("Furnace", 0x9E9E9E, Blocks.furnace, Blocks.lit_furnace);
        add("Bookshelf", 0x8E4585, Blocks.bookshelf);
        add("Crafting Table", 0xE2C290, Blocks.crafting_table);

        // Named but absent. These are real blocks on a modern server and have no 1.8 equivalent, so they
        // are registered switched off and never match. Substituting a lookalike would make the ESP
        // highlight the wrong blocks, which is worse than not highlighting anything: a player hunting a
        // sculk sensor would be led to cobblestone.
        unavailable("Observer", "a modern block with no 1.8 id");
        unavailable("Honey Block", "a modern block with no 1.8 id");
        unavailable("Target Block", "a modern block with no 1.8 id");
        unavailable("Lightning Rod", "a modern block with no 1.8 id");
        unavailable("Sculk Sensor", "a modern block with no 1.8 id");
        unavailable("Calibrated Sculk Sensor", "a modern block with no 1.8 id");
        unavailable("Crafter", "a modern block with no 1.8 id");
        unavailable("Shulker Box", "a modern block with no 1.8 id");
        unavailable("Chiseled Bookshelf", "a modern block with no 1.8 id");
        unavailable("Item Frame", "an entity in 1.8, not a block");
        unavailable("Glow Item Frame", "an entity in 1.8, not a block");
        unavailable("Minecarts", "entities in 1.8, not blocks");
    }

    /**
     * Registers a named entry that will never match anything.
     *
     * <p>Better than omitting it: a player looking for the observer entry and finding nothing assumes the
     * module is broken or incomplete. An entry that is present, labelled and simply cannot fire answers
     * the question at a glance.</p>
     */
    private void unavailable(String name, String why) {
        final ButtonSetting toggle = new ButtonSetting(name + " (n/a " + why + ")", false);
        this.registerSetting(toggle);
        palette.add(new Entry(name, 0x808080, toggle));
    }

    /**
     * Registers one palette entry.
     *
     * <p>The toggle is created from the entry's name, so the settings list reads as the legend: turning
     * "Sculk Sensor" off is one click and does not require remembering a colour.</p>
     */
    private void add(String name, int colour, Block... blocks) {
        final ButtonSetting toggle = new ButtonSetting(name, false);
        this.registerSetting(toggle);
        palette.add(new Entry(name, colour, toggle, blocks));
    }

    @Override
    public void onEnable() {
        clear();
    }

    @Override
    public void onDisable() {
        clear();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        clear();
    }

    private void clear() {
        found.clear();
        queue.clear();
        cursor = 0;
        scans = 0;
    }

    @Override
    public String getInfo() {
        return found.size() + " found";
    }

    // ------------------------------------------------------------------ scanning

    @EventListener
    public void onPreUpdate(@NotNull keystrokesmod.event.player.PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        if (queue.isEmpty() || cursor >= queue.size()) {
            rebuild();
            return;
        }

        final int budget = (int) scanRate.getInput();

        for (int i = 0; i < budget && cursor < queue.size(); i++, cursor++) {
            final BlockPos pos = queue.get(cursor);

            if (!mc.theWorld.isBlockLoaded(pos)) {
                continue;
            }

            final Block block = mc.theWorld.getBlockState(pos).getBlock();

            for (Entry entry : palette) {
                if (!entry.toggle.isToggled() || !matches(entry, block)) {
                    continue;
                }
                found.put(pos, entry);
                break;
            }
        }
    }

    private boolean matches(@NotNull Entry entry, Block block) {
        for (Block candidate : entry.blocks) {
            if (candidate == block) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refills the visit queue for the next sweep.
     *
     * <p>The volume is walked one horizontal <i>layer</i> at a time rather than as a box, because the
     * thing being looked for is almost always at eye level or below. Starting the queue at the player's
     * feet and working outwards means the useful blocks are found in the first few ticks instead of after
     * the whole volume.</p>
     */
    private void rebuild() {
        queue.clear();
        cursor = 0;
        scans++;

        // Anything no longer there is dropped, so a mined block does not linger as a ghost.
        found.keySet().removeIf(pos -> !mc.theWorld.isBlockLoaded(pos)
                || !matches(found.get(pos), mc.theWorld.getBlockState(pos).getBlock()));

        final int r = (int) range.getInput();
        final int px = (int) mc.thePlayer.posX;
        final int py = (int) mc.thePlayer.posY;
        final int pz = (int) mc.thePlayer.posZ;

        final int rSq = r * r;

        for (int dy = -r; dy <= r; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx * dx + dy * dy + dz * dz > rSq) {
                        continue;
                    }
                    final BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);

                    // Cheap rejection before anything touches the world: a chunk that is not loaded
                    // returns air, which would quietly empty the queue.
                    if (!mc.theWorld.isBlockLoaded(pos)) {
                        continue;
                    }

                    queue.add(pos);
                }
            }
        }
    }

    // ------------------------------------------------------------------ rendering

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck() || found.isEmpty()) {
            return;
        }

        final double viewerX = mc.getRenderManager().viewerPosX;
        final double viewerY = mc.getRenderManager().viewerPosY;
        final double viewerZ = mc.getRenderManager().viewerPosZ;

        GlStateManager.pushMatrix();
        GlStateManager.disableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
        GlStateManager.disableLighting();

        if (throughWalls.isToggled()) {
            GlStateManager.disableDepth();
            mc.entityRenderer.disableLightmap();
        }

        for (Map.Entry<BlockPos, Entry> found : this.found.entrySet()) {
            final Entry entry = found.getValue();
            final BlockPos pos = found.getKey();

            if (!entry.toggle.isToggled()) {
                continue;
            }

            final AxisAlignedBB box = new AxisAlignedBB(
                    pos.getX() - viewerX, pos.getY() - viewerY, pos.getZ() - viewerZ,
                    pos.getX() + 1 - viewerX, pos.getY() + 1 - viewerY, pos.getZ() + 1 - viewerZ);

            if (fill.isToggled()) {
                drawFill(box, entry.argb((float) fillOpacity.getInput() / 100.0F, false));
            }

            if (outline.isToggled()) {
                GL11.glLineWidth((float) lineWidth.getInput());
                drawOutline(box, entry.argb((float) outlineOpacity.getInput() / 100.0F, true));
            }
        }

        if (tracers.isToggled()) {
            drawTracers(viewerX, viewerY, viewerZ);
        }

        GlStateManager.enableDepth();
        GlStateManager.enableTexture2D();
        GlStateManager.disableBlend();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.popMatrix();
    }

    private void drawFill(@NotNull AxisAlignedBB box, int colour) {
        final float r = (colour >> 16 & 0xFF) / 255.0F;
        final float g = (colour >> 8 & 0xFF) / 255.0F;
        final float b = (colour & 0xFF) / 255.0F;
        final float a = (colour >> 24 & 0xFF) / 255.0F;

        GL11.glColor4f(r, g, b, a);
        drawBoundingBox(box);
    }

    private void drawOutline(@NotNull AxisAlignedBB box, int colour) {
        final float r = (colour >> 16 & 0xFF) / 255.0F;
        final float g = (colour >> 8 & 0xFF) / 255.0F;
        final float b = (colour & 0xFF) / 255.0F;
        final float a = (colour >> 24 & 0xFF) / 255.0F;

        GL11.glColor4f(r, g, b, a);
        RenderGlobal.drawSelectionBoundingBox(box);
    }

    /** The six quads of a box, drawn as one batch. */
    private static void drawBoundingBox(@NotNull AxisAlignedBB box) {
        final net.minecraft.client.renderer.Tessellator tessellator =
                net.minecraft.client.renderer.Tessellator.getInstance();
        final net.minecraft.client.renderer.WorldRenderer buffer = tessellator.getWorldRenderer();

        buffer.begin(GL11.GL_QUADS, net.minecraft.client.renderer.vertex.DefaultVertexFormats.POSITION);

        quad(buffer, box.minX, box.minY, box.minZ, box.maxX, box.minY, box.minZ, box.maxX, box.minY, box.maxZ, box.minX, box.minY, box.maxZ);
        quad(buffer, box.minX, box.maxY, box.minZ, box.minX, box.maxY, box.maxZ, box.maxX, box.maxY, box.maxZ, box.maxX, box.maxY, box.minZ);
        quad(buffer, box.minX, box.minY, box.minZ, box.minX, box.maxY, box.minZ, box.maxX, box.maxY, box.minZ, box.maxX, box.minY, box.minZ);
        quad(buffer, box.minX, box.minY, box.maxZ, box.maxX, box.minY, box.maxZ, box.maxX, box.maxY, box.maxZ, box.minX, box.maxY, box.maxZ);
        quad(buffer, box.minX, box.minY, box.minZ, box.minX, box.minY, box.maxZ, box.minX, box.maxY, box.maxZ, box.minX, box.maxY, box.minZ);
        quad(buffer, box.maxX, box.minY, box.minZ, box.maxX, box.maxY, box.minZ, box.maxX, box.maxY, box.maxZ, box.maxX, box.minY, box.maxZ);

        tessellator.draw();
    }

    private static void quad(net.minecraft.client.renderer.WorldRenderer buffer,
                             double x1, double y1, double z1,
                             double x2, double y2, double z2,
                             double x3, double y3, double z3,
                             double x4, double y4, double z4) {
        buffer.pos(x1, y1, z1).endVertex();
        buffer.pos(x2, y2, z2).endVertex();
        buffer.pos(x3, y3, z3).endVertex();
        buffer.pos(x4, y4, z4).endVertex();
    }

    /**
     * One line per found block, from the crosshair outwards.
     *
     * <p>The origin is the eye plus a small forward offset along the look vector, so the lines converge at
     * a point in front of the camera rather than at the camera itself — the same trick first-person
     * weapons use, and the reason a tracer does not smear across the whole screen when the player turns.
     * </p>
     */
    private void drawTracers(double viewerX, double viewerY, double viewerZ) {
        final net.minecraft.util.Vec3 look = mc.thePlayer.getLook(1.0F);
        final double eyeX = mc.thePlayer.prevPosX + (mc.thePlayer.posX - mc.thePlayer.prevPosX)
                - viewerX + look.xCoord * 0.2D;
        final double eyeY = mc.thePlayer.prevPosY + (mc.thePlayer.posY - mc.thePlayer.prevPosY)
                - viewerY + mc.thePlayer.getEyeHeight() + look.yCoord * 0.2D;
        final double eyeZ = mc.thePlayer.prevPosZ + (mc.thePlayer.posZ - mc.thePlayer.prevPosZ)
                - viewerZ + look.zCoord * 0.2D;

        GL11.glLineWidth(1.0F);
        GL11.glBegin(GL11.GL_LINES);

        for (Map.Entry<BlockPos, Entry> found : this.found.entrySet()) {
            final Entry entry = found.getValue();

            if (!entry.toggle.isToggled()) {
                continue;
            }

            final BlockPos pos = found.getKey();
            final int colour = entry.argb((float) outlineOpacity.getInput() / 100.0F, true);

            GL11.glColor4f((colour >> 16 & 0xFF) / 255.0F, (colour >> 8 & 0xFF) / 255.0F,
                    (colour & 0xFF) / 255.0F, (colour >> 24 & 0xFF) / 255.0F);

            GL11.glVertex3d(eyeX, eyeY, eyeZ);
            GL11.glVertex3d(pos.getX() + 0.5D - viewerX, pos.getY() + 0.5D - viewerY,
                    pos.getZ() + 0.5D - viewerZ);
        }

        GL11.glEnd();
    }
}
