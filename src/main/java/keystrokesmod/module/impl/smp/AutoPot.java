package keystrokesmod.module.impl.smp;

import keystrokesmod.event.player.PreUpdateEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.item.ItemPotion;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Drinks a potion when the situation calls for it.
 *
 * <h3>What triggers a drink</h3>
 *
 * <p>The client's own health and hunger, the effect list the server has sent, and nothing else. There is no
 * reading of the other player's state and no attempt to predict damage — the module reacts to what it can
 * actually see, which is the same information the player would have.</p>
 *
 * <p>Two separate features, because they fire at different times and want different potions. Healing is
 * for a fight that is going badly and wants the fastest effect available. Regen, strength, speed and
 * fire resistance are for the moment before a fight and want the longest one.</p>
 *
 * <h3>Why the drink is a held right click</h3>
 *
 * <p>Drinking is a use action with a duration; the server watches the item leave and re-enter the player's
 * hand. Writing the effect onto the player would be fiction. The module selects the potion in the hotbar,
 * holds use, and lets vanilla's own {@code onItemUseFinish} consume it — the same path a real drink takes,
 * so the server credits it the same way.</p>
 */
public class AutoPot extends Module {

    private static final int STATE_IDLE = 0;
    private static final int STATE_DRINKING = 1;

    private final ButtonSetting heal;
    private final SliderSetting healAt;
    private final ModeSetting healType;

    private final ButtonSetting buff;
    private final SliderSetting reDrinkAt;
    private final SliderSetting buffLength;

    private final SliderSetting useDelay;
    private final ButtonSetting onlyInCombat;

    private int state = STATE_IDLE;
    private int previousSlot = -1;
    private long lastDrinkMillis;
    private long lastBuffMillis;

    public AutoPot() {
        super("AutoPot", category.smp, "Drinks a healing or buff potion when you need one.");

        this.registerSetting(new DescriptionSetting("Healing"));
        this.registerSetting(heal = new ButtonSetting("Heal", true, "Drinks a healing potion when health drops."));
        this.registerSetting(healAt = new SliderSetting("Heal below", 12, 2, 20, 1, "hearts"));
        this.registerSetting(healType = new ModeSetting("Potion", new String[]{"Health", "Regeneration"}, 0,
                "Which kind of potion to look for when healing."));

        this.registerSetting(new DescriptionSetting("Buffs"));
        this.registerSetting(buff = new ButtonSetting("Buff", false,
                "Keeps strength, speed, regeneration and fire resistance topped up."));
        this.registerSetting(new DescriptionSetting("Drinks a fresh buff when the running one is this "
                + "close to expiring."));
        this.registerSetting(buffLength = new SliderSetting("Buff early", 5, 1, 30, 1, "s"));
        this.registerSetting(reDrinkAt = new SliderSetting("Re-drink delay", 400, 100, 2000, 100, "ms"));

        this.registerSetting(new DescriptionSetting("Timing"));
        this.registerSetting(new DescriptionSetting("Minimum gap between two drinks, so a low health bar "
                + "does not drain a stack."));
        this.registerSetting(useDelay = new SliderSetting("Use delay", 1200, 200, 4000, 100, "ms"));
        this.registerSetting(onlyInCombat = new ButtonSetting("Only in combat", false,
                "Waits until something has hit you recently. Off drinks during a fight that has not started."));
    }

    @Override
    public void onEnable() {
        state = STATE_IDLE;
        previousSlot = -1;
        lastBuffMillis = 0L;
        lastDrinkMillis = 0L;
    }

    @Override
    public void onDisable() {
        setUse(false);
        restoreSlot();
        state = STATE_IDLE;
    }

    @Override
    public String getInfo() {
        return state == STATE_DRINKING ? "Drinking" : "";
    }

    @EventListener
    public void onPreUpdate(@NotNull PreUpdateEvent event) {
        if (!Utils.nullCheck() || mc.thePlayer.deathTime != 0) {
            return;
        }

        if (state == STATE_DRINKING) {
            tickDrinking();
            return;
        }

        if (mc.currentScreen != null || mc.thePlayer.isUsingItem()) {
            return;
        }

        if (System.currentTimeMillis() - lastDrinkMillis < (long) useDelay.getInput()) {
            return;
        }

        if (onlyInCombat.isToggled() && mc.thePlayer.getLastAttacker() == null
                && mc.thePlayer.hurtTime == 0) {
            return;
        }

        final int slot = chooseSlot();
        if (slot == -1) {
            return;
        }

        beginDrink(slot);
    }

