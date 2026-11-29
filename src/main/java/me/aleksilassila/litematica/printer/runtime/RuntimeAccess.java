package me.aleksilassila.litematica.printer.runtime;

import java.util.Objects;

/**
 * Thin client bridge used only where Minecraft callbacks cannot receive the runtime instance.
 */
public final class RuntimeAccess {
    private static volatile BedrockRuntime current;

    private RuntimeAccess() {
    }

    public static void install(BedrockRuntime runtime) {
        current = Objects.requireNonNull(runtime, "runtime");
    }

    public static BedrockRuntime get() {
        BedrockRuntime runtime = current;
        if (runtime == null) {
            throw new IllegalStateException("BedrockRuntime has not been installed");
        }
        return runtime;
    }

    public static BedrockRuntime currentOrNull() {
        return current;
    }
}
