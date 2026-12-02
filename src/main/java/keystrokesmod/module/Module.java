package keystrokesmod.module;

import keystrokesmod.Client;
import keystrokesmod.module.impl.client.Gui;
import keystrokesmod.module.impl.client.Notifications;
import keystrokesmod.module.impl.client.Settings;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SubMode;
import keystrokesmod.script.Script;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.i18n.I18nModule;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import scala.reflect.internal.util.WeakHashSet;

import java.util.ArrayList;

public class Module {
    /** Mouse buttons are stored as this offset plus the button index. */
    private static final int MOUSE_BASE = 1000;
    /** LWJGL's keyboard state buffer is 256 entries wide; anything past it is not a keyboard key. */
    private static final int MAX_KEY_CODE = 255;

    protected static Minecraft mc;
    @Getter
    protected final ArrayList<Setting> settings;
    private final WeakHashSet<Setting> settingsWeak;
    private final String moduleName;
    private final Module.category moduleCategory;
    private final @Nullable String toolTip;
    public boolean canBeEnabled = true;
    public boolean ignoreOnSave = false;
    @Setter
    @Getter
    public boolean hidden = false;
    public Script script = null;
    @Getter
    @Setter
    private @Nullable I18nModule i18nObject = null;
    private String prettyName;
    private String prettyInfo = "";
    @Getter
    @Setter
    private boolean enabled;
    @Getter
    private int keycode;
    private boolean isToggled = false;

    public Module(String moduleName, Module.category moduleCategory, int keycode) {
        this(moduleName, moduleCategory, keycode, null);
    }

    public Module(String moduleName, Module.category moduleCategory, int keycode, @Nullable String toolTip) {
        this.moduleName = moduleName;
        this.prettyName = moduleName;
        this.moduleCategory = moduleCategory;
        this.keycode = isValidKeybind(keycode) ? keycode : 0;
        this.toolTip = toolTip;
        this.enabled = false;
        mc = Minecraft.getMinecraft();
        this.settings = new ArrayList<>();
        this.settingsWeak = new WeakHashSet<>();
        if (!(this instanceof SubMode))
            Client.moduleCounter++;
    }

    public Module(String name, Module.category moduleCategory) {
        this(name, moduleCategory, null);
    }

    public Module(String name, Module.category moduleCategory, String toolTip) {
        this(name, moduleCategory, 0, toolTip);
    }

    public Module(@NotNull Script script) {
        this(script.name, category.scripts);
        this.script = script;
    }

    public void keybind() {
        if (!isValidKeybind(this.keycode)) {
            return;
        }

        try {
            final int key = this.keycode;
            final boolean down = key >= MOUSE_BASE
                    ? Mouse.isButtonDown(key - MOUSE_BASE)
                    : Keyboard.isKeyDown(key);

            if (down && !this.isToggled) {
                this.toggle();
            }
            this.isToggled = down;
        } catch (Exception e) {
            Utils.handleException(e, String.format("checking keyBind for module '%s'", this.getName()));
            this.keycode = 0;
        }
    }

    public final boolean canBeEnabled() {
        if (this.script != null && script.error) {
            return false;
        }
        return this.canBeEnabled;
    }

    public final void enable() {
        if (!this.canBeEnabled() || this.isEnabled()) {
            return;
        }
        this.setEnabled(true);
        ModuleManager.organizedModules.add(this);

        if (this.script != null) {
            Client.scriptManager.onEnable(script);
        } else {
            try {
                Client.EVENT_BUS.register(this);
                this.onEnable();
            } catch (Throwable e) {
                Utils.handleException(e, String.format("enable module '%s'", this.getName()));
            }
        }
    }

    public final void disable() {
        if (!this.isEnabled()) {
            return;
        }
        this.setEnabled(false);
        ModuleManager.organizedModules.remove(this);
        if (this.script != null) {
            Client.scriptManager.onDisable(script);
        } else {
            try {
                Client.EVENT_BUS.unregister(this);
                this.onDisable();
            } catch (Throwable e) {
                Utils.handleException(e, String.format("disable module '%s'", this.getName()));
            }
        }
    }

    public String getInfo() {
        return "";
    }

