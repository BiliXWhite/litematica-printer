package me.aleksilassila.litematica.printer.mixin.printer.mc;

import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Authoritative block and inventory observations for the bedrock subsystem. */
@Mixin(ClientPacketListener.class)
public abstract class MixinClientPacketListenerBedrock {

    @Inject(method = "handleAwardStats", at = @At("TAIL"))
    private void litematica_printer$confirmInventorySync(ClientboundAwardStatsPacket packet, CallbackInfo ci) {
        if ((Object) this != Minecraft.getInstance().getConnection()) return;
        Object connection = ((ClientPacketListener) (Object) this).getConnection();
        InventoryRecoveryFence.received(connection);
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) runtime.onInventorySynchronized(connection);
    }

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"))
    private void litematica_printer$observeBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        if ((Object) this != Minecraft.getInstance().getConnection()) return;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) runtime.onBlockUpdate(packet.getPos());
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"))
    private void litematica_printer$observeSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        if ((Object) this != Minecraft.getInstance().getConnection()) return;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) packet.runUpdates((pos, state) -> runtime.onBlockUpdate(pos));
    }
}
