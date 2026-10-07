package keystrokesmod.module.impl.legit;

import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/** One-tick-or-longer key pulse that restores the real hardware state when it ends. */
final class KeyPulse {
    private int keyCode;
    private int releaseAtTick;
    private boolean active;

    boolean press(KeyBinding key, int currentTick, int durationTicks) {
        if (active || key == null) {
            return false;
        }

        int code = key.getKeyCode();
        if (code == 0 || key.isKeyDown() || isPhysicallyDown(code)) {
            return false;
        }

        keyCode = code;
        releaseAtTick = currentTick + Math.max(1, durationTicks);
        active = true;
        KeyBinding.setKeyBindState(keyCode, true);
        KeyBinding.onTick(keyCode);
        return true;
    }

    void update(int currentTick) {
        if (active && currentTick >= releaseAtTick) {
            release();
        }
    }

    void release() {
        if (!active) {
            return;
        }

        KeyBinding.setKeyBindState(keyCode, isPhysicallyDown(keyCode));
        active = false;
        keyCode = 0;
        releaseAtTick = 0;
    }

    private static boolean isPhysicallyDown(int code) {
        if (code == 0) {
            return false;
        }
        return code < 0 ? Mouse.isButtonDown(code + 100) : Keyboard.isKeyDown(code);
    }
}
