package keystrokesmod.module.impl.legit;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.other.SlotHandler;
import keystrokesmod.module.impl.other.anticheats.utils.world.PlayerRotation;
import keystrokesmod.module.impl.world.Scaffold;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.script.classes.Vec3;
import keystrokesmod.utility.BlockUtils;
import keystrokesmod.utility.ContainerUtils;
import keystrokesmod.utility.RotationUtils;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.aim.AimSimulator;
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockTNT;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityTNTPrimed;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemCloth;
import net.minecraft.item.ItemStack;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import org.apache.commons.lang3.tuple.Triple;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.stream.Collectors;

public class BedDefenderLB extends Module {
    private final ModeSetting pattern;
    private final SliderSetting layers;
    private final SliderSetting roofLayers;
    private final SliderSetting floorLayers;
    private final SliderSetting minCps;
    private final SliderSetting maxCps;
    private final SliderSetting range;
    private final SliderSetting aimSpeed;
    private final SliderSetting accuracy;
    private final SliderSetting tntDetectRange;
    private final SliderSetting enemyDetectRange;
    private final ButtonSetting autoSwitch;
    private final ButtonSetting sneak;
    private final ButtonSetting floorDefense;
    private final ButtonSetting roofDefense;
    private final ButtonSetting cornerPillars;
    private final ButtonSetting tntAutoRoof;
    private final ButtonSetting smartOrder;
    private final ButtonSetting completeUnsneak;
    private final ButtonSetting emergencyBoost;
    private final ButtonSetting debugInfo;

    private BlockPos placeBlock;
    private EnumFacing placeFacing;
    private Vec3 placeHit;
    private long nextPlace;
    private int targetIndex;
    private int lastSlot = -1;
    private boolean wasSneaking;
    private boolean isComplete;
    private boolean emergencyMode;
    private int completedTicks;
    private int totalToPlace;
    private int totalPlaced;
    private long lastTntDetected;
    private List<Triple<BlockPos, EnumFacing, Vec3>> lastDefendList = new ArrayList<>();

    public BedDefenderLB() {
        super("BedDefenderLB", category.legit,
                "Enhanced bed defense: walls, roof, floor, pillars, TNT counter");
        this.registerSetting(pattern = new ModeSetting("Pattern",
                new String[]{"Basic", "Butterfly", "Diagonal", "Box", "Fortress", "Bunker", "Igloo", "Citadel"}, 1));
        this.registerSetting(layers = new SliderSetting("Wall layers", 2, 1, 5, 1));
        this.registerSetting(roofLayers = new SliderSetting("Roof layers", 2, 1, 5, 1));
        this.registerSetting(floorLayers = new SliderSetting("Floor layers", 1, 0, 3, 1));
        this.registerSetting(minCps = new SliderSetting("Min CPS", 3, 1, 12, 1));
        this.registerSetting(maxCps = new SliderSetting("Max CPS", 6, 1, 12, 1));
        this.registerSetting(range = new SliderSetting("Range", 4.5, 3.0, 6.0, 0.1));
        this.registerSetting(aimSpeed = new SliderSetting("Aim speed", 30, 1, 180, 1));
        this.registerSetting(accuracy = new SliderSetting("Accuracy", 4, 1, 30, 1));
        this.registerSetting(tntDetectRange = new SliderSetting("TNT detect range", 8, 3, 20, 1));
        this.registerSetting(enemyDetectRange = new SliderSetting("Enemy detect range", 10, 3, 30, 1));
        this.registerSetting(autoSwitch = new ButtonSetting("Auto switch wool", true));
        this.registerSetting(sneak = new ButtonSetting("Sneak while placing", true));
        this.registerSetting(floorDefense = new ButtonSetting("Floor defense", true));
        this.registerSetting(roofDefense = new ButtonSetting("Roof defense", true));
        this.registerSetting(cornerPillars = new ButtonSetting("Corner pillars", true));
        this.registerSetting(tntAutoRoof = new ButtonSetting("TNT auto-thicken roof", true));
        this.registerSetting(smartOrder = new ButtonSetting("Smart block order", true));
        this.registerSetting(completeUnsneak = new ButtonSetting("Unsneak when done", true));
        this.registerSetting(emergencyBoost = new ButtonSetting("Emergency CPS boost", true));
        this.registerSetting(debugInfo = new ButtonSetting("Debug info", false));
    }

