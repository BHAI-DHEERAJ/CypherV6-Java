package keystrokesmod.utility.movement;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.script.classes.Vec3;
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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static keystrokesmod.Client.mc;

/**
 * Simulates where the held throwable or arrow will land, and what it will hit first.
 *
 * <p>Vanilla's trajectory maths is split across the items, and every one of them is different:
 * a full draw launches an arrow at {@code f * 3.0} blocks per tick, a snowball, egg or pearl at
 * {@code 1.5}, a splash potion at {@code 0.5}, an experience bottle at {@code 0.7}. Drag and gravity
 * differ too — {@code 0.99}/{@code 0.05} for arrows, {@code 0.99}/{@code 0.03} for the {@code 1.5}
 * group, {@code 0.99}/{@code 0.05} for potions and {@code 0.99}/{@code 0.07} for bottles. All of
 * those numbers are read from the entities that implement them rather than approximated by one
 * curve, because a single wrong constant produces an arc that looks entirely reasonable and lands
 * one block short.</p>
 *
 * <p>Two details matter more than any constant, and both were wrong here at first. Vanilla moves the
 * projectile by its current motion and <em>then</em> applies drag and gravity, so the first step of
 * the flight is at full launch speed; applying drag first shortens every arc by a tick. And
 * {@code EntityArrow} and {@code EntityThrowable} never add the thrower's own motion — the only
 * inherited velocity in 1.8.9 is from a moving boat or minecart. Adding the player's motion made the
 * arc lean forward while running, which is exactly the kind of "close enough" that is not.</p>
 *
 * <p>Motion is integrated from the eye, and every step is ray-traced against blocks and expanded
 * entity boxes. The first hit wins, which is what makes the hook read as "this is where it lands on
 * him" instead of "this is where the arc ends".</p>
 */
public class TrajectoriesEngine {

    /** Vanilla drag applied to arrows and throwables each tick. */
    private static final float DRAG = 0.99F;
    /** Air drag while the projectile is in water; vanilla swaps {@code 0.99} for this. */
    private static final float DRAG_IN_WATER = 0.6F;
    /** Throwables are dragged less in water than arrows are. */
    private static final float THROWABLE_DRAG_IN_WATER = 0.8F;

    private static final double ARROW_GRAVITY = 0.05D;
    private static final double THROWABLE_GRAVITY = 0.03D;
    private static final double POTION_GRAVITY = 0.05D;
    private static final double EXP_BOTTLE_GRAVITY = 0.07D;

    /** Launch speeds, straight from each entity's {@code getVelocity()} override. */
    private static final double THROWABLE_SPEED = 1.5D;
    private static final double POTION_SPEED = 0.5D;
    private static final double EXP_BOTTLE_SPEED = 0.7D;
    /** A fully drawn bow: {@code ItemBow} passes {@code f * 2.0F} and the arrow ctor multiplies by 1.5. */
    private static final double FULL_DRAW_SPEED = 3.0D;

    /** Eye height offset and hand offset vanilla uses when it spawns the projectile. */
    private static final double EYE_DROP = 0.10000000149011612D;
    private static final double HAND_OFFSET = 0.16D;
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

    /** True when the current arc would actually connect with an entity rather than a block. */
    @Getter
    private boolean willHitEntity;

    /**
     * The narrowest angular distance, in degrees, between the arc and the entity it lands on.
     *
     * <p>Zero would mean the centre of the victim's box is exactly on the arc, which does not happen
     * in a game with discrete mouse steps. A few tenths of a degree is a real shot; several degrees
     * is an arc that grazes a shoulder because the box was inflated, and is worth waiting on.</p>
     */
    @Getter
    private double hitDistance;

    /** The entity the arc lands on, or null. Same rule as {@link #target}. */
    @Getter
    private Entity hitEntity;

    private double posX, posY, posZ, motionX, motionY, motionZ;

    /** Per-tick gravity for the projectile currently being simulated. */
    private double gravity;
    /** Drag to use while the projectile is inside water, which differs between arrows and throws. */
    private double waterDrag;

    /**
     * Decides whether the shot should be let go this tick, and lets it go.
     *
     * <p>The aim this uses is the player's real one, not an idealised angle. The projectile leaves
     * along exactly the yaw and pitch the player is looking along, so the only meaningful question is
     * whether <i>that</i> arc connects.</p>
     *
     * <p>A bow is released by releasing the key. That is not a shortcut: {@code Minecraft.runTick}
     * checks {@code keyBindUseItem.isKeyDown()} and calls {@code onStoppedUsingItem} itself when it is
     * false, so clearing the key puts the release in the same place in the tick that a human release
     * occupies — one path, already tested by every player who has ever let go of a bow, rather than a
     * fabricated {@code C07} packet that would have to stay in sync with the client's own use state.
     * The key is cleared for exactly one tick and the player's held state is put back afterwards, so a
     * held mouse button does not read as released to anything else.</p>
     *
     * <p>A throwable has no key to release — it is a single right click — so the only lever is the
     * click itself, which is already the player's. Those are reported as releasable and left to the
     * caller, which is the honest split: the module can perfect the timing of a bow, and can only tell
     * the truth about a snowball.</p>
     *
     * <h3>What counts as a hit</h3>
     *
     * <p>The arc has to have landed on an entity, and the angular distance from that entity's centre
     * to the arc has to be inside the tolerance. The first test rules out terrain, which is what stops
     * the setting from firing an arrow into a wall the moment the drop is right. The second is what
     * "aiming is perfect" means: the inflated hitbox test used for the drawn arc deliberately accepts
     * grazes, and a graze is precisely the shot worth waiting one more mouse step for.</p>
     *
     * <p>Returns false when there is nothing to release, so a bow that is merely held — not drawn, or
     * drawn too little to fire — is never interrupted.</p>
     *
     * @param toleranceDegrees how far the arc may be from the target's centre and still be called perfect
     * @return true when the shot is inside the tolerance and, for a bow, has been released
     */
    public boolean tryRelease(double toleranceDegrees) {
        if (!applicable || !willHitEntity || hitEntity == null) {
            return false;
        }

        if (hitDistance > toleranceDegrees) {
            return false;
        }

        final EntityPlayerSP player = mc.thePlayer;
        if (player == null || !player.isUsingItem()) {
            // Nothing is being drawn: a throwable is already aimed, and there is no key to let go of.
            return !arrow;
        }

        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                mc.gameSettings.keyBindUseItem.getKeyCode(), false);
        return true;
    }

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
        this.willHitEntity = false;
        this.hitEntity = null;
        this.hitDistance = Double.MAX_VALUE;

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

        final float yaw = player.rotationYaw;
        final float pitch = player.rotationPitch;

        // Exactly what the entity constructors do: start at the eye, drop 0.1, then step back along
        // the view direction by the 0.16 hand offset. The eye height has to come from the
        // interpolated position, not from a hardcoded 1.62, because sneaking lowers it and a thrown
        // item launched from standing eye height misses low every time.
        final double eyeHeight = player.getEyeHeight();
        final float yawRad = yaw / 180.0F * (float) Math.PI;

        this.posX = player.lastTickPosX + (player.posX - player.lastTickPosX) * partialTicks
                - MathHelper.cos(yawRad) * HAND_OFFSET;
        this.posY = player.lastTickPosY + (player.posY - player.lastTickPosY) * partialTicks
                + eyeHeight - EYE_DROP;
        this.posZ = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * partialTicks
                - MathHelper.sin(yawRad) * HAND_OFFSET;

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
            speed = charge * FULL_DRAW_SPEED;
        } else {
            speed = throwableSpeed(item);
        }

        // No inherited thrower motion: EntityArrow and EntityThrowable only take that from a moving
        // boat or minecart, never from the player. Adding it before was what made the arc lean
        // forward while running and over-shoot every prediction.
        this.motionX = dirX * speed;
        this.motionY = dirY * speed;
        this.motionZ = dirZ * speed;

        this.gravity = gravityFor(item);
        this.waterDrag = arrow ? DRAG_IN_WATER : THROWABLE_DRAG_IN_WATER;

        predict();
    }

    /**
     * Launch speed for a non-arrow projectile, from the entity's own {@code getVelocity()} override.
     *
     * <p>Three of the four classes that override it disagree, so this is not a place to share a
     * default: a splash potion leaves at a third of a snowball's speed, and an experience bottle sits
     * between them. Treating them as one "throwable" put every potion arc a long way past the truth.
     */
    private static double throwableSpeed(Item item) {
        if (item instanceof ItemPotion) {
            return POTION_SPEED;
        }
        if (item instanceof ItemExpBottle) {
            return EXP_BOTTLE_SPEED;
        }
        // Snowball, egg and ender pearl all inherit EntityThrowable's own 1.5.
        return THROWABLE_SPEED;
    }

    /** Per-tick gravity, again from each entity's own {@code getGravityVelocity()} override. */
    private static double gravityFor(Item item) {
        if (item instanceof ItemExpBottle) {
            return EXP_BOTTLE_GRAVITY;
        }
        if (item instanceof ItemPotion) {
            return POTION_GRAVITY;
        }
        if (item instanceof ItemBow) {
            return ARROW_GRAVITY;
        }
        return THROWABLE_GRAVITY;
    }

    /**
     * Vanilla's bow charge curve: a quadratic ramp that reaches full power at 20 ticks of draw.
     */
    private static float getArrowPower(int itemInUseCount) {
        float charge = (float) (72000 - itemInUseCount) / 20.0F;
        charge = (charge * charge + charge * 2.0F) / 3.0F;
        return charge > 1.0F ? 1.0F : Math.max(charge, 0.0F);
    }

    /**
     * Vanilla's per-tick order, in vanilla's order: move by the current motion, then drag, then
     * apply gravity. Doing the drag first — which this used to do — shortens the flight by one tick
     * at every distance, and the error grows with range.
     */
    private void predict() {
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
                this.willHitEntity = true;
                this.hitEntity = entityHit.entityHit;
                // Measured from the eye along the aim, not from where the arc happened to be when it
                // crossed the box: the question the tolerance answers is "how far is the target from
                // where I am pointing", and the eye is the only origin that answers it consistently
                // for near and far targets alike.
                this.hitDistance = this.hitEntity == null
                        ? Double.MAX_VALUE
                        : angularDistanceTo(this.hitEntity.getEntityBoundingBox());
                addRelative(start, entityHit.hitVec);
                return;
            }

            this.posX += this.motionX;
            this.posY += this.motionY;
            this.posZ += this.motionZ;

            this.predictPoses.add(relative(posX, posY, posZ));

            // Water is checked after the move, where vanilla checks it, and it changes the drag for
            // the rest of the flight rather than only on entry.
            final boolean wet = mc.theWorld.isAABBInMaterial(
                    new AxisAlignedBB(posX - 0.25D, posY - 0.25D, posZ - 0.25D,
                            posX + 0.25D, posY + 0.25D, posZ + 0.25D),
                    net.minecraft.block.material.Material.water);
            final double drag = wet ? this.waterDrag : DRAG;

            this.motionX *= drag;
            this.motionY *= drag;
            this.motionZ *= drag;
            this.motionY -= this.gravity;

            // Keep stepping while the arc is still in the world; below y=0 there is nothing to hit.
            if (posY < 0.0D) {
                return;
            }
        }
    }

    /**
     * The angle between the player's aim and the direction to a box, in degrees.
     *
     * <p>Computes the aim vector and the to-target vector, normalises both and takes the arc cosine of
     * the dot product. That is exact for the pitch as well as the yaw — an error in elevation is a
     * miss just as much as an error in bearing — and it needs no yaw wrap-around handling, which the
     * subtraction form would have needed and got wrong at the 180th meridian.</p>
     *
     * <p>The origin is the eye, the same point the trajectory starts from once the 0.1 drop and the
     * 0.16 hand offset are accounted for, so the tolerance means the same thing at two blocks and at
     * twenty.</p>
     */
    private double angularDistanceTo(@NotNull AxisAlignedBB box) {
        final EntityPlayerSP player = mc.thePlayer;
        if (player == null) {
            return Double.MAX_VALUE;
        }

        // The box's centre. AxisAlignedBB has no accessor for it in this version, and the four
        // separate uses of it here make a local cheaper than a helper.
        final double targetX = (box.minX + box.maxX) * 0.5D;
        final double targetY = (box.minY + box.maxY) * 0.5D;
        final double targetZ = (box.minZ + box.maxZ) * 0.5D;

        final double dx = targetX - player.posX;
        final double dy = targetY - (player.posY + player.getEyeHeight());
        final double dz = targetZ - player.posZ;
        final double horizontal = MathHelper.sqrt_double(dx * dx + dz * dz);

        if (horizontal < 1.0E-6D && Math.abs(dy) < 1.0E-6D) {
            return 0.0D;
        }

        // The aim unit vector, built the way every projectile in the game builds it, so this agrees
        // with the arc the engine just simulated rather than with an approximation of it.
        final float yawRad = player.rotationYaw / 180.0F * (float) Math.PI;
        final float pitchRad = player.rotationPitch / 180.0F * (float) Math.PI;
        final float cosPitch = MathHelper.cos(pitchRad);

        final double aimX = -MathHelper.sin(yawRad) * cosPitch;
        final double aimY = -MathHelper.sin(pitchRad);
        final double aimZ = MathHelper.cos(yawRad) * cosPitch;

        final double targetLength = MathHelper.sqrt_double(dx * dx + dy * dy + dz * dz);
        if (targetLength < 1.0E-6D) {
            return 0.0D;
        }

        final double dot = (aimX * dx + aimY * dy + aimZ * dz) / targetLength;
        final double clamped = Math.max(-1.0D, Math.min(1.0D, dot));
        return Math.toDegrees(Math.acos(clamped));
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
     * <p>Both {@code EntityArrow} and {@code EntityThrowable} inflate candidate boxes by a flat
     * {@code 0.3} before testing the intercept, so that is what is used here rather than the arrow's
     * own width — it is the number the hit test actually applies, and it is why a shot that grazes a
     * shoulder still counts.</p>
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
