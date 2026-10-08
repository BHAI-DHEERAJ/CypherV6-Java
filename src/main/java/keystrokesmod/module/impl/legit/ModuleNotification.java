package keystrokesmod.module.impl.legit;

import keystrokesmod.Client;
import keystrokesmod.event.render.Render2DEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.font.CenterMode;
import keystrokesmod.utility.font.FontManager;
import keystrokesmod.utility.render.AnimationUtils;
import keystrokesmod.utility.render.ColorUtils;
import keystrokesmod.utility.render.RRectUtils;
import net.minecraft.client.gui.ScaledResolution;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class ModuleNotification extends Module {
    private static final double CARD_WIDTH = 220.0;
    private static final double CARD_HEIGHT = 38.0;
    private static final double CARD_GAP = 6.0;
    private static final double RIGHT_MARGIN = 10.0;
    private static final double BOTTOM_MARGIN = 10.0;

    private final SliderSetting duration;
    private final ButtonSetting showEnabled;
    private final ButtonSetting showDisabled;
    private final Map<Module, Boolean> states = new HashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private boolean initialized;

    public ModuleNotification() {
        super("ModuleNotification", category.render, "Animated notifications for module state changes.");
        this.registerSetting(duration = new SliderSetting("Duration", 2.5, 1.0, 6.0, 0.1, "Notification duration in seconds"));
        this.registerSetting(showEnabled = new ButtonSetting("Show enabled", true));
        this.registerSetting(showDisabled = new ButtonSetting("Show disabled", true));
    }

    @Override
    public void onEnable() {
        states.clear();
        entries.clear();
        initialized = false;
    }

    @Override
    public void onDisable() {
        states.clear();
        entries.clear();
        initialized = false;
    }

    @Override
    public void onUpdate() {
        if (Client.getModuleManager() == null) {
            return;
        }

        List<Module> modules = Client.getModuleManager().getModules();
        if (!initialized) {
            for (Module module : modules) {
                if (shouldTrack(module)) {
                    states.put(module, module.isEnabled());
                }
            }
            initialized = true;
            return;
        }

        for (Module module : modules) {
            if (!shouldTrack(module)) {
                continue;
            }

            boolean enabled = module.isEnabled();
            Boolean previous = states.put(module, enabled);
            if (previous != null && previous != enabled) {
                if ((enabled && showEnabled.isToggled()) || (!enabled && showDisabled.isToggled())) {
                    addEntry(module, enabled);
                }
            }
        }

        Iterator<Map.Entry<Module, Boolean>> iterator = states.entrySet().iterator();
        while (iterator.hasNext()) {
            if (modules.indexOf(iterator.next().getKey()) == -1) {
                iterator.remove();
            }
        }
    }

    @EventListener
    public void onRender(Render2DEvent event) {
        if (Client.mc.currentScreen == null && entries.isEmpty()) {
            return;
        }

        ScaledResolution resolution = new ScaledResolution(mc);
        long now = System.currentTimeMillis();
        for (int index = entries.size() - 1; index >= 0; index--) {
            Entry entry = entries.get(index);
            if (!entry.exiting && now >= entry.expiresAt) {
                entry.exiting = true;
                entry.exitStarted = now;
            }

            double targetX = entry.exiting
                    ? resolution.getScaledWidth() + CARD_WIDTH + 20.0
                    : resolution.getScaledWidth() - CARD_WIDTH - RIGHT_MARGIN;
            double targetY = resolution.getScaledHeight() - BOTTOM_MARGIN - CARD_HEIGHT
                    - index * (CARD_HEIGHT + CARD_GAP);
            entry.x.setAnimation(targetX, entry.exiting ? 24.0 : 18.0);
            entry.y.setAnimation(targetY, 18.0);

            if (entry.exiting && now - entry.exitStarted > 350L) {
                entries.remove(index);
                continue;
            }

            render(entry, resolution, now);
        }
    }

    private void addEntry(Module module, boolean enabled) {
        ScaledResolution resolution = new ScaledResolution(mc);
        String name = ColorUtils.stripColor(module.getPrettyName());
        entries.add(new Entry(
                name,
                enabled,
                System.currentTimeMillis() + (long) (duration.getInput() * 1000.0),
                new AnimationUtils(resolution.getScaledWidth() + CARD_WIDTH + 20.0),
                new AnimationUtils(resolution.getScaledHeight() - BOTTOM_MARGIN - CARD_HEIGHT)
        ));
    }

    private void render(Entry entry, ScaledResolution resolution, long now) {
        double x = entry.x.getValue();
        double y = entry.y.getValue();
        double visible = clamp((resolution.getScaledWidth() + 20.0 - x) / (CARD_WIDTH + 30.0), 0.0, 1.0);
        int alpha = (int) (visible * 235.0);
        if (alpha <= 0) {
            return;
        }

        Color accent = entry.enabled
                ? new Color(82, 224, 194, alpha)
                : new Color(255, 99, 131, alpha);
        Color background = new Color(13, 16, 28, alpha);
        Color secondary = new Color(172, 181, 201, alpha);
        Color title = entry.enabled ? accent : accent;
        double progress = entry.exiting ? 0.0 : clamp((entry.expiresAt - now) / (duration.getInput() * 1000.0), 0.0, 1.0);

        RRectUtils.drawRound(x, y, CARD_WIDTH, CARD_HEIGHT, 7.0, background);
        RRectUtils.drawRound(x + 1.0, y + 7.0, 3.0, CARD_HEIGHT - 14.0, 2.0, accent);
        RRectUtils.drawRound(x + 14.0, y + 10.0, 18.0, 18.0, 9.0, accent);
        FontManager.regular16.drawString(entry.enabled ? "+" : "-", x + 23.0, y + 19.0, CenterMode.XY, false, new Color(13, 16, 28, alpha).getRGB());
        FontManager.regular16.drawString(entry.enabled ? "MODULE ENABLED" : "MODULE DISABLED", x + 40.0, y + 11.0, CenterMode.Y, false, title.getRGB());
        FontManager.productSans16.drawString(entry.name, x + 40.0, y + 25.0, CenterMode.Y, false, new Color(245, 247, 255, alpha).getRGB());
        if (progress > 0.0) {
            RRectUtils.drawRound(x + 14.0, y + CARD_HEIGHT - 4.0, (CARD_WIDTH - 28.0) * progress, 2.0, 1.0, accent);
        }
    }

    private boolean shouldTrack(Module module) {
        return module != this && !(module instanceof Gui);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static class Entry {
        private final String name;
        private final boolean enabled;
        private final long expiresAt;
        private final AnimationUtils x;
        private final AnimationUtils y;
        private boolean exiting;
        private long exitStarted;

        private Entry(String name, boolean enabled, long expiresAt, AnimationUtils x, AnimationUtils y) {
            this.name = name;
            this.enabled = enabled;
            this.expiresAt = expiresAt;
            this.x = x;
            this.y = y;
        }
    }
}
