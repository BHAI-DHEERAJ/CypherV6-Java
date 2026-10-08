package keystrokesmod.module.impl.render;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;

/**
 * Physics for dropped items.
 *
 * <p>Vanilla lets items hover on a sine wave and spin forever on the Y axis.
 * This rests them on the ground, lays flat items down, and tumbles them on
 * their way down instead. The transforms are applied by
 * {@code MixinRenderEntityItem}, which replaces the translate/rotate block of
 * {@code RenderEntityItem.func_177077_a}.</p>
 *
 * <p>The tumble angle is derived from the item age rather than kept in a per
 * entity map, so a freshly dropped item starts its rotation from scratch with
 * no state to leak or clean up.</p>
 */
public class ItemPhysics extends Module {

    public final ButtonSetting noHover;
    public final ButtonSetting landFlat;
    public final ButtonSetting spin;
    public final SliderSetting speed;
    public final SliderSetting axisX;
    public final SliderSetting axisY;
    public final SliderSetting axisZ;

    public ItemPhysics() {
        super("ItemPhysics", category.render,
                "Gives dropped items physics: they rest on the ground, lay flat and tumble while falling.");

        this.registerSetting(noHover = new ButtonSetting("No hover", true,
                "Remove the up and down bobbing so items sit still on the ground."));
        this.registerSetting(landFlat = new ButtonSetting("Land flat", true,
                "Lay flat items (blocks, ingots) down instead of leaving them standing up."));
        this.registerSetting(spin = new ButtonSetting("Spin in air", true,
                "Tumble items on every axis while they are falling. Off keeps the vanilla spin."));
        this.registerSetting(speed = new SliderSetting("Spin speed", 10, 1, 50, 1,
                "How fast items tumble while falling."));
        this.registerSetting(axisX = new SliderSetting("Axis X", 1, 0, 10, 0.1,
                "How much the tumble leans around the X axis."));
        this.registerSetting(axisY = new SliderSetting("Axis Y", 1, 0, 10, 0.1,
                "How much the tumble leans around the Y axis."));
        this.registerSetting(axisZ = new SliderSetting("Axis Z", 1, 0, 10, 0.1,
                "How much the tumble leans around the Z axis."));
    }
}
