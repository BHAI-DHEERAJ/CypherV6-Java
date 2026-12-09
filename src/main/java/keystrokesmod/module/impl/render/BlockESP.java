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
import net.minecraft.util.MathHelper;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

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

        /** The colour with the given opacity, 0..1. */
        int argb(float opacity) {
            final int alpha = Math.max(0, Math.min(255, Math.round(opacity * 255.0F)));
            return (alpha << 24) | (colour & 0x00FFFFFF);
        }
    }

    private final ButtonSetting renderDistance;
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

    /**
     * Sub-chunk origins still to be visited, consumed a slice per tick.
     *
     * <p>Positions would be eight million at render distance and a sweep would take hours. Sub-chunks are
     * 4,096 positions each and — this is the part that makes it work — an empty one is skipped in a single
     * call. Most of the world above the surface and below the caves is empty, so the great majority of the
     * volume costs one branch rather than 4,096 reads.</p>
     */
    private final List<BlockPos> queue = new ArrayList<>();

    /** Chunks visited in the current sweep, so a chunk is not re-walked for every sub-chunk in it. */
    private int cursor;
    private int scans;

    /** The range the current queue was built from, so a changed render distance triggers a rebuild. */
    private int builtRange = -1;

    public BlockESP() {
        super("BlockESP", category.render,
                "Outlines and tracers for redstone and storage blocks, each with its own colour.");

        this.registerSetting(new DescriptionSetting("Render"));
        this.registerSetting(renderDistance = new ButtonSetting("Render distance", true,
                "Scans as far as the server lets you see, instead of a fixed radius."));
        this.registerSetting(range = new SliderSetting("Range", 128, 16, 256, 8, "blocks",
                () -> !renderDistance.isToggled()));
        this.registerSetting(outline = new ButtonSetting("Outline", true));
        this.registerSetting(fill = new ButtonSetting("Fill", true));
        this.registerSetting(throughWalls = new ButtonSetting("Through walls", true,
                "Draws the box even when it is behind terrain."));
        this.registerSetting(outlineOpacity = new SliderSetting("Outline opacity", 90, 0, 100, 5, "%",
                () -> outline.isToggled()));
        this.registerSetting(fillOpacity = new SliderSetting("Fill opacity", 15, 0, 100, 1, "%",
                () -> fill.isToggled()));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 1.5, 0.5, 4.0, 0.5));
        this.registerSetting(tracers = new ButtonSetting("Tracers", true,
                "A line from the crosshair to each block, in that block's colour."));

        this.registerSetting(new DescriptionSetting("Scan"));
        this.registerSetting(new DescriptionSetting("Scan rate: higher finds faster, costs frames"));
        this.registerSetting(scanRate = new SliderSetting("Scan rate", 4, 1, 16, 1, "slices/tick"));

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
        builtRange = -1;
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

        final int range = effectiveRange();

        if (queue.isEmpty() || cursor >= queue.size() || range != builtRange) {
            rebuild(range);
            return;
        }

        final int budget = (int) scanRate.getInput();

        for (int i = 0; i < budget && cursor < queue.size(); i++, cursor++) {
            scanSubChunk(queue.get(cursor));
        }

        // Whatever is still queued is stale by now; the next rebuild drops anything that moved out of
        // range. Cheap enough to run once a sweep.
        if (cursor >= queue.size()) {
            prune(range);
        }
    }

    /** The scan range: the slider, or the server's own view distance when tied to it. */
    private int effectiveRange() {
        if (!renderDistance.isToggled()) {
            return (int) range.getInput();
        }

        // A chunk is 16 blocks; the player can see roughly that far in every direction. Capped at the
        // slider's maximum so the setting does not become a promise the scanner cannot keep.
        final int chunks = Math.max(2, mc.gameSettings.renderDistanceChunks);
        return Math.min((int) range.getMax(), chunks * 16);
    }

    /**
     * Walks one 16x16x16 sub-chunk, skipping it entirely when it holds nothing.
     *
     * <p>{@code ExtendedBlockStorage.isEmpty()} is the whole reason render-distance scanning is possible:
     * a sub-chunk with no blocks answers in one call, and the sky and the deep underground — the vast
     * majority of any column — are exactly that. Only a sub-chunk that holds something is walked.</p>
     *
     * <p>The chunk lookup is guarded on load, so a sub-chunk at the edge of render distance that has been
     * unloaded since the queue was built costs nothing.</p>
     */
    private void scanSubChunk(@NotNull BlockPos origin) {
        if (!mc.theWorld.isBlockLoaded(origin)) {
            return;
        }

        final Chunk chunk = mc.theWorld.getChunkFromBlockCoords(origin);
        if (chunk == null) {
            return;
        }

        final int sectionIndex = origin.getY() >> 4;
        final ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();

        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            return;
        }

        final ExtendedBlockStorage section = sections[sectionIndex];
        if (section == null || section.isEmpty()) {
            return;
        }

        // Only the entries that are switched on are worth testing, and only once per sweep rather than
        // once per block.
        final List<Entry> activeEntries = new ArrayList<>();
        for (Entry entry : palette) {
            if (entry.toggle.isToggled() && entry.blocks.length > 0) {
                activeEntries.add(entry);
            }
        }

        if (activeEntries.isEmpty()) {
            return;
        }

        final int baseX = origin.getX();
        final int baseY = origin.getY();
        final int baseZ = origin.getZ();

        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    final Block block = section.getBlockByExtId(x, y, z);

                    if (block == net.minecraft.init.Blocks.air) {
                        continue;
                    }

                    for (Entry entry : activeEntries) {
                        if (!matches(entry, block)) {
                            continue;
                        }

                        found.put(new BlockPos(baseX + x, baseY + y, baseZ + z), entry);
                        break;
                    }
                }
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
     * <p>Ordered nearest sub-chunk first, so the blocks around the player appear within a second of
     * enabling rather than after the whole sphere has been walked. The sort is on the squared distance of
     * the sub-chunk origin, which is monotonic in the real distance and needs no square root.</p>
     */
    private void rebuild(int range) {
        queue.clear();
        cursor = 0;
        scans++;
        builtRange = range;

        final int px = MathHelper.floor_double(mc.thePlayer.posX);
        final int py = MathHelper.floor_double(mc.thePlayer.posY);
        final int pz = MathHelper.floor_double(mc.thePlayer.posZ);

        final int chunks = (range >> 4) + 1;
        final int chunkX = px >> 4;
        final int chunkZ = pz >> 4;
        final int rangeSq = range * range;

        for (int cx = chunkX - chunks; cx <= chunkX + chunks; cx++) {
            for (int cz = chunkZ - chunks; cz <= chunkZ + chunks; cz++) {
                // Whole-chunk rejection: the nearest corner of the column is already out of range.
                final int nearX = Math.max(0, Math.abs(cx * 16 - px) - 16);
                final int nearZ = Math.max(0, Math.abs(cz * 16 - pz) - 16);
                if (nearX * nearX + nearZ * nearZ > rangeSq) {
                    continue;
                }

                for (int cy = 0; cy < 16; cy++) {
                    final BlockPos origin = new BlockPos(cx << 4, cy << 4, cz << 4);

                    if (!mc.theWorld.isBlockLoaded(origin)) {
                        continue;
                    }

                    final int dx = (cx << 4) + 8 - px;
                    final int dy = (cy << 4) + 8 - py;
                    final int dz = (cz << 4) + 8 - pz;

                    if (dx * dx + dy * dy + dz * dz > rangeSq) {
                        continue;
                    }

                    queue.add(origin);
                }
            }
        }

        // Nearest first. Stable enough for a queue that is consumed in one sweep.
        queue.sort((a, b) -> Double.compare(a.distanceSqToCenter(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ),
                b.distanceSqToCenter(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ)));
    }

    /** Drops anything that is gone, has been mined, or has left the range. */
    private void prune(int range) {
        final double rangeSq = (double) range * range;

        found.keySet().removeIf(pos -> {
            if (!mc.theWorld.isBlockLoaded(pos)) {
                return true;
            }
            if (mc.thePlayer.getDistanceSqToCenter(pos) > rangeSq) {
                return true;
            }

            final Entry entry = found.get(pos);
            return entry == null || !matches(entry, mc.theWorld.getBlockState(pos).getBlock());
        });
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
        }

        for (Map.Entry<BlockPos, Entry> hit : this.found.entrySet()) {
            final Entry entry = hit.getValue();
            final BlockPos pos = hit.getKey();

            if (!entry.toggle.isToggled()) {
                continue;
            }

            final AxisAlignedBB box = new AxisAlignedBB(
                    pos.getX() - viewerX, pos.getY() - viewerY, pos.getZ() - viewerZ,
                    pos.getX() + 1 - viewerX, pos.getY() + 1 - viewerY, pos.getZ() + 1 - viewerZ);

            if (fill.isToggled()) {
                drawFill(box, entry.argb((float) fillOpacity.getInput() / 100.0F));
            }

            if (outline.isToggled()) {
                GL11.glLineWidth((float) lineWidth.getInput());
                drawOutline(box, entry.argb((float) outlineOpacity.getInput() / 100.0F));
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

        for (Map.Entry<BlockPos, Entry> hit : this.found.entrySet()) {
            final Entry entry = hit.getValue();

            if (!entry.toggle.isToggled()) {
                continue;
            }

            final BlockPos pos = hit.getKey();
            final int colour = entry.argb((float) outlineOpacity.getInput() / 100.0F);

            GL11.glColor4f((colour >> 16 & 0xFF) / 255.0F, (colour >> 8 & 0xFF) / 255.0F,
                    (colour & 0xFF) / 255.0F, (colour >> 24 & 0xFF) / 255.0F);

            GL11.glVertex3d(eyeX, eyeY, eyeZ);
            GL11.glVertex3d(pos.getX() + 0.5D - viewerX, pos.getY() + 0.5D - viewerY,
                    pos.getZ() + 0.5D - viewerZ);
        }

        GL11.glEnd();
    }
}
