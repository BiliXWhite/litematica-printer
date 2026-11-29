package me.aleksilassila.litematica.printer.handler.scan;

import net.minecraft.core.BlockPos;

/**
 * Candidate stream with an explicit lifecycle status.
 */
public interface ScanCandidateIterable extends Iterable<BlockPos> {
    ScanAvailability availability();

    /** False after the owner, source, chunk or runtime generation has been closed. */
    default boolean isValid() {
        return true;
    }

    /** True when the iterable is an already-built action queue, not a live world scan. */
    default boolean isBuffered() {
        return false;
    }
}
