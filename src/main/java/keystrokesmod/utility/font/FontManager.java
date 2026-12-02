package keystrokesmod.utility.font;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIntImmutablePair;
import keystrokesmod.utility.font.impl.FontRenderer;
import keystrokesmod.utility.font.impl.FontUtil;
import keystrokesmod.utility.font.impl.MinecraftFontRenderer;
import lombok.Getter;
import net.minecraft.client.gui.ScaledResolution;
import org.jetbrains.annotations.NotNull;

import static keystrokesmod.Client.mc;

import java.util.Map;

public class FontManager {
    public static FontRenderer
            regular16, regular22,
            icon20,
            productSans16,
            productSans20,
            productSansMedium,
            tenacity16,
            tenacity20,
            poppins16,
            poppins18,
            poppins20,
            poppinsMedium16,
            poppinsMedium18,
            poppinsMedium20,
            poppinsSemiBold16,
            poppinsSemiBold18;

    private static int prevScale;
    private static final Map<ObjectIntImmutablePair<Fonts>, FontRenderer> fontsMap = new Object2ObjectOpenHashMap<>(10);

    static {

        ScaledResolution sr = new ScaledResolution(mc);

        int scale = sr.getScaleFactor();

        if (scale != prevScale) {
            prevScale = scale;

            regular16 = getFont(Fonts.REGULAR, 16);
            regular22 = getFont(Fonts.REGULAR, 22);
            icon20 = getFont(Fonts.ICON, 20);
            productSans16 = getFont(Fonts.PRODUCT_SANS_REGULAR, 16);
            productSans20 = getFont(Fonts.PRODUCT_SANS_REGULAR, 20);
            productSansMedium = getFont(Fonts.PRODUCT_SANS_MEDIUM, 22);
            tenacity16 = getFont(Fonts.TENACITY, 16);
            tenacity20 = getFont(Fonts.TENACITY, 20);
            poppins16 = getFont(Fonts.POPPINS_REGULAR, 16);
            poppins18 = getFont(Fonts.POPPINS_REGULAR, 18);
            poppins20 = getFont(Fonts.POPPINS_REGULAR, 20);
            poppinsMedium16 = getFont(Fonts.POPPINS_MEDIUM, 16);
            poppinsMedium18 = getFont(Fonts.POPPINS_MEDIUM, 18);
            poppinsMedium20 = getFont(Fonts.POPPINS_MEDIUM, 20);
            poppinsSemiBold16 = getFont(Fonts.POPPINS_SEMI_BOLD, 16);
            poppinsSemiBold18 = getFont(Fonts.POPPINS_SEMI_BOLD, 18);
        }
    }

    public static FontRenderer getFont(Fonts font, int size) {
        final ObjectIntImmutablePair<Fonts> data = ObjectIntImmutablePair.of(font, size);
        if (fontsMap.containsKey(data)) {
            return fontsMap.get(data);
        } else {
            FontRenderer renderer = new FontRenderer(FontUtil.getResource(font.toString(), size));
            fontsMap.put(data, renderer);
            return renderer;
        }
    }

    public static MinecraftFontRenderer getMinecraft() {
        return MinecraftFontRenderer.INSTANCE;
    }

    public enum Fonts {
        REGULAR("Regular", "regular.ttf"),
        ICON("Icon", "icon.ttf"),
        PRODUCT_SANS_REGULAR("ProductSans regular", "product_sans_regular.ttf"),
        PRODUCT_SANS_MEDIUM("ProductSans medium", "product_sans_medium.ttf"),
        TENACITY("Tenacity", "tenacity.ttf"),
        // Poppins is SIL OFL 1.1, see fonts/POPPINS_LICENSE.txt. Latin subset, converted losslessly
        // from the official @fontsource WOFF because Java's Font.createFont only accepts TTF/OTF.
        POPPINS_REGULAR("Poppins", "poppins_regular.ttf"),
        POPPINS_MEDIUM("Poppins Medium", "poppins_medium.ttf"),
        POPPINS_SEMI_BOLD("Poppins SemiBold", "poppins_semibold.ttf"),
        MAPLESTORY("Maplestory", "MAPLESTORY_OTF_BOLD.OTF");

        @Getter
        private final String prettyName;
        private final String filename;

        Fonts(String prettyName, String filename) {
            this.prettyName = prettyName;
            this.filename = filename;
        }

        @Override
        public @NotNull String toString() {
            return filename;
        }
    }
}