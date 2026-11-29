//#if MC > 11802
package me.aleksilassila.litematica.printer.mixin.printer.mc;

import me.aleksilassila.litematica.printer.mixin.extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.NetworkUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sequence allocation and authoritative block observation for the bedrock subsystem. */
@Mixin(ClientLevel.class)
public abstract class MixinClientLevelBedrock implements NetworkUtils.SequenceExtension {

    @Final
    @Shadow
    private net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler blockStatePredictionHandler;

    @Shadow
    @Final
    private ClientPacketListener connection;

    @Inject(method = "handleBlockChangedAck", at = @At("RETURN"))
    private void litematica_printer$acknowledgeBlockAction(int sequence, CallbackInfo ci) {
        var client = Minecraft.getInstance();
        if (client.level != (Object) this || client.getConnection() != this.connection
                || sequence > this.blockStatePredictionHandler.currentSequence()) return;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) runtime.onBlockActionAcknowledged(this.connection.getConnection(), sequence);
    }

    @Override
    public Packet<ServerGamePacketListener> litematica_printer$createPacket(
            MultiPlayerGameModeExtension.PredictiveAction action) {
        try (net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler pending =
                     this.blockStatePredictionHandler.startPredicting()) {
            return action.predict(pending.currentSequence());
        }
    }

    @Inject(method = "syncBlockState", at = @At("RETURN"))
    private void litematica_printer$observePrediction(BlockPos pos, BlockState state, Vec3 playerPosition, CallbackInfo ci) {
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null) runtime.onBlockUpdate(pos);
    }
}
//#else
//$$ package me.aleksilassila.litematica.printer.mixin.printer.mc;
//$$
//$$ import net.minecraft.client.multiplayer.ClientLevel;
//$$ import org.spongepowered.asm.mixin.Mixin;
//$$
//$$ /** 1.18 has no client prediction pipeline; block updates are observed elsewhere. */
//$$ @Mixin(ClientLevel.class)
//$$ public abstract class MixinClientLevelBedrock {
//$$ }
//#endif
