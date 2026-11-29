package me.aleksilassila.litematica.printer.mixin.printer.mc;

import io.netty.channel.Channel;
import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.PacketBatchConnection;
import me.aleksilassila.litematica.printer.utils.PacketBatchSender;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;

/** Ordered batch delivery and interaction observation for the bedrock subsystem. */
@Environment(EnvType.CLIENT)
@Mixin(Connection.class)
public class MixinConnectionBedrock implements PacketBatchConnection {
    @Shadow
    private Channel channel;

    @Override
    public boolean litematica_printer$sendBatch(List<Packet<?>> packets) {
        return PacketBatchSender.send(this.channel, packets, ((Connection) (Object) this)::send);
    }

    @ModifyVariable(method = "sendPacket", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
    private Packet<?> litematica_printer$observeInput(Packet<?> packet) {
        Object self = this;
        InventoryRecoveryFence.inputSent(self, packet);
        NetworkUtils.observeUseItemOn(self, packet);
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) runtime.toolSwitchService().onInventoryInput(packet);
        return packet;
    }

    @ModifyVariable(method = "doSendPacket", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
    private Packet<?> litematica_printer$observeSent(Packet<?> packet) {
        InventoryRecoveryFence.sent(this, packet);
        return packet;
    }
}
