package keystrokesmod.mixins.impl.network;

import net.minecraft.network.play.server.S15PacketEntityRelMove;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the relative deltas of a move packet.
 *
 * <p>1.8 gives {@code S15PacketEntityRelMove} no getters at all, and the deltas are what make a
 * position estimate possible: summing the deltas of the packets still being withheld is the only
 * way to know where an entity actually is while its rendered body is frozen. {@code getEntityId}
 * lives on the parent, see {@link S14PacketEntityAccessor}.</p>
 */
@Mixin(S15PacketEntityRelMove.class)
public interface S15PacketEntityAccessor {

    @Accessor("x")
    short getX();

    @Accessor("y")
    short getY();

    @Accessor("z")
    short getZ();
}
