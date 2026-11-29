package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.HighlightType;
import me.aleksilassila.litematica.printer.handler.Module;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockCandidatePlanner;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockController;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockInventory;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockTargetBlocks;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.runtime.BedrockRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.search.SearchSpec;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.MessageUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class Bedrock extends Module {
    public final static String NAME = "bedrock";

    private final BedrockCandidatePlanner candidatePlanner;
    private boolean materialsPrepared;
    private boolean controllerTickStarted;
    private boolean wasEnabled;

    public Bedrock() {
        super(NAME, Configs.Bedrock.ENABLED, null, true);
        BedrockRuntime runtime = RuntimeAccess.currentOrNull();
        if (runtime == null) {
            runtime = new BedrockRuntime(Minecraft.getInstance());
            RuntimeAccess.install(runtime);
        }
        this.candidatePlanner = new BedrockCandidatePlanner(runtime.scanEngine(), runtime.litematica());
    }

    @Override
    protected int getTickInterval() {
        // 破基岩的节奏由 BedrockController 的准入窗口控制，状态机必须每刻运行。
        return 0;
    }

    @Override
    protected int getMaxExecutions() {
        return Math.max(1, Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK.getIntegerValue());
    }

    @Override
    public void tick() {
        BedrockRuntime runtime = RuntimeAccess.get();
        runtime.tick();

        if (!Configs.Bedrock.ENABLED.getBooleanValue() || !ConfigUtils.isPrinterEnable()) {
            if (this.wasEnabled) {
                this.wasEnabled = false;
                BedrockController.reset();
                this.candidatePlanner.reset();
            }
            super.tick();
            return;
        }
        this.wasEnabled = true;

        this.controllerTickStarted = false;
        try {
            super.tick();
        } finally {
            if (this.controllerTickStarted) {
                this.controllerTickStarted = false;
                BedrockController.finishTick(this.canMutateController());
            }
        }
    }

    @Override
    protected void preprocess() {
        // 已有机器先于新材料请求推进，避免它们等待自己完成所需的材料。
        BedrockController.beginTick(this.canMutateController());
        this.controllerTickStarted = true;
        this.materialsPrepared = this.canMutateController() && BedrockController.prepareMaterials();
    }

    @Override
    protected boolean canExecute() {
        if (player.isCreative()) {
            BedrockController.clearHorizontalLookState();
            MessageUtils.setOverlayMessage(I18n.BEDROCK_CREATIVE_MODE.getName());
            return false;
        }
        if (!this.canMutateController()) {
            return false;
        }
        String warning = BedrockInventory.warningMessage();
        if (warning != null) {
            MessageUtils.setOverlayMessage(MessageUtils.translatable(warning));
            if (this.materialsPrepared && !BedrockController.hasActiveWork()) {
                BedrockController.clearHorizontalLookState();
                return false;
            }
        }
        return this.materialsPrepared;
    }

    @Override
    protected boolean canIterate() {
        this.candidatePlanner.refreshEligibility(this.level, this.player);
        // 已发现的候选必须能继续进入控制器，不能被新提交窗口暂时关闭而卡住。
        if (!BedrockController.canSubmitInCurrentWindow()) {
            return false;
        }
        return this.candidatePlanner.hasPendingCandidates()
                || BedrockController.canScanForTargets();
    }

    @Override
    protected @Nullable Iterable<BlockPos> getCustomIterationPositions(PrinterBox box) {
        BedrockController.clearSubmissionPlans();
        if (box == null || this.level == null || this.player == null) {
            return List.of();
        }
        return this.candidatePlanner.iterable(
                box,
                this.level,
                this.player,
                this.getMaxExecutions(),
                0
        );
    }

    @Override
    public boolean canProcessPos(BlockPos pos) {
        return this.level.getBlockState(pos).is(Blocks.BEDROCK)
                || BedrockTargetBlocks.isTargetBlock(this.level.getBlockState(pos));
    }

    @Override
    public boolean isCorrectBlock(BlockPos pos) {
        return !BedrockTargetBlocks.isTargetBlock(this.level.getBlockState(pos));
    }

    @Override
    protected boolean canIterationBlockPos(BlockPos pos) {
        if (this.level == null || !BedrockTargetBlocks.isTargetBlock(this.level.getBlockState(pos))) {
            return false;
        }
        return BedrockController.canAccept(pos);
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (this.level == null || !BedrockTargetBlocks.isTargetBlock(this.level.getBlockState(blockPos))) {
            this.candidatePlanner.discard(blockPos);
            return;
        }
        boolean submitted = BedrockController.submit(blockPos);
        if (submitted) {
            addHighlight(blockPos, HighlightType.BREAK);
        }
        this.candidatePlanner.recordSubmissionResult(blockPos, submitted);
        if (submitted) {
            skipIteration.set(!BedrockController.canScanForTargets());
        }
    }

    @Override
    public void resetScanState() {
        super.resetScanState();
        this.candidatePlanner.reset();
        BedrockController.reset();
    }

    @Override
    public @Nullable SearchSpec buildSearchSpec() {
        // 破基岩使用自己的候选规划器，不进入异步搜索队列。
        return null;
    }

    private boolean canMutateController() {
        return this.player != null
                && !this.player.getAbilities().instabuild
                && this.player.containerMenu == this.player.inventoryMenu
                && this.player.containerMenu.getCarried().isEmpty()
                && !RuntimeAccess.get().inventorySwitchGuard().isWaiting();
    }
}
