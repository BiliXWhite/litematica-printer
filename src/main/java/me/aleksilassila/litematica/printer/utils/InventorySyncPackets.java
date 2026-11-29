package me.aleksilassila.litematica.printer.utils;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
//#if MC >= 12105
import net.minecraft.network.HashedStack;
//#else
//$$ import net.minecraft.world.item.ItemStack;
//#endif
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;

/** Builds non-mutating requests for an authoritative player-inventory snapshot. */
public final class InventorySyncPackets {
    private InventorySyncPackets() { }

    /** Append this marker after the full snapshot request, on the same connection. */
    public static SyncFence prepareFence(Object connection) {
        return connection == null ? null : new SyncFence(connection, InventoryRecoveryFence.prepare(connection));
    }

    public static final class SyncFence {
        private final Object connection;
        private final InventoryRecoveryFence.Ticket ticket;

        private SyncFence(Object connection, InventoryRecoveryFence.Ticket ticket) {
            this.connection = connection;
            this.ticket = ticket;
        }

        public ServerboundClientCommandPacket packet() { return this.ticket.packet(); }
        public boolean isForConnection(Object connection) { return this.connection == connection; }

        public boolean complete() { return this.ticket.complete(); }
    }

    /** Returns null while another menu or a carried stack owns the player's inventory. */
    public static ServerboundContainerClickPacket createPlayerInventoryFullSync(Player player) {
        if (player == null || player.inventoryMenu == null
                || player.containerMenu != player.inventoryMenu
                || !player.inventoryMenu.getCarried().isEmpty()) return null;
        ClickType input = ClickType.PICKUP;
        //#if MC >= 12105
        return new ServerboundContainerClickPacket(player.inventoryMenu.containerId, -1,
                (short) -1, (byte) 0, input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY);
        //#else
        //$$ return new ServerboundContainerClickPacket(player.inventoryMenu.containerId, -1,
        //$$         -1, 0, input, ItemStack.EMPTY, new Int2ObjectOpenHashMap<>());
        //#endif
    }
}
