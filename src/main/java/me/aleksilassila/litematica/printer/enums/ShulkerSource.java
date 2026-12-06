package me.aleksilassila.litematica.printer.enums;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.ConfigOptionListEntry;
import org.jetbrains.annotations.Nullable;

public enum ShulkerSource implements ConfigOptionListEntry<ShulkerSource> {
    AUTO("shulkerSource.auto"),
    MOD("shulkerSource.mod"),
    PLUGIN("shulkerSource.plugin"),
    //#if MC >= 260102
    TAKE_IT_OUT("shulkerSource.takeItOut");
    //#else
    //$$ TAKE_IT_OUT("shulkerSource.takeItOut");
    //#endif

    private final I18n i18n;

    ShulkerSource(String translateKey) {
        this.i18n = I18n.of(translateKey);
    }

    @Override
    public I18n getI18n() {
        return i18n;
    }

    /**
     * 按「用户设置 → 实际能力」决定这次开箱走哪条路，null 表示都不可用。
     * MOD 接口解析不到就什么都不做，而不是硬装成模组模式；
     * PLUGIN 右键开箱无法从客户端验证服务端是否接住，只认用户显式选择。
     */
    @Nullable
    public static ShulkerSource resolve(ShulkerSource configured, boolean modAvailable, boolean takeItOutAvailable) {
        if (configured == MOD) return modAvailable ? MOD : null;
        if (configured == PLUGIN) return PLUGIN;
        if (configured == AUTO) {
            if (modAvailable) return MOD;
            return takeItOutAvailable ? TAKE_IT_OUT : null;
        }
        return takeItOutAvailable ? TAKE_IT_OUT : null;
    }
}
