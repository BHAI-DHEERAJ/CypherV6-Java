package keystrokesmod.module.impl.other;

import com.mojang.authlib.GameProfile;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.combat.KBDisplacement;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.entity.EntityOtherPlayerMP;
import net.minecraft.entity.Entity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Spawns a still, client-side player model to test against.
 *
 * <h3>What this is</h3>
 *
 * <p>A real {@code EntityOtherPlayerMP} added to the client world, in front of you, with no server involvement
 * at all. It has a player hit box, a player model, a name tag if you want one, and a health bar. It cannot swing
 * back, take damage, or report anything to anyone. Delete it and nothing happened.</p>
 *
 * <p>The alternative — testing on a server or an alt — is slow, needs a second account, and cannot be put in
 * the exact position you want. This exists so a combat module can be checked in single player in a few
 * seconds.</p>
 *
 * <h3>What it can and cannot tell you</h3>
 *
 * <p>It is honest about being a fake. Knockback is not computed for it, because knockback is the server's job:
 * the victim's velocity is decided in {@code EntityLivingBase.knockBack} on the server and sent to the attacker
 * as an {@code S12PacketEntityVelocity}. A client-side entity has no server, so nothing will push it and you
 * will never <i>see</i> it fly.</p>
 *
 * <p>What it does verify is everything that happens before that: whether the module finds a target, whether the
 * displacement fits inside its hit box, whether the click still lands on it after the rotation, and what angle
 * it reports. Those are the parts that go wrong, and they are all decided on the client. With
 * <i>Explain</i> on, the numbers are written to chat every tick so you can watch the fit being clamped and see
 * precisely what would have been sent.</p>
 */
public class FakePlayer extends Module {
    /** How long a spawn attempt may sit queued before it is abandoned, in milliseconds. */
    private static final long SPAWN_TIMEOUT = 5000L;

    private final SliderSetting distance;
    private final SliderSetting offsetX;
    private final SliderSetting offsetY;
    private final SliderSetting health;
    private final ButtonSetting sneak;
    private final ButtonSetting showName;
    private final ButtonSetting explain;
    private final ButtonSetting removeOnWorldChange;

    /** The spawned entity, if any. Only touched on the client thread. */
    private @Nullable EntityOtherPlayerMP bot;

    /** Ids requested for removal that the world has not processed yet. */
    private final List<Integer> pendingRemoval = new ArrayList<>();

    /** Wall clock when the last spawn was requested, so a silenced failure does not look like a no-op. */
    private long spawnRequestedAt;

    /** Whether the world-change handler was reached while a spawn was still queued. */
    private boolean spawnCancelled;

    public FakePlayer() {
        super("FakePlayer", category.other,
                "Spawns a still client-side player to test combat modules against.");
        this.registerSetting(distance = new SliderSetting("Distance", 2.5, 1.0, 6.0, 0.1,
                "How far in front of you the fake is placed."));
        this.registerSetting(offsetX = new SliderSetting("Side offset", 0.0, -3.0, 3.0, 0.1,
                "How far to your right the fake is placed. Useful for testing an angle that is not head-on."));
        this.registerSetting(offsetY = new SliderSetting("Vertical offset", 0.0, -2.0, 2.0, 0.1,
                "Up or down relative to your feet, for testing pitch."));
        this.registerSetting(health = new SliderSetting("Health", 20.0, 1.0, 20.0, 1.0,
                "Health shown on the fake. Cosmetic; it takes no damage."));
        this.registerSetting(sneak = new ButtonSetting("Sneaking", false,
                "Pose the fake as sneaking, which lowers its hit box."));
        this.registerSetting(showName = new ButtonSetting("Name tag", true,
                "Show a name above the fake."));
        this.registerSetting(explain = new ButtonSetting("Explain", false,
                "Write the module's displacement figures to chat every tick, so you can watch the fit."));
        this.registerSetting(removeOnWorldChange = new ButtonSetting("Remove on world change", true,
                "Delete the fake when you change world or dimension, rather than leaving a stale entity."));
    }

    /**
     * Spawns on enable.
     *
     * <p>{@code onEnable} runs from the click that toggled the module, which is inside the ClickGUI screen, so
     * the world may not be safe to add an entity to at that instant. {@code addScheduledTask} defers it to the
     * start of the next tick, where the world is definitely not mid-update.</p>
     */
    @Override
    public void onEnable() {
        pendingRemoval.clear();
        spawnCancelled = false;
        spawnRequestedAt = System.currentTimeMillis();
        mc.addScheduledTask(this::spawn);
    }

    @Override
    public void onDisable() {
        // Deferred for the same reason: removing mid-tick while the world iterates its entity list is how a
        // ConcurrentModificationException happens.
        if (bot != null) {
            pendingRemoval.add(bot.getEntityId());
            mc.addScheduledTask(this::flushRemovals);
            bot = null;
        }
    }

    @Override
    public String getInfo() {
        if (bot == null) {
            return spawnCancelled ? "Failed" : "";
        }
        return String.format("%.1fm", mc.thePlayer == null ? 0.0D : mc.thePlayer.getDistanceToEntity(bot));
    }