    @Override
    public void onDisable() {
        placeBlock = null;
        placeFacing = null;
        placeHit = null;
        targetIndex = 0;
        isComplete = false;
        emergencyMode = false;
        completedTicks = 0;
        totalToPlace = 0;
        totalPlaced = 0;
        lastDefendList.clear();
        if (lastSlot != -1) {
            SlotHandler.setCurrentSlot(lastSlot);
            lastSlot = -1;
        }
        if (wasSneaking) {
            wasSneaking = false;
            restoreSneak();
        }
    }

    @Override
    public void guiUpdate() {
        Utils.correctValue(minCps, maxCps);
    }

    @Override
    public String getInfo() {
        String base = pattern.getSelected() + " x" + (int) layers.getInput();
        if (emergencyMode) base += " §c⚠EMG";
        if (isComplete) base += " §a✓";
        if (debugInfo.isToggled()) {
            base += " [" + totalPlaced + "/" + totalToPlace + "]";
        }
        return base;
    }

    // ==================== THREAT DETECTION ====================

    private boolean isTntNearby() {
        if (mc.theWorld == null) return false;
        double range = tntDetectRange.getInput();
        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity instanceof EntityTNTPrimed) {
                if (mc.thePlayer.getDistanceToEntity(entity) <= range) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isEnemyNearby() {
        if (mc.theWorld == null) return false;
        double range = enemyDetectRange.getInput();
        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity instanceof net.minecraft.entity.player.EntityPlayer
                    && entity != mc.thePlayer
                    && !((net.minecraft.entity.player.EntityPlayer) entity).isDead) {
                if (mc.thePlayer.getDistanceToEntity(entity) <= range) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isTntBlockNearby(BlockPos bedPos) {
        // Check for TNT blocks that could be triggered near the bed
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (BlockUtils.getBlock(bedPos.add(dx, dy, dz)) instanceof BlockTNT) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ==================== MAIN LOGIC ====================

    @EventListener
    public void onPreUpdate(PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        // --- Threat assessment ---
        boolean tntNear = isTntNearby();
        boolean enemyNear = isEnemyNearby();
        if (tntNear) {
            lastTntDetected = System.currentTimeMillis();
        }
        // Stay in emergency for 5 seconds after last TNT detected
        emergencyMode = tntNear ||
                (System.currentTimeMillis() - lastTntDetected < 5000 && emergencyBoost.isToggled());

        // --- Item check ---
        ItemStack heldItem = mc.thePlayer.getHeldItem();
        if (heldItem == null || !(heldItem.getItem() instanceof ItemBlock)
                || !ContainerUtils.canBePlaced((ItemBlock) heldItem.getItem())) {
            if (autoSwitch.isToggled()) {
                int slot = getWoolSlot();
                if (slot != -1) {
                    if (mc.thePlayer.inventory.currentItem != slot) {
                        lastSlot = mc.thePlayer.inventory.currentItem;
                        SlotHandler.setCurrentSlot(slot);
                    }
                } else {
                    resetPlacement();
                    return;
                }
            } else {
                resetPlacement();
                return;
            }
        }

        // --- Get defense positions ---
        List<Triple<BlockPos, EnumFacing, Vec3>> poses = getNeedToDefend();
        lastDefendList = poses;

        if (poses.isEmpty()) {
            // All blocks placed - defense complete
            if (!isComplete) {
                isComplete = true;
                completedTicks = 0;
            }
            completedTicks++;

            // Unsneak after defense is complete
            if (completeUnsneak.isToggled() && wasSneaking && completedTicks > 10) {
                wasSneaking = false;
                restoreSneak();
            }

            // Restore slot after completion
            if (lastSlot != -1 && completedTicks > 20) {
                SlotHandler.setCurrentSlot(lastSlot);
                lastSlot = -1;
            }
            return;
        }

        // Defense not yet complete
        isComplete = false;
        completedTicks = 0;

        if (targetIndex >= poses.size()) {
            targetIndex = 0;
        }

        Triple<BlockPos, EnumFacing, Vec3> target = poses.get(targetIndex);
        placeBlock = target.getLeft();
        placeFacing = target.getMiddle();
        placeHit = target.getRight();

        if (Utils.getEyePos().distanceTo(placeHit) > range.getInput()) {
            // Try next target instead of resetting entirely
            targetIndex++;
            if (targetIndex >= poses.size()) {
                targetIndex = 0;
            }
            return;
        }

        // --- Aim rotation ---
        float placeYaw = PlayerRotation.getYaw(placeHit);
        float placePitch = PlayerRotation.getPitch(placeHit);

        float speed = (float) aimSpeed.getInput();
        if (emergencyMode && emergencyBoost.isToggled()) {
            speed = Math.min(180, speed * 2.5f); // Much faster aim in emergency
        }

        mc.thePlayer.rotationYaw = (float) AimSimulator.rotMove(
                placeYaw, mc.thePlayer.rotationYaw, speed);
        mc.thePlayer.rotationPitch = (float) AimSimulator.rotMove(
                placePitch, mc.thePlayer.rotationPitch, speed);

        double yawDiff = MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - placeYaw);
        double pitchDiff = mc.thePlayer.rotationPitch - placePitch;
        if (Math.abs(yawDiff) > accuracy.getInput()
                || Math.abs(pitchDiff) > accuracy.getInput()) {
            return;
        }

        // --- Sneak ---
        if (sneak.isToggled() && !isComplete) {
            wasSneaking = true;
            KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), true);
        }

        // --- Place ---
        float minC = (float) minCps.getInput();
        float maxC = (float) maxCps.getInput();
        if (emergencyMode && emergencyBoost.isToggled()) {
            // Boost CPS during emergency
            minC = Math.min(12, minC * 2);
            maxC = Math.min(12, maxC * 2);
        }
        float cps = (float) Utils.randomizeDouble(minC, maxC);

        if (System.currentTimeMillis() >= nextPlace) {
            if (mc.playerController.onPlayerRightClick(
                    mc.thePlayer, mc.theWorld, mc.thePlayer.getHeldItem(),
                    placeBlock, placeFacing, placeHit.toVec3())) {
                mc.thePlayer.swingItem();
                nextPlace = System.currentTimeMillis() + (long) (1000.0 / Math.max(1.0, cps));
                targetIndex++;
                totalPlaced++;
            }
        }
    }

