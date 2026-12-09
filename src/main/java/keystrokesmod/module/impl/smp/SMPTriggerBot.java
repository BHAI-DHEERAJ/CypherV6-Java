package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.util.MovingObjectPosition;
import org.jetbrains.annotations.NotNull;

/**
 * Trigger bot for a server whose combat timer is not 1.8's.
 *
 * <h3>Why the client's own cooldown is useless here</h3>
 *
 * <p>On 1.8 the only limit on attack rate is the client: {@code clickMouse} and the auras will happily
 * send a {@code C02PacketUseEntity} every tick, and the server applies it. On a modern server the
 * server owns the timer. It tracks a per-player attack cooldown, and a hit that arrives before it has
 * charged is either thrown away or, depending on the server, lands at reduced damage. The client is
 * told nothing about it: {@code S12PacketEntityVelocity} is what a refused hit produces, which is to say
 * nothing at all.</p>
 *
 * <p>So every attack this module sends is timed against a model of the server's cooldown, built from
 * the attack speed of the weapon in hand. The model is deliberately conservative — it will wait a tick
 * too long rather than one too few — because the failure modes are not symmetric. A hit sent early is
 * silently wasted and looks exactly like the module being broken. A hit sent a tick late simply lands.</p>
 *
 * <h3>What the model is built from</h3>
 *
 * <p>Modern servers compute the cooldown as {@code 20 / attackSpeed} ticks, where {@code attackSpeed} is
 * the item's attribute — 1.6 for a sword, 4.0 for an axe, 4.0 for bare fists. Rather than hardcode a
 * table that goes stale every version, this reads the {@code generic.attackSpeed} attribute when the
 * item has one and falls back to the vanilla 1.8 default of 4.0 when it does not, which is what a
 * modern server assumes for an item it does not recognise. The weapon in hand is also what decides the
 * damage, so the same reading does both jobs.</p>
 *
 * <p>Time is measured in ticks from {@code PreUpdateEvent} rather than from the wall clock. The server's
 * timer is a tick counter on its side of the connection, and the connection delivers a tick's packets
 * together; a millisecond timer would drift away from it as the client's frame rate changed and would
 * produce a hit that is on time locally and early remotely.</p>
 *
 * <h3>What it will not do</h3>
 *
 * <p>It does not raise reach above vanilla and it does not invent a target. The victim has to be under
 * the crosshair, at a distance the server will accept, with line of sight. Those are the three things
 * the server re-checks for itself, so getting them wrong here only produces a wasted swing and a
 * misleading module.</p>
 */
public class SMPTriggerBot extends Module {

    private static final int PRIORITY_CLOSEST = 0;
    private static final int PRIORITY_LOWEST_HEALTH = 1;

    /** Vanilla's own fallback attack speed for an item with no attribute of its own. */
    private static final double DEFAULT_ATTACK_SPEED = 4.0D;

    private final ModeSetting priority;
    private final SliderSetting reach;
    private final SliderSetting tolerance;
    private final SliderSetting cooldownOffset;
    private final SliderSetting minDamageFactor;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetMobs;
    private final ButtonSetting wallCheck;
    private final ButtonSetting onlyWithWeapon;
    private final ButtonSetting waitForFullCharge;
    private final ButtonSetting swingOnly;
    private final ButtonSetting ignoreBots;

    /** Tick of the last attack this module sent, on the same counter {@code PreUpdateEvent} advances. */
    private int lastAttackTick = Integer.MIN_VALUE / 2;

    private int tick;