    public String getPrettyInfo() {
        return ModuleManager.customName.isEnabled() && ModuleManager.customName.info.isToggled()
                ? getRawPrettyInfo()
                : getInfo();
    }

    public final void setPrettyInfo(String name) {
        this.prettyInfo = name;
    }

    public String getName() {
        return this.moduleName;
    }

    public String getPrettyName() {
        return ModuleManager.customName.isEnabled()
                ? getRawPrettyName()
                : i18nObject != null ? i18nObject.getName() : getName();
    }

    public final void setPrettyName(String name) {
        this.prettyName = name;
    }

    public @Nullable String getToolTip() {
        return toolTip;
    }

    public @Nullable String getPrettyToolTip() {
        return i18nObject != null ? i18nObject.getToolTip() : getToolTip();
    }

    public String getRawPrettyName() {
        return prettyName;
    }

    public String getRawPrettyInfo() {
        return prettyInfo.isEmpty() ? getInfo() : prettyInfo;
    }

    public void registerSetting(Setting setting) {
        synchronized (settings) {
            if (settingsWeak.contains(setting))
                throw new RuntimeException("Setting '" + setting.getName() + "' is already registered in module '" + this.getName() + "'!");

            this.settingsWeak.add(setting);
            this.settings.add(setting);
            setting.setParent(this);
        }
    }

    public void registerSetting(Setting @NotNull ... setting) {
        for (Setting set : setting) {
            registerSetting(set);
        }
    }

    public void registerSetting(@NotNull Iterable<Setting> setting) {
        for (Setting set : setting) {
            registerSetting(set);
        }
    }

    @SuppressWarnings("unused")
    public void unregisterSetting(@NotNull Setting setting) {
        synchronized (settings) {
            this.settings.remove(setting);
            this.settingsWeak.remove(setting);
        }
    }

    public final Module.category moduleCategory() {
        return this.moduleCategory;
    }

    public void onEnable() throws Throwable {
    }

    public void onDisable() throws Throwable {
    }

    public void toggle() {
        if (this.isEnabled()) {
            this.disable();
            if (Settings.toggleSound.getInput() != 0) mc.thePlayer.playSound(Settings.getToggleSound(false), 1, 1);
            if (Notifications.moduleToggled.isToggled() && !(this instanceof Gui))
                Notifications.sendNotification(Notifications.NotificationTypes.INFO, "§4Disabled " + this.getPrettyName());
        } else {
            this.enable();
            if (Settings.toggleSound.getInput() != 0) mc.thePlayer.playSound(Settings.getToggleSound(true), 1, 1);
            if (Notifications.moduleToggled.isToggled() && !(this instanceof Gui))
                Notifications.sendNotification(Notifications.NotificationTypes.INFO, "§2Enabled " + this.getPrettyName());
        }

    }

    public void onUpdate() throws Throwable {
    }

    public void guiUpdate() throws Throwable {
    }

    public void guiButtonToggled(ButtonSetting b) {
    }

    /**
     * True when {@code keycode} names an input device that actually exists.
     *
     * <p>The sentinels matter here. This client stores "no bind" as {@code 0}, but profiles write
     * their top-level bind as {@code -1} and a saved config can carry anything a previous version
     * wrote. Nothing used to check, so a persisted {@code -1} reached {@code Keyboard.isKeyDown} on
     * the first frame and threw {@code IndexOutOfBoundsException} out of the 256-entry key state
     * buffer. One bad number in a JSON file should cost a bind, not a chat message on every launch.
     */
    public static boolean isValidKeybind(int keycode) {
        if (keycode >= MOUSE_BASE) {
            final int button = keycode - MOUSE_BASE;
            final int count = Mouse.getButtonCount();
            // Before the display exists the count is 0, so fall back to a plausible ceiling rather
            // than wiping every stored mouse bind on a headless or pre-window code path.
            return button >= 0 && button < (count > 0 ? count : 16);
        }
        return keycode > 0 && keycode <= MAX_KEY_CODE;
    }

    public void setBind(int keybind) {
        this.keycode = isValidKeybind(keybind) ? keybind : 0;
    }

    public enum category {
        combat,
        render,
        movement,
        player,
        world,
        minigames,
        fun,
        other,
        client,
        exploit,
        trash,
        profiles,
        scripts,
        legit,
        experimental
    }
}
