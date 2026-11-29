package me.aleksilassila.litematica.printer.handler;

/** Lightweight HUD counters. The bedrock engine only reports rate units and resets them. */
public final class HudStatsManager {
    public enum Mode {
        PRINT, MINE, FILL, FLUID, COVER, BEDROCK
    }

    private static final HudStatsManager INSTANCE = new HudStatsManager();

    private HudStatsManager() {
    }

    public static HudStatsManager getRuntime() {
        return INSTANCE;
    }

    public void resetAll() {
    }

    public void resetMode(Mode mode) {
    }

    public void recordRateUnit(Mode mode, int count) {
    }

    public void recordFailure(Mode mode, String reason) {
    }

    public void recordDeferred(Mode mode, String reason) {
    }

    public void recordStatus(Mode mode, String reason) {
    }
}
