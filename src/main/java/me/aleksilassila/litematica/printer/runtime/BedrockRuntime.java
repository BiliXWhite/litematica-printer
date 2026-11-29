package me.aleksilassila.litematica.printer.runtime;

import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.ModuleManager;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockEngine;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.interaction.ToolSwitchService;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

/**
 * Runtime holder for the native bedrock subsystem.
 * <p>
 * The upstream project owns one runtime for every feature. This mod keeps its existing
 * module loop and exposes only the services the bedrock engine actually consumes.
 */
public final class BedrockRuntime {
    private final Minecraft client;
    private final CooldownUtils cooldowns = new CooldownUtils();
    private final InventorySwitchGuard inventorySwitchGuard;
    private final ToolSwitchService toolSwitchService;
    private final MaterialRequestCoordinator materialRequests;
    private final ScanEngine scanEngine;
    private final LitematicaAdapter litematica = new LitematicaAdapter();
    private final ActionBroker actionBroker = new ActionBroker();
    private BedrockEngine bedrockEngine;
    private RuntimeEpoch epoch = RuntimeEpoch.INITIAL;

    public BedrockRuntime(Minecraft client) {
        this.client = client;
        this.inventorySwitchGuard = new InventorySwitchGuard(client, ModuleManager::getCurrentHandlerTime);
        this.toolSwitchService = new ToolSwitchService(client, this.inventorySwitchGuard);
        this.materialRequests = new MaterialRequestCoordinator(client);
        this.scanEngine = new ScanEngine(client);
    }

    public long currentTick() {
        return ModuleManager.getCurrentHandlerTime();
    }

    public RuntimeEpoch epoch() {
        return this.epoch;
    }

    public ActionBroker actionBroker() {
        return this.actionBroker;
    }

    public ToolSwitchService toolSwitchService() {
        return this.toolSwitchService;
    }

    public InventorySwitchGuard inventorySwitchGuard() {
        return this.inventorySwitchGuard;
    }

    public MaterialRequestCoordinator materialRequests() {
        return this.materialRequests;
    }

    public ScanEngine scanEngine() {
        return this.scanEngine;
    }

    public LitematicaAdapter litematica() {
        return this.litematica;
    }

    public BedrockEngine bedrockEngine() {
        if (this.bedrockEngine == null) {
            this.bedrockEngine = new BedrockEngine(this.client, this.cooldowns, this::currentTick, this.litematica);
        }
        return this.bedrockEngine;
    }

    /** Per-tick maintenance that is independent of module enablement. */
    public void tick() {
        this.cooldowns.tick();
        this.materialRequests.tick();
    }

    public void onBlockUpdate(BlockPos pos) {
        if (pos == null) return;
        this.scanEngine.onBlockUpdate(pos);
        if (this.bedrockEngine != null) {
            this.bedrockEngine.onRuntimeEvent(new RuntimeEvent.BlockUpdated(pos.getX(), pos.getY(), pos.getZ()));
        }
    }

    public void onBlockActionAcknowledged(Object connection, int sequence) {
        this.toolSwitchService.acknowledgeMiningAction(connection, sequence);
        if (this.bedrockEngine != null) {
            this.bedrockEngine.onRuntimeEvent(new RuntimeEvent.BlockActionAcknowledged(connection, sequence));
        }
    }

    public void onInventorySynchronized(Object connection) {
        this.toolSwitchService.onInventorySynchronized(connection);
        if (this.bedrockEngine != null) {
            this.bedrockEngine.onRuntimeEvent(new RuntimeEvent.InventorySynchronized(connection));
        }
    }

    public void reset() {
        this.epoch = this.epoch.next();
        this.cooldowns.clearAllCooldowns();
        this.inventorySwitchGuard.reset();
        this.toolSwitchService.reset();
        this.scanEngine.clear();
        this.materialRequests.reset();
        if (this.bedrockEngine != null) this.bedrockEngine.reset();
    }

    public static final class ActionBroker {
        public void setShift(LocalPlayer player, boolean shift) {
            if (player != null) ActionManager.INSTANCE.setShift(player, shift);
        }

        public PlayerLook getLook() {
            return ActionManager.INSTANCE.look;
        }
    }
}
