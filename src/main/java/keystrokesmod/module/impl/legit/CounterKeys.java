package keystrokesmod.module.impl.legit;

import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;

/**
 * Turns a knockback bearing into the closest key press the keyboard can actually make.
 *
 * <h3>The problem this solves</h3>
 *
 * <p>A hit pushes the player along the attacker's yaw, and the player wants to move against that. The
 * keyboard offers eight directions — nothing between them — so any bearing that is not on an axis or a
 * diagonal has an irreducible remainder. That remainder is the whole game: a counter that is 45° off
 * does not stop the knockback, it converts it into sideways speed.</p>
 *
 * <p>The two existing modules both stopped short here. {@code VelocityNew} projects the counter direction
 * onto forward and left and then <i>throws one axis away</i>, so the best it ever achieves is the closer
 * of the four cardinal keys — up to 45° off, and 45° exactly when the hit arrives on a diagonal, which
 * is most of the time in practice. {@code VelocityLB} presses one key as well.</p>
 *
 * <p>Pressing two adjacent keys gives eight directions instead of four and halves the worst case to
 * 22.5°. Which of the eight is nearest is decided by comparing the two unit-key vectors directly — no
 * trigonometry, no projection thresholds to get wrong.</p>
 *
 * <h3>What this deliberately is not</h3>
 *
 * <p>The player's yaw is never turned. In 1.8 the friction after a knockback is applied on the world axis
 * ({@code motionX *= f4}), not along the look direction, so spinning the camera does not change how much
 * of the knockback survives — it only changes how much of it the player's own movement input fights.
 * Snapping the view for a movement benefit would be a lie that also throws off the crosshair, so the yaw
 * is left exactly where the player put it and only key state is touched.</p>
 */
final class CounterKeys {

    /** Smallest press is exactly one key; anything shorter is the player's own input, not a counter. */
    private static final double TAN_22_5 = Math.tan(Math.toRadians(22.5D));
    private static final double MIN_MAGNITUDE_SQ = 1.0E-6D;

    private final GameSettings settings;

    CounterKeys(GameSettings settings) {
        this.settings = settings;
    }

    /**
     * The keys to hold so the resulting movement is as close to {@code (-impulseX, -impulseZ)} as the
     * keyboard allows.
     *
     * <p>Empty when there is no horizontal impulse to counter or the keys cannot be resolved, so a
     * vertical impulse is never answered with a meaningless sideways twitch.</p>
     *
     * @param impulseX packet motion X, in the packet's own units — only the ratio to Z matters
     * @param impulseZ packet motion Z
     * @param yaw      the yaw the movement input is built from, which is the player's own view
     * @return one or two key bindings, adjacent, in no particular order
     */
    KeyBinding[] solve(double impulseX, double impulseZ, float yaw) {
        double magnitudeSq = impulseX * impulseX + impulseZ * impulseZ;
        if (magnitudeSq < MIN_MAGNITUDE_SQ) {
            return new KeyBinding[0];
        }

        // Movement is built from these two unit vectors:
        //   forward -> (-sin yaw,  cos yaw)
        //   left    -> ( cos yaw,  sin yaw)
        // with moveFlying's strafe/forward split, so the counter direction is projected onto them.
        double radians = Math.toRadians(yaw);
        double forwardX = -Math.sin(radians);
        double forwardZ = Math.cos(radians);
        double leftX = Math.cos(radians);
        double leftZ = Math.sin(radians);

        // The direction to move: opposite the impulse.
        double counterX = -impulseX;
        double counterZ = -impulseZ;

        // Projections onto the unit key vectors. Because the basis is orthonormal these are already the
        // dot products with a unit length, so comparing their magnitudes compares the cosines.
        double forwardProjection = counterX * forwardX + counterZ * forwardZ;
        double leftProjection = counterX * leftX + counterZ * leftZ;

        boolean useForward = Math.abs(forwardProjection) >= Math.abs(leftProjection) * TAN_22_5;
        boolean useLeft = Math.abs(leftProjection) >= Math.abs(forwardProjection) * TAN_22_5;

        // Never both false: if each projection were below the other's threshold the product of the two
        // thresholds would have to exceed one, and tan(22.5)^2 is 0.17.
        if (!useForward && !useLeft) {
            useForward = true;
        }

        if (useForward && useLeft) {
            return new KeyBinding[]{
                    forwardProjection > 0.0D ? settings.keyBindForward : settings.keyBindBack,
                    leftProjection > 0.0D ? settings.keyBindLeft : settings.keyBindRight
            };
        }

        if (useForward) {
            return new KeyBinding[]{
                    forwardProjection > 0.0D ? settings.keyBindForward : settings.keyBindBack
            };
        }

        return new KeyBinding[]{
                leftProjection > 0.0D ? settings.keyBindLeft : settings.keyBindRight
        };
    }
}
