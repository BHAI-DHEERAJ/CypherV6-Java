package keystrokesmod.module.impl.legit;

import keystrokesmod.event.network.AttackEntityEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.world.AntiBot;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.ContainerUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import net.minecraft.block.Block;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import org.apache.commons.lang3.tuple.Triple;

import java.util.Optional;

/**
 * Occasionally places one block in front of the player after an attack on a nearby opponent.
 * Hotbar changes use the normal game bindings, then return to the configured sword slot.
 */
public class BlockPvP extends Module {
    private enum Stage {
        IDLE,
        WAITING_FOR_BLOCK_SLOT,
        PLACE_NEXT_TICK,
        RESTORING_SWORD
    }

    private final SliderSetting swordSlot;
    private final SliderSetting blockSlot;
    private final SliderSetting chance;
    private final SliderSetting cooldown;
    private final SliderSetting targetRange;
    private final SliderSetting placeRange;
    private final ButtonSetting wallCheck;

    private Stage stage = Stage.IDLE;
    private EntityPlayer pendingTarget;
    private EntityPlayer activeTarget;
    private int activeSwordSlot = -1;
    private int activeBlockSlot = -1;
    private int tickCount;
    private int stageStartedAtTick;
    private long nextAttemptAt;

    public BlockPvP() {
        super("BlockPvP", category.combat,
                "Sometimes places one block toward an attacked player, then returns to your sword.");

        this.registerSetting(swordSlot = new SliderSetting("Sword slot", 1, 1, 9, 1,
                "Your main sword hotbar slot."));
        this.registerSetting(blockSlot = new SliderSetting("Block slot", 3, 1, 9, 1,
                "A hotbar slot with a placeable block."));
        this.registerSetting(chance = new SliderSetting("Chance", 20, 0, 100, 1,
                "% per player attack"));
        this.registerSetting(cooldown = new SliderSetting("Cooldown", 600, 0, 3000, 50,
                "Minimum time between placement attempts, in ms."));
        this.registerSetting(targetRange = new SliderSetting("Target range", 4.5, 1, 6, 0.1,
                "Maximum distance to the attacked player."));
        this.registerSetting(placeRange = new SliderSetting("Place range", 4.5, 1, 6, 0.1,
                "Maximum distance to the block's support face."));
        this.registerSetting(wallCheck = new ButtonSetting("Wall check", true,
                "Only trigger when the attacked player is visible."));
    }

    @Override
    public void onEnable() {
        resetState();
    }

    @Override
    public void onDisable() {
        // Finish any queued hotbar input in the requested sword slot before unregistering.
        if (stage != Stage.IDLE && activeSwordSlot >= 0 && Utils.nullCheck()) {
            pressHotbarSlot(activeSwordSlot + 1);
        }
        resetState();
    }

    @Override
    public String getInfo() {
        return (int) swordSlot.getInput() + " → " + (int) blockSlot.getInput();
    }

