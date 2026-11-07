package keystrokesmod.utility;

import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Reads the enchantments off an item stack as names a player can read.
 *
 * <p>{@code EnchantmentHelper.getEnchantments} returns effect ids mapped to levels, and the map has
 * no order: it is built from a {@code HashMap} in vanilla, so iterating it gives a different order
 * for the same sword between runs. A nametag that shuffles its own text is worse than one that
 * shows less, so the names are sorted before they are handed out.</p>
 *
 * <p>Names come from {@code getTranslatedName}, which gives the localised name with a roman level —
 * "Sharpness V" in English, and the right thing in any other language without a table here. The one
 * exception is a single-level enchantment, where vanilla drops the numeral because "Silk Touch I"
 * reads worse than "Silk Touch".</p>
 */
public final class EnchantUtils {

    private EnchantUtils() {
    }

    /** The enchantments on {@code stack} as display names, alphabetically, or an empty list. */
    public static @NotNull List<String> getNames(@Nullable ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) {
            return Collections.emptyList();
        }

        final Map<Integer, Integer> raw = EnchantmentHelper.getEnchantments(stack);
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }

        final List<String> names = new ArrayList<>(raw.size());
        for (Map.Entry<Integer, Integer> entry : raw.entrySet()) {
            final Enchantment enchantment = Enchantment.getEnchantmentById(entry.getKey());
            if (enchantment == null) {
                // A server can send an id this client has no enchantment for; skipping it beats
                // printing a bare number into a nametag.
                continue;
            }
            names.add(enchantment.getTranslatedName(entry.getValue()));
        }

        Collections.sort(names);
        return names;
    }

    /**
     * The enchantments joined for display, truncated with a count when there are more than {@code max}.
     *
     * <p>The truncation is not cosmetic: a sword can legally carry seven enchantments on an anarchy
     * server, and seven names on a nametag is wider than the screen at arm's length.</p>
     */
    public static @NotNull String format(@Nullable ItemStack stack, int max) {
        final List<String> names = getNames(stack);
        if (names.isEmpty()) {
            return "";
        }

        final int limit = Math.max(1, max);
        final StringBuilder out = new StringBuilder();

        for (int i = 0; i < names.size() && i < limit; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(names.get(i));
        }

        if (names.size() > limit) {
            out.append(" +").append(names.size() - limit);
        }

        return out.toString();
    }

    /**
     * Compact form for tight spaces: one letter per enchantment plus its level, e.g. {@code S5 U3}.
     *
     * <p>Only the enchantments worth reading at a glance survive the abbreviation. Sharpness,
     * Protection and the rest of the damage and defence set get a letter because their level changes
     * the fight; Unbreaking and Mending do not, so they are left out of this form rather than
     * stealing width from the ones that matter.</p>
     */
    public static @NotNull String abbreviate(@Nullable ItemStack stack) {
        final List<String> shortNames = new ArrayList<>(4);

        if (stack == null || !stack.hasTagCompound()) {
            return "";
        }

        final Map<Integer, Integer> raw = EnchantmentHelper.getEnchantments(stack);

        for (Map.Entry<Integer, Integer> entry : raw.entrySet()) {
            final Enchantment enchantment = Enchantment.getEnchantmentById(entry.getKey());
            if (enchantment == null) {
                continue;
            }

            final String letter = letterFor(enchantment);
            if (letter != null) {
                shortNames.add(letter + entry.getValue());
            }
        }

        Collections.sort(shortNames);
        return String.join(" ", shortNames);
    }

    /** The short code for the combat-relevant enchantments, or null for the rest. */
    private static @Nullable String letterFor(@NotNull Enchantment enchantment) {
        if (enchantment == Enchantment.sharpness) return "S";
        if (enchantment == Enchantment.smite) return "Sm";
        if (enchantment == Enchantment.baneOfArthropods) return "B";
        if (enchantment == Enchantment.knockback) return "K";
        if (enchantment == Enchantment.fireAspect) return "F";
        if (enchantment == Enchantment.protection) return "P";
        if (enchantment == Enchantment.fireProtection) return "FP";
        if (enchantment == Enchantment.blastProtection) return "BP";
        if (enchantment == Enchantment.projectileProtection) return "PP";
        if (enchantment == Enchantment.featherFalling) return "FF";
        if (enchantment == Enchantment.thorns) return "T";
        if (enchantment == Enchantment.power) return "Pw";
        if (enchantment == Enchantment.punch) return "Pu";
        if (enchantment == Enchantment.flame) return "Fl";
        if (enchantment == Enchantment.infinity) return "Inf";
        return null;
    }
}
