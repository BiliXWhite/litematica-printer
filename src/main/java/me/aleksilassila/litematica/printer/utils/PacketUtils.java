package me.aleksilassila.litematica.printer.utils;

import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.mixin.printer.mc.ServerboundMovePlayerPacketAccessor;
import me.aleksilassila.litematica.printer.mixin.extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;

public class PacketUtils {

    private static final Minecraft client = Minecraft.getInstance();

    public static void sendPacket(Packet<?> packet) {
        ClientPacketListener connection = client.getConnection();
        if (connection != null) {
            connection.send(packet);
        }
    }

    public static void sendPacket(MultiPlayerGameModeExtension.PredictiveAction packetCreator) {
        if (client.level instanceof SequenceExtension sequenceExtension) {
            sequenceExtension.litematica_printer$sendPrediction(packetCreator);
        }
    }

    public static void sendLookPacket(LocalPlayer playerEntity, float lookYaw, float lookPitch) {
        playerEntity.connection.send(new ServerboundMovePlayerPacket.Rot(
                lookYaw,
                lookPitch,
                playerEntity.onGround()
                //#if MC > 12101
                , playerEntity.horizontalCollision
                //#endif
        ));
    }

    public static void sendLookPacket(LocalPlayer playerEntity, PlayerLook playerLook) {
        sendLookPacket(playerEntity, playerLook.yaw(), playerLook.pitch());
    }


    public static boolean isRotPacket(Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket.Rot;
    }

    public static boolean isPosRotPacket(Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket.PosRot;
    }

    public static boolean isMovePlayerPacket(Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket;
    }

    public static Packet<?> getFixedPacket(Packet<?> packet) {
        PlayerLook playerLook = ActionManager.INSTANCE.look;
        if (NetworkUtils.shouldBypassQueuedLookOverride()) return packet;
        if (NetworkUtils.getScopedLookOverride() != null) {
            playerLook = NetworkUtils.getScopedLookOverride();
        }
        if (!isMovePlayerPacket(packet) || playerLook == null) {
            return packet;
        }
        boolean onGround = ((ServerboundMovePlayerPacketAccessor) packet).getOnGround();
        if (isRotPacket(packet)) {
            return new ServerboundMovePlayerPacket.Rot(playerLook.yaw(), playerLook.pitch(), onGround
                    //#if MC > 12101
                    , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
                    //#endif
            );
        } else if (isPosRotPacket(packet)) {
            double x = ((ServerboundMovePlayerPacketAccessor) packet).getX();
            double y = ((ServerboundMovePlayerPacketAccessor) packet).getY();
            double z = ((ServerboundMovePlayerPacketAccessor) packet).getZ();
            return new ServerboundMovePlayerPacket.PosRot(x, y, z, playerLook.yaw(), playerLook.pitch(), onGround
                    //#if MC > 12101
                    , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
                    //#endif
            );
        }
        Reference.LOGGER.warn("PacketUtils.getFixedPacket: Unknown packet type: {}", packet.getClass().getName());
        return packet;
    }

    public interface SequenceExtension {
        default void litematica_printer$sendPrediction(MultiPlayerGameModeExtension.PredictiveAction action) {
            PacketUtils.sendPacket(action.predict(0));
        }
    }
}