    /** Only queue uncancelled attacks, so cancelled or rejected hits do not start a swap. */
    @EventListener(priority = -3)
    public void onAttack(AttackEntityEvent event) {
        if (!(event.getTarget() instanceof EntityPlayer)
                || stage != Stage.IDLE
                || pendingTarget != null
                || System.currentTimeMillis() < nextAttemptAt) {
            return;
        }

        EntityPlayer target = (EntityPlayer) event.getTarget();
        if (!canStartFor(target)) {
            return;
        }

        double chancePercent = chance.getInput();
        if (chancePercent <= 0.0 || Utils.random() * 100.0 >= chancePercent) {
            return;
        }

        pendingTarget = target;
    }

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck()) {
            pendingTarget = null;
            activeTarget = null;
            if (stage != Stage.IDLE) {
                // Keep the saved sword slot so it can be restored after a world reconnect.
                stage = Stage.RESTORING_SWORD;
                stageStartedAtTick = tickCount;
            }
            return;
        }

        tickCount++;

        if (stage != Stage.IDLE) {
            advanceSequence();
            return;
        }

        if (pendingTarget == null) {
            return;
        }

        EntityPlayer target = pendingTarget;
        pendingTarget = null;

        if (System.currentTimeMillis() < nextAttemptAt || !canStartFor(target)) {
            return;
        }

        activeSwordSlot = getSwordSlotIndex();
        activeBlockSlot = getBlockSlotIndex();
        activeTarget = target;

        if (!pressHotbarSlot(activeBlockSlot + 1)) {
            clearSequence();
            return;
        }

        nextAttemptAt = System.currentTimeMillis() + (long) cooldown.getInput();
        stage = Stage.WAITING_FOR_BLOCK_SLOT;
        stageStartedAtTick = tickCount;
    }

    private void advanceSequence() {
        if (stage == Stage.RESTORING_SWORD) {
            if (mc.currentScreen != null) {
                if (tickCount - stageStartedAtTick >= 2) {
                    pressHotbarSlot(activeSwordSlot + 1);
                    stageStartedAtTick = tickCount;
                }
            } else if (mc.thePlayer.inventory.currentItem == activeSwordSlot) {
                clearSequence();
            } else if (tickCount - stageStartedAtTick >= 2) {
                pressHotbarSlot(activeSwordSlot + 1);
                stageStartedAtTick = tickCount;
            }
            return;
        }

        if (mc.currentScreen != null || mc.thePlayer.isDead || mc.thePlayer.deathTime != 0) {
            restoreSword();
            return;
        }

        switch (stage) {
            case WAITING_FOR_BLOCK_SLOT:
                if (mc.thePlayer.inventory.currentItem == activeBlockSlot) {
                    // Let vanilla send the held-item change before issuing the placement.
                    stage = Stage.PLACE_NEXT_TICK;
                    stageStartedAtTick = tickCount;
                } else if (tickCount - stageStartedAtTick >= 3) {
                    restoreSword();
                }
                break;

            case PLACE_NEXT_TICK:
                if (mc.thePlayer.inventory.currentItem != activeBlockSlot
                        || tickCount - stageStartedAtTick < 1) {
                    restoreSword();
                    return;
                }

                try {
                    if (canStillPlace(activeTarget)) {
                        placeOneBlock(activeTarget);
                    }
                } finally {
                    restoreSword();
                }
                break;

            default:
                clearSequence();
        }
    }

    private boolean canStartFor(EntityPlayer target) {
        if (!Utils.nullCheck() || mc.currentScreen != null
                || mc.thePlayer.isDead || mc.thePlayer.deathTime != 0 || !mc.thePlayer.isEntityAlive()
                || mc.thePlayer.isSpectator() || SlotHandler.isSilentSlot()) {
            return false;
        }

        if (ModuleManager.scaffold != null && ModuleManager.scaffold.isEnabled()) {
            return false;
        }

        int sword = getSwordSlotIndex();
        int blocks = getBlockSlotIndex();
        if (sword == blocks || mc.thePlayer.inventory.currentItem != sword
                || !hasSword(sword) || !hasPlaceableBlock(blocks)) {
            return false;
        }

        return isValidTarget(target);
    }

    private boolean canStillPlace(EntityPlayer target) {
        return target != null
                && mc.thePlayer.inventory.currentItem == activeBlockSlot
                && hasSword(activeSwordSlot)
                && hasPlaceableBlock(activeBlockSlot)
                && isValidTarget(target)
                && !SlotHandler.isSilentSlot();
    }

    private boolean isValidTarget(EntityPlayer target) {
        if (target == null || target == mc.thePlayer || target.isDead || !target.isEntityAlive()
                || target.deathTime != 0 || target.getHealth() <= 0.0F || target.isSpectator()
                || AntiBot.isBot(target) || Utils.isFriended(target) || Utils.isTeamMate(target)) {
            return false;
        }

        if (!mc.theWorld.playerEntities.contains(target)
                || mc.thePlayer.getDistanceToEntity(target) > targetRange.getInput()) {
            return false;
        }

        return !wallCheck.isToggled() || mc.thePlayer.canEntityBeSeen(target);
    }

    private boolean hasSword(int slot) {
        if (slot < 0 || slot >= 9) {
            return false;
        }
        ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
        return stack != null && stack.stackSize > 0 && stack.getItem() instanceof ItemSword;
    }

    private boolean hasPlaceableBlock(int slot) {
        if (slot < 0 || slot >= 9) {
            return false;
        }
        ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
        return stack != null && stack.stackSize > 0 && stack.getItem() instanceof ItemBlock
                && ContainerUtils.canBePlaced((ItemBlock) stack.getItem());
    }

    private void placeOneBlock(EntityPlayer target) {
        ItemStack stack = mc.thePlayer.inventory.getStackInSlot(activeBlockSlot);
        if (stack == null || !(stack.getItem() instanceof ItemBlock)) {
            return;
        }

        BlockPos targetPos = getFrontPlacementCell(target);
        if (targetPos == null || targetPos.getY() < 0 || targetPos.getY() >= 256
                || !BlockUtils.replaceable(targetPos)) {
            return;
        }

        Optional<Triple<BlockPos, EnumFacing, Vec3>> side = RotationUtils.getPlaceSide(targetPos);
        if (!side.isPresent()) {
            return;
        }

        Triple<BlockPos, EnumFacing, Vec3> hit = side.get();
        if (Utils.getEyePos().distanceTo(hit.getRight()) > placeRange.getInput()) {
            return;
        }

        Block block = ((ItemBlock) stack.getItem()).getBlock();
        AxisAlignedBB placedBox = block.getCollisionBoundingBox(
                mc.theWorld, targetPos, mc.theWorld.getBlockState(targetPos));
        if (placedBox != null && (placedBox.intersectsWith(mc.thePlayer.getEntityBoundingBox())
                || placedBox.intersectsWith(target.getEntityBoundingBox()))) {
            return;
        }

        if (mc.playerController.onPlayerRightClick(
                mc.thePlayer, mc.theWorld, stack, hit.getLeft(), hit.getMiddle(), hit.getRight().toVec3())) {
            mc.thePlayer.swingItem();
        }
    }

    /** Find the first adjacent cell in the direction of the opponent, at the player's feet. */
    private BlockPos getFrontPlacementCell(EntityPlayer target) {
        double dx = target.posX - mc.thePlayer.posX;
        double dz = target.posZ - mc.thePlayer.posZ;
        if (dx * dx + dz * dz < 1.0E-6D) {
            return null;
        }

        int directionX = 0;
        int directionZ = 0;
        if (Math.abs(dx) >= Math.abs(dz)) {
            directionX = dx > 0.0D ? 1 : -1;
        } else {
            directionZ = dz > 0.0D ? 1 : -1;
        }

        AxisAlignedBB playerBox = mc.thePlayer.getEntityBoundingBox();
        int x = directionX > 0
                ? (int) Math.ceil(playerBox.maxX)
                : directionX < 0 ? MathHelper.floor_double(playerBox.minX) - 1
                : MathHelper.floor_double(mc.thePlayer.posX);
        int z = directionZ > 0
                ? (int) Math.ceil(playerBox.maxZ)
                : directionZ < 0 ? MathHelper.floor_double(playerBox.minZ) - 1
                : MathHelper.floor_double(mc.thePlayer.posZ);

        return new BlockPos(x, MathHelper.floor_double(mc.thePlayer.posY), z);
    }

    private void restoreSword() {
        if (activeSwordSlot >= 0 && activeSwordSlot < 9
                && mc.thePlayer.inventory.currentItem != activeSwordSlot) {
            pressHotbarSlot(activeSwordSlot + 1);
        }
        stage = Stage.RESTORING_SWORD;
        stageStartedAtTick = tickCount;
        activeTarget = null;
    }

    private boolean pressHotbarSlot(int slotOneBased) {
        if (mc.gameSettings == null || slotOneBased < 1 || slotOneBased > 9) {
            return false;
        }

        KeyBinding binding = mc.gameSettings.keyBindsHotbar[slotOneBased - 1];
        int keyCode = binding.getKeyCode();
        if (keyCode == 0) {
            return false;
        }

        KeyBinding.setKeyBindState(keyCode, true);
        KeyBinding.onTick(keyCode);
        KeyBinding.setKeyBindState(keyCode, false);
        return true;
    }

    private int getSwordSlotIndex() {
        return (int) swordSlot.getInput() - 1;
    }

    private int getBlockSlotIndex() {
        return (int) blockSlot.getInput() - 1;
    }

    private void clearSequence() {
        stage = Stage.IDLE;
        activeTarget = null;
        activeSwordSlot = -1;
        activeBlockSlot = -1;
        stageStartedAtTick = tickCount;
    }

    private void resetState() {
        stage = Stage.IDLE;
        pendingTarget = null;
        activeTarget = null;
        activeSwordSlot = -1;
        activeBlockSlot = -1;
        tickCount = 0;
        stageStartedAtTick = 0;
        nextAttemptAt = 0L;
    }
}
