package me.aleksilassila.litematica.printer.compat;

import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * quickshulker-multi / MoRanpcy 分支的反射桥：ClientUtil.CheckAndSend(ItemStack, int) 返回是否已发出开箱包。
 * mod id "quickshulker" 同时被一个只做预览的模组占用，所以是否有这个类与方法才是唯一判据。
 */
public final class QuickShulkerCompat {
    private static final String CLIENT_UTIL = "net.kyrptonaught.quickshulker.client.ClientUtil";
    private static final String METHOD = "CheckAndSend";
    private static final Logger LOGGER = LoggerFactory.getLogger("litematica-printer");

    private static Method checkAndSend;
    private static boolean resolved;
    private static boolean warnedMismatch;

    private QuickShulkerCompat() {
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        try {
            Method method = Class.forName(CLIENT_UTIL).getMethod(METHOD, ItemStack.class, int.class);
            if (Modifier.isStatic(method.getModifiers()) && method.getReturnType() == boolean.class) {
                checkAndSend = method;
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isAvailable() {
        resolve();
        return checkAndSend != null;
    }

    /** 返回是否真的发出了开箱请求，调用方据此决定要不要进入等待状态。 */
    public static boolean openShulker(ItemStack stack, int inventorySlot) {
        if (!isAvailable()) return false;
        try {
            return checkAndSend.invoke(null, stack, inventorySlot) == Boolean.TRUE;
        } catch (Throwable t) {
            LOGGER.warn("QuickShulker {} 调用失败", METHOD, t);
            return false;
        }
    }

    public static void warnWrongImplementation() {
        if (warnedMismatch) return;
        warnedMismatch = true;
        LOGGER.warn("检测到 quickshulker 但没有可用的 {}#{}，可能装成了同名预览模组；"
                + "开箱模组请改用 quickshulker-multi（https://modrinth.com/mod/quickshulker-multi）。", CLIENT_UTIL, METHOD);
    }
}
