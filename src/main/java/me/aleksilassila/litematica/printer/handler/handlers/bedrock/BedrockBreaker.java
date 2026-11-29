package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.interaction.ToolPreparationResult;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class BedrockBreaker {
    private static final Minecraft CLIENT = Minecraft.getInstance();
    private static final int FAILED_RETRY_COOLDOWN_TICKS = BedrockNetworkSync.DEFAULT_CONFIRMATION_TIMEOUT_TICKS;
    private final Minecraft client;
    private final BedrockPlacer placer;
    private final Map<BlockPos, CleanupAttempt> pending = new HashMap<>();
    private Object connection;
    private Object player;
    private ClientLevel level;
    private Object epoch;
    private CleanupAttempt active;
    private boolean resetPending;
    private long cleanupYieldTick = Long.MIN_VALUE;

    BedrockBreaker(Minecraft client, BedrockPlacer placer) {
        this.client = client;
        this.placer = placer;
    }

    /** One owner for residue from targets and the retired-machine cleanup queue. */
    boolean breakCleanup(BlockPos pos, Direction direction) {
        if (!this.refresh() || pos == null || direction == null) return false;
        if (this.active != null) return this.advanceActive();
        if (this.level.getGameTime() <= this.cleanupYieldTick) return false;
        var previous = this.pending.get(pos);
        if (previous != null && (!previous.retryNeeded || this.level.getGameTime() < previous.retryAtTick)) return false;
        return this.startCleanup(pos, direction, previous != null);
    }

    private boolean startCleanup(BlockPos pos, Direction direction, boolean fallback) {
        var prepared = this.prepareCleanup(pos, direction, fallback);
        return prepared != null && this.sendCleanup(List.of(prepared));
    }

    int breakCleanupBatch(List<BlockPos> positions, int limit) {
        if (positions == null || positions.isEmpty() || limit <= 0 || !this.refresh()) return 0;
        if (this.active != null) return this.advanceActive() ? 1 : 0;
        if (this.level.getGameTime() <= this.cleanupYieldTick) return 0;
        var prepared = new ArrayList<PreparedCleanup>();
        int sent = 0;
        int hardUses = 0;
        for (BlockPos pos : positions) {
            if (sent + prepared.size() >= limit) break;
            if (pos == null || prepared.stream().anyMatch(entry -> entry.attempt().pos.equals(pos))) continue;
            var previous = this.pending.get(pos);
            if (previous != null && (!previous.retryNeeded || this.level.getGameTime() < previous.retryAtTick)) continue;
            var entry = this.prepareCleanup(pos, Direction.DOWN, previous != null);
            if (entry == null) continue;
            // Keep dependent parts in ordered submissions without inserting an extra client tick.
            if (prepared.stream().anyMatch(other -> cleanupConflicts(pos, entry.attempt().state, other.attempt()))) {
                if (!this.sendCleanup(prepared)) return sent;
                sent += prepared.size();
                prepared.clear();
                hardUses = 0;
            }
            if (entry.attempt().stopTick < 0) {
                if (!prepared.isEmpty()) {
                    if (!this.sendCleanup(prepared)) return sent;
                    sent += prepared.size();
                }
                // A native OPEN owner must never be followed by another position's START.
                return sent + (this.sendCleanup(List.of(entry)) ? 1 : 0);
            }
            if (entry.usesTool() && !this.placer.canReserveToolUses(hardUses + 1)) continue;
            prepared.add(entry);
            if (entry.usesTool()) hardUses++;
        }
        return sent + (!prepared.isEmpty() && this.sendCleanup(prepared) ? prepared.size() : 0);
    }

    private static boolean cleanupConflicts(BlockPos pos, BlockState state, CleanupAttempt other) {
        return pos.distManhattan(other.pos) <= 1
                || BedrockEnvironment.isRedstoneTorch(state) && BedrockEnvironment.getTorchInfluencePositions(other.pos).contains(pos)
                || BedrockEnvironment.isRedstoneTorch(other.state) && BedrockEnvironment.getTorchInfluencePositions(pos).contains(other.pos);
    }

    private PreparedCleanup prepareCleanup(BlockPos pos, Direction direction, boolean fallback) {
        if (!this.canMine(pos)
                || this.placer.isInventorySettling() || !NetworkUtils.canSendPacketBatch()) return null;
        BlockState state = this.level.getBlockState(pos);
        if (!BedrockTargetBlocks.isCleanupResidue(state) || state.is(Blocks.MOVING_PISTON)) return null;
        float hardness = state.getDestroySpeed(this.level, pos);
        if (hardness < 0.0F) return null;
        if (hardness > 0.0F) {
            if (!this.placer.prepareTool(state, true)
                    || !toolReady(RuntimeAccess.get().toolSwitchService().prepareForBedrockBreak(pos, state), this.placer)
                    || !this.placer.prepareCriticalToolTick()) return null;
        } else if (me.aleksilassila.litematica.printer.config.Configs.Break.BREAK_TOOL_RESERVE.getIntegerValue() > 0
                && !toolReady(RuntimeAccess.get().toolSwitchService().prepareForBedrockBreak(pos, state), this.placer)) {
            return null;
        }
        float progress = hardness == 0.0F || this.client.player.getAbilities().instabuild
                ? 1.0F : fallback ? state.getDestroyProgress(this.client.player, this.level, pos)
                // The confirmed tool is ready on the server; its client attribute packet can arrive later.
                : PlayerUtils.getDestroyProgress(this.client.player, state, this.client.player.getMainHandItem());
        if (!(progress > 0.0F)) return null;
        var packets = new ArrayList<Packet<?>>();
        if (!appendAction(packets, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, direction)) return null;
        boolean open = progress < 0.7F || fallback;
        if (!open && progress < 1.0F
                && !appendAction(packets, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, direction)) return null;
        var attempt = new CleanupAttempt(pos.immutable(), direction, state, this.level.getGameTime(), open, fallback,
                this.client.player.getMainHandItem(), InventoryUtils.getSelectedSlot(this.client.player.getInventory()));
        boolean usesTool = hardness > 0.0F
                || me.aleksilassila.litematica.printer.config.Configs.Break.BREAK_TOOL_RESERVE.getIntegerValue() > 0
                    && this.client.player.getMainHandItem().getItem() instanceof net.minecraft.world.item.ShearsItem;
        return new PreparedCleanup(attempt, packets, InventoryUtils.getSelectedSlot(this.client.player.getInventory()), usesTool);
    }

    private boolean sendCleanup(List<PreparedCleanup> prepared) {
        if (!this.sameContext() || this.placer.isInventorySettling()) return false;
        int hardUses = 0;
        var packets = new ArrayList<Packet<?>>();
        for (var entry : prepared) {
            if (entry.usesTool()) {
                if (entry.toolSlot() != InventoryUtils.getSelectedSlot(this.client.player.getInventory())
                        || !sameTool(entry.attempt().tool, normalizedTool(this.client.player.getMainHandItem()))
                        || this.placer.isToolSettling() || !this.placer.canReserveToolUses(++hardUses)) return false;
            }
            packets.addAll(entry.packets());
        }
        if (!this.placer.reserveRawBreaks(packets) || !NetworkUtils.sendPacketBatch(packets)) return false;
        for (var entry : prepared) {
            var attempt = entry.attempt();
            if (entry.usesTool()) this.placer.recordToolUse(entry.toolSlot());
            this.pending.put(attempt.pos, attempt);
            if (attempt.stopTick < 0) this.active = attempt;
        }
        return true;
    }

    private record PreparedCleanup(CleanupAttempt attempt, List<Packet<?>> packets, int toolSlot, boolean usesTool) { }

    boolean hasActiveMining() {
        return this.active != null && this.sameWorld()
                && (!BedrockEnvironment.isChunkLoaded(this.level, this.active.pos)
                || !this.level.getBlockState(this.active.pos).isAir());
    }

    boolean isPendingAt(BlockPos pos) {
        return pos != null && this.sameWorld()
                && (this.sameContext() || this.active != null && this.active.pos.equals(pos))
                && this.pending.containsKey(pos)
                && (!BedrockEnvironment.isChunkLoaded(this.level, pos) || !this.level.getBlockState(pos).isAir());
    }

    /** Failed work yields capacity until its next real START, even after its retry deadline passes. */
    boolean isRetryPausedAt(BlockPos pos) {
        CleanupAttempt attempt = pos == null || !this.sameContext() ? null : this.pending.get(pos);
        return attempt != null && attempt.retryPaused;
    }

    void advanceMining() {
        if (this.refresh() && this.active != null) this.advanceActive();
    }

    void onServerBlockUpdate(BlockPos pos) {
        if (this.bindContext() && pos != null && BedrockEnvironment.isChunkLoaded(this.level, pos)
                && this.level.getBlockState(pos).isAir()) {
            this.pending.remove(pos);
            if (this.active != null && this.active.pos.equals(pos)) this.active = null;
        }
    }

    void reset() {
        this.resetPending = true;
        this.resetContext();
    }

    private boolean resetContext() {
        if (this.active != null && this.sameWorld()
                && (!BedrockEnvironment.isChunkLoaded(this.level, this.active.pos)
                || !this.level.getBlockState(this.active.pos).isAir())) {
            this.active.discardAfterAbort = true;
            if (!this.cancelActive()) return false;
        }
        this.pending.clear();
        this.active = null;
        this.connection = this.player = this.epoch = null;
        this.level = null;
        this.resetPending = false;
        this.cleanupYieldTick = Long.MIN_VALUE;
        return true;
    }

    private boolean bindContext() {
        if (this.client.gameMode == null) {
            this.reset();
            return false;
        }
        var listener = this.client.getConnection();
        Object currentConnection = listener == null ? null : listener.getConnection();
        var runtime = RuntimeAccess.currentOrNull();
        Object currentEpoch = runtime == null ? null : runtime.epoch();
        if (this.resetPending || this.connection != currentConnection || this.player != this.client.player
                || this.level != this.client.level || !Objects.equals(this.epoch, currentEpoch)) {
            if (!this.resetContext()) return false;
            this.connection = currentConnection;
            this.player = this.client.player;
            this.level = this.client.level;
            this.epoch = currentEpoch;
        }
        return this.connection != null && this.player != null && this.level != null;
    }

    private boolean sameWorld() {
        var listener = this.client.getConnection();
        return listener != null && this.connection == listener.getConnection()
                && this.player == this.client.player && this.level == this.client.level;
    }

    private boolean sameContext() {
        var runtime = RuntimeAccess.currentOrNull();
        return this.sameWorld() && this.client.gameMode != null
                && Objects.equals(this.epoch, runtime == null ? null : runtime.epoch());
    }

    private boolean refresh() {
        if (!this.bindContext()) return false;
        long now = this.level.getGameTime();
        var iterator = this.pending.values().iterator();
        while (iterator.hasNext()) {
            var attempt = iterator.next();
            if (!BedrockEnvironment.isChunkLoaded(this.level, attempt.pos)) {
                // Unknown AIR cannot acknowledge this START. Cancel the hand owner while the
                // target/coordinator keeps the footprint for a later loaded observation.
                if (attempt == this.active) {
                    attempt.discardAfterAbort = true;
                    if (!this.cancelActive()) return false;
                }
                iterator.remove();
                continue;
            }
            BlockState state = this.level.getBlockState(attempt.pos);
            boolean changed = state.getBlock() != attempt.state.getBlock();
            long sentTick = attempt.stopTick < 0 ? attempt.startTick : attempt.stopTick;
            boolean timedOut = !attempt.retryNeeded && (attempt != this.active || attempt.stopTick >= 0)
                    && now - sentTick >= BedrockNetworkSync.DEFAULT_CONFIRMATION_TIMEOUT_TICKS;
            if (changed || !this.canMine(attempt.pos)) {
                if (attempt == this.active) {
                    attempt.discardAfterAbort = true;
                    if (!state.isAir() && !this.cancelActive()) return false;
                    this.active = null;
                }
                iterator.remove();
            } else if (attempt == this.active && attempt.abortRequested) {
                if (!this.cancelActive()) return false;
                if (attempt.discardAfterAbort) iterator.remove();
            } else if (timedOut) {
                // Unknown results retain their retry phase. Repeating START-only forever never
                // finishes when the server's actual delta was lower than the client estimate.
                attempt.retryNeeded = true;
                if (attempt == this.active && !this.cancelActive()) return false;
            }
        }
        return true;
    }

    private boolean advanceActive() {
        var attempt = this.active;
        if (attempt.stopTick >= 0) return false;
        // START already reserved this use; continuing it must not require credit for another START.
        if (attempt.toolSlot != InventoryUtils.getSelectedSlot(this.client.player.getInventory())
                || RuntimeAccess.get().inventorySwitchGuard().isWaiting()
                || !RuntimeAccess.get().toolSwitchService().canContinueReservedBreak(
                        attempt.pos, attempt.state, attempt.startedTool)) {
            attempt.discardAfterAbort = true;
            if (this.cancelActive()) this.pending.remove(attempt.pos);
            return false;
        }
        float progress = this.level.getBlockState(attempt.pos)
                .getDestroyProgress(this.client.player, this.level, attempt.pos);
        long elapsed = this.level.getGameTime() - attempt.startTick;
        // The server evaluates the current delta * (elapsed + 1), not the number of client calls.
        if (elapsed <= 0 || !(progress * (elapsed + 1) >= 0.7F)) return false;
        var packets = new ArrayList<Packet<?>>();
        if (!appendAction(packets, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                attempt.pos, attempt.direction) || !NetworkUtils.sendPacketBatch(packets)) return false;
        attempt.stopTick = this.level.getGameTime();
        return true;
    }

    private boolean canMine(BlockPos pos) {
        return BedrockEnvironment.isChunkLoaded(this.level, pos)
                && BedrockEnvironment.canInteract(pos) && this.level.getWorldBorder().isWithinBounds(pos);
    }

    /** Releasing the local owner is safe only after this connection accepts its native ABORT. */
    private boolean cancelActive() {
        var attempt = this.active;
        if (attempt == null) return true;
        attempt.abortRequested = true;
        var packets = new ArrayList<Packet<?>>();
        if (!appendAction(packets, ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                attempt.pos, attempt.direction) || !NetworkUtils.sendPacketBatch(packets)) return false;
        if (!attempt.discardAfterAbort) {
            attempt.retryNeeded = true;
            if (attempt.fallback) {
                attempt.retryAtTick = this.level.getGameTime() + FAILED_RETRY_COOLDOWN_TICKS;
                attempt.retryPaused = true;
                // Both cleanup passes must yield this tick so another machine can advance.
                this.cleanupYieldTick = this.level.getGameTime();
            }
        }
        this.active = null;
        return true;
    }

    private static boolean appendAction(List<Packet<?>> packets, ServerboundPlayerActionPacket.Action action,
                                        BlockPos pos, Direction direction) {
        var packet = NetworkUtils.createPacket(sequence -> {
            //#if MC > 11802
            return new ServerboundPlayerActionPacket(action, pos, direction, sequence);
            //#else
            //$$ return new ServerboundPlayerActionPacket(action, pos, direction);
            //#endif
        });
        if (packet == null) return false;
        packets.add(packet);
        return true;
    }

    private static ItemStack normalizedTool(ItemStack stack) {
        if (stack.isEmpty()) return ItemStack.EMPTY;
        var copy = stack.copy();
        copy.setCount(1);
        copy.setDamageValue(0);
        return copy;
    }

    private static boolean sameTool(ItemStack first, ItemStack second) {
        return InventoryUtils.sameItemSameComponents(first, second);
    }

    private static final class CleanupAttempt {
        final BlockPos pos;
        final Direction direction;
        final BlockState state;
        final long startTick;
        final ItemStack tool;
        final ItemStack startedTool;
        final int toolSlot;
        final boolean fallback;
        long stopTick;
        long retryAtTick;
        boolean retryPaused;
        boolean retryNeeded;
        boolean abortRequested;
        boolean discardAfterAbort;

        CleanupAttempt(BlockPos pos, Direction direction, BlockState state, long tick,
                       boolean open, boolean fallback, ItemStack tool, int toolSlot) {
            this.pos = pos;
            this.direction = direction;
            this.state = state;
            this.startTick = tick;
            this.tool = normalizedTool(tool);
            this.startedTool = tool.copy();
            this.toolSlot = toolSlot;
            this.fallback = fallback;
            this.stopTick = open ? -1 : tick;
        }
    }

    public static boolean breakBlock(BlockPos pos, BedrockPlacer placer) {
        return breakBlock(pos, Direction.DOWN, placer);
    }

    public static boolean breakBlock(BlockPos pos, Direction direction, BedrockPlacer placer) {
        return placer != null && placer.breakCleanupBlock(pos, direction);
    }

    static boolean prepareCriticalTool(BlockPos pistonPos, BlockState pistonState) {
        return prepareCriticalTool(pistonPos, pistonState, null);
    }

    static boolean prepareCriticalTool(BlockPos pistonPos, BlockState pistonState, BedrockPlacer placer) {
        if (CLIENT.level == null || CLIENT.player == null || pistonPos == null
                || pistonState == null || pistonState.isAir()) {
            return false;
        }
        if (!(placer == null ? BedrockInventory.switchToBestTool(pistonState) : placer.prepareTool(pistonState, false))) {
            return false;
        }
        var service = RuntimeAccess.get().toolSwitchService();
        return toolReady(placer == null ? service.prepareForBreak(pistonPos, pistonState, false)
                        : service.prepareForBedrockBreak(pistonPos, pistonState), placer)
                && BedrockInventory.canBreakInCriticalBundle(CLIENT.player, pistonState, CLIENT.player.getMainHandItem())
                && (placer == null || placer.prepareCriticalToolTick());
    }

    private static boolean toolReady(ToolPreparationResult preparation, BedrockPlacer placer) {
        if (preparation == ToolPreparationResult.SWITCHED_WAITING_SYNC && placer != null) {
            // Tweakeroo may move a replacement tool after our ordinary selection.
            placer.confirmToolSwitch();
        }
        return preparation == ToolPreparationResult.READY;
    }

}
