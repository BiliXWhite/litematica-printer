package me.aleksilassila.litematica.printer.utils;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

public final class CooldownUtils {
    private final Map<Info, Integer> cooldownMap = new HashMap<>();

    public CooldownUtils() {
    }

    /** 冷却刻数递减，到期项移除。 */
    public void tick() {
        if (!ConfigUtils.isPrinterEnable()) {
            if (!cooldownMap.isEmpty()) {
                cooldownMap.clear();
            }
            return;
        }
        if (cooldownMap.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Info, Integer>> iterator = cooldownMap.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Info, Integer> entry = iterator.next();
            int remaining = entry.getValue() - 1;
            if (remaining <= 0) {
                iterator.remove();
            } else {
                entry.setValue(remaining);
            }
        }
    }

    public void setCooldown(ClientLevel level, String type, BlockPos pos, int cooldownTicks) {
        if (cooldownTicks <= 0) return;
        this.cooldownMap.put(new Info(level.dimension(), type, pos), cooldownTicks);
    }

    public boolean isOnCooldown(ClientLevel level, String type, BlockPos pos) {
        return this.cooldownMap.containsKey(new Info(level.dimension(), type, pos));
    }

    public void removeCooldown(ClientLevel level, String type, BlockPos pos) {
        this.cooldownMap.remove(new Info(level.dimension(), type, pos));
    }

    public int getRemainingCooldown(ClientLevel level, String type, BlockPos pos) {
        return this.cooldownMap.getOrDefault(new Info(level.dimension(), type, pos), 0);
    }

    public void clearAllCooldowns() {
        this.cooldownMap.clear();
    }

    @SuppressWarnings("ClassCanBeRecord")
    private static final class Info {
        private final ResourceKey<Level> dimension;
        private final String type;
        private final BlockPos pos;

        private Info(ResourceKey<Level> dimension, String type, BlockPos pos) {
            this.dimension = Objects.requireNonNull(dimension, "Dimension cannot be null!");
            this.type = Objects.requireNonNull(type, "Cool down type cannot be null!");
            this.pos = Objects.requireNonNull(pos, "BlockPos cannot be null!");
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.dimension, this.type, this.pos);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (obj == null || getClass() != obj.getClass()) return false;
            Info info = (Info) obj;
            return Objects.equals(this.dimension, info.dimension)
                    && Objects.equals(this.type, info.type)
                    && Objects.equals(this.pos, info.pos);
        }
    }
}
