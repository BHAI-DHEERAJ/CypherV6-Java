package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.module.setting.utils.ModeOnly;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * Aims and shoots a bow.
 *
 * <p>Aiming a bow is not the same as aiming a crosshair. The arrow keeps travelling after it leaves
 * the bow, so it drops, and the drop grows with how far the shot has to go. Pointing the head
 * straight at the target therefore misses by more the further away they are. So instead of aiming
 * at the target, this solves for the pitch whose simulated arc actually passes through the target's
 * hitbox, and aims at that.</p>
 *
 * <p>Charge is linked to the same problem: a short draw is slow and drops hard, so the longer the
 * shot the longer the draw. {@code Auto charge} scales draw time with distance between
 * {@code Min charge} and {@code Max charge}, which is what keeps far targets reachable instead of
 * watching a weak arrow sag into the ground.</p>
 *
 * <p>With {@code Attack} enabled, drawing and releasing go through {@link Utils#sendClick}, the same
 * path {@code RightSpamLB} uses, rather than a second private right-click implementation.
 * {@code RightSpamLB} stands down while this module manages bow use, because two modules toggling
 * {@code keyBindUseItem} in the same tick can interrupt or cancel the draw.</p>
 *
 * <p>{@code Preview} draws that solved arc. It is not a second simulation: {@link #fly} is the same
 * flight model {@link #solvePitch} searches with, run once more with a vertex list attached, so the
 * line on screen cannot describe a different shot from the one the solver picked. The line is green
 * when the arc terminates inside the target's box and amber when nothing lands, which is the only
 * thing worth reading off it: a long shot that clears a wall by a block still misses.</p>
 */
public class BowAim extends Module {

    /** Aim at whoever the usual filters pick. */
    private static final int MODE_NORMAL = 0;
    /** Aim and shoot only at the Murder Mystery murderer. */
    private static final int MODE_MURDERER = 1;

    /** Vanilla caps a bow's charge at 20 ticks; the curve below reaches 1.0 there. */
    private static final int FULL_CHARGE_TICKS = 20;
    /** Vanilla refuses to fire below this power. */
    private static final double MIN_FIRE_POWER = 0.1D;
    /** How long a virtual arrow is followed before a pitch is given up on. */
    private static final int MAX_FLIGHT_STEPS = 200;
    /** Vanilla drops the arrow spawn this far below the eye: {@code EntityArrow}'s constructor. */
    private static final double EYE_DROP = 0.10000000149011612D;
    /** And steps it back this far along the view direction, which is the hand. */
    private static final double HAND_OFFSET = 0.16D;
    /** Ticks to wait for the use key to land before assuming the draw will not start. */
    private static final int PRESS_GRACE_TICKS = 3;
    /** Points kept for the preview arc. Past this the line is longer than any useful shot. */
    private static final int MAX_PREVIEW_POINTS = 80;

    /** Target ranking: closest by distance, or closest to where the crosshair already is. */
    private static final int TARGET_NEAREST = 0;
    private static final int TARGET_CROSSHAIR = 1;

    /** Green when the solved arc ends on the target's box, amber when it only flies past. */
    private static final int PREVIEW_HIT = 0xFF55E07A;
    private static final int PREVIEW_MISS = 0xFFE0A855;

    private final ModeSetting mode;
    private final ModeSetting targetMode;
    private final ButtonSetting attack;
    private final ButtonSetting autoCharge;
    private final ButtonSetting switchBow;
    private final ButtonSetting predictMovement;

    private final SliderSetting minCharge;
    private final SliderSetting maxCharge;
    private final SliderSetting chargeRange;
    private final SliderSetting arrowSpeed;
    private final SliderSetting hitboxExpand;

    private final SliderSetting aimRange;
    private final SliderSetting minRange;
    private final SliderSetting aimSpeed;
    private final SliderSetting releaseAccuracy;
    private final SliderSetting shotDelay;

    private final ButtonSetting fovCheck;
    private final SliderSetting fov;
    private final ButtonSetting wallCheck;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting targetInvisible;
    private final ButtonSetting ignoreFriends;
    private final ButtonSetting ignoreBots;

    private final ButtonSetting preview;
    private final SliderSetting previewWidth;

    private final ButtonSetting rememberMurderer;

    private final List<EntityPlayer> knownMurderers = new ArrayList<>();

    /** Whichever instance is currently enabled, so {@code RightSpamLB} can stand down for us. */
    private static BowAim active;

    /** World-space points of the arc the last tick solved for, in flight order. */
    private final List<Vec3> previewPoints = new ArrayList<>();
    /** Whether that arc actually terminates on the target's box. */
    private boolean previewConnects;

    /** Ticks the bow has actually been drawn for, or -1 when it is not drawn. */
    private int drawTicks = -1;
    /** Ticks spent waiting for the use key to start a draw, or -1 when not trying. */
    private int pressTicks = -1;
    private int lastCharge;
    private long nextShot;
    private boolean startedDraw;

    /**
     * True while this module is managing bow use, including the pause between auto-shots.
     *
     * <p>{@code RightSpamLB} taps the same key, and a tap during a draw or cooldown can interrupt
     * the next arrow, so it needs to know to keep its hands off.</p>
     */
    public static boolean isUsingUseKey() {
        BowAim module = active;
        return module != null && module.isEnabled()
                && (module.drawTicks >= 0 || module.pressTicks >= 0
                || (Utils.nullCheck() && module.holdingBow()
                && (module.attack.isToggled() || mc.thePlayer.isUsingItem())));
    }

    public BowAim() {
        super("BowAim", category.combat,
                "Solves the bow arc, draws further for longer shots, and lets go at the target.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Normal", "Murderer hit"}, MODE_NORMAL));
        this.registerSetting(targetMode = new ModeSetting("Target", new String[]{"Nearest", "Crosshair"}, TARGET_NEAREST,
                "Nearest picks the closest valid enemy. Crosshair picks whichever one your view is" +
                        " already closest to, which turns the head less and so looks calmer."));
        this.registerSetting(attack = new ButtonSetting("Attack", true,
                "Automatically draws and releases an arrow at the target. Off only aims."));
        this.registerSetting(autoCharge = new ButtonSetting("Auto charge", true,
                "Scales draw time with distance; a short draw cannot reach a far target."));
        this.registerSetting(switchBow = new ButtonSetting("Switch bow", true,
                "Moves to a bow in the hotbar when one is not held."));
        this.registerSetting(predictMovement = new ButtonSetting("Predict movement", true,
                "Leads targets that are moving."));

        this.registerSetting(minCharge = new SliderSetting("Min charge", 5, 1, FULL_CHARGE_TICKS, 1,
                "ticks drawn when the target is close"));
        this.registerSetting(maxCharge = new SliderSetting("Max charge", FULL_CHARGE_TICKS, 1, FULL_CHARGE_TICKS, 1,
                "ticks drawn for the longest shots", () -> autoCharge.isToggled()));
        this.registerSetting(chargeRange = new SliderSetting("Charge range", 50, 10, 120, 1,
                "distance at which Max charge is reached", () -> autoCharge.isToggled()));
        this.registerSetting(arrowSpeed = new SliderSetting("Arrow speed", 3.0, 1.0, 6.0, 0.1,
                "launch speed at full draw, blocks per tick"));
        this.registerSetting(hitboxExpand = new SliderSetting("Hitbox expand", 0.2, 0.0, 1.0, 0.05,
                "how far past the target's box still counts as a hit"));

        this.registerSetting(aimRange = new SliderSetting("Aim range", 60, 4, 120, 1,
                "how far we look for targets"));
        this.registerSetting(minRange = new SliderSetting("Min range", 0, 0, 30, 1,
                "targets closer than this are ignored"));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 90, 5, 180, 1,
                "degrees the head may move per tick"));
        this.registerSetting(releaseAccuracy = new SliderSetting("Release accuracy", 1.5, 0.1, 10.0, 0.1,
                "degrees from the solution before letting go"));
        this.registerSetting(shotDelay = new SliderSetting("Shot delay", 500, 0, 3000, 10,
                "ms between shots"));

        this.registerSetting(fovCheck = new ButtonSetting("FOV check", true, "Ignores targets outside the FOV."));
        this.registerSetting(fov = new SliderSetting("FOV", 90, 10, 180, 1, "degrees",
                () -> fovCheck.isToggled()));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true, "Ignores targets behind walls."));
        this.registerSetting(targetPlayers = new ButtonSetting("Target players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Target mobs", true));
        this.registerSetting(targetInvisible = new ButtonSetting("Target invisible", false));
        this.registerSetting(ignoreFriends = new ButtonSetting("Ignore friends", true));
        this.registerSetting(ignoreBots = new ButtonSetting("Ignore bots", true));

        this.registerSetting(preview = new ButtonSetting("Preview", true,
                "Draws the solved flight path before the arrow is released, so the arc can be" +
                        " checked against the target rather than trusted."));
        this.registerSetting(previewWidth = new SliderSetting("Preview width", 2.0, 1.0, 6.0, 0.5,
                "Line width of the preview arc.", preview::isToggled));

        this.registerSetting(rememberMurderer = new ButtonSetting("Remember murderer", true,
                new ModeOnly(mode, MODE_MURDERER),
                "Keeps aiming at them after they put the blade away."));
    }

    @Override
    public void onEnable() {
        active = this;
        reset();
    }

    @Override
    public void onDisable() {
        if (active == this) {
            active = null;
        }
        // Never leave the bow drawn behind us; it would keep charging with no way to release.
        releaseIfDrawing();
        reset();
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCharge, maxCharge);
    }

    @Override
    public String getInfo() {
        return this.drawTicks > 0 ? "drawing " + this.drawTicks : "ready";
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            this.previewPoints.clear();
            releaseIfDrawing();
            return;
        }

        if (mode.getInput() == MODE_MURDERER) {
            trackMurderers();
        }

        if (!holdingBow()) {
            if (switchBow.isToggled()) {
                int slot = findBowSlot();
                if (slot >= 0) {
                    mc.thePlayer.inventory.currentItem = slot;
                }
            }
            if (!holdingBow()) {
                // No bow in hand means no shot, so the arc from the last one is not shown.
                this.previewPoints.clear();
                releaseIfDrawing();
                return;
            }
        }

        EntityLivingBase target = findTarget();
        if (target == null) {
            this.previewPoints.clear();
            releaseIfDrawing();
            return;
        }

        double distance = mc.thePlayer.getDistanceToEntity(target);
        this.lastCharge = requiredCharge(distance);
        Vec3 aimPoint = targetPos(target, distance);
        float yaw = PlayerRotation.getYaw(aimPoint);
        float pitch = solvePitch(target, yaw, aimPoint);
        updatePreview(target, aimPoint, yaw, pitch);

        mc.thePlayer.rotationYaw = (float) AimSimulator.rotMove(yaw, mc.thePlayer.rotationYaw,
                (float) aimSpeed.getInput());
        mc.thePlayer.rotationPitch = (float) AimSimulator.rotMove(pitch, mc.thePlayer.rotationPitch,
                (float) aimSpeed.getInput());

        // Aim only means we never touch the use key at all.
        if (!attack.isToggled()) {
            releaseIfDrawing();
            return;
        }
        if (!hasArrowAmmo()) {
            releaseIfDrawing();
            return;
        }

        if (!mc.thePlayer.isUsingItem()) {
            this.drawTicks = -1;
            if (System.currentTimeMillis() < this.nextShot) {
                this.pressTicks = -1;
                return;
            }

            if (this.pressTicks < 0) {
                this.startedDraw = false;
                Utils.sendClick(1, true);
                this.pressTicks = 0;
                this.startedDraw = true;
            } else if (++this.pressTicks > PRESS_GRACE_TICKS) {
                // The use press was ignored, so release the binding instead of leaving it stuck down.
                Utils.sendClick(1, false);
                this.pressTicks = -1;
                this.startedDraw = false;
            }
            return;
        }

        this.pressTicks = -1;
        ItemStack bow = mc.thePlayer.getHeldItem();
        this.drawTicks = bow == null ? 0 : Math.max(0, Math.min(FULL_CHARGE_TICKS,
                bow.getMaxItemUseDuration() - mc.thePlayer.getItemInUseCount()));

        if (this.drawTicks < this.lastCharge) {
            return; // still drawing, not enough power for this distance yet
        }

        double yawDiff = Math.abs(MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - yaw));
        double pitchDiff = Math.abs(mc.thePlayer.rotationPitch - pitch);
        if (yawDiff > releaseAccuracy.getInput() || pitchDiff > releaseAccuracy.getInput()) {
            return;
        }
        if (System.currentTimeMillis() < this.nextShot) {
            return;
        }

        Utils.sendClick(1, false);
        this.drawTicks = -1;
        this.startedDraw = false;
        this.nextShot = System.currentTimeMillis() + (long) shotDelay.getInput();
    }

    /**
     * Where to point: the target now, or ahead of it if it is moving.
     *
     * <p>The lead assumes the arrow covers the gap at launch speed, which is the right first
     * approximation because the shot leaves the bow the moment the draw finishes.</p>
     */
    private Vec3 targetPos(EntityLivingBase target, double distance) {
        double x = target.posX;
        double y = target.posY + target.getEyeHeight() * 0.9D;
        double z = target.posZ;

        if (predictMovement.isToggled()) {
            double speed = chargePower(this.lastCharge) * arrowSpeed.getInput();
            if (speed > 0.0D) {
                double vx = target.posX - target.lastTickPosX;
                double vy = target.posY - target.lastTickPosY;
                double vz = target.posZ - target.lastTickPosZ;
                // A second of lead is already absurd; clamping stops a teleport or a knockback
                // from swinging the aim to the far side of the map.
                double flightTicks = Math.min(distance / speed, 20.0D);
                x += vx * flightTicks;
                y += vy * flightTicks;
                z += vz * flightTicks;
            }
        }
        return new Vec3(x, y, z);
    }

    /**
     * Vanilla's 1.8.9 draw curve: {@code (x^2 + 2x) / 3} with {@code x = ticks / 20}, clamped. A
     * fully drawn bow lands exactly on 1.0, which is why 20 ticks is the useful maximum.
     */
    private static double chargePower(int ticks) {
        double x = Math.min(ticks / (double) FULL_CHARGE_TICKS, 1.0D);
        double power = (x * x + 2.0D * x) / 3.0D;
        return Math.max(Math.min(power, 1.0D), MIN_FIRE_POWER);
    }

    /** Draw long enough for the shot; farther targets get a deeper draw because power is reach. */
    private int requiredCharge(double distance) {
        if (!autoCharge.isToggled()) {
            return (int) maxCharge.getInput();
        }
        double range = chargeRange.getInput();
        double fraction = range <= 0.0D ? 1.0D : Math.min(distance / range, 1.0D);
        int ticks = (int) Math.round(fraction * FULL_CHARGE_TICKS);
        return Math.max((int) minCharge.getInput(), Math.min(ticks, (int) maxCharge.getInput()));
    }

    /**
     * Finds the pitch whose simulated arrow hits the target, searching coarse then fine.
     *
     * <p>Returns whichever pitch came closest when nothing lands, so an unreachable shot degrades
     * to roughly aiming at the target instead of pointing at the sky.</p>
     */
    private float solvePitch(EntityLivingBase target, float yaw, Vec3 predictedTarget) {
        double speed = chargePower(this.lastCharge) * arrowSpeed.getInput();
        if (speed <= 0.0D) {
            return 0.0F;
        }

        net.minecraft.util.Vec3 eye = launchPoint();
        AxisAlignedBB box = aimBox(target, predictedTarget);

        float bestPitch = 0.0F;
        double bestMiss = Double.MAX_VALUE;
        for (float pitch = 89.0F; pitch >= -29.0F; pitch -= 1.0F) {
            double miss = simulate(eye, yaw, pitch, speed, box);
            if (miss <= 0.0D) {
                return pitch;
            }
            if (miss < bestMiss) {
                bestMiss = miss;
                bestPitch = pitch;
            }
        }

        // Nothing hit at one degree steps, so refine around the closest miss before settling.
        double refinedMiss = bestMiss;
        for (float pitch = bestPitch + 0.9F; pitch >= bestPitch - 0.9F; pitch -= 0.1F) {
            double miss = simulate(eye, yaw, pitch, speed, box);
            if (miss <= 0.0D) {
                return pitch;
            }
            if (miss < refinedMiss) {
                refinedMiss = miss;
                bestPitch = pitch;
            }
        }
        return bestPitch;
    }

    /**
     * Where vanilla actually spawns the arrow.
     *
     * <p>Not the eye. {@code EntityArrow} is placed at the shooter's eye minus {@code 0.1}, then
     * stepped back along the view direction by {@code 0.16}, and the whole flight is integrated from
     * there. Solving from the eye points the bow about 0.16 blocks too far forward, which at 30 blocks
     * is a third of a degree — enough to clear a shoulder instead of hitting it.</p>
     */
    private net.minecraft.util.Vec3 launchPoint() {
        net.minecraft.util.Vec3 eye = mc.thePlayer.getPositionEyes(1.0F);
        float yawRad = mc.thePlayer.rotationYaw / 180.0F * (float) Math.PI;
        return new net.minecraft.util.Vec3(
                eye.xCoord - MathHelper.cos(yawRad) * HAND_OFFSET,
                eye.yCoord - EYE_DROP,
                eye.zCoord - MathHelper.sin(yawRad) * HAND_OFFSET);
    }

    /**
     * The target's box moved to where it will be when the arrow arrives, plus the tolerance.
     *
     * <p>Shared with the preview so the line ends on exactly the box the pitch was solved against;
     * a preview built from the present position would read as a miss on every lead.</p>
     */
    private AxisAlignedBB aimBox(EntityLivingBase target, Vec3 predictedTarget) {
        double expand = hitboxExpand.getInput();
        double leadY = predictedTarget.y - (target.posY + target.getEyeHeight() * 0.9D);
        return target.getEntityBoundingBox().offset(
                predictedTarget.x - target.posX, leadY, predictedTarget.z - target.posZ)
                .expand(expand, expand, expand);
    }

    /**
     * Flies a virtual arrow and reports how close it got to {@code box}, or 0.0 on a hit.
     *
     * <p>Per tick the arrow advances by its current motion, then applies the vanilla {@code 0.99}
     * drag and {@code -0.05} vertical gravity. Testing the whole movement segment (not just its
     * endpoint) prevents a fast arrow from skipping through a narrow hitbox between ticks.</p>
     */
    private double simulate(net.minecraft.util.Vec3 eye, float yaw, float pitch, double speed,
                            AxisAlignedBB box) {
        return fly(eye, yaw, pitch, speed, box, null);
    }

    /**
     * The flight model itself, shared by the pitch solver and the preview.
     *
     * <p>When {@code path} is non-null every position the arrow occupies is appended to it, starting
     * at the launch point, so the preview is a recording of this exact flight rather than a second
     * approximation of it. The recording is capped at {@link #MAX_PREVIEW_POINTS} because a shot
     * that never lands is not worth drawing in full.</p>
     *
     * @return distance from the closest approach to {@code box}, or 0.0 if the arrow entered it
     */
    private double fly(net.minecraft.util.Vec3 eye, float yaw, float pitch, double speed,
                       AxisAlignedBB box, List<Vec3> path) {
        net.minecraft.util.Vec3 dir = RotationUtils.getVectorForRotation(pitch, yaw);

        double px = eye.xCoord;
        double py = eye.yCoord;
        double pz = eye.zCoord;
        double mx = dir.xCoord * speed;
        double my = dir.yCoord * speed;
        double mz = dir.zCoord * speed;

        if (path != null) {
            path.add(new Vec3(px, py, pz));
        }

        double best = Double.MAX_VALUE;
        for (int step = 0; step < MAX_FLIGHT_STEPS; step++) {
            double nx = px + mx;
            double ny = py + my;
            double nz = pz + mz;

            // Recorded before the hit test so the last segment reaches the box instead of stopping
            // an arrow-length short of it, which is what makes a green line look like a near miss.
            if (path != null && path.size() < MAX_PREVIEW_POINTS) {
                path.add(new Vec3(nx, ny, nz));
            }

            if (segmentIntersectsBox(box, px, py, pz, nx, ny, nz)) {
                return 0.0D;
            }

            double miss = distanceToBox(nx, ny, nz, box);
            best = Math.min(best, miss);

            px = nx;
            py = ny;
            pz = nz;
            mx *= 0.99D;
            my = my * 0.99D - 0.05D;
            mz *= 0.99D;

            // Once the shot has dropped well below the target there is nothing left to hit.
            if (py < box.minY - 8.0D) {
                break;
            }
        }
        return best;
    }

    /**
     * Re-runs the solved shot with the recorder attached, for the on-screen arc.
     *
     * <p>Uses the same charge the solver used, so the preview and the release condition agree: the
     * arrow is only let go once the head is within {@code Release accuracy} of the pitch this arc
     * was drawn from.</p>
     */
    private void updatePreview(EntityLivingBase target, Vec3 predictedTarget, float yaw, float pitch) {
        this.previewPoints.clear();
        if (!preview.isToggled()) {
            return;
        }

        double speed = chargePower(this.lastCharge) * arrowSpeed.getInput();
        if (speed <= 0.0D) {
            return;
        }

        net.minecraft.util.Vec3 eye = launchPoint();
        double miss = fly(eye, yaw, pitch, speed, aimBox(target, predictedTarget), this.previewPoints);
        this.previewConnects = miss <= 0.0D;
    }

    /**
     * Draws the arc the solver settled on, and marks where it stops.
     *
     * <p>Depth test off, like {@code Trajectories}, so the line stays readable past the tip of the
     * bow; the state is put back afterwards because the 3D pass continues with other modules
     * drawing after this one.</p>
     */
    @EventListener
    public void onRender3D(Render3DEvent event) {
        if (this.previewPoints.isEmpty() || !preview.isToggled()) {
            return;
        }

        int color = this.previewConnects ? PREVIEW_HIT : PREVIEW_MISS;
        double viewerX = mc.getRenderManager().viewerPosX;
        double viewerY = mc.getRenderManager().viewerPosY;
        double viewerZ = mc.getRenderManager().viewerPosZ;

        GlStateManager.pushMatrix();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glLineWidth((float) previewWidth.getInput());
        GL11.glColor4f(
                (color >> 16 & 0xFF) / 255.0F,
                (color >> 8 & 0xFF) / 255.0F,
                (color & 0xFF) / 255.0F,
                (color >> 24 & 0xFF) / 255.0F);

        GL11.glBegin(GL11.GL_LINE_STRIP);
        for (Vec3 point : this.previewPoints) {
            GL11.glVertex3d(point.x - viewerX, point.y - viewerY, point.z - viewerZ);
        }
        GL11.glEnd();

        Vec3 end = this.previewPoints.get(this.previewPoints.size() - 1);
        drawMarker(end.x - viewerX, end.y - viewerY, end.z - viewerZ);

        GL11.glLineWidth(1.0F);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.popMatrix();
    }

    /** A small cube where the arc stops, so the landing point reads as a place and not a taper. */
    private static void drawMarker(double x, double y, double z) {
        double s = 0.15D;
        double minX = x - s;
        double minY = y - s;
        double minZ = z - s;
        double maxX = x + s;
        double maxY = y + s;
        double maxZ = z + s;

        GL11.glBegin(GL11.GL_LINES);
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
        GL11.glEnd();
    }

    /** One marker edge. Caller brackets this with {@code glBegin(GL_LINES)}/{@code glEnd}. */
    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }

    /** Slab intersection test for the whole arrow movement segment, with no per-step allocations. */
    private static boolean segmentIntersectsBox(AxisAlignedBB box,
                                                double startX, double startY, double startZ,
                                                double endX, double endY, double endZ) {
        double tMin = 0.0D;
        double tMax = 1.0D;

        double delta = endX - startX;
        if (delta == 0.0D) {
            if (startX < box.minX || startX > box.maxX) return false;
        } else {
            double t1 = (box.minX - startX) / delta;
            double t2 = (box.maxX - startX) / delta;
            if (t1 > t2) {
                double swap = t1;
                t1 = t2;
                t2 = swap;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMax < tMin) return false;
        }

        delta = endY - startY;
        if (delta == 0.0D) {
            if (startY < box.minY || startY > box.maxY) return false;
        } else {
            double t1 = (box.minY - startY) / delta;
            double t2 = (box.maxY - startY) / delta;
            if (t1 > t2) {
                double swap = t1;
                t1 = t2;
                t2 = swap;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMax < tMin) return false;
        }

        delta = endZ - startZ;
        if (delta == 0.0D) {
            return startZ >= box.minZ && startZ <= box.maxZ;
        }

        double t1 = (box.minZ - startZ) / delta;
        double t2 = (box.maxZ - startZ) / delta;
        if (t1 > t2) {
            double swap = t1;
            t1 = t2;
            t2 = swap;
        }
        tMin = Math.max(tMin, t1);
        tMax = Math.min(tMax, t2);
        return tMax >= tMin;
    }

    /** Distance from a point to an AABB, 0 when the point is inside it. */
    private static double distanceToBox(double x, double y, double z, AxisAlignedBB box) {
        double cx = Math.max(box.minX, Math.min(x, box.maxX));
        double cy = Math.max(box.minY, Math.min(y, box.maxY));
        double cz = Math.max(box.minZ, Math.min(z, box.maxZ));
        double dx = x - cx;
        double dy = y - cy;
        double dz = z - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private EntityLivingBase findTarget() {
        EntityLivingBase best = null;
        double bestAngle = Double.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase)) {
                continue;
            }
            EntityLivingBase candidate = (EntityLivingBase) entity;
            if (!isTargetValid(candidate)) {
                continue;
            }

            double distance = mc.thePlayer.getDistanceToEntity(candidate);
            if (distance > aimRange.getInput() || distance < minRange.getInput()) {
                continue;
            }

            // Rank on yaw alone. The solved pitch sits well above the crosshair on long shots, so
            // ranking on the full angle would put every near target ahead of every far one.
            float targetYaw = RotationUtils.angle(candidate.posX, candidate.posZ);
            double angle = Math.abs(MathHelper.wrapAngleTo180_float(targetYaw - mc.thePlayer.rotationYaw));
            if (fovCheck.isToggled() && angle > fov.getInput()) {
                continue;
            }

            if (targetMode.getInput() == TARGET_NEAREST) {
                // Distance first, and angle only breaks a tie: the nearest enemy is the one the
                // request names, and a shot at it needs the least lead and the least arc.
                if (distance < bestDistance || (distance == bestDistance && angle < bestAngle)) {
                    bestAngle = angle;
                    bestDistance = distance;
                    best = candidate;
                }
            } else if (angle < bestAngle || (angle == bestAngle && distance < bestDistance)) {
                bestAngle = angle;
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private boolean isTargetValid(EntityLivingBase e) {
        if (e == mc.thePlayer || e.deathTime != 0 || e.isDead || !e.isEntityAlive()
                || e.getHealth() <= 0.0F) {
            return false;
        }
        if (e.hurtResistantTime > 10) {
            return false; // just took a hit, so the knockback and damage flash are still settling
        }
        if (!targetInvisible.isToggled() && e.isInvisible()) {
            return false;
        }
        if (wallCheck.isToggled() && !mc.thePlayer.canEntityBeSeen(e)) {
            return false;
        }

        if (mode.getInput() == MODE_MURDERER) {
            return e instanceof EntityPlayer && this.knownMurderers.contains(e);
        }

        if (e instanceof EntityPlayer) {
            EntityPlayer player = (EntityPlayer) e;
            if (!targetPlayers.isToggled()) {
                return false;
            }
            if (ignoreFriends.isToggled() && Utils.isFriended(player)) {
                return false;
            }
            return !(ignoreBots.isToggled() && AntiBot.isBot(player));
        }

        // EntityHostile does not exist in these mappings; EntityMob is the top of the hostile tree
        // and is the test TriggerBot and AuraLB already use, which leaves slimes and ghasts reading
        // as non-hostile.
        return targetMobs.isToggled();
    }

    /**
     * Works out who is holding a blade and keeps that list usable.
     *
     * <p>Murder Mystery hides the role, so the held item is the only signal available, and the
     * murderer can put the blade away. Without a memory the aim would drop them the instant they
     * switched slots.</p>
     */
    private void trackMurderers() {
        List<EntityPlayer> connected = new ArrayList<>(mc.theWorld.playerEntities);
        List<EntityPlayer> holding = new ArrayList<>();
        for (EntityPlayer player : connected) {
            if (player != mc.thePlayer && !player.isDead && MurderRoles.isMurderer(player)) {
                holding.add(player);
            }
        }

        if (!rememberMurderer.isToggled()) {
            this.knownMurderers.clear();
            this.knownMurderers.addAll(holding);
            return;
        }

        this.knownMurderers.removeIf(p -> p == null || p.isDead || !connected.contains(p));
        for (EntityPlayer player : holding) {
            if (!this.knownMurderers.contains(player)) {
                this.knownMurderers.add(player);
            }
        }
    }

    private boolean hasArrowAmmo() {
        ItemStack bow = mc.thePlayer.getHeldItem();
        if (mc.thePlayer.capabilities.isCreativeMode
                || (bow != null && EnchantmentHelper.getEnchantmentLevel(Enchantment.infinity.effectId, bow) > 0)) {
            return true;
        }

        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (stack != null && stack.stackSize > 0 && stack.getItem() == Items.arrow) {
                return true;
            }
        }
        return false;
    }

    private boolean holdingBow() {
        ItemStack held = mc.thePlayer.getHeldItem();
        return held != null && held.getItem() instanceof ItemBow;
    }

    private int findBowSlot() {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
            if (stack != null && stack.getItem() instanceof ItemBow) {
                return slot;
            }
        }
        return -1;
    }

    private void releaseIfDrawing() {
        if (this.startedDraw || this.pressTicks >= 0) {
            Utils.sendClick(1, false);
        }
        this.drawTicks = -1;
        this.pressTicks = -1;
        this.startedDraw = false;
    }

    private void reset() {
        this.drawTicks = -1;
        this.pressTicks = -1;
        this.lastCharge = FULL_CHARGE_TICKS;
        this.nextShot = 0L;
        this.startedDraw = false;
        this.knownMurderers.clear();
        this.previewPoints.clear();
        this.previewConnects = false;
    }
}