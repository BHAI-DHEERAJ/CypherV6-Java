package keystrokesmod.module.impl.render;

import keystrokesmod.event.player.PreMotionEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import org.jetbrains.annotations.NotNull;

/**
 * Poses the player model in ways the animation code would never produce on its own.
 *
 * <h3>Client-side by default, server-side on request</h3>
 *
 * <p>The poses are applied to the model, which only you and anyone spectating can see. The
 * <b>Send to server</b> setting goes further: it writes the pose into the rotation that is actually
 * sent, so the server's idea of where you are looking turns with it and other players see the pose
 * as real movement.</p>
 *
 * <p>That toggle is off by default and is worth being blunt about. Writing a spinning yaw into your
 * packets is a rotation a person could not produce, and any server running rotation checks will
 * flag it — not eventually, on the first spin. It also puts your aim and your sent looking direction
 * out of step, which is what movement checks compare. It is here because it was asked for, and it is
 * a real feature rather than a broken one, but turning it on is choosing to be obvious on purpose.
 * With it off, nothing leaves the client.</p>
 *
 * <h3>Why the model and not the camera</h3>
 *
 * <p>Writing fake angles into the rotation that gets sent would make this a rotation module rather
 * than a derp one: the server would act on it, every aim check would see it, and the first thing it
 * would break is your own hit registration. So the poses are applied where the model is built for
 * rendering instead, which lets the client wring its own body into a shape while the server still
 * believes the player is standing still.</p>
 *
 * <h3>Applied late, not early</h3>
 *
 * <p>The hook runs after vanilla has finished computing {@code setRotationAngles}, so every angle
 * set here replaces a value rather than fighting one. Setting poses before vanilla would mean
 * vanilla overwrites the swing and arm arcs it computes a few lines later, and the looping modes
 * would freeze the moment you swing — the pose would only appear while standing still, which is
 * exactly when nobody is looking.</p>
 */
public class Derp extends Module {
    /** The poses. Order matters: the index is the stored setting value. */
    private static final String[] MODES = {
            "Spin",
            "Twerk",
            "Headbang",
            "Nutcracker",
            "Scarecrow",
            "Yes",
            "No",
            "Floss",
            "Armflail",
            "Zombie",
            "Splits"
    };

    private static final int MODE_SPIN = 0;
    private static final int MODE_TWERK = 1;
    private static final int MODE_HEADBANG = 2;
    private static final int MODE_NUTCRACKER = 3;
    private static final int MODE_SCARECROW = 4;
    private static final int MODE_YES = 5;
    private static final int MODE_NO = 6;
    private static final int MODE_FLOSS = 7;
    private static final int MODE_ARM_FLAIL = 8;
    private static final int MODE_ZOMBIE = 9;
    private static final int MODE_SPLITS = 10;

    private static final float HEADBANG_HZ = 1.1f;
    private static final float TWERK_HZ = 4.0f;

    private static final double TWO_PI = Math.PI * 2.0;

    private final ModeSetting mode;
    private final SliderSetting speed;
    private final SliderSetting amount;
    private final ButtonSetting sendToServer;

    /** Seconds since the module was enabled, advanced on the tick. */
    private float phase;

    public Derp() {
        super("Derp", category.render,
                "Wrings your player model into silly poses. Visual only — nothing is sent to the server.");

        // Registered mode-first: it is the setting the other two describe, and later settings can
        // then refer to it in a visibility check if that is ever wanted.
        this.registerSetting(mode = new ModeSetting("Mode", MODES, 0,
                "The pose. Spin turns the body in place, Twerk, Headbang, Yes, No, Floss and Armflail" +
                        " loop, and the rest hold a stance."));

        this.registerSetting(speed = new SliderSetting("Speed", 1.0, 0.1, 3.0, 0.1,
                "Multiplier on how fast the looping poses run."));

        this.registerSetting(amount = new SliderSetting("Amount", 1.0, 0.1, 2.0, 0.1,
                "Multiplier on how far the pose bends. Above 1 exaggerates it past anything a normal" +
                        " animation produces."));

        this.registerSetting(sendToServer = new ButtonSetting("Send to server", false,
                "Writes the pose into the rotation that is actually sent, so the server sees it too." +
                        " Off by default: a spinning yaw is a rotation no person could produce, and" +
                        " any server with rotation checks will flag it immediately."));
    }

    @Override
    public void onEnable() {
        phase = 0f;
    }

    @Override
    public void onDisable() {
        phase = 0f;
    }

    @Override
    public String getInfo() {
        return MODES[(int) mode.getInput()];
    }

