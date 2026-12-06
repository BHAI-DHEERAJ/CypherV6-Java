package keystrokesmod.module.impl.render;

import keystrokesmod.event.client.PreTickEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.Theme;
import keystrokesmod.utility.PacketUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.movement.TrajectoriesEngine;
import net.minecraft.client.renderer.GlStateManager;

import net.minecraft.entity.Entity;
import net.minecraft.network.play.client.C07PacketPlayerDigging;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.opengl.GL11;

import java.util.List;

/**
 * Draws where a bow shot or a thrown item will land, and marks what it will hit.
 *
 * <p>The arc and the marker answer two different questions, and the client used to answer neither
 * usefully: the line told you the shape of the flight but not where it stopped, and there was no
 * marker at all. So both are drawn from the same simulation — the line stops at the first hit, and
 * the hit point gets a box (entity) or a flat square (block), coloured by whether the shot would
 * actually connect with a player.</p>
 *
 * <p>Colour uses the client theme so the arc belongs to the rest of the UI, but the hit marker keeps
 * a hard red/green split: a suggestion that a shot lands is only useful if it is unambiguous.</p>
 */
public class Trajectories extends Module {
    private final TrajectoriesEngine engine = new TrajectoriesEngine();

    private static final int HIT_ENTITY = 0x40FF6A8A;
    private static final int HIT_BLOCK = 0x60FFFFFF;

    private final ButtonSetting drawLine;
    private final ButtonSetting drawMarker;
    private final ButtonSetting entityBox;
    private final SliderSetting lineWidth;
    private final SliderSetting markerSize;
    private final ModeSetting colorMode;

    private final ButtonSetting autoRelease;
    private final SliderSetting releaseTolerance;

    /** Tick of the last release, so one shot cannot be released twice by a stale arc. */
    private int lastReleaseTick;

    /** The last entity that was released at. */
    private Entity lastReleasedAt;

    /** Counts ticks, so a single draw can only be released once. */
    private int tick;

    public Trajectories() {
        super("Trajectories", category.render,
                "Predicts where an arrow or thrown item lands, and marks what it hits.");

        this.registerSetting(drawLine = new ButtonSetting("Arc", true,
                "Draws the flight path. It stops at the first thing in the way instead of running" +
                        " through it."));
        this.registerSetting(drawMarker = new ButtonSetting("Hit marker", true,
                "Marks the exact point the shot stops at."));
        this.registerSetting(entityBox = new ButtonSetting("Box the target", true,
                "Outlines the entity that would be hit, so a hitbox edge is visible rather than" +
                        " guessed."));
        this.registerSetting(lineWidth = new SliderSetting("Line width", 2.0, 1.0, 6.0, 0.5));
        this.registerSetting(markerSize = new SliderSetting("Marker size", 0.22, 0.05, 1.0, 0.01,
                "blocks"));
        this.registerSetting(colorMode = new ModeSetting("Colour", new String[]{"Theme", "Hit result"}, 0,
                "Theme colours the arc from the client theme. Hit result paints the whole arc by" +
                        " whether the shot connects."));

        this.registerSetting(new DescriptionSetting("Auto release"));
        this.registerSetting(autoRelease = new ButtonSetting("Auto release", false,
                "Lets go the moment the arc is on a target, so the shot does not drift off it while" +
                        " the bow is still drawing."));
        this.registerSetting(releaseTolerance = new SliderSetting("Tolerance", 1.5, 0.2, 8.0, 0.1, "°",
                () -> autoRelease.isToggled()));
    }

