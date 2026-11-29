package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.config.Configs;

/** Client-thread iteration allowance, independent of discovery and actual action execution. */
public interface ScanWorkSlice {
    /** Expensive planning work yields early; the user-selected amount scales the allowance. */
    static long configuredTimeLimitNanos() {
        return Math.max(1_000_000L, Configs.Core.ITERATION_TIME_LIMIT.getIntegerValue() * 2_000_000L / 8L);
    }
}