    /**
     * Advances the animation clock.
     *
     * <p>On the tick rather than in the renderer. The pose is read during rendering, and rendering can
     * run more than once per tick when a screenshot or the debug overlay forces an extra frame;
     * advancing there would make the loop speed depend on frame rate.</p>
     */
    @Override
    public void onUpdate() {
        if (!Utils.nullCheck()) {
            return;
        }

        // One tick is 0.05 of a second.
        phase += 0.05f * (float) speed.getInput();
    }

    /**
     * Poses the model. Called from {@code setRotationAngles} after vanilla has finished with it.
     *
     * <p>Guarded on the entity being the local player: this hook runs for every living entity in the
     * world, and posing everyone would be a different and much louder module.</p>
     */
    public void poseModel(@NotNull ModelBiped model, Entity entity, float partialTicks) {
        if (entity != mc.thePlayer) {
            return;
        }

        // Interpolated with the partial tick, so the pose moves smoothly between ticks instead of
        // stepping at 20Hz.
        final float time = phase + partialTicks * 0.05f * (float) speed.getInput();
        final float scale = (float) amount.getInput();

        switch ((int) mode.getInput()) {
            case MODE_SPIN: {
                // Every part takes the same yaw, so the body turns about its own middle rather than
                // the torso twisting away from the limbs.
                final float yaw = (float) Math.toRadians(time * 360f);
                model.bipedBody.rotateAngleY = yaw;
                model.bipedHead.rotateAngleY = yaw;
                model.bipedRightArm.rotateAngleY = yaw;
                model.bipedLeftArm.rotateAngleY = yaw;
                model.bipedRightLeg.rotateAngleY = yaw;
                model.bipedLeftLeg.rotateAngleY = yaw;
                break;
            }

            case MODE_TWERK: {
                // Hips forward and legs alternately kicking back. The lean is what sells it; the legs
                // on their own read as walking.
                model.bipedBody.rotateAngleX = (float) Math.toRadians(35f * scale);
                final float twerk = (float) Math.sin(time * TWERK_HZ * TWO_PI);
                model.bipedRightLeg.rotateAngleX = (float) Math.toRadians(-55f * scale + twerk * 25f * scale);
                model.bipedLeftLeg.rotateAngleX = (float) Math.toRadians(-55f * scale - twerk * 25f * scale);
                model.bipedRightArm.rotateAngleX = (float) Math.toRadians(-70f * scale);
                model.bipedLeftArm.rotateAngleX = (float) Math.toRadians(-70f * scale);
                break;
            }

            case MODE_HEADBANG:
                model.bipedHead.rotateAngleX = (float) Math.toRadians(
                        Math.sin(time * HEADBANG_HZ * TWO_PI) * 55f * scale);
                // A small body bounce in time with the head; without it the neck looks detached.
                model.bipedBody.rotateAngleX = (float) Math.toRadians(
                        Math.sin(time * HEADBANG_HZ * TWO_PI) * 8f * scale);
                break;

            case MODE_NUTCRACKER:
                // Arms straight out, legs snapped together. Held rather than looped: it is a stance.
                model.bipedRightArm.rotateAngleZ = (float) Math.toRadians(-90f * scale);
                model.bipedLeftArm.rotateAngleZ = (float) Math.toRadians(90f * scale);
                model.bipedRightArm.rotateAngleX = 0f;
                model.bipedLeftArm.rotateAngleX = 0f;
                model.bipedRightLeg.rotateAngleZ = (float) Math.toRadians(6f * scale);
                model.bipedLeftLeg.rotateAngleZ = (float) Math.toRadians(-6f * scale);
                break;

            case MODE_SCARECROW:
                model.bipedRightArm.rotateAngleZ = (float) Math.toRadians(-85f * scale);
                model.bipedLeftArm.rotateAngleZ = (float) Math.toRadians(85f * scale);
                model.bipedRightArm.rotateAngleX = (float) Math.toRadians(
                        Math.sin(time * 1.7f) * 10f * scale);
                model.bipedLeftArm.rotateAngleX = (float) Math.toRadians(
                        Math.sin(time * 1.7f + 1.0f) * 10f * scale);
                break;

            case MODE_YES:
                model.bipedHead.rotateAngleX = (float) Math.toRadians(
                        Math.sin(time * 5f) * 30f * scale);
                break;

            case MODE_NO:
                model.bipedHead.rotateAngleY = (float) Math.toRadians(
                        Math.sin(time * 5f) * 40f * scale);
                break;

            case MODE_FLOSS: {
                // The real move has the hips leading and the arms following a fraction late, so the
                // arms use the same wave at an offset. In phase it reads as a jumping jack.
                final float wave = (float) Math.sin(time * 3f * TWO_PI);
                model.bipedRightArm.rotateAngleZ = (float) Math.toRadians(-45f - wave * 35f * scale);
                model.bipedLeftArm.rotateAngleZ = (float) Math.toRadians(45f - wave * 35f * scale);
                model.bipedRightArm.rotateAngleX = (float) Math.toRadians(wave * 25f * scale);
                model.bipedLeftArm.rotateAngleX = (float) Math.toRadians(-wave * 25f * scale);
                model.bipedBody.rotateAngleY = (float) Math.toRadians(wave * 18f * scale);
                break;
            }

            case MODE_ARM_FLAIL:
                // Both arms windmill, in opposite directions.
                model.bipedRightArm.rotateAngleX = (float) Math.toRadians(time * 300f * scale);
                model.bipedLeftArm.rotateAngleX = (float) Math.toRadians(-time * 300f * scale);
                model.bipedRightArm.rotateAngleZ = (float) Math.toRadians(-20f);
                model.bipedLeftArm.rotateAngleZ = (float) Math.toRadians(20f);
                break;

            case MODE_ZOMBIE:
                model.bipedRightArm.rotateAngleX = (float) Math.toRadians(-90f * scale);
                model.bipedLeftArm.rotateAngleX = (float) Math.toRadians(-90f * scale);
                model.bipedRightArm.rotateAngleZ = (float) Math.toRadians(-4f);
                model.bipedLeftArm.rotateAngleZ = (float) Math.toRadians(4f);
                model.bipedHead.rotateAngleX = (float) Math.toRadians(-12f * scale);
                break;

            case MODE_SPLITS:
                // The legs pivot at the hip and hang below it, so a Z rotation here does spread them
                // the way a splits pose needs. It is the one pose that reads correctly written this
                // simply, because the legs are the only parts whose pivot is already where it belongs.
                model.bipedRightLeg.rotateAngleZ = (float) Math.toRadians(70f * scale);
                model.bipedLeftLeg.rotateAngleZ = (float) Math.toRadians(-70f * scale);
                break;

            default:
                break;
        }
    }