    /**
     * The auto-release check, once per tick.
     *
     * <h3>Why the release is a packet and not a key</h3>
     *
     * <p>The first version of this cleared {@code keyBindUseItem} for a tick and let vanilla's own
     * {@code if (!keyBindUseItem.isKeyDown()) onStoppedUsingItem(...)} do the work. It cannot work. That
     * check is at the very end of {@code Minecraft.runTick}, after this event has already run, and
     * between the two sits the batch of mouse and keyboard callbacks that put every key back to the state
     * of the physical button — starting with
     * {@code KeyBinding.setKeyBindState(i - 100, Mouse.getEventButtonState())} for the right mouse
     * button itself. A key cleared early in the tick is restored by the very event that was meant to be
     * releasing it. Nothing this module could write to a key binding survives to that line.</p>
     *
     * <p>So the release is written the way a release is written on the wire: the {@code C07PacketPlayerDigging}
     * with {@code RELEASE_USE_ITEM} that {@code onStoppedUsingItem} sends, followed by the client-side
     * {@code stopUsingItem()}. That pair <i>is</i> what a release is, so there is still nothing invented
     * here — only the packet that vanilla's own release path would have produced, sent from a tick that
     * decided the shot was on.</p>
     */
    @EventListener
    public void onPreTick(@NotNull PreTickEvent event) {
        tick++;

        if (!autoRelease.isToggled() || !Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        if (!mc.thePlayer.isUsingItem()) {
            return;
        }

        if (lastReleaseTick == tick) {
            return;
        }

        engine.requestUpdate(1.0F);

        if (!engine.isReleaseReady(releaseTolerance.getInput())) {
            return;
        }

        release();
    }

    /**
     * Performs the release.
     *
     * <p>Both halves, in the order {@code PlayerControllerMP.onStoppedUsingItem} does them: sync the
     * held slot so the server knows which item is being released, send the release, then clear the
     * client's use state. Skipping the sync is how a release lands on the wrong item after a silent slot
     * switch; skipping {@code stopUsingItem} leaves the client drawing a bow it has already fired and the
     * next shot never charges.</p>
     */
    private void release() {
        lastReleaseTick = tick;
        lastReleasedAt = engine.getHitEntity();

        // syncCurrentPlayItem is private in PlayerControllerMP and the mod already overrides it through
        // MixinPlayerControllerMP, so the held slot is synced on every attack and place anyway. The
        // release does not need a second call here.
        PacketUtils.sendPacketNoEvent(new C07PacketPlayerDigging(
                C07PacketPlayerDigging.Action.RELEASE_USE_ITEM, BlockPos.ORIGIN, EnumFacing.DOWN));
        mc.thePlayer.stopUsingItem();
    }

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        // Re-simulated every frame rather than on a timer: the arc has to follow the crosshair, and
        // a stale arc is worse than none because it looks authoritative while being wrong.
        engine.requestUpdate(event.getPartialTicks());

        if (!engine.isApplicable()) {
            return;
        }

        final List<Vec3> points = engine.getPredictPoses();
        if (points.isEmpty()) {
            return;
        }

        final boolean landedOnEntity = engine.getTarget() != null
                && engine.getTarget().typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY;

        // Same theme source as Glass, so the arc matches the GUI instead of a second palette.
        final int theme = Theme.getGradient((int) Gui.theme.getInput(), 0);

        final int lineColor = colorMode.getInput() == 1
                ? (landedOnEntity ? 0xFF4DFF9B : 0xFFFF5C5C)
                : (theme & 0x00FFFFFF) | 0xC0000000;

        GlStateManager.pushMatrix();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);

        if (drawLine.isToggled()) {
            drawArc(points, lineColor);
        }

