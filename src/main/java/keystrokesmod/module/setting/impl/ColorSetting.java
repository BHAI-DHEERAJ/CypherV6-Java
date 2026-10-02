package keystrokesmod.module.setting.impl;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import keystrokesmod.module.setting.Setting;
import keystrokesmod.module.setting.interfaces.InputSetting;
import org.jetbrains.annotations.NotNull;

import java.util.function.Supplier;

/**
 * An ARGB colour stored as a single int. It is an {@link InputSetting} so the profile code persists
 * it through the same path as sliders and modes without any special casing: the int is read as a
 * double on the way out and cast back on the way in.
 */
public class ColorSetting extends Setting implements InputSetting {
    private final String settingName;
    private int value;

    public ColorSetting(String settingName, int defaultValue) {
        this(settingName, defaultValue, () -> true);
    }

    public ColorSetting(String settingName, int defaultValue, String toolTip) {
        this(settingName, defaultValue, () -> true, toolTip);
    }

    public ColorSetting(String settingName, int defaultValue, Supplier<Boolean> visibleCheck) {
        super(settingName, visibleCheck);
        this.settingName = settingName;
        this.value = defaultValue;
    }

    public ColorSetting(String settingName, int defaultValue, Supplier<Boolean> visibleCheck, String toolTip) {
        super(settingName, visibleCheck, toolTip);
        this.settingName = settingName;
        this.value = defaultValue;
    }

    @Override
    public String getName() {
        return this.settingName;
    }

    public int getValue() {
        return this.value;
    }

    public void setColor(int color) {
        this.value = color;
    }

    @Override
    public double getInput() {
        return this.value;
    }

    @Override
    public double getMin() {
        return 0;
    }

    @Override
    public double getMax() {
        return Integer.MAX_VALUE;
    }

    @Override
    public void setValue(double value) {
        this.value = (int) value;
    }

    @Override
    public void loadProfile(@NotNull JsonObject data) {
        if (data.has(getName()) && data.get(getName()).isJsonPrimitive()) {
            JsonPrimitive primitive = data.getAsJsonPrimitive(getName());

            if (primitive.isNumber()) {
                this.value = primitive.getAsInt();
            }
        }
    }
}