    private void resetPlacement() {
        placeBlock = null;
        placeFacing = null;
        placeHit = null;
        targetIndex = 0;
        isComplete = false;
        if (lastSlot != -1) {
            SlotHandler.setCurrentSlot(lastSlot);
            lastSlot = -1;
        }
        if (wasSneaking) {
            wasSneaking = false;
            restoreSneak();
        }
    }

    private int getWoolSlot() {
        int woolSlot = ContainerUtils.getSlot(ItemCloth.class);
        if (woolSlot != -1) {
            return woolSlot;
        }
        return Scaffold.getSlot();
    }

    // ==================== PATTERN OFFSETS ====================

    private @NotNull List<int[]> patternOffsets() {
        switch ((int) pattern.getInput()) {
            case 0: // Basic - 4 cardinal
                return Arrays.asList(
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0});
            case 1: // Butterfly - 4 cardinal + 4 diagonal
                return Arrays.asList(
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0},
                        new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1});
            case 2: // Diagonal - 4 diagonal only
                return Arrays.asList(
                        new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1});
            case 3: // Box - full 3x3 ring
                return Arrays.asList(
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0},
                        new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1},
                        new int[]{2, 0}, new int[]{-2, 0}, new int[]{0, 2}, new int[]{0, -2});
            case 4: // Fortress - thick walls + corners extended
                return Arrays.asList(
                        // Inner ring
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0},
                        new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1},
                        // Outer ring
                        new int[]{2, 0}, new int[]{-2, 0}, new int[]{0, 2}, new int[]{0, -2},
                        new int[]{2, 1}, new int[]{2, -1}, new int[]{-2, 1}, new int[]{-2, -1},
                        new int[]{1, 2}, new int[]{1, -2}, new int[]{-1, 2}, new int[]{-1, -2},
                        new int[]{2, 2}, new int[]{2, -2}, new int[]{-2, 2}, new int[]{-2, -2});
            case 5: // Bunker - everything within radius 2 (filled)
                List<int[]> bunker = new ArrayList<>();
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (dx == 0 && dz == 0) continue; // skip bed pos
                        bunker.add(new int[]{dx, dz});
                    }
                }
                return bunker;
            case 6: // Igloo - dome shape (smaller at top)
                return Arrays.asList(
                        // Base ring
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0},
                        new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1},
                        // Outer ring (ground level only)
                        new int[]{2, 0}, new int[]{-2, 0}, new int[]{0, 2}, new int[]{0, -2},
                        new int[]{2, 1}, new int[]{2, -1}, new int[]{-2, 1}, new int[]{-2, -1},
                        new int[]{1, 2}, new int[]{1, -2}, new int[]{-1, 2}, new int[]{-1, -2});
            case 7: // Citadel - maximum defense, radius 3
                List<int[]> citadel = new ArrayList<>();
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        citadel.add(new int[]{dx, dz});
                    }
                }
                return citadel;
            default:
                return Arrays.asList(
                        new int[]{0, 1}, new int[]{0, -1}, new int[]{1, 0}, new int[]{-1, 0});
        }
    }

    // ==================== ROOF OFFSETS ====================

    /**
     * Returns offsets for the roof at a given height layer.
     * Shrinks the roof for igloo pattern to create a dome.
     */
    private @NotNull List<int[]> roofOffsets(int roofLayer) {
        int patIdx = (int) pattern.getInput();

        // Igloo: shrink roof each layer up
        if (patIdx == 6) {
            int maxRadius = Math.max(0, 2 - roofLayer);
            if (maxRadius == 0) return Collections.singletonList(new int[]{0, 0});
            List<int[]> offsets = new ArrayList<>();
            for (int dx = -maxRadius; dx <= maxRadius; dx++) {
                for (int dz = -maxRadius; dz <= maxRadius; dz++) {
                    offsets.add(new int[]{dx, dz});
                }
            }
            return offsets;
        }

        // For other patterns, use the same horizontal offsets as walls
        List<int[]> base = patternOffsets();
        // Also fill the center of the roof (above the bed)
        List<int[]> roof = new ArrayList<>(base);
        roof.add(new int[]{0, 0}); // Cover directly above bed
        return roof;
    }

    // ==================== FLOOR OFFSETS ====================

    private @NotNull List<int[]> floorOffsets() {
        // Floor covers the same area as the base pattern + center
        List<int[]> base = patternOffsets();
        List<int[]> floor = new ArrayList<>(base);
        floor.add(new int[]{0, 0});
        return floor;
    }

    // ==================== CORNER PILLAR OFFSETS ====================

    private @NotNull List<int[]> cornerOffsets() {
        return Arrays.asList(
                new int[]{1, 1}, new int[]{1, -1}, new int[]{-1, 1}, new int[]{-1, -1});
    }

    // ==================== BLOCK PRIORITY ====================

    /**
     * Assigns a priority value - lower = more important = placed first.
     * Roof blocks get highest priority when TNT is detected.
     */
    private int getBlockPriority(BlockPos pos, BlockPos bedPos, BlockCategory category) {
        int priority = category.basePriority;

        // During TNT threat, prioritize roof heavily
        if (emergencyMode && tntAutoRoof.isToggled()) {
            if (category == BlockCategory.ROOF) {
                priority -= 100; // Very high priority
                // Higher roof layers closer = more important
                int heightAboveBed = pos.getY() - bedPos.getY();
                priority -= (10 - heightAboveBed);
            }
        }

        // Closer to bed = more important
        double distToBed = Math.sqrt(
                Math.pow(pos.getX() - bedPos.getX(), 2) +
                Math.pow(pos.getZ() - bedPos.getZ(), 2));
        priority += (int) (distToBed * 2);

        return priority;
    }

    private enum BlockCategory {
        FLOOR(30),    // placed last
        WALL(20),     // default
        ROOF(15),     // high priority
        PILLAR(10);   // highest priority (structural)

        final int basePriority;
        BlockCategory(int basePriority) {
            this.basePriority = basePriority;
        }
    }

    // ==================== DEFENSE CALCULATION ====================

    private @NotNull List<Triple<BlockPos, EnumFacing, Vec3>> getNeedToDefend() {
        final BlockPos playerPos = new BlockPos(mc.thePlayer).up();
        final Vec3 eyePos = Utils.getEyePos();
        final List<BlockPos> box = BlockUtils.getAllInBox(
                playerPos.add(-6, -6, -6), playerPos.add(6, 6, 6));

        final List<int[]> offsets = patternOffsets();
        final int wallLayerCount = (int) layers.getInput();
        final int roofLayerCount = (int) roofLayers.getInput();
        final int floorLayerCount = (int) floorLayers.getInput();

        // Use a map to avoid duplicates and track priority
        final Map<BlockPos, PriorityEntry> entryMap = new LinkedHashMap<>();

        for (BlockPos block : box) {
            if (!(BlockUtils.getBlock(block) instanceof BlockBed)) continue;

            // === WALLS ===
            for (int layer = 0; layer < wallLayerCount; layer++) {
                for (int[] offset : offsets) {
                    BlockPos wallPos = block.add(offset[0], layer, offset[1]);
                    addPlaceWithPriority(wallPos, eyePos, entryMap,
                            getBlockPriority(wallPos, block, BlockCategory.WALL));
                }
            }

            // === ROOF ===
            if (roofDefense.isToggled()) {
                for (int roofLayer = 0; roofLayer < roofLayerCount; roofLayer++) {
                    // Emergency: add extra roof layers
                    int extraRoof = (emergencyMode && tntAutoRoof.isToggled()) ? 2 : 0;
                    int currentRoofY = wallLayerCount + roofLayer;

                    List<int[]> roofOff = roofOffsets(roofLayer);
                    for (int[] offset : roofOff) {
                        BlockPos roofPos = block.add(offset[0], currentRoofY, offset[1]);
                        addPlaceWithPriority(roofPos, eyePos, entryMap,
                                getBlockPriority(roofPos, block, BlockCategory.ROOF));
                    }

                    // Extra thick roof in emergency
                    for (int extra = 1; extra <= extraRoof; extra++) {
                        int extraY = currentRoofY + roofLayerCount + extra;
                        for (int[] offset : roofOff) {
                            BlockPos extraPos = block.add(offset[0], extraY, offset[1]);
                            addPlaceWithPriority(extraPos, eyePos, entryMap,
                                    getBlockPriority(extraPos, block, BlockCategory.ROOF));
                        }
                    }
                }
            }

            // === FLOOR ===
            if (floorDefense.isToggled() && floorLayerCount > 0) {
                List<int[]> floorOff = floorOffsets();
                for (int floorLayer = 1; floorLayer <= floorLayerCount; floorLayer++) {
                    for (int[] offset : floorOff) {
                        BlockPos floorPos = block.add(offset[0], -floorLayer, offset[1]);
                        addPlaceWithPriority(floorPos, eyePos, entryMap,
                                getBlockPriority(floorPos, block, BlockCategory.FLOOR));
                    }
                }
            }

            // === CORNER PILLARS ===
            if (cornerPillars.isToggled()) {
                List<int[]> corners = cornerOffsets();
                int pillarHeight = wallLayerCount + roofLayerCount;
                for (int[] corner : corners) {
                    for (int y = 0; y < pillarHeight; y++) {
                        BlockPos pillarPos = block.add(corner[0], y, corner[1]);
                        addPlaceWithPriority(pillarPos, eyePos, entryMap,
                                getBlockPriority(pillarPos, block, BlockCategory.PILLAR));
                    }
                }
            }

            // === TNT BLOCK DEFENSE ===
            // If TNT block is nearby, add extra layers around the bed at the same Y
            if (isTntBlockNearby(block)) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dy = -1; dy <= wallLayerCount + roofLayerCount; dy++) {
                            BlockPos extraPos = block.add(dx, dy, dz);
                            if (dx == 0 && dz == 0 && dy == 0) continue;
                            addPlaceWithPriority(extraPos, eyePos, entryMap,
                                    getBlockPriority(extraPos, block, BlockCategory.WALL) - 50);
                        }
                    }
                }
            }
        }

        // Convert to list and sort
        List<Map.Entry<BlockPos, PriorityEntry>> sortedEntries = new ArrayList<>(entryMap.entrySet());
        if (smartOrder.isToggled()) {
            // Sort by priority (lower = first), then by distance
            sortedEntries.sort(Comparator.comparingInt((Map.Entry<BlockPos, PriorityEntry> e) ->
                            e.getValue().priority)
                    .thenComparingDouble(e -> e.getValue().distance));
        } else {
            // Sort by Y level (bottom up), then distance
            sortedEntries.sort(Comparator
                    .comparingInt((Map.Entry<BlockPos, PriorityEntry> e) ->
                            e.getKey().getY())
                    .thenComparingDouble(e -> e.getValue().distance));
        }

        List<Triple<BlockPos, EnumFacing, Vec3>> result = new ArrayList<>();
        for (Map.Entry<BlockPos, PriorityEntry> entry : sortedEntries) {
            result.add(entry.getValue().triple);
        }

        totalToPlace = result.size();
        return result;
    }

    private static class PriorityEntry {
        final Triple<BlockPos, EnumFacing, Vec3> triple;
        final int priority;
        final double distance;

        PriorityEntry(Triple<BlockPos, EnumFacing, Vec3> triple, int priority, double distance) {
            this.triple = triple;
            this.priority = priority;
            this.distance = distance;
        }
    }

    private void addPlaceWithPriority(BlockPos pos, Vec3 eyePos,
                                       Map<BlockPos, PriorityEntry> out, int priority) {
        if (!BlockUtils.replaceable(pos)) return;
        Optional<Triple<BlockPos, EnumFacing, Vec3>> place = RotationUtils.getPlaceSide(pos);
        if (!place.isPresent()) return;
        double dist = place.get().getRight().distanceTo(eyePos);
        if (dist > range.getInput()) return;

        PriorityEntry entry = new PriorityEntry(place.get(), priority, dist);
        // Keep the higher priority (lower number) entry if duplicate
        PriorityEntry existing = out.get(pos);
        if (existing == null || priority < existing.priority) {
            out.put(pos, entry);
        }
    }

    private void restoreSneak() {
        boolean pressed = mc.gameSettings.keyBindSneak.isKeyDown();
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), pressed);
    }
}