package me.aleksilassila.litematica.printer.printer;

import me.aleksilassila.litematica.printer.utils.BlockUtils;
import net.minecraft.core.Direction;

public class PlayerLook {
    public final float yaw;
    public final float pitch;

    public PlayerLook(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
    }

    public float yaw() {
        return this.yaw;
    }

    public float pitch() {
        return this.pitch;
    }

    public float getYaw() {
        return this.yaw;
    }

    public float getPitch() {
        return this.pitch;
    }

    public PlayerLook(Direction lookDirection) {
        this(BlockUtils.getRequiredYaw(lookDirection), BlockUtils.getRequiredPitch(lookDirection));
    }

    public PlayerLook(Direction lookDirectionYaw, Direction lookDirectionPitch) {
        this(BlockUtils.getRequiredYaw(lookDirectionYaw), BlockUtils.getRequiredPitch(lookDirectionPitch));
    }

    public PlayerLook(int rotation) {
        this(BlockUtils.rotationToPlayerYaw(rotation), 0);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof PlayerLook look)) return false;
        return Float.compare(this.yaw, look.yaw) == 0 && Float.compare(this.pitch, look.pitch) == 0;
    }

    @Override
    public int hashCode() {
        return 31 * Float.hashCode(this.yaw) + Float.hashCode(this.pitch);
    }

    @Override
    public String toString() {
        return "PlayerLook[yaw=" + this.yaw + ", pitch=" + this.pitch + "]";
    }
}
