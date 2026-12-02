package keystrokesmod.utility.movement;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.Utils;
import lombok.Getter;
import lombok.var;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.*;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static keystrokesmod.Client.mc;

/**
 * Simulates where the held throwable or arrow will land, and what it will hit first.
 *
 * <p>Vanilla's trajectory maths is split across three places: the bow scales speed by draw time and
 * applies {@code 0.99}/{@code -0.05}, the potion applies {@code 0.99}/{@code -0.03}, and the snowball
 * and egg do the same as the potion with a shorter drag. Getting one of those wrong makes the
 * prediction honest-looking but wrong, so each is reproduced from the item that launches it rather
 * than approximated by a single curve.</p>
 *
 * <p>Motion is integrated from the eye, and every step is ray-traced against blocks and expanded
 * entity boxes. The first hit wins, which is what makes the hook read as "this is where it lands on
 * him" instead of "this is where the arc ends".</p>
 */
public class TrajectoriesEngine {

    /** Vanilla drag applied to arrows and throwables each tick. */
    private static final float DRAG = 0.99F;
    /** Gravity per tick: arrows fall harder than thrown potions and eggs. */
    private static final double ARROW_GRAVITY = 0.05D;
    private static final double THROWABLE_GRAVITY = 0.03D;
    /**
     * Steps before the simulation gives up. At a full-charge arrow's 3 blocks per tick and 0.99 drag
     * this is about 60 blocks of flight, which is past any range worth aiming at, and it bounds the
     * per-frame cost: every step is a block ray trace.
     */
    private static final int MAX_STEPS = 200;

    /** World-space points relative to the viewer, already offset for rendering. */
    @Getter
    private final List<Vec3> predictPoses = new ObjectArrayList<>(MAX_STEPS);

    /** What the arc hits first: a block or an entity. Null while flying into open sky. */
    @Getter
    private MovingObjectPosition target = null;

    /** Eye position the last simulation started from, in world space. */
    @Getter
    private double startX;
    @Getter
    private double startY;
    @Getter
    private double startZ;

    /** True when the last simulation was an arrow, so callers can label the arc correctly. */
    @Getter
    private boolean arrow;

    /** True when the held item even has a trajectory worth drawing. */
    @Getter
    private boolean applicable;

    private double posX, posY, posZ, motionX, motionY, motionZ;

    /**
     * Rebuilds the arc for the held item.
     *
     * @param partialTicks render partial ticks, so the arc starts from where the eye is drawn rather
     *                     than where it was at the last tick — a tick-perfect start visibly lags the
     *                     crosshair while walking
     */
    public void requestUpdate(float partialTicks) {
        this.predictPoses.clear();
        this.target = null;
        this.applicable = false;

        final EntityPlayerSP player = mc.thePlayer;
        // Checked before the held item, because SlotHandler reads the player's inventory and would
        // throw on a null player rather than returning null.
        if (player == null || mc.theWorld == null) {
            return;
        }

        final ItemStack heldItem = SlotHandler.getHeldItem();
        if (heldItem == null) {
            return;
        }

        final Item item = heldItem.getItem();
        this.arrow = item instanceof ItemBow;

        // A bow only launches while it is drawn; an undrawn bow has no arc at all, so drawing one
        // would be a straight line to nowhere.
        final boolean drawing = player.isUsingItem() && player.getItemInUseCount() > 0;

        if (!arrow && !(item instanceof ItemSnowball) && !(item instanceof ItemEgg)
                && !(item instanceof ItemEnderPearl) && !(item instanceof ItemExpBottle)
                && !(item instanceof ItemPotion)) {
            return;
        }

        if (arrow && !drawing) {
            return;
        }

        this.applicable = true;

        final double eye = player.getEyeHeight() - 0.10000000149011612D;
        final float yaw = player.rotationYaw;
        final float pitch = player.rotationPitch;

        // Held items are not launched from the eye, they leave the hand slightly offset. Matching
        // vanilla here is what stops a short throw from reading one block off.
        final float yawRad = yaw / 180.0F * (float) Math.PI;
        final double handOffset = 0.16D;

        this.posX = player.lastTickPosX + (player.posX - player.lastTickPosX) * partialTicks
                - MathHelper.cos(yawRad) * handOffset;
        this.posY = player.lastTickPosY + (player.posY - player.lastTickPosY) * partialTicks + eye;
        this.posZ = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * partialTicks
                - MathHelper.sin(yawRad) * handOffset;

        this.startX = posX;
        this.startY = posY;
        this.startZ = posZ;

        final float pitchRad = pitch / 180.0F * (float) Math.PI;
        final float cosPitch = MathHelper.cos(pitchRad);

        // Arrows and throwables use the same initial unit vector; only the scalar differs.
        double dirX = -MathHelper.sin(yawRad) * cosPitch;
        double dirY = -MathHelper.sin(pitchRad);
        double dirZ = MathHelper.cos(yawRad) * cosPitch;
        final double length = MathHelper.sqrt_double(dirX * dirX + dirY * dirY + dirZ * dirZ);
        if (length <= 0.0D) {
            return;
        }
        dirX /= length;
        dirY /= length;
        dirZ /= length;

        double speed;
        if (arrow) {
            final float charge = getArrowPower(player.getItemInUseCount());
            if (charge < 0.1F) {
                // Below this vanilla refuses to fire, so there is nothing to predict.
                this.applicable = false;
                return;
            }
            speed = charge * 3.0F;
        } else {
            speed = 1.5D;
        }

        // Drawn bows and thrown items both get the thrower's own motion added, which is why an arc
        // drawn while sprinting leans forward. Ignoring it is a guaranteed miss at range.
        this.motionX = dirX * speed + player.motionX;
        this.motionY = dirY * speed + player.motionY;
        this.motionZ = dirZ * speed + player.motionZ;

        predict();
    }

