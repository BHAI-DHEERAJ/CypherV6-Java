package keystrokesmod.module.impl.render;

import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.utility.font.IFont;
import keystrokesmod.utility.render.RenderUtils;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.util.BlockPos;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;

/**
 * Shows the full registry name of whatever the crosshair is on.
 *
 * <p>Blocks, items and entities each come from a different registry, and they disagree about what
 * "name" means, so all three are resolved to a canonical {@code minecraft:something} string:</p>
 * <ul>
 *     <li><b>Block</b> — {@code Block.blockRegistry.getNameForObject(block)}. Read from the
 *     {@code world.getBlockState} at the position, not the display name, so the answer is the same
 *     in every language and for the modded case too (modded registries use their own domain).</li>
 *     <li><b>Item</b> — the held item's {@code Item.getRegistryName()}, plus its stack size when it
 *     is above one. A dropped item entity is reported as {@code item} and its contents are reported
 *     on the second line, which is what makes it obvious that the thing on the ground is not the
 *     item whose name is showing.</li>
 *     <li><b>Entity</b> — {@code EntityList.getEntityString(entity)}, falling back to the class
 *     name so an entity that is not registered anywhere still reports something usable. 1.8 has no
 *     registry ids for entities: the class-string mapping is the canonical id, which is why the
 *     result reads {@code minecraft:Creeper} rather than {@code minecraft:creeper}.</li>
 * </ul>
 *
 * <p>The crosshair ray is cast here rather than reused from {@code mc.objectMouseOver} so the module
 * keeps working while the vanilla pick is suppressed by reach or a rotation module. Entities are
 * picked through an {@link AxisAlignedBB} sweep along the same ray, which is how the target under
 * the crosshair is found even when it is not the block in front of it.</p>
 *
 * <p>Purely a read. The module never sends anything, and the registry lookups are pure reads of
 * loaded state, so this is safe on any server.</p>
 */
public class Info extends Module {
    private final SliderSetting offsetX;
    private final SliderSetting offsetY;
    private final SliderSetting range;
    private final ModeSetting anchor;
    private final ButtonSetting showBlock;
    private final ButtonSetting showItem;
    private final ButtonSetting showHeld;
    private final ButtonSetting showEntity;
    private final ButtonSetting showStackSize;
    private final ButtonSetting showDistance;
    private final ButtonSetting shadow;
    private final ButtonSetting background;

    /** Entity picked by the last tick's cast, so the 2D pass does not repeat the sweep. */
    private Entity hoveredEntity;
    private BlockPos hoveredBlock;
    private ItemStack hoveredStack;

    public Info() {
        super("Info", category.render,
                "Names the block, item or entity your crosshair is on, using its full minecraft:id name.");

        this.registerSetting(offsetX = new SliderSetting("X", 4, 0, 400, 1));
        this.registerSetting(offsetY = new SliderSetting("Y", 4, 0, 400, 1));
        this.registerSetting(anchor = new ModeSetting("Anchor", new String[]{"Top left", "Bottom left", "Crosshair"}, 0,
                "Where the label is drawn."));
        this.registerSetting(range = new SliderSetting("Range", 8.0, 1.0, 64.0, 1.0, "blocks"));
        this.registerSetting(showBlock = new ButtonSetting("Block", true,
                "Report the block the crosshair is on."));
        this.registerSetting(showItem = new ButtonSetting("Dropped items", true,
                "Report what is inside a dropped item entity the crosshair is on."));
        this.registerSetting(showHeld = new ButtonSetting("Held item", false,
                "Also report the item in your own hand, on its own line."));
        this.registerSetting(showEntity = new ButtonSetting("Entity", true,
                "Report the entity under the crosshair."));
        this.registerSetting(showStackSize = new ButtonSetting("Stack size", true,
                "Append x2, x16 and so on when a stack is larger than one."));
        this.registerSetting(showDistance = new ButtonSetting("Distance", false,
                "Append how far away the block or entity is."));
        this.registerSetting(shadow = new ButtonSetting("Shadow", true,
                "Drops a shadow behind the text."));
        this.registerSetting(background = new ButtonSetting("Background", true,
                "Draws a dark plate behind the text so it stays readable over the world."));
    }

