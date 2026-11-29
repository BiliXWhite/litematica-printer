package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;

/**
 * Failure-recovery fence, scoped to the actual connection rather than a runtime epoch.
 */
public final class InventoryRecoveryFence {
    private static final Map<Object, State> CONNECTIONS = new WeakHashMap<>();

    private InventoryRecoveryFence() { }

    public static void inputSent(Object connection, Packet<?> packet) {
        if (packet instanceof net.minecraft.network.protocol.game.ServerboundContainerClickPacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundContainerClosePacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundInteractPacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundUseItemPacket
                //#if MC >= 12104
                || packet instanceof net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket
                || packet instanceof net.minecraft.network.protocol.game.ServerboundPickItemFromEntityPacket
                //#endif
                || packet instanceof net.minecraft.network.protocol.game.ServerboundPlayerActionPacket action
                    && (action.getAction() == net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND
                        || action.getAction() == net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.DROP_ITEM
                        || action.getAction() == net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS)) {
            invalidate(connection);
        }
    }

    public static synchronized Ticket prepare(Object connection) {
        State state = CONNECTIONS.computeIfAbsent(connection, ignored -> new State());
        Ticket ticket = new Ticket(state);
        state.pending.removeIf(reference -> reference.get() == null);
        state.pending.add(new WeakReference<>(ticket));
        return ticket;
    }

    public static synchronized void invalidate(Object connection) {
        State state = CONNECTIONS.get(connection);
        if (state != null) state.inputGeneration++;
    }

    public static void sent(Object connection, Packet<?> packet) {
        if (!(packet instanceof ServerboundClientCommandPacket command)
                || command.getAction() != ServerboundClientCommandPacket.Action.REQUEST_STATS) return;
        synchronized (InventoryRecoveryFence.class) {
            State state = CONNECTIONS.computeIfAbsent(connection, ignored -> new State());
            long ordinal = ++state.requests;
            var iterator = state.pending.iterator();
            while (iterator.hasNext()) {
                Ticket ticket = iterator.next().get();
                if (ticket == null) {
                    iterator.remove();
                } else if (ticket.packet == packet) {
                    iterator.remove();
                    ticket.ordinal = ordinal;
                    break;
                }
            }
        }
    }

    public static synchronized void received(Object connection) {
        State state = CONNECTIONS.get(connection);
        if (state != null && state.replies < state.requests) state.replies++;
    }

    private static final class State {
        long requests;
        long replies;
        long inputGeneration;
        final List<WeakReference<Ticket>> pending = new ArrayList<>();
    }

    public static final class Ticket {
        private final State state;
        private final long inputGeneration;
        private final ServerboundClientCommandPacket packet = new ServerboundClientCommandPacket(
                ServerboundClientCommandPacket.Action.REQUEST_STATS);
        private long ordinal;

        private Ticket(State state) {
            this.state = state;
            this.inputGeneration = state.inputGeneration;
        }

        public ServerboundClientCommandPacket packet() { return packet; }

        public boolean complete() {
            synchronized (InventoryRecoveryFence.class) {
                return ordinal > 0 && state.replies >= ordinal;
            }
        }

        public boolean invalidated() {
            synchronized (InventoryRecoveryFence.class) {
                return state.inputGeneration != inputGeneration;
            }
        }
    }
}
