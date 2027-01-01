package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.HighlightType;
import me.aleksilassila.litematica.printer.handler.Module;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class FluidRemoval extends Module {
    public final static String NAME = "fluid";

    private List<String> fillBlocks = new ArrayList<>();
    private List<Item> fillItems = new ArrayList<>();

    private List<String> fluidBlocks = new ArrayList<>();
    // 可能被后台搜索线程读取，主线程只在 preprocess 中整体替换引用
    private volatile List<net.minecraft.world.level.material.Fluid> fluids = List.of(new net.minecraft.world.level.material.Fluid[0]);

    public FluidRemoval() {
        super(NAME, Configs.Fluid.ENABLED, Configs.Fluid.FLUID_SELECTION_TYPE, true);
    }

    @Override
    protected int getTickInterval() {
        return Configs.Placement.PLACE_INTERVAL.getIntegerValue();
    }

    @Override
    protected int getMaxExecutions() {
        return Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
    }

    @Override
    protected void preprocess() {
        // 填充方块
        List<String> fileBlocks = Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings();
        if (!fileBlocks.equals(fillBlocks)) {
            fillBlocks = new ArrayList<>(fileBlocks);
            if (!fileBlocks.isEmpty()) {
                fillItems = new ArrayList<>();
                for (String itemName : fillBlocks) {
                    List<Item> list = BuiltInRegistries.ITEM.stream().filter(item -> MatchUtils.matches(itemName, new ItemStack(item))).toList();
                    fillItems.addAll(list);
                }
            }
        }
        // 流体方块
        List<String> fluidBlocks = Configs.Fluid.FLUID_LIST.getStrings();
        if (!fluidBlocks.equals(this.fluidBlocks)) {
            this.fluidBlocks = new ArrayList<>(fluidBlocks);
            if (!fluidBlocks.isEmpty()) {
                fluids = new ArrayList<>();
                for (String itemName : this.fluidBlocks) {
                    List<net.minecraft.world.level.material.Fluid> list = BuiltInRegistries.FLUID.stream().filter(item -> MatchUtils.matches(itemName, item.defaultFluidState().createLegacyBlock())).toList();
                    fluids.addAll(list);
                }
            }
        }
    }

    @Override
    protected boolean canIterate() {
        return !fillItems.isEmpty() && !fluidBlocks.isEmpty();
    }

    private boolean isTargetFluidBlock(BlockState state) {
        FluidState fluidState = state.getFluidState();
        if (!fluids.contains(fluidState.getType())) {
            return false;
        }
        if (!Configs.Fluid.FILL_FLOWING_FLUID.getBooleanValue() && !fluidState.isSource()) {
            return false;
        }
        // 只处理可被方块直接替换的流体（如水、岩浆、海草等），跳过含水活板门/半砖等不可替换的含水方块，
        // 避免排流体反复放置失败并上冷却，导致挖掘模式无法破坏含水活板门（#165）
        return state.getBlock() instanceof LiquidBlock || BlockUtils.isReplaceable(state);
    }

    @Override
    public boolean canProcessPos(BlockPos pos) {
        return isTargetFluidBlock(level.getBlockState(pos));
    }

    @Override
    public boolean isCorrectBlock(BlockPos pos) {
        return !isTargetFluidBlock(level.getBlockState(pos));
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (isTargetFluidBlock(level.getBlockState(blockPos))) {
            if (!InventoryUtils.switchToItems(player, fillItems.toArray(new Item[0]))) {
                if (!fillItems.isEmpty() && fillItems.get(0) != null) {
                    MissingMaterialTracker.getInstance().recordMissing(fillItems.get(0),
                            //#if MC >= 260100
                            //$$ fillItems.get(0).getName(fillItems.get(0).getDefaultInstance())
                            //#elseif MC > 12101
                            fillItems.get(0).getName()
                            //#else
                            //$$ fillItems.get(0).getDescription()
                            //#endif
                    );
                }
                return;
            }
            Action action = new Action().queueAction(blockPos, Direction.UP, false, player);
            addHighlight(blockPos, HighlightType.PLACE);
            ActionManager.INSTANCE.setNeedWaitModifyLookFromAction(action.getNeedWaitModifyLook());
            if (ActionManager.INSTANCE.sendQueue(player).needWaitModifyLook) {
                skipIteration.set(true);
            } else {
                setCooldown(blockPos, ConfigUtils.getPlaceCooldown());
            }
        }
    }
}