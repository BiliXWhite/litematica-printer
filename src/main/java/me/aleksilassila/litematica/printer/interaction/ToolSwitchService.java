package me.aleksilassila.litematica.printer.interaction;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockInventory;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.ModUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * Coordinates effective-tool selection for the bedrock subsystem.
 * <p>
 * The durability guard relies on the external ToolSwitchService from the upstream runtime.
 * This mod keeps the same public surface with the guard disabled, which is an upstream-supported
 * mode: tool selection still happens through {@link BedrockInventory}, while durability
 * reservations are plain permissive checks.
 */
public final class ToolSwitchService {
    private final Minecraft client;
    private final InventorySwitchGuard switchGuard;
    private int lastAcknowledgedMiningAction;

    public ToolSwitchService(Minecraft client, InventorySwitchGuard switchGuard) {
        this.client = client;
        this.switchGuard = switchGuard;
    }

    public ToolPreparationResult prepareForBreak(BlockPos pos, BlockState state, boolean allowEffectiveSwitch) {
        LocalPlayer player = this.client.player;
        if (player == null) return ToolPreparationResult.UNAVAILABLE;
        if (player.getAbilities().instabuild || pos == null || state == null
                || state.isAir() || state.getBlock() instanceof LiquidBlock) return ToolPreparationResult.READY;
        if (this.switchGuard.isWaiting()) return ToolPreparationResult.SWITCHED_WAITING_SYNC;
        if (!allowEffectiveSwitch || !ModUtils.isToolSwitchEnabled()) {
            return ToolPreparationResult.READY;
        }
        int beforeSlot = InventoryUtils.getSelectedSlot(player.getInventory());
        ItemStack before = player.getMainHandItem().copy();
        ModUtils.trySwitchToEffectiveTool(pos);
        if (beforeSlot != InventoryUtils.getSelectedSlot(player.getInventory())
                || fingerprintChanged(before, player.getMainHandItem())) {
            this.switchGuard.markSwitchIfNeeded(player.getMainHandItem());
            return ToolPreparationResult.SWITCHED_WAITING_SYNC;
        }
        return ToolPreparationResult.READY;
    }

    /** Bedrock follows a pure hotbar selection with its own native equipment-tick acknowledgement. */
    public ToolPreparationResult prepareForBedrockBreak(BlockPos pos, BlockState state) {
        return this.prepareForBreak(pos, state, false);
    }

    public boolean isDurabilityGuardActive() {
        return false;
    }

    public boolean isToolUsable(ItemStack stack) {
        return true;
    }

    public boolean reserveForBreak(BlockPos pos, BlockState state) { return true; }

    public boolean canReserveRawToolUses(int uses) { return true; }

    public boolean reserveRawBreaks(List<Packet<?>> packets) { return true; }

    public boolean canContinueReservedBreak(BlockPos pos, BlockState state) {
        return this.client.player != null && !this.switchGuard.isWaiting();
    }

    public boolean canContinueReservedBreak(BlockPos pos, BlockState state, ItemStack startedTool) {
        if (this.client.player == null) return false;
        ItemStack held = this.client.player.getMainHandItem();
        if (held.isDamageableItem() && held.getDamageValue() < startedTool.getDamageValue()) return false;
        ItemStack compared = startedTool.copy();
        if (compared.isDamageableItem()) compared.setDamageValue(held.getDamageValue());
        return ItemStack.matches(compared, held) && this.canContinueReservedBreak(pos, state);
    }

    public void onInventoryInput(Packet<?> packet) { }

    public void onInventorySynchronized(Object connection) { }

    public void acknowledgeMiningAction(Object connection, int sequence) {
        if (sequence > this.lastAcknowledgedMiningAction) this.lastAcknowledgedMiningAction = sequence;
    }

    public int lastAcknowledgedMiningAction() {
        return this.lastAcknowledgedMiningAction;
    }

    public void reset() {
        this.lastAcknowledgedMiningAction = 0;
    }

    private static boolean fingerprintChanged(ItemStack before, ItemStack after) {
        if (before.isEmpty() || after.isEmpty()) {
            return before.isEmpty() != after.isEmpty();
        }
        return before.getItem() != after.getItem()
                || before.getDamageValue() != after.getDamageValue()
                || before.getCount() != after.getCount();
    }
}
