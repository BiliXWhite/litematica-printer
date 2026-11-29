package me.aleksilassila.litematica.printer.integration.inventory;

import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.QuickShulkerUtils;
import me.aleksilassila.litematica.printer.utils.RemoteContainerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;

import java.util.Arrays;
import java.util.List;

/**
 * Serializes external material acquisition for the bedrock subsystem.
 * <p>
 * Requests first check the player's inventory, then hand off to the mod's existing
 * quick-shulker and remote-container retrieval paths. No new provider chain is introduced.
 */
public final class MaterialRequestCoordinator {
    private final Minecraft client;
    private long nextToken = 1L;

    public MaterialRequestCoordinator(Minecraft client) {
        this.client = client;
    }

    public MaterialReservation request(Item item, MaterialRequest.Source source) {
        return this.request(item, 1, source);
    }

    public MaterialReservation request(Item item, int minimumCount, MaterialRequest.Source source) {
        long token = this.nextToken++;
        LocalPlayer player = this.client.player;
        if (player != null && InventoryUtils.countItem(player.getInventory(), item) >= minimumCount) {
            return new MaterialReservation(token, MaterialReservation.State.AVAILABLE, item);
        }
        if (this.isBusy()) {
            return new MaterialReservation(token, MaterialReservation.State.PENDING, null);
        }
        if (player != null && QuickShulkerUtils.requestShulkerItem(player, new Item[]{item})) {
            return new MaterialReservation(token, MaterialReservation.State.PENDING, null);
        }
        if (RemoteContainerUtils.tryGetItemFromContainers(item)) {
            return new MaterialReservation(token, MaterialReservation.State.PENDING, null);
        }
        return new MaterialReservation(token, MaterialReservation.State.UNAVAILABLE, null);
    }

    public MaterialReservation request(Item[] acceptedItems, MaterialRequest.Source source) {
        if (acceptedItems == null || acceptedItems.length == 0) {
            throw new IllegalArgumentException("acceptedItems must not be empty");
        }
        return this.request(acceptedItems[0], 1, source);
    }

    public MaterialReservation request(List<Item> acceptedItems, Item preferredItem, MaterialRequest.Source source) {
        return this.request(preferredItem, 1, source);
    }

    public void tick() { }

    public boolean isBusy() {
        return QuickShulkerUtils.isOpenHandler() || RemoteContainerUtils.hasPendingExchange();
    }

    public long activeToken() { return 0L; }

    public Item activeItem() { return null; }

    public List<Item> activeItems() { return List.of(); }

    public boolean blocksPrinterWhilePending() { return false; }

    public void reset() { }
}
