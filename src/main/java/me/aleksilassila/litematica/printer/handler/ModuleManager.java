package me.aleksilassila.litematica.printer.handler;

import com.google.common.collect.ImmutableList;
import lombok.Getter;
import lombok.Setter;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.*;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.search.SearchScheduler;
import me.aleksilassila.litematica.printer.search.SearchSpec;
import me.aleksilassila.litematica.printer.utils.BreakUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.ModUtils;
import me.aleksilassila.litematica.printer.utils.QuickShulkerUtils;
import me.aleksilassila.litematica.printer.utils.RemoteContainerUtils;
import me.aleksilassila.litematica.printer.compat.TakeItOutCompat;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;

public class ModuleManager {
    public static final Minecraft mc = Minecraft.getInstance();

    public static final GUI GUI = new GUI();
    public static final Print PRINT = new Print();
    public static final Fill FILL = new Fill();
    public static final Mine MINE = new Mine();
    public static final MossMine MOSS_MINE = new MossMine();
    public static final FluidRemoval FLUID_REMOVAL = new FluidRemoval();
    public static final Bedrock BEDROCK = new Bedrock();

    @Getter
    @Setter
    private static int packetTick;
    @Getter
    private static long currentHandlerTime;

    public static final ImmutableList<Module> VALUES = ImmutableList.of(
            GUI, PRINT, FILL, FLUID_REMOVAL, MINE, MOSS_MINE, BEDROCK
    );

    private static boolean lastPrinterEnabled = false;

    public static void tick() {
        QuickShulkerUtils.tick();
        if (QuickShulkerUtils.isOpenHandler()) return;

        // If TakeItOut is waiting for a server-side shulker extraction, skip
        // all processing so the printer does not interfere.
        if (TakeItOutCompat.isAwaitingItem()) return;

        if (ModUtils.isRemoteInventoryNextLoaded()) {
            RemoteContainerUtils.tick();
        }
        boolean printerEnabled = ConfigUtils.isPrinterEnable();
        if (printerEnabled && !lastPrinterEnabled) {
            MissingMaterialTracker.getInstance().reset();
            for (Module module : VALUES) {
                module.resetScanState();
            }
        }
        lastPrinterEnabled = printerEnabled;

        // 后台异步搜索：工作池空闲时提交新一轮扫描，主线程随后从队列消费
        if (printerEnabled && !SearchScheduler.INSTANCE.isBusy()) {
            List<SearchSpec> specs = new ArrayList<>();
            for (Module module : VALUES) {
                SearchSpec spec = module.buildSearchSpec();
                if (spec != null) specs.add(spec);
            }
            if (!specs.isEmpty()) {
                SearchScheduler.INSTANCE.submit(specs, Configs.Core.SEARCH_THREADS.getIntegerValue());
            }
        }

        MissingMaterialTracker.getInstance().startCycle();

        if (ActionManager.INSTANCE.sendQueue(mc.player).needWaitModifyLook) {
            return;
        }

        if (Configs.Core.LAG_CHECK.getBooleanValue()) {
            if (packetTick > Configs.Core.LAG_CHECK_MAX.getIntegerValue()) {
                return;
            }
            packetTick++;
        }

        for (Module module : VALUES) {
            if (!(module instanceof GUI)) {
                if (BreakUtils.INSTANCE.isNeedHandle()) {
                    return;
                }
                if (ActionManager.INSTANCE.needWaitModifyLook) {
                    return;
                }
            }
            module.tick();
            if (QuickShulkerUtils.isOpenHandler()) return;
        }
    }

    public static void updateTickHandlerTime() {
        currentHandlerTime++;
    }
}