    /** Retries a queued spawn, which is what happens when the world was not ready the first time. */
    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            return;
        }

        if (bot != null && (bot.isDead || bot.getEntityId() == 0)) {
            bot = null;
        }

        if (bot == null
                && System.currentTimeMillis() - spawnRequestedAt < SPAWN_TIMEOUT
                && mc.theWorld != null) {
            // The world may not have been ready when the scheduled task ran. Retrying here is cheaper than
            // failing silently, which reads to the user as the module being broken.
            spawn();
        }

        if (bot != null && explain.isToggled()) {
            explainTick();
        }
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        if (!removeOnWorldChange.isToggled()) {
            return;
        }
        bot = null;
        pendingRemoval.clear();
    }

    /**
     * Adds the entity.
     *
     * <p>Guards are deliberately heavy: this runs from a scheduled task, so the world can be null, unloaded, the
     * player can be mid-death, or the module can have been switched off between the request and the task running.
     * Any of those has to be a quiet no-op rather than a crash.</p>
     */
    private void spawn() {
        if (!isEnabled() || !Utils.nullCheck() || mc.theWorld == null) {
            return;
        }
        if (bot != null) {
            return;
        }

        final Entity player = mc.thePlayer;
        final double yaw = Math.toRadians(player.rotationYaw);

        // Forward is -sin, cos, the same basis the game uses for movement.
        final double forwardX = -Math.sin(yaw) * distance.getInput();
        final double forwardZ = Math.cos(yaw) * distance.getInput();

        // Right is cos, sin, so a positive side offset sits to the player's right.
        final double rightX = Math.cos(yaw) * offsetX.getInput();
        final double rightZ = Math.sin(yaw) * offsetX.getInput();

        final double x = player.posX + forwardX + rightX;
        final double y = player.posY + offsetY.getInput();
        final double z = player.posZ + forwardZ + rightZ;

        // Refuse to place it inside a wall, which would put it out of reach and look like a targeting bug.
        if (!isClear(x, y, z)) {
            Utils.sendMessage("&e[FakePlayer] &7No room there — move back or change the distance.");
            spawnCancelled = true;
            return;
        }

        final GameProfile profile = new GameProfile(
                UUID.nameUUIDFromBytes(("FakePlayer" + System.nanoTime()).getBytes()), "FakePlayer");

        final EntityOtherPlayerMP fake = new EntityOtherPlayerMP(mc.theWorld, profile);
        fake.setPosition(x, y, z);

        // Facing the player, so the model is looking at you rather than away — a turned back makes it hard to
        // tell whether the hit box is where you think it is.
        fake.rotationYaw = player.rotationYaw + 180.0F;
        fake.prevRotationYaw = fake.rotationYaw;
        fake.rotationYawHead = fake.rotationYaw;
        fake.prevRotationYawHead = fake.rotationYaw;
        fake.rotationPitch = -player.rotationPitch;
        fake.prevRotationPitch = fake.rotationPitch;

        fake.setHealth((float) health.getInput());
        fake.setSneaking(sneak.isToggled());

        if (!mc.theWorld.spawnEntityInWorld(fake)) {
            Utils.sendMessage("&e[FakePlayer] &7The world refused the entity.");
            spawnCancelled = true;
            return;
        }

        bot = fake;
        spawnCancelled = false;
    }

    /**
     * Whether a bounding box the size of a player fits at this position.
     *
     * <p>Tests the block the feet are in and the block the head is in, which is what a player needs. Done against
     * the block map rather than by sweeping for collisions, because the only thing that makes a fake unusable is
     * being buried.</p>
     */
    private boolean isClear(double x, double y, double z) {
        final AxisAlignedBB box = new AxisAlignedBB(
                x - 0.3D, y, z - 0.3D,
                x + 0.3D, y + 1.8D, z + 0.3D);

        if (!mc.theWorld.checkNoEntityCollision(box)) {
            return false;
        }

        // A block intersecting the box means it is inside geometry.
        for (int dy = 0; dy <= 1; dy++) {
            final BlockPos pos = new BlockPos(x, y + dy, z);
            if (mc.theWorld.getBlockState(pos).getBlock().isFullBlock()) {
                return false;
            }
        }

        return true;
    }

    private void flushRemovals() {
        if (mc.theWorld == null) {
            pendingRemoval.clear();
            return;
        }

        for (Integer id : pendingRemoval) {
            final Entity entity = mc.theWorld.getEntityByID(id);
            if (entity != null) {
                mc.theWorld.removeEntity(entity);
            }
        }
        pendingRemoval.clear();
    }

    /**
     * Writes the displacement figures to chat.
     *
     * <p>Reads the module rather than recomputing anything, so what is printed is what would actually be sent.
     * Only writes when the values change, otherwise a tick loop would bury the chat.</p>
     */
    private void explainTick() {
        final KBDisplacement kb = keystrokesmod.module.ModuleManager.kbDisplacement;
        if (kb == null || !kb.isEnabled()) {
            return;
        }

        final String info = kb.getInfo();
        if (info.equals(lastExplained)) {
            return;
        }
        lastExplained = info;
        Utils.sendMessage("&e[FakePlayer] &7KB: &f" + info);
    }

    private String lastExplained = "";

}
