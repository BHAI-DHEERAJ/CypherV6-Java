package keystrokesmod.module.impl.smp;

import keystrokesmod.event.network.ReceivePacketEvent;
import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.entity.projectile.EntityFishHook;
import net.minecraft.item.ItemFishingRod;
import net.minecraft.network.play.server.S29PacketSoundEffect;
import org.jetbrains.annotations.NotNull;

/**
 * Casts, waits, and reels in on the splash.
 *
 * <h3>How a bite is detected</h3>
 *
 * <p>From the sound packet, not from the bobber's motion. The server sends an {@code S29PacketSoundEffect}
 * splash at the bobber's position when something bites. Motion is the wrong signal: the bobber bobs
 * constantly in water, and a threshold on its velocity fires on every wave.</p>
 *
 * <p>The sound is also the only reliable signal through a 1.8 client on a modern server. A modern server
 * sends the bite as a sound effect for compatibility, but does not necessarily move the bobber entity the
 * way 1.8 did, so a module reading position would see nothing at all.</p>
 *
 * <h3>Why the reel is a use-key press</h3>
 *
 * <p>Reeling in is a right click with a fishing rod in hand. There is no packet for it that the server
 * will accept as a reel; {@code CPacketPlayerTryUseItem} is how a modern client sends it and a 1.8 client
 * has no equivalent, so the only path that works on both is to make the client's own right-click happen.
 * That is a key state, held for one tick — the same shape as a real click.</p>
 */
public class AutoFish extends Module {

    private static final int STATE_IDLE = 0;
    private static final int STATE_WAITING = 1;
    private static final int STATE_REELING = 2;
    private static final int STATE_RECASTING = 3;

    /** Vanilla's bite window is under a second; this is the longest a bite can take to be noticed. */
    private static final int BITE_TIMEOUT = 60;
    /** Delay between the reel and the next cast, so the server sees two distinct actions. */
    private static final int RECAST_DELAY = 15;

    private final SliderSetting recastDelay;
    private final ButtonSetting reelOnSplash;
    private final ButtonSetting castWhenIdle;

    private int state = STATE_IDLE;
    private int timer;
    private boolean reelPressed;

    public AutoFish() {
        super("AutoFish", category.smp, "Casts, watches for the splash, and reels in.");

        this.registerSetting(new DescriptionSetting("Fishing"));
        this.registerSetting(reelOnSplash = new ButtonSetting("Reel on splash", true,
                "Reels when the server sends the bite sound. Off reels on a timer instead, which misses more."));
        this.registerSetting(castWhenIdle = new ButtonSetting("Auto cast", true,
                "Casts again after the reel if the rod is in hand."));
        this.registerSetting(recastDelay = new SliderSetting("Recast delay", 15, 5, 60, 5, "ticks"));
    }

    @Override
    public void onEnable() {
        state = STATE_IDLE;
        timer = 0;
    }

    @Override
    public void onDisable() {
        setUse(false);
        state = STATE_IDLE;
    }

    @Override
    public String getInfo() {
        return state == STATE_WAITING ? "Waiting" : "Idle";
    }

    /**
     * The bite.
     *
     * <p>Filtered on the sound name and on the bobber's own position rather than on any sound at all: a
     * server sends splash sounds for players, mobs, boats and water buckets, and reeling on those would
     * cast and reel continuously.</p>
     */
    @EventListener
    public void onReceive(@NotNull ReceivePacketEvent event) {
        if (!reelOnSplash.isToggled() || !(event.getPacket() instanceof S29PacketSoundEffect)) {
            return;
        }

        if (!Utils.nullCheck()) {
            return;
        }

        final EntityFishHook hook = mc.thePlayer.fishEntity;
        if (hook == null) {
            return;
        }

        final S29PacketSoundEffect sound = (S29PacketSoundEffect) event.getPacket();
        final String name = sound.getSoundName();

        if (name == null || !name.toLowerCase().contains("splash")) {
            return;
        }

        // Distance from the bobber, not from the player: the player is on the bank and a bite is a metre
        // out, while a nearby player swimming is further than that from the hook.
        final double dx = sound.getX() - hook.posX;
        final double dy = sound.getY() - hook.posY;
        final double dz = sound.getZ() - hook.posZ;

        if (dx * dx + dy * dy + dz * dz > 4.0D) {
            return;
        }

        if (state == STATE_WAITING) {
            reel();
        }
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.currentScreen != null || mc.thePlayer.deathTime != 0) {
            return;
        }

        final boolean holdingRod = mc.thePlayer.getHeldItem() != null
                && mc.thePlayer.getHeldItem().getItem() instanceof ItemFishingRod;

        if (!holdingRod) {
            state = STATE_IDLE;
            return;
        }

        timer++;

        switch (state) {
            case STATE_IDLE:
                if (castWhenIdle.isToggled() || mc.thePlayer.fishEntity == null) {
                    cast();
                }
                break;

            case STATE_WAITING:
                // A hook that vanished means the rod was already reeled or the server ended the cast.
                if (mc.thePlayer.fishEntity == null) {
                    state = STATE_IDLE;
                    timer = 0;
                } else if (timer > 20 * 40) {
                    // Nothing bit in forty seconds: the cast is in dead water. Reel and try again.
                    reel();
                }
                break;

            case STATE_REELING:
                // The press lasts one tick; the release happens on the next.
                if (reelPressed) {
                    setUse(false);
                    reelPressed = false;
                    state = STATE_RECASTING;
                    timer = 0;
                }
                break;

            case STATE_RECASTING:
                if (timer >= (int) recastDelay.getInput()) {
                    state = STATE_IDLE;
                    timer = 0;
                }
                break;

            default:
                break;
        }
    }

    private void cast() {
        if (mc.thePlayer.fishEntity != null) {
            return;
        }

        setUse(true);
        setUse(false);

        state = STATE_WAITING;
        timer = 0;
    }

    private void reel() {
        setUse(true);
        reelPressed = true;
        state = STATE_REELING;
        timer = 0;
    }

    private void setUse(boolean down) {
        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                mc.gameSettings.keyBindUseItem.getKeyCode(), down);
        net.minecraft.client.settings.KeyBinding.onTick(mc.gameSettings.keyBindUseItem.getKeyCode());
    }
}