    // ------------------------------------------------------------------ drinking

    private void beginDrink(int slot) {
        previousSlot = mc.thePlayer.inventory.currentItem;
        SmpUtil.selectSlot(slot);

        setUse(true);
        state = STATE_DRINKING;
        lastDrinkMillis = System.currentTimeMillis();
    }

    private void tickDrinking() {
        // The use key stays held for the whole drink: releasing early cancels it in vanilla, so the only
        // correct moment to let go is once the player has stopped using the item.
        if (!mc.thePlayer.isUsingItem()) {
            setUse(false);
            restoreSlot();
            state = STATE_IDLE;
        }
    }

    private void restoreSlot() {
        if (previousSlot == -1) {
            return;
        }

        SmpUtil.selectSlot(previousSlot);
        previousSlot = -1;
    }

    private void setUse(boolean down) {
        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                mc.gameSettings.keyBindUseItem.getKeyCode(), down);
        net.minecraft.client.settings.KeyBinding.onTick(mc.gameSettings.keyBindUseItem.getKeyCode());
    }

    // ------------------------------------------------------------------ choosing

    private int chooseSlot() {
        final int health = (int) Math.ceil(mc.thePlayer.getHealth());
        final boolean needHeal = heal.isToggled() && health <= (int) healAt.getInput();

        if (needHeal) {
            final int slot = findPotion(healType.getInput() == 0 ? Potion.heal.id : Potion.regeneration.id);

            if (slot != -1) {
                return slot;
            }
        }

        if (!buff.isToggled()) {
            return -1;
        }

        // Buffs get their own, slower clock. Healing is urgent and can fire the moment health drops; a
        // buff is not, and re-checking it every tick would burn a stack on the first second of a fight.
        if (System.currentTimeMillis() - lastBuffMillis < (long) reDrinkAt.getInput()) {
            return -1;
        }

        final int[] wanted = {Potion.damageBoost.id, Potion.moveSpeed.id, Potion.regeneration.id,
                Potion.fireResistance.id};

        for (int effect : wanted) {
            if (hasEffectWithTimeLeft(effect)) {
                continue;
            }

            final int slot = findPotion(effect);
            if (slot != -1) {
                lastBuffMillis = System.currentTimeMillis();
                return slot;
            }
        }

        return -1;
    }

    /**
     * Whether the effect is running with more than the configured time left.
     *
     * <p>Time left, not "present at all". Re-drinking while an effect is nearly expired is the point of a
     * buff module; re-drinking the instant it starts would drain the supply in seconds.</p>
     */
    private boolean hasEffectWithTimeLeft(int effectId) {
        final PotionEffect effect = mc.thePlayer.getActivePotionEffect(Potion.potionTypes[effectId]);

        if (effect == null) {
            return false;
        }

        return effect.getDuration() > (int) buffLength.getInput() * 20;
    }

    /**
     * Finds a hotbar potion whose effects include the wanted one.
     *
     * <p>Only the hotbar. A potion in the main inventory cannot be drunk without opening the inventory,
     * which would break whatever the player is doing; pulling from the backpack is a separate feature with
     * a separate risk of losing the item if the container closes mid-move.</p>
     */
    private int findPotion(int effectId) {
        for (int slot = 0; slot < 9; slot++) {
            final ItemStack stack = mc.thePlayer.inventory.mainInventory[slot];

            if (!(stack != null && stack.getItem() instanceof ItemPotion)) {
                continue;
            }

            // A splash potion is thrown, not drunk. Including one would make the module hurl the potion at
            // the player's own feet and count it as a heal.
            if (ItemPotion.isSplash(stack.getMetadata())) {
                continue;
            }

            if (grants(stack, effectId)) {
                return slot;
            }
        }

        return -1;
    }

    /**
     * Whether a potion grants an effect, read from its actual effect list.
     *
     * <p>Not from the damage value. A potion's data value encodes several independent flags — the potion
     * kind, whether it is splash, whether it is extended, whether it is tier two — so matching on the raw
     * number is how a module ends up drinking a splash poison as a healing potion. The list the item
     * reports is the truth.</p>
     */
    private boolean grants(@NotNull ItemStack stack, int effectId) {
        final List<PotionEffect> effects = ((ItemPotion) stack.getItem()).getEffects(stack);

        if (effects == null) {
            return false;
        }

        for (@Nullable PotionEffect effect : effects) {
            if (effect != null && effect.getPotionID() == effectId) {
                return true;
            }
        }

        return false;
    }
}
