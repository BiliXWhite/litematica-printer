package me.aleksilassila.litematica.printer.config;

import com.google.common.collect.ImmutableList;
import fi.dy.masa.malilib.config.IConfigBase;
import org.jetbrains.annotations.Nullable;

public record ConfigSection(@Nullable String labelKey, ImmutableList<IConfigBase> configs) {
    public static ConfigSection labeled(String labelKey, IConfigBase... configs) {
        return new ConfigSection(labelKey, ImmutableList.copyOf(configs));
    }

    public static ImmutableList<IConfigBase> flatten(ImmutableList<ConfigSection> sections) {
        ImmutableList.Builder<IConfigBase> builder = ImmutableList.builder();
        for (ConfigSection section : sections) {
            builder.addAll(section.configs());
        }
        return builder.build();
    }
}