    /**
     * Vanilla's bow charge curve: a quadratic ramp that reaches full power at 20 ticks of draw.
     */
    private static float getArrowPower(int itemInUseCount) {
        float charge = (float) (72000 - itemInUseCount) / 20.0F;
        charge = (charge * charge + charge * 2.0F) / 3.0F;
        return charge > 1.0F ? 1.0F : Math.max(charge, 0.0F);
    }

    private void predict() {
        final double gravity = arrow ? ARROW_GRAVITY : THROWABLE_GRAVITY;

        for (int step = 0; step < MAX_STEPS; step++) {
            final var start = new net.minecraft.util.Vec3(posX, posY, posZ);
            final var end = new net.minecraft.util.Vec3(posX + motionX, posY + motionY, posZ + motionZ);

            // Blocks first: a wall between us and the target has to win over the target behind it.
            final MovingObjectPosition blockHit = mc.theWorld.rayTraceBlocks(start, end, false, true, false);
            if (blockHit != null) {
                this.target = blockHit;
                addRelative(start, blockHit.hitVec);
                return;
            }

            final MovingObjectPosition entityHit = getEntityHit(start, end);
            if (entityHit != null) {
                this.target = entityHit;
                addRelative(start, entityHit.hitVec);
                return;
            }

            this.motionX *= DRAG;
            this.motionY = this.motionY * DRAG - gravity;
            this.motionZ *= DRAG;

            this.posX += this.motionX;
            this.posY += this.motionY;
            this.posZ += this.motionZ;

            this.predictPoses.add(relative(posX, posY, posZ));

            // Keep stepping while the arc is still in the world; below y=0 there is nothing to hit.
            if (posY < 0.0D) {
                return;
            }
        }
    }

    private void addRelative(net.minecraft.util.Vec3 from, @Nullable net.minecraft.util.Vec3 hit) {
        if (hit != null) {
            this.predictPoses.add(relative(hit.xCoord, hit.yCoord, hit.zCoord));
        } else {
            this.predictPoses.add(relative(from.xCoord, from.yCoord, from.zCoord));
        }
    }

    private Vec3 relative(double x, double y, double z) {
        return new Vec3(x - mc.getRenderManager().viewerPosX,
                y - mc.getRenderManager().viewerPosY,
                z - mc.getRenderManager().viewerPosZ);
    }

    /**
     * Finds the first entity the segment passes through.
     *
     * <p>The box is inflated because vanilla arrow collision uses the entity's bounding box grown by
     * its own width, and because the endpoint of a fast step can land past a thin target: testing the
     * segment, not just the point, is what stops the prediction from claiming a clean miss on a
     * direct hit.</p>
     */
    private static @Nullable MovingObjectPosition getEntityHit(
            net.minecraft.util.Vec3 origin, net.minecraft.util.Vec3 destination) {

        Entity closest = null;
        net.minecraft.util.Vec3 closestHit = null;
        double closestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase) || entity == mc.thePlayer) {
                continue;
            }
            if (entity instanceof EntityPlayer && AntiBot.isBot(entity)) {
                continue;
            }
            if (!entity.canBeCollidedWith()) {
                continue;
            }

            final float expand = 0.3F;
            final AxisAlignedBB box = entity.getEntityBoundingBox().expand(expand, expand, expand);
            final MovingObjectPosition hit = box.calculateIntercept(origin, destination);
            if (hit == null) {
                continue;
            }

            final double distance = origin.distanceTo(hit.hitVec);
            if (distance < closestDistance) {
                closestDistance = distance;
                closest = entity;
                closestHit = hit.hitVec;
            }
        }

        if (closest == null) {
            return null;
        }

        final MovingObjectPosition result =
                new MovingObjectPosition(closest, closestHit == null ? destination : closestHit);
        result.typeOfHit = MovingObjectPosition.MovingObjectType.ENTITY;
        return result;
    }
}