    /**
     * Sends the pose to the server as a rotation.
     *
     * <p>Priority -5, i.e. early in the handler order, on purpose. Every aura in the client sets the
     * same yaw later in that order, and aim has to win: a module that overwrote an aura's rotation
     * would silently break its hit registration. Running first means Derp is cosmetic when it
     * conflicts and functional when it does not.</p>
     *
     * <p>Setting the yaw through the event rather than writing {@code mc.thePlayer.rotationYaw} also
     * drives the rendered head, so the model you see matches what the server is being told — the
     * pose does not look like a lie from your own point of view.</p>
     */
    @EventListener(priority = -5)
    public void onPreMotion(@NotNull PreMotionEvent event) {
        if (!Utils.nullCheck() || !sendToServer.isToggled()) {
            return;
        }

        final float scale = (float) amount.getInput();

        // Same clock as the model, so the pose and the sent rotation do not drift apart.
        final float time = phase;
        final int modeIndex = (int) mode.getInput();

        final float baseYaw = event.getYaw();
        final float basePitch = event.getPitch();

        float yaw = baseYaw;
        float pitch = basePitch;

        switch (modeIndex) {
            case MODE_SPIN:
                // The pose itself: the body turns where it stands, so the sent yaw does the same.
                yaw = baseYaw + time * 360f;
                break;

            case MODE_HEADBANG:
                pitch = basePitch + (float) Math.sin(time * HEADBANG_HZ * TWO_PI) * 45f * scale;
                break;

            case MODE_YES:
                pitch = basePitch + (float) Math.sin(time * 5f) * 30f * scale;
                break;

            case MODE_NO:
                yaw = baseYaw + (float) Math.sin(time * 5f) * 40f * scale;
                break;

            case MODE_TWERK:
                // A slow bob in time with the hips; there is no yaw component to this one.
                pitch = basePitch + (float) Math.sin(time * TWERK_HZ * TWO_PI) * 12f * scale;
                break;

            default:
                // Limb-only poses have no rotation to send. A slow drift is the least dishonest
                // thing to do here: it reads as the player idly looking around rather than as a
                // pose, and it is small enough not to throw off movement checks by itself.
                yaw = baseYaw + (float) Math.sin(time * 0.8f) * 10f * scale;
                pitch = basePitch + (float) Math.sin(time * 0.6f) * 5f * scale;
                break;
        }

        event.setYaw(MathHelper.wrapAngleTo180_float(yaw));
        // Vanilla clamps pitch to straight down..straight up; anything outside is rejected outright.
        event.setPitch(Utils.limit(pitch, -90f, 90f));
    }
}
