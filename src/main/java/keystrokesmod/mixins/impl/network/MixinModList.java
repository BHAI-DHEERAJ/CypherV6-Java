package keystrokesmod.mixins.impl.network;

import org.spongepowered.asm.mixin.Mixin;
import net.minecraftforge.fml.common.network.handshake.FMLHandshakeMessage;

@Mixin(FMLHandshakeMessage.ModList.class)
public abstract class MixinModList {
}