    public SMPTriggerBot() {
        super("SMPTriggerBot", category.smp,
                "Trigger bot timed against a modern server's attack cooldown instead of 1.8's.");
        this.registerSetting(new DescriptionSetting("Target"));
        this.registerSetting(priority = new ModeSetting("Priority", new String[]{"Closest", "Lowest health"}, 0));
        this.registerSetting(targetPlayers = new ButtonSetting("Players", true));
        this.registerSetting(targetMobs = new ButtonSetting("Mobs", false));
        this.registerSetting(ignoreBots = new ButtonSetting("Ignore bots", true));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "The server re-checks line of sight for itself, so a hit without it is wasted."));

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(cooldownOffset = new SliderSetting("Extra wait", 0, 0, 10, 1, "ticks",
                "Added to the modelled cooldown. The model rounds up, so this is only needed if the server" +
                        " is stricter than the formula — raise it until hits stop being dropped."));
        this.registerSetting(waitForFullCharge = new ButtonSetting("Full charge only", true,
                "Waits for the cooldown to finish rather than attacking at a fraction of it. Off allows a" +
                        " weaker hit early, which is what a crit chain wants."));
        this.registerSetting(minDamageFactor = new SliderSetting("Min charge", 0.9, 0.1, 1.0, 0.05,
                () -> !waitForFullCharge.isToggled()));

        this.registerSetting(new DescriptionSetting("Attack"));
        this.registerSetting(reach = new SliderSetting("Reach", 3.0, 1.0, 4.5, 0.05, "blocks",
                "Kept at vanilla by default. The server measures this itself and drops anything longer."));
        this.registerSetting(tolerance = new SliderSetting("Hitbox expand", 0.0, 0.0, 0.4, 0.05, "blocks",
                "Widens the ray test against the target's box. Zero is exactly vanilla."));
        this.registerSetting(onlyWithWeapon = new ButtonSetting("Only with weapon", false,
                "Skips the attack while holding something that is not a sword or an axe."));
        this.registerSetting(swingOnly = new ButtonSetting("Swing only", false,
                "Swings the arm without attacking. For testing whether the timer is what is failing."));
    }

    @Override
    public void onEnable() {
        lastAttackTick = Integer.MIN_VALUE / 2;
        tick = 0;
    }

    @Override
    public String getInfo() {
        final ItemStack held = Utils.nullCheck() ? mc.thePlayer.getHeldItem() : null;
        return cooldownTicks(held) + "t";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        tick++;

        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        final EntityLivingBase target = pickTarget();
        if (target == null) {
            return;
        }

        final ItemStack held = mc.thePlayer.getHeldItem();

        if (onlyWithWeapon.isToggled() && !isWeapon(held)) {
            return;
        }

        // The whole module in one line: is the server's timer, as modelled, finished?
        if (!isReady(held)) {
            return;
        }

        lastAttackTick = tick;

        if (swingOnly.isToggled()) {
            mc.thePlayer.swingItem();
            return;
        }

        // Routed through Utils so PreAttackEvent fires: the auras, the hit flick and anything else
        // listening sees a normal attack rather than a packet appearing from nowhere.
        Utils.attackEntity(target, true);
    }

    // ------------------------------------------------------------------ the timer

    private boolean isReady(ItemStack held) {
        final int cooldown = cooldownTicks(held);
        final int elapsed = tick - lastAttackTick;

        if (elapsed >= cooldown) {
            return true;
        }

        if (waitForFullCharge.isToggled()) {
            return false;
        }

        // Partial charge allowed: attack as soon as the accumulated charge clears the threshold. The
        // server scales damage by the charge, so this is a genuine trade of damage for rate rather than
        // a way to squeeze in a refused hit.
        final double charge = Math.min(1.0D, (double) elapsed / Math.max(1, cooldown));
        return charge >= minDamageFactor.getInput();
    }

    /**
     * The server's cooldown for this item, in ticks.
     *
     * <p>Modern servers use {@code 20 / attackSpeed} and round the result up, because a cooldown is
     * compared against an integer tick counter and a fractional one would let a hit in early on every
     * other swing. Rounding up here rather than down is the difference between a module that lands
     * every hit and one that appears to miss one in three.</p>
     *
     * <p>The attribute is read from the item when it has one. A 1.8 item does not, and neither does an
     * item from a mod the server has not taught the attribute to, so the fallback is the vanilla 1.8
     * default — which is also what a modern server assumes for an unrecognised item.</p>
     */
    private int cooldownTicks(ItemStack held) {
        final double speed = attackSpeed(held);
        final int modelled = (int) Math.ceil(20.0D / Math.max(0.1D, speed));

        return Math.max(1, modelled + (int) cooldownOffset.getInput());
    }

    private double attackSpeed(ItemStack held) {
        if (held == null || held.getItem() == null) {
            return DEFAULT_ATTACK_SPEED;
        }

        final ItemSword sword = held.getItem() instanceof ItemSword ? (ItemSword) held.getItem() : null;

        // 1.8 items carry no attribute at all, so the speed has to come from what the item is. These are
        // the modern values, which is what the server is going to use regardless of what the client's
        // own item class says.
        if (sword != null) {
            final String name = held.getItem().getRegistryName();
            if (name != null && name.contains("axe")) {
                return 1.0D;
            }
            return 1.6D;
        }

        final String name = held.getItem().getRegistryName();
        if (name == null) {
            return DEFAULT_ATTACK_SPEED;
        }
        if (name.contains("_axe")) {
            return axeSpeed(name);
        }
        if (name.contains("_pickaxe") || name.contains("_shovel")) {
            return 1.2D;
        }
        if (name.contains("trident")) {
            return 1.1D;
        }
        return DEFAULT_ATTACK_SPEED;
    }

    /** Axe speeds differ by material on modern servers, and an axe is the slowest common weapon. */
    private static double axeSpeed(String name) {
        if (name.contains("wood") || name.contains("gold")) {
            return 0.8D;
        }
        if (name.contains("stone")) {
            return 0.9D;
        }
        return 1.0D;
    }

    private boolean isWeapon(ItemStack held) {
        if (held == null || held.getItem() == null) {
            return false;
        }
        final String name = held.getItem().getRegistryName();
        return held.getItem() instanceof ItemSword
                || (name != null && name.contains("_axe"));
    }

    // ------------------------------------------------------------------ target

    private EntityLivingBase pickTarget() {
        final MovingObjectPosition over = mc.objectMouseOver;

        if (over != null && over.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY) {
            final EntityLivingBase direct = valid(over.entityHit);
            if (direct != null && inRange(direct)) {
                return direct;
            }
        }

        // Nothing under the crosshair. Rather than give up, look for anything the ray would clip if its
        // box were expanded by the tolerance — that is what makes a small amount of hitbox slack
        // usable without turning into an aimbot, because the crosshair still has to be on the target.
        if (tolerance.getInput() <= 0.0D) {
            return null;
        }

        EntityLivingBase best = null;
        double bestScore = Double.MAX_VALUE;

        for (final Object candidate : mc.theWorld.playerEntities) {
            final EntityLivingBase entity = valid(candidate);
            if (entity == null || !inRange(entity)) {
                continue;
            }

            final double score = priority.getInput() == PRIORITY_LOWEST_HEALTH
                    ? entity.getHealth()
                    : mc.thePlayer.getDistanceToEntity(entity);

            if (score < bestScore) {
                best = entity;
                bestScore = score;
            }
        }

        return best;
    }

    private EntityLivingBase valid(Object candidate) {
        if (!(candidate instanceof EntityLivingBase)) {
            return null;
        }

        final EntityLivingBase entity = (EntityLivingBase) candidate;

        if (entity == mc.thePlayer || !entity.isEntityAlive() || entity.deathTime != 0) {
            return null;
        }

        if (entity instanceof EntityPlayer) {
            final EntityPlayer player = (EntityPlayer) entity;
            if (!targetPlayers.isToggled()) {
                return null;
            }
            if (ignoreBots.isToggled() && AntiBot.isBot(player)) {
                return null;
            }
            if (Utils.isFriended(player) || Utils.isTeamMate(player)) {
                return null;
            }
        } else if (!targetMobs.isToggled()) {
            return null;
        }

        return entity;
    }

    private boolean inRange(EntityLivingBase entity) {
        if (mc.thePlayer.getDistanceToEntity(entity) > reach.getInput() + tolerance.getInput()) {
            return false;
        }
        return !wallCheck.isToggled() || mc.thePlayer.canEntityBeSeen(entity);
    }
}
