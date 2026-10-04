package keystrokesmod.module.impl.legit;

import keystrokesmod.utility.Utils;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Murder Mystery role detection, shared so every module that needs it agrees.
 *
 * <p>Murder Mystery has no scoreboard packets for roles to read, so both signals here come from
 * the held item: the murderer carries a blade and the bow carrier carries a bow. That makes the
 * answer wrong the moment the player swaps slots, which is why callers that care (see
 * {@code Remember murderer}) keep a memory instead of re-asking every tick.</p>
 *
 * <p>Display names are only consulted as a fallback, because Hypixel renames blades and bows to
 * coloured names on some game modes.</p>
 */
public final class MurderRoles {

    /**
     * Blades the murderer may hold. Kept as a list of Items rather than name matching alone so a
     * renamed or enchanted blade still counts, and includes the throwables the mode hands out as
     * blades so they are not mistaken for an innocent holding junk.
     */
    private static final List<Item> KNIFE_ITEMS = Collections.unmodifiableList(new ArrayList<Item>() {{
        add(Items.wooden_sword);
        add(Items.stone_sword);
        add(Items.golden_sword);
        add(Items.iron_sword);
        add(Items.diamond_sword);
        add(Items.wooden_axe);
        add(Items.stone_axe);
        add(Items.golden_axe);
        add(Items.iron_axe);
        add(Items.diamond_axe);
        add(Items.stick);
        add(Items.blaze_rod);
        add(Items.stone_shovel);
        add(Items.diamond_shovel);
        add(Items.quartz);
        add(Items.golden_pickaxe);
        add(Items.carrot_on_a_stick);
        add(Items.bone);
        add(Items.shears);
    }});

    private MurderRoles() {
    }

    /** True while {@code en} is visibly holding something that reads as a blade. */
    public static boolean isMurderer(EntityPlayer en) {
        if (en.getHeldItem() == null) {
            return false;
        }
        String name = displayName(en);
        if (name.contains("knife") || name.contains("sword") || name.contains("shank")) {
            return true;
        }
        return KNIFE_ITEMS.contains(en.getHeldItem().getItem());
    }

    /** True while {@code en} is visibly holding a bow. */
    public static boolean isBowHolder(EntityPlayer en) {
        if (en.getHeldItem() == null) {
            return false;
        }
        if (en.getHeldItem().getItem() instanceof ItemBow) {
            return true;
        }
        return displayName(en).contains("bow");
    }

    private static String displayName(EntityPlayer en) {
        return en.getHeldItem().hasDisplayName()
                ? Utils.stripColor(en.getHeldItem().getDisplayName()).toLowerCase()
                : "";
    }
}