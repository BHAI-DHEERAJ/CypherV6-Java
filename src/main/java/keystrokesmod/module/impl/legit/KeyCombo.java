package keystrokesmod.module.impl.legit;

import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * A short press of up to three keys at once, restored to the real hardware state afterwards.
 *
 * <p>{@link KeyPulse} presses one key, which is all a jump or a sneak needs. Countering a knockback is
 * not one key: the keyboard can only express eight directions, and the bearing a hit arrives on is
 * rarely one of them, so the closest approach is usually two keys at once. Splitting that into two
 * independent pulses would let them be released a tick apart, which is a direction that never existed
 * for the whole press.</p>
 *
 * <p>Unlike {@code KeyPulse}, a key the player is already holding is not skipped. On a movement axis the
 * player's own key is usually the <i>wrong</i> direction and is precisely what has to be released for
 * the counter to mean anything — so it is recorded, released, and put back if it was down. Keys that
 * were not down are released at the end rather than assumed released, because
 * {@code KeyBinding.setKeyBindState} is global state and leaving it set leaves the player walking.</p>
 */
final class KeyCombo {

    private final int[] codes = new int[4];
    private final boolean[] restoreTo = new boolean[4];
    private int count;
    private int releaseAtTick;
    private boolean active;

    /**
     * Presses all of {@code keys} for at least one tick.
     *
     * @return true if anything was pressed, i.e. at least one key was not already down at this state
     */
    boolean press(int currentTick, int durationTicks, KeyBinding... keys) {
        if (active || keys == null || keys.length == 0) {
            return false;
        }

        int n = 0;
        for (KeyBinding key : keys) {
            if (key == null) {
                continue;
            }
            int code = key.getKeyCode();
            if (code == 0) {
                continue;
            }
            codes[n] = code;
            restoreTo[n] = isPhysicallyDown(code);
            n++;
            if (n == codes.length) {
                break;
            }
        }

        if (n == 0) {
            return false;
        }

        count = n;
        active = true;
        releaseAtTick = currentTick + Math.max(1, durationTicks);

        for (int i = 0; i < count; i++) {
            KeyBinding.setKeyBindState(codes[i], true);
            KeyBinding.onTick(codes[i]);
        }
        return true;
    }

    /** Counts down in ticks. Called at the head of every tick, so a one-tick press lasts one update. */
    void update(int currentTick) {
        if (active && currentTick >= releaseAtTick) {
            release();
        }
    }

    boolean isActive() {
        return active;
    }

    void release() {
        if (!active) {
            return;
        }

        for (int i = 0; i < count; i++) {
            KeyBinding.setKeyBindState(codes[i], restoreTo[i]);
        }

        active = false;
        count = 0;
        releaseAtTick = 0;
    }

    private static boolean isPhysicallyDown(int code) {
        if (code == 0) {
            return false;
        }
        return code < 0 ? Mouse.isButtonDown(code + 100) : Keyboard.isKeyDown(code);
    }
}