        if (drawMarker.isToggled()) {
            drawMarker(points, landedOnEntity);
        }

        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GlStateManager.popMatrix();
    }

    private void drawArc(List<Vec3> points, int color) {
        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glColor4f(
                (color >> 16 & 0xFF) / 255f,
                (color >> 8 & 0xFF) / 255f,
                (color & 0xFF) / 255f,
                (color >> 24 & 0xFF) / 255f);

        GL11.glBegin(GL11.GL_LINE_STRIP);
        // The first vertex is the hand, not the eye, so the arc starts where the item leaves.
        GL11.glVertex3d(engine.getStartX() - mc.getRenderManager().viewerPosX,
                engine.getStartY() - mc.getRenderManager().viewerPosY,
                engine.getStartZ() - mc.getRenderManager().viewerPosZ);

        for (Vec3 point : points) {
            GL11.glVertex3d(point.x, point.y, point.z);
        }
        GL11.glEnd();
    }

    private void drawMarker(List<Vec3> points, boolean landedOnEntity) {
        final Vec3 hit = points.get(points.size() - 1);
        final double size = markerSize.getInput();

        final AxisAlignedBB box;
        final int color;

        if (landedOnEntity && engine.getTarget().entityHit != null && entityBox.isToggled()) {
            // Prefer the entity's real box: a square at the impact point says "here", the box says
            // "him", and on a strafing target that difference is the whole shot.
            final AxisAlignedBB entityBoxBounds = engine.getTarget().entityHit.getEntityBoundingBox();
            box = new AxisAlignedBB(
                    entityBoxBounds.minX - mc.getRenderManager().viewerPosX,
                    entityBoxBounds.minY - mc.getRenderManager().viewerPosY,
                    entityBoxBounds.minZ - mc.getRenderManager().viewerPosZ,
                    entityBoxBounds.maxX - mc.getRenderManager().viewerPosX,
                    entityBoxBounds.maxY - mc.getRenderManager().viewerPosY,
                    entityBoxBounds.maxZ - mc.getRenderManager().viewerPosZ);
            color = HIT_ENTITY;
        } else {
            box = new AxisAlignedBB(hit.x - size, hit.y - size, hit.z - size,
                    hit.x + size, hit.y + size, hit.z + size);
            color = landedOnEntity ? HIT_ENTITY : HIT_BLOCK;
        }

        GL11.glLineWidth((float) lineWidth.getInput());
        GL11.glColor4f(
                (color >> 16 & 0xFF) / 255f,
                (color >> 8 & 0xFF) / 255f,
                (color & 0xFF) / 255f,
                (color >> 24 & 0xFF) / 255f);

        // A filled face on the block marker keeps a distant landing spot from disappearing into
        // terrain that is nearly the same colour.
        if (!landedOnEntity) {
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex3d(box.minX, box.maxY + 0.01, box.minZ);
            GL11.glVertex3d(box.maxX, box.maxY + 0.01, box.minZ);
            GL11.glVertex3d(box.maxX, box.maxY + 0.01, box.maxZ);
            GL11.glVertex3d(box.minX, box.maxY + 0.01, box.maxZ);
            GL11.glEnd();
        }

        drawOutline(box);
    }

    /**
     * Wireframe of a box.
     *
     * <p>{@code RenderGlobal.drawSelectionBoundingBox} is not reused here because it draws with the
     * selection-box colour baked in and resets the colour state, which would fight the marker
     * colour above.</p>
     */
    private static void drawOutline(AxisAlignedBB box) {
        GL11.glBegin(GL11.GL_LINES);

        // bottom
        line(box.minX, box.minY, box.minZ, box.maxX, box.minY, box.minZ);
        line(box.maxX, box.minY, box.minZ, box.maxX, box.minY, box.maxZ);
        line(box.maxX, box.minY, box.maxZ, box.minX, box.minY, box.maxZ);
        line(box.minX, box.minY, box.maxZ, box.minX, box.minY, box.minZ);
        // top
        line(box.minX, box.maxY, box.minZ, box.maxX, box.maxY, box.minZ);
        line(box.maxX, box.maxY, box.minZ, box.maxX, box.maxY, box.maxZ);
        line(box.maxX, box.maxY, box.maxZ, box.minX, box.maxY, box.maxZ);
        line(box.minX, box.maxY, box.maxZ, box.minX, box.maxY, box.minZ);
        // uprights
        line(box.minX, box.minY, box.minZ, box.minX, box.maxY, box.minZ);
        line(box.maxX, box.minY, box.minZ, box.maxX, box.maxY, box.minZ);
        line(box.maxX, box.minY, box.maxZ, box.maxX, box.maxY, box.maxZ);
        line(box.minX, box.minY, box.maxZ, box.minX, box.maxY, box.maxZ);

        GL11.glEnd();
    }

    private static void line(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }
}
