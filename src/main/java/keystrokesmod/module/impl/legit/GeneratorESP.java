package keystrokesmod.module.impl.legit;

import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.lwjgl.opengl.GL11.*;

/**
 * Highlights generator blocks so they can be found without walking the map.
 *
 * <p>Rendering is the same world-space approach as {@link EspCorners} and {@code BedESP}: the block
 * bounds become an {@link AxisAlignedBB} in render coordinates and are stroked with plain GL lines,
 * with the depth test optionally off so generators behind terrain still show. No matrix projection,
 * no HUD pass.</p>
 *
 * <p>The block walk is the expensive part, so it only runs on {@link #rate} and the results are
 * cached as positions for every frame in between. {@link #maxBlocks} caps how many get boxed.</p>
 */
public class GeneratorESP extends Module {

    private static final Set<Block> WOOL = setOf(Blocks.wool);
    private static final Set<Block> GLOWSTONE = setOf(Blocks.glowstone);
    private static final Set<Block> BEACON = setOf(Blocks.beacon);
    private static final Set<Block> MINERALS = setOf(Blocks.gold_block, Blocks.iron_block, Blocks.diamond_block, Blocks.emerald_block);
    private static final Set<Block> FURNACE = setOf(Blocks.furnace, Blocks.lit_furnace);
    private static final Set<Block> ALL = setOf(Blocks.wool, Blocks.glowstone, Blocks.beacon,
            Blocks.gold_block, Blocks.iron_block, Blocks.diamond_block, Blocks.emerald_block,
            Blocks.furnace, Blocks.lit_furnace);

    private final ModeSetting blocks;
    private final SliderSetting radius;
    private final SliderSetting height;
    private final SliderSetting maxBlocks;
    private final SliderSetting rate;
    private final SliderSetting lineWidth;
    private final ButtonSetting throughWalls;
    private final ButtonSetting rainbow;
    private final SliderSetting red;
    private final SliderSetting green;
    private final SliderSetting blue;

    private final List<BlockPos> hits = new ArrayList<>();

    private long lastScan;
    private int rgb = Color.RED.getRGB();

    public GeneratorESP() {
        super("GeneratorESP", category.render, "Boxes generator blocks around you so you do not have to hunt for them.");

        this.registerSetting(blocks = new ModeSetting("Blocks", new String[]{"Wool", "Glowstone", "Beacon", "Minerals", "Furnace", "All"}, 0));
        this.registerSetting(radius = new SliderSetting("Radius", 16.0, 2.0, 48.0, 1.0, "blocks"));
        this.registerSetting(height = new SliderSetting("Height", 24.0, 4.0, 64.0, 1.0, "blocks scanned vertically"));
        this.registerSetting(maxBlocks = new SliderSetting("Max boxes", 120.0, 10.0, 500.0, 10.0, "per frame"));
        this.registerSetting(rate = new SliderSetting("Rate", 0.4, 0.1, 3.0, 0.1, " second between scans"));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 2.0, 0.5, 5.0, 0.5));
        this.registerSetting(throughWalls = new ButtonSetting("Through walls", true));
        this.registerSetting(red = new SliderSetting("Red", 255.0, 0.0, 255.0, 1.0));
        this.registerSetting(green = new SliderSetting("Green", 200.0, 0.0, 255.0, 1.0));
        this.registerSetting(blue = new SliderSetting("Blue", 0.0, 0.0, 255.0, 1.0));
        this.registerSetting(rainbow = new ButtonSetting("Rainbow", false));
    }

    @Override
    public void guiUpdate() {
        this.rgb = new Color(
                (int) red.getInput(),
                (int) green.getInput(),
                (int) blue.getInput()
        ).getRGB();
    }

    @Override
    public void onDisable() {
        this.hits.clear();
        this.lastScan = 0L;
    }

    @Override
    public String getInfo() {
        return String.valueOf(this.hits.size());
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck()) {
            this.hits.clear();
            return;
        }

        long now = System.currentTimeMillis();

        if (now - this.lastScan >= rate.getInput() * 1000.0) {
            this.lastScan = now;
            scan();
        }

        if (this.hits.isEmpty()) {
            return;
        }

        int color = rainbow.isToggled() ? Utils.getChroma(2L, 0L) : this.rgb;

        float a = (color >> 24 & 255) / 255.0F;
        float r = (color >> 16 & 255) / 255.0F;
        float g = (color >> 8 & 255) / 255.0F;
        float b = (color & 255) / 255.0F;

        GL11.glPushMatrix();
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL_BLEND);
        GL11.glDisable(GL_TEXTURE_2D);
        if (throughWalls.isToggled()) {
            GL11.glDisable(GL_DEPTH_TEST);
            GL11.glDepthMask(false);
        }
        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glColor4f(r, g, b, a);

        GL11.glBegin(GL_LINES);

        int limit = Math.min(this.hits.size(), (int) maxBlocks.getInput());

        for (int i = 0; i < limit; i++) {
            box(this.hits.get(i));
        }

        GL11.glEnd();

        GL11.glEnable(GL_TEXTURE_2D);
        GL11.glEnable(GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL_BLEND);
        GL11.glPopMatrix();
    }

    /** Walks a cylinder around the player and caches every block matching the preset. */
    private void scan() {
        this.hits.clear();

        Set<Block> wanted = targets();
        int limit = (int) maxBlocks.getInput();

        int centreX = (int) Math.floor(mc.thePlayer.posX);
        int centreY = (int) Math.floor(mc.thePlayer.posY);
        int centreZ = (int) Math.floor(mc.thePlayer.posZ);

        int range = (int) radius.getInput();
        int vertical = (int) height.getInput();
        int minY = Math.max(0, centreY - vertical);
        int maxY = Math.min(255, centreY + vertical);

        for (int dx = -range; dx <= range && this.hits.size() < limit; dx++) {
            for (int dz = -range; dz <= range && this.hits.size() < limit; dz++) {
                int x = centreX + dx;
                int z = centreZ + dz;

                for (int y = minY; y <= maxY && this.hits.size() < limit; y++) {
                    if (wanted.contains(mc.theWorld.getBlockState(new BlockPos(x, y, z)).getBlock())) {
                        this.hits.add(new BlockPos(x, y, z));
                    }
                }
            }
        }
    }

    /** Twelve edges of one block, nudged outwards so the lines do not fight with the block face. */
    private static void box(BlockPos pos) {
        double px = pos.getX() - mc.getRenderManager().viewerPosX;
        double py = pos.getY() - mc.getRenderManager().viewerPosY;
        double pz = pos.getZ() - mc.getRenderManager().viewerPosZ;

        double e = 0.002;
        double minX = px - e;
        double minY = py - e;
        double minZ = pz - e;
        double maxX = px + 1.0 + e;
        double maxY = py + 1.0 + e;
        double maxZ = pz + 1.0 + e;

        edge(minX, minY, minZ, maxX, minY, minZ);
        edge(maxX, minY, minZ, maxX, minY, maxZ);
        edge(maxX, minY, maxZ, minX, minY, maxZ);
        edge(minX, minY, maxZ, minX, minY, minZ);

        edge(minX, maxY, minZ, maxX, maxY, minZ);
        edge(maxX, maxY, minZ, maxX, maxY, maxZ);
        edge(maxX, maxY, maxZ, minX, maxY, maxZ);
        edge(minX, maxY, maxZ, minX, maxY, minZ);

        edge(minX, minY, minZ, minX, maxY, minZ);
        edge(maxX, minY, minZ, maxX, maxY, minZ);
        edge(maxX, minY, maxZ, maxX, maxY, maxZ);
        edge(minX, minY, maxZ, minX, maxY, maxZ);
    }

    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }

    private Set<Block> targets() {
        switch (blocks.getSelected().toLowerCase()) {
            case "glowstone":
                return GLOWSTONE;
            case "beacon":
                return BEACON;
            case "minerals":
                return MINERALS;
            case "furnace":
                return FURNACE;
            case "all":
                return ALL;
            default:
                return WOOL;
        }
    }

    private static Set<Block> setOf(Block... values) {
        return new HashSet<>(Arrays.asList(values));
    }
}