    @Override
    public String getInfo() {
        if (!Utils.nullCheck()) {
            return "";
        }

        if (hoveredEntity != null) {
            return registryName(hoveredEntity);
        }

        if (hoveredBlock != null) {
            return blockName(hoveredBlock);
        }

        return "";
    }

    /** Refresh the pick once per tick, before the frame that draws it. */
    @Override
    public void onUpdate() {
        hoveredEntity = null;
        hoveredBlock = null;
        hoveredStack = null;

        if (!Utils.nullCheck() || mc.currentScreen != null) {
            return;
        }

        final Vec3 eye = mc.thePlayer.getPositionEyes(1.0F);
        final Vec3 look = mc.thePlayer.getLook(1.0F);
        final double reach = range.getInput();
        final Vec3 end = eye.addVector(look.xCoord * reach, look.yCoord * reach, look.zCoord * reach);

        final MovingObjectPosition blockHit = mc.theWorld.rayTraceBlocks(eye, end, false, true, false);
        if (blockHit != null && blockHit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            hoveredBlock = blockHit.getBlockPos();
        }

        if (showEntity.isToggled()) {
            hoveredEntity = traceEntity(eye, end);
        }

        if (showItem.isToggled() && hoveredEntity instanceof EntityItem) {
            final ItemStack stack = ((EntityItem) hoveredEntity).getEntityItem();
            if (stack != null) {
                hoveredStack = stack;
            }
        }
    }

    @EventListener
    public void onRender2D(@NotNull Render2DEvent event) {
        if (!Utils.nullCheck() || mc.gameSettings.showDebugInfo || mc.currentScreen != null) {
            return;
        }

        final String entityLine = showEntity.isToggled() && hoveredEntity != null ? describeEntity(hoveredEntity) : null;
        final String blockLine = showBlock.isToggled() && hoveredBlock != null ? describeBlock(hoveredBlock) : null;
        final String itemLine = itemLine();

        if (entityLine == null && blockLine == null && itemLine == null) {
            return;
        }

        final IFont font = FontManager.getMinecraft();
        final int lineHeight = (int) Math.round(font.height() + 2);
        final int padding = 3;

        // Longest line wins, so the plate hugs the text instead of the window.
        int widest = 0;
        for (String line : new String[]{entityLine, blockLine, itemLine}) {
            if (line != null) {
                widest = Math.max(widest, (int) font.width(line));
            }
        }

        final ScaledResolution resolution = new ScaledResolution(mc);
        final int height = lines(entityLine, blockLine, itemLine) * lineHeight;

        final int px;
        final int py;

        switch ((int) anchor.getInput()) {
            case 1:
                px = (int) offsetX.getInput();
                py = resolution.getScaledHeight() - (int) offsetY.getInput() - height;
                break;
            case 2:
                px = resolution.getScaledWidth() / 2 - widest / 2;
                py = resolution.getScaledHeight() / 2 + (int) offsetY.getInput();
                break;
            default:
                px = (int) offsetX.getInput();
                py = (int) offsetY.getInput();
                break;
        }

        if (background.isToggled()) {
            RenderUtils.drawRoundedRectangle(px - padding, py - padding,
                    px + widest + padding, py + height + padding - 2, 3,
                    new Color(20, 20, 20, 170).getRGB());
        }

        int y = py;
        for (String line : new String[]{entityLine, blockLine, itemLine}) {
            if (line == null) {
                continue;
            }

            font.drawString(line, px, y, -1, shadow.isToggled());
            y += lineHeight;
        }
    }

    @Override
    public void onDisable() {
        hoveredEntity = null;
        hoveredBlock = null;
        hoveredStack = null;
    }

    private String itemLine() {
        if (showItem.isToggled() && hoveredStack != null) {
            return "item: " + stackName(hoveredStack);
        }

        if (!showHeld.isToggled()) {
            return null;
        }

        final ItemStack held = mc.thePlayer.getHeldItem();
        return held == null ? null : "held: " + stackName(held);
    }

    private String describeEntity(Entity entity) {
        final String name = registryName(entity);
        return showDistance.isToggled()
                ? "entity: " + name + " (" + Utils.rnd(mc.thePlayer.getDistanceToEntity(entity), 1) + "m)"
                : "entity: " + name;
    }

    private double distanceToBlockSq(BlockPos pos) {
        final double dx = mc.thePlayer.posX - (pos.getX() + 0.5D);
        final double dy = mc.thePlayer.posY + mc.thePlayer.getEyeHeight() - (pos.getY() + 0.5D);
        final double dz = mc.thePlayer.posZ - (pos.getZ() + 0.5D);
        return dx * dx + dy * dy + dz * dz;
    }

    private String describeBlock(BlockPos pos) {
        final String name = blockName(pos);
        return showDistance.isToggled()
                ? "block: " + name + " (" + Utils.rnd(MathHelper.sqrt_double(distanceToBlockSq(pos)), 1) + "m)"
                : "block: " + name;
    }

    /**
     * {@code RegistryNamespaced.getNameForObject} returns a {@link ResourceLocation}, not a String
     * like {@code Item.getRegistryName()} does. Joining through {@code toString()} is the only thing
     * available here: ResourceLocation overrides it to {@code domain:path}, which is exactly the name
     * wanted, and there is no accessor that hands back the joined form directly.
     */
    private String blockName(BlockPos pos) {
        final IBlockState state = mc.theWorld.getBlockState(pos);
        final Block block = state.getBlock();
        final ResourceLocation id = Block.blockRegistry.getNameForObject(block);
        return id == null ? block.getUnlocalizedName() : qualify(id.toString());
    }

    private String stackName(ItemStack stack) {
        if (stack.getItem() == null) {
            return stack.getUnlocalizedName();
        }

        final String name = stack.getItem().getRegistryName();
        final StringBuilder builder = new StringBuilder(name == null ? stack.getUnlocalizedName() : qualify(name));

        if (showStackSize.isToggled() && stack.stackSize > 1) {
            builder.append(" x").append(stack.stackSize);
        }

        return builder.toString();
    }

    /**
     * {@code EntityList.getEntityString} returns the raw mapping key — {@code "Creeper"}, not a
     * registry path — so the {@code minecraft:} prefix is added to make the output consistent with
     * the block and item lines. The capital letter is the 1.8 convention and matches what
     * {@code /summon} takes; lowercasing it would produce an id that does not exist in this version.
     *
     * <p>Entities that were never registered come back null and fall through to the class name,
     * which is at least recognisable.</p>
     */
    private static String registryName(Entity entity) {
        final String name = EntityList.getEntityString(entity);
        return name == null ? entity.getClass().getSimpleName() : qualify(name);
    }

    private static String qualify(String name) {
        return name.indexOf(':') >= 0 ? name : "minecraft:" + name;
    }

    /**
     * Sweeps an {@link AxisAlignedBB} along the crosshair ray and keeps the nearest entity whose box
     * the ray actually enters.
     *
     * <p>Plain distance-to-entity is wrong for this: a wide box whose centre is off to the side would
     * win over a narrow one the ray runs straight through. Expanding every candidate box by its own
     * collision border and asking for an intercept is the same approach vanilla's {@code getMouseOver}
     * uses, just without the pointer bookkeeping.</p>
     */
    private Entity traceEntity(Vec3 eye, Vec3 end) {
        final AxisAlignedBB sweep = mc.thePlayer.getEntityBoundingBox()
                .addCoord(end.xCoord - eye.xCoord, end.yCoord - eye.yCoord, end.zCoord - eye.zCoord)
                .expand(1.0, 1.0, 1.0);

        Entity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity candidate : mc.theWorld.getEntitiesWithinAABBExcludingEntity(mc.thePlayer, sweep)) {
            if (candidate == null || !candidate.canBeCollidedWith()) {
                continue;
            }

            final float border = candidate.getCollisionBorderSize();
            final AxisAlignedBB box = candidate.getEntityBoundingBox().expand(border, border, border);
            final MovingObjectPosition hit = box.calculateIntercept(eye, end);

            if (hit == null) {
                continue;
            }

            final double distance = eye.distanceTo(hit.hitVec);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }

        return best;
    }

    private static int lines(String a, String b, String c) {
        int count = 0;
        if (a != null) count++;
        if (b != null) count++;
        if (c != null) count++;
        return Math.max(count, 1);
    }
}
