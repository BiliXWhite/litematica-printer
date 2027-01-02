package me.aleksilassila.litematica.printer.printer;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.printer.action.LilyPadAction;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchingType;
import me.aleksilassila.litematica.printer.utils.*;
//#if MC < 260300
//#endif
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@SuppressWarnings("IfCanBeSwitch")
public class PlacementGuide {
    protected static final Map<Block, Block> STRIPPED_LOGS = BlockUtils.getStrippedBlocksMap();
    protected static List<String> compostWhitelistCache = new ArrayList<>();      // 缓存堆肥桶白名单的字符串列表（用于判断是否修改）
    protected static Item[] whitelistItemsCache = new Item[0];    // 缓存过滤后的可堆肥物品列表（避免重复计算）
    protected final @NotNull Minecraft mc;
    protected final AtomicReference<Boolean> skip = new AtomicReference<>(false);


    public PlacementGuide(@NotNull Minecraft client) {
        this.mc = client;
    }

    public @Nullable Action getAction(SchematicBlockContext ctx) {
        BlockMatchingType state = BlockMatchingType.get(ctx);
        if (state == BlockMatchingType.CORRECT) return null;
        // canSurvive 只阻拦放置（MISSING），不阻拦破坏（ERROR_BLOCK 走 BREAK_WRONG_BLOCK）
        if (state == BlockMatchingType.MISSING_BLOCK && !ctx.requiredState.canSurvive(ctx.level, ctx.blockPos)) return null;
        // 双格方块（玫瑰丛等）：MISSING 时上半部分由下半部分自动生成，不独立放置
        if (state == BlockMatchingType.MISSING_BLOCK
                && ctx.requiredState.getBlock() instanceof DoublePlantBlock
                && ctx.requiredState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            return null;
        }
        for (ClassHook hook : ClassHook.values()) {
            for (Class<?> clazz : hook.classes) {
                if (clazz != null && clazz.isInstance(ctx.requiredState.getBlock())) {
                    skip.set(false);
                    @Nullable Action action = buildAction(ctx, hook, state, skip);
                    if (action == null && skip.get()) {   // hook 不处理该方块, 继续尝试下一个
                        continue;
                    }
                    return action;
                }
            }
        }
        return buildAction(ctx, ClassHook.DEFAULT, state, skip);    // 兜底处理
    }

    @SuppressWarnings("EnhancedSwitchMigration")
    private @Nullable Action buildAction(SchematicBlockContext ctx, ClassHook requiredType, BlockMatchingType state, AtomicReference<Boolean> skip) {
        // 跳过含水方块
        if (Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue() && (BlockUtils.needsWater(ctx.requiredState) || BlockUtils.isLiveCoral(ctx.requiredState))) {
            return null;
        }
        if (Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()
                && BlockUtils.needsWater(ctx.requiredState)) {
            // 已有水：直接放置含水方块
            if (BlockUtils.isWaterSource(ctx.currentState) || BlockUtils.isWaterlogged(ctx.currentState)) {
                return buildActionMissingBlock(ctx, requiredType, skip);
            }
            // 已是冰：入队挖掘，并返回占位 Action 保证 canProcessPos 通过
            if (ctx.currentState.getBlock() instanceof IceBlock) {
                if (!BreakUtils.INSTANCE.inQueue(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx.blockPos);
                return new Action().setItem(Items.ICE);
            }
            // 空位：仅在生存模式且下方能形成水时放冰
            if (state == BlockMatchingType.MISSING_BLOCK) {
                boolean isCreative = mc.gameMode != null && !mc.gameMode.getPlayerMode().isCreative();
                if (!isCreative || !canGenerateWater(ctx)) {
                    if (mc.gameMode != null && mc.gameMode.getPlayerMode().isCreative()) {
                        MessageUtils.setOverlayMessage(I18n.ICE_CREATIVE_MODE.getName());
                    }
                    return null;
                }
                return new Action().setItem(Items.ICE);
            }
        }
        Action action;
        switch (state) {
            case MISSING_BLOCK:
                action = buildActionMissingBlock(ctx, requiredType, skip);
                break;
            case ERROR_BLOCK:
                action = buildActionErrorBlock(ctx, requiredType, skip);
                break;
            case ERROR_BLOCK_STATE:
                action = buildActionErrorBlockState(ctx, requiredType, skip);
                break;
            default:
                action = null;
                break;
        }
        return action;
    }

    /** 冰下方为普通可阻挡方块时，破坏后才能形成水源 */
    private boolean canGenerateWater(SchematicBlockContext ctx) {
        Block below = ctx.level.getBlockState(ctx.blockPos.below()).getBlock();
        return (below != Blocks.COBWEB
                && below != Blocks.BAMBOO_SAPLING
                && below != Blocks.AIR)
                || below instanceof LiquidBlock;
    }

    /*** 缺失方块：实际位置为空，或当前方块在可替换列表中且启用了替换功能 ***/
    private @Nullable Action buildActionMissingBlock(SchematicBlockContext ctx, ClassHook requiredType, AtomicReference<Boolean> skip) {
        switch (requiredType) {
            case TALL_GRASS -> {
                // 高草/高蕨在生存中无对应物品，先放矮方块，再骨粉催熟
                if (!isTallGrassOrFern(ctx.requiredState)) {
                    skip.set(true);
                    return null;
                }
                boolean isTallGrass = ctx.requiredState.getBlock() == Blocks.TALL_GRASS;
                //#if MC >= 12003
                Block smallBlock = isTallGrass ? Blocks.SHORT_GRASS : Blocks.FERN;
                Item smallItem = isTallGrass ? Items.SHORT_GRASS : Items.FERN;
                //#else
                //$$ Block smallBlock = isTallGrass ? Blocks.GRASS : Blocks.FERN;
                //$$ Item smallItem = isTallGrass ? Items.GRASS : Items.FERN;
                //#endif
                // 对应的矮方块已存在（如矮草在覆盖列表中，会被判定为 MISSING），改为骨粉催熟
                if (ctx.currentState.getBlock() == smallBlock) {
                    return new ClickAction().setItem(Items.BONE_MEAL);
                }
                return new Action()
                        .setItem(smallItem)
                        .setSides(Direction.DOWN)
                        .setRequiresSupport();
            }
            case KELP -> {
                // kelp_plant（茎）和 kelp（顶部）都通过放置海带物品来生成
                return new Action()
                        .setItem(Items.KELP)
                        .setSides(Direction.DOWN)
                        .setRequiresSupport();
            }
            case SMALL_DRIPLEAF -> {
                Direction facing = ctx.requiredState.getValue(SmallDripleafBlock.FACING);
                return new Action()
                        .setSides(Direction.DOWN)
                        .setLookDirection(facing.getOpposite())
                        .setNeedWaitModifyLook()
                        .setRequiresSupport();
            }
            case TURTLE_EGG -> {
                // 首次放置：从下方点击支撑面
                return new Action()
                        .setSides(Direction.DOWN)
                        .setRequiresSupport();
            }
            case SEAGRASS -> {
                // 高海草上半部分由下半部分生长出来，不单独放置
                if (ctx.requiredState.getBlock() instanceof TallSeagrassBlock
                        && ctx.requiredState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
                    return null;
                }
                // 目标位置为空/水：先放普通海草
                return new Action()
                        .setItem(Items.SEAGRASS)
                        .setSides(Direction.DOWN)
                        .setRequiresSupport();
            }
            case LILY_PAD -> {
                // 睡莲必须放在水上：先确认睡莲下方那格水已经存在，否则跳过
                BlockPos waterPos = ctx.blockPos.below();
                if (!BlockUtils.isWaterSource(ctx.level.getBlockState(waterPos))) {
                    return null;
                }
                // 把视线从眼睛指向睡莲中心（不是简单的朝下），再射线确认目视命中的就是睡莲下方那格水
                LocalPlayer player = ctx.client.player;
                if (player == null) return null;
                Vec3 eye = player.getEyePosition();
                Vec3 target = Vec3.atCenterOf(ctx.blockPos);
                PlayerLook look = getLookAt(eye, target);
                if (!isLookingAtWater(ctx, player, look, waterPos)) {
                    return null;
                }
                return new LilyPadAction()
                        .setItem(Items.LILY_PAD)
                        .setSides(Direction.DOWN)
                        .setLook(look);
            }
            case TORCH -> {
                Direction lookDirection = ctx.getRequiredStateProperty(WallTorchBlock.FACING).orElse(Direction.UP).getOpposite();
                return new Action().setSides(lookDirection).setLookDirection(lookDirection).setRequiresSupport();
            }
            case AMETHYST -> {
                Direction lookDirection = ctx.getRequiredStateProperty(AmethystClusterBlock.FACING).orElse(Direction.UP).getOpposite();
                return new Action().setSides(lookDirection).setRequiresSupport();
            }
            case SLAB -> {
                Map<Direction, Vec3> slabSides = BlockUtils.getSlabSides(ctx.level, ctx.blockPos, ctx.requiredState.getValue(SlabBlock.TYPE));
                return new Action().setSides(slabSides);
            }
            case STAIR -> {
                Direction facing = ctx.requiredState.getValue(StairBlock.FACING);
                Half half = ctx.requiredState.getValue(StairBlock.HALF);
                Map<Direction, Vec3> sides = new HashMap<>();
                if (half == Half.BOTTOM) {
                    sides.put(Direction.DOWN, new Vec3(0, 0, 0));
                    sides.put(facing, new Vec3(0, 0, 0));
                } else {
                    sides.put(Direction.UP, new Vec3(0, 0.75, 0));
                    sides.put(facing.getOpposite(), new Vec3(0, 0.75, 0));
                }
                return new Action().setSides(sides).setLookDirection(facing);
            }
            case TRAPDOOR -> {
                Half half = ctx.requiredState.getValue(TrapDoorBlock.HALF);
                Direction side = half == Half.TOP ? Direction.UP : Direction.DOWN;
                Direction facing = ctx.requiredState.getValue(TrapDoorBlock.FACING);
                return new Action()
                        .setSides(side)
                        .setLookDirection(facing.getOpposite());
            }
            case STRIP_LOG -> {
                Action action = new Action().setSides(ctx.requiredState.getValue(RotatedPillarBlock.AXIS));
                Item[] items = {ctx.requiredState.getBlock().asItem()};
                if (Configs.Print.STRIP_LOGS.getBooleanValue()) {
                    for (Map.Entry<Block, Block> entry : STRIPPED_LOGS.entrySet()) {
                        if (ctx.requiredState.getBlock() == entry.getValue()) {
                            items = new Item[]{entry.getValue().asItem(), entry.getKey().asItem()};
                            break;
                        }
                    }
                }
                action.setItems(items);
                return action;
            }
            case ANVIL -> {
                return new Action().setLookDirection(ctx.requiredState.getValue(AnvilBlock.FACING).getCounterClockWise());
            }
            case HOPPER -> {
                Direction facing = ctx.requiredState.getValue(HopperBlock.FACING);
                return new Action().setSides(facing);
            }
            case NETHER_PORTAL -> {
                boolean canCreatePortal = PortalShape.findEmptyPortalShape(ctx.level, ctx.blockPos, Direction.Axis.X).isPresent();
                if (canCreatePortal) {
                    return new Action().setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
                }
            }
            case COCOA -> {
                return new Action().setSides(ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING));
            }
            //#if MC >= 12003
            case CRAFTER -> {
                FrontAndTop frontAndTop = ctx.requiredState.getValue(BlockStateProperties.ORIENTATION);
                Direction facing = frontAndTop.front().getOpposite();
                Direction rotation = frontAndTop.top().getOpposite();
                if (facing == Direction.UP) {
                    return new Action().setLookDirection(rotation, Direction.UP).setNeedWaitModifyLook(true);
                } else if (facing == Direction.DOWN) {
                    return new Action().setLookDirection(rotation.getOpposite(), Direction.DOWN).setNeedWaitModifyLook(true);
                } else {
                    return new Action().setLookDirection(facing, facing).setNeedWaitModifyLook(true);
                }
            }
            //#endif
            case CHEST -> {
                Direction facing = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
                ChestType type = ctx.requiredState.getValue(BlockStateProperties.CHEST_TYPE);

                // 单箱子：潜行对着下表面，面向对应方向放置
                if (type == ChestType.SINGLE) {
                    return new Action()
                            .setSides(Direction.DOWN)
                            .setLookDirection(facing)
                            .setShift(true);
                }

                // 多箱子：先算另一只箱子应该在哪个方向
                Direction chestFacing = facing;
                if (type == ChestType.LEFT) {
                    chestFacing = facing.getCounterClockWise();
                } else if (type == ChestType.RIGHT) {
                    chestFacing = facing.getClockWise();
                }

                // 另一只箱子已经放置：对着那只箱子的侧面，潜行放置
                if (ctx.level.getBlockState(ctx.blockPos.relative(chestFacing)).getBlock() instanceof ChestBlock) {
                    return new Action()
                            .setSides(chestFacing)
                            .setLookDirection(chestFacing)
                            .setShift(true);
                }

                // 另一只箱子还没放置：潜行对着下表面，面向对应方向放置
                return new Action()
                        .setSides(Direction.DOWN)
                        .setLookDirection(facing)
                        .setShift(true);
            }
            case BED -> {
                if (ctx.requiredState.getValue(BedBlock.PART) == BedPart.FOOT)
                    return new Action().setLookDirection(ctx.requiredState.getValue(BedBlock.FACING));
            }
            case BELL -> {
                Direction side;
                switch (ctx.requiredState.getValue(BellBlock.ATTACHMENT)) {
                    case FLOOR -> side = Direction.DOWN;
                    case CEILING -> side = Direction.UP;
                    default -> side = ctx.requiredState.getValue(BellBlock.FACING);
                }

                Direction look = ctx.requiredState.getValue(BellBlock.ATTACHMENT) != BellAttachType.SINGLE_WALL && ctx.requiredState.getValue(BellBlock.ATTACHMENT) != BellAttachType.DOUBLE_WALL ? ctx.requiredState.getValue(BellBlock.FACING) : null;

                return new Action().setSides(side).setLookDirection(look);
            }
            case DOOR -> {
                Direction facing = ctx.requiredState.getValue(DoorBlock.FACING);
                DoorHingeSide hinge = ctx.requiredState.getValue(DoorBlock.HINGE);
                BlockPos upperPos = ctx.blockPos.above();

                // 获取门铰链方向
                Direction hingeSide = facing.getCounterClockWise();

                double offset = hinge == DoorHingeSide.RIGHT ? 0.25 : -0.25;
                Vec3 hingeVec = facing.getAxis() == Direction.Axis.X ? new Vec3(0, 0, offset) : new Vec3(offset, 0, 0);

                Map<Direction, Vec3> sides = new HashMap<>();
                sides.put(hingeSide, Vec3.ZERO); // 靠墙方向需要支撑
                sides.put(Direction.DOWN, hingeVec); // 底部点击偏移
                sides.put(facing, hingeVec); // 正面点击偏移

                // 获取左右方块状态
                Direction left = facing.getCounterClockWise();
                Direction right = facing.getCounterClockWise();
                BlockState leftState = ctx.level.getBlockState(ctx.blockPos.relative(left));
                BlockState leftUpperState = ctx.level.getBlockState(upperPos.relative(left));
                BlockState rightState = ctx.level.getBlockState(ctx.blockPos.relative(right));
                BlockState rightUpperState = ctx.level.getBlockState(upperPos.relative(right));

                int occupancy = (leftState.isCollisionShapeFullBlock(ctx.level, ctx.blockPos.relative(left)) ? -1 : 0) + (leftUpperState.isCollisionShapeFullBlock(ctx.level, upperPos.relative(left)) ? -1 : 0) + (rightState.isCollisionShapeFullBlock(ctx.level, ctx.blockPos.relative(right)) ? 1 : 0) + (rightUpperState.isCollisionShapeFullBlock(ctx.level, upperPos.relative(right)) ? 1 : 0);

                boolean isLeftDoor = leftState.getBlock() instanceof DoorBlock && leftState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;
                boolean isRightDoor = rightState.getBlock() instanceof DoorBlock && rightState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;

                boolean condition = (hinge == DoorHingeSide.RIGHT && ((isLeftDoor && !isRightDoor) || occupancy > 0)) || (hinge == DoorHingeSide.LEFT && ((isRightDoor && !isLeftDoor) || occupancy < 0)) || (occupancy == 0 && (isLeftDoor == isRightDoor));
                if (condition) return new Action().setSides(sides).setLookDirection(facing).setRequiresSupport();
            }
            case DIRT_PATH, FARMLAND -> {
                return new Action().setItems(Items.DIRT, Items.GRASS_BLOCK, Items.COARSE_DIRT, Items.ROOTED_DIRT, Items.MYCELIUM, Items.PODZOL);
            }
            case BIG_DRIPLEAF_STEM -> {
                return new Action().setItem(Items.BIG_DRIPLEAF);
            }
            case CAVE_VINES -> {
                return new Action().setItem(Items.GLOW_BERRIES).setRequiresSupport();
            }
            case WEEPING_VINES -> {
                return new Action().setItem(Items.WEEPING_VINES).setRequiresSupport();
            }
            case TWISTING_VINES -> {
                return new Action().setItem(Items.TWISTING_VINES).setRequiresSupport();
            }
            case FLOWER_POT -> {
                return new Action().setItem(Items.FLOWER_POT);
            }
            case VINES, GLOW_LICHEN -> {
                for (Direction direction : Direction.values()) {
                    if (direction == Direction.DOWN && ctx.requiredState.getBlock() == Blocks.VINE) continue;
                    if ((Boolean) BlockUtils.getPropertyByName(ctx.requiredState, direction.name())) {
                        return new Action()
                                .setSides(direction)
                                .setLookDirection(direction)
                                .setNeedWaitModifyLook()
                                .setRequiresSupport();
                    }
                }
            }
            case FIRE -> {
                if (ctx.requiredState.getBlock() instanceof SoulFireBlock)
                    return new Action().setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
                for (Direction direction : Direction.values()) {
                    if (direction == Direction.DOWN) continue;
                    if ((Boolean) BlockUtils.getPropertyByName(ctx.requiredState, direction.name())) {
                        return new Action().setSides(direction).setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
                    }
                }
                return new Action().setSides(Direction.DOWN).setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
            }
            case OBSERVER -> {
                @Nullable
                Direction facing = ctx.getRequiredStateProperty(ObserverBlock.FACING).orElse(null);
                if (facing == null) {
                    return null;
                }

                SchematicBlockContext input = ctx.offset(facing);
                SchematicBlockContext output = ctx.offset(facing.getOpposite());

                if (Configs.Print.SAFELY_OBSERVER.getBooleanValue()) {
                    List<Property<?>> inputPropertiesToIgnore = new ArrayList<>();
                    if (input.requiredState.getBlock() instanceof WallBlock) {
                        BlockUtils.getWallFacingProperty(facing.getOpposite())
                                .ifPresent(inputPropertiesToIgnore::add);
                    }
                    if (output.requiredState.getBlock() instanceof CrossCollisionBlock) {
                        BlockUtils.getCrossCollisionBlock(facing.getOpposite())
                                .ifPresent(inputPropertiesToIgnore::add);
                    }

                    BlockMatchingType inputState = BlockMatchingType.get(input, inputPropertiesToIgnore.toArray(new Property<?>[0]));
                    BlockMatchingType outputState = BlockMatchingType.get(output);

                    if (inputState == BlockMatchingType.CORRECT && outputState == BlockMatchingType.CORRECT) {
                        if (BlockUtils.checkObserverChain(input)) {
                            return new Action().setLookDirection(facing).setNeedWaitModifyLook(true);
                        }
                        return null;
                    }

                    if (inputState == BlockMatchingType.CORRECT) {
                        SchematicBlockContext temp = input;
                        while (temp.requiredState.getBlock() instanceof FallingBlock) {
                            SchematicBlockContext offset = temp.offset(Direction.DOWN);
                            if (BlockMatchingType.get(offset) != BlockMatchingType.CORRECT) {
                                return null;
                            }
                            temp = offset;
                        }

                        if (!output.requiredState.isAir() && !BlockUtils.checkObserverChain(input)) {
                            return null;
                        }

                        for (Direction d : Direction.values()) {
                            SchematicBlockContext offset = output.offset(d);
                            if (offset.blockPos.equals(output.blockPos) || offset.blockPos.equals(input.blockPos) || offset.blockPos.equals(ctx.blockPos)) {
                                continue;
                            }
                            if (offset.requiredState.getBlock() instanceof PistonBaseBlock && !offset.currentState.isAir()) {
                                return null;
                            }
                        }

                    } else if (inputState == BlockMatchingType.ERROR_BLOCK_STATE) {
                        return null;
                    } else {
                        if (!output.requiredState.isAir()) {
                            if (output.currentState.isAir() && input.requiredState.getBlock() instanceof WallBlock) {
                                BlockPosCooldownManager.INSTANCE.setCooldown(ctx.level, "observer", ctx.blockPos, 2);
                                return new Action().setLookDirection(facing).setNeedWaitModifyLook(true);
                            }
                            return null;
                        } else {
                            // 检查是否被其他侦测器侦测
                            if (BlockUtils.checkObserverChain(input)) {
                                return new Action().setLookDirection(facing).setNeedWaitModifyLook(true);
                            }
                            if (!BlockUtils.checkObserverChain(output)) {
                                return null;
                            }
                        }
                    }
                }

                return new Action().setLookDirection(facing).setNeedWaitModifyLook(true);
            }
            case LADDER -> {
                Direction facing = ctx.requiredState.getValue(LadderBlock.FACING);
                return new Action()
                        .setSides(facing)
                        .setLookDirection(facing.getOpposite())
                        .setNeedWaitModifyLook();
            }
            case LANTERN -> {
                if (ctx.requiredState.getValue(LanternBlock.HANGING))
                    return new Action().setLookDirection(Direction.UP);
                return new Action().setLookDirection(Direction.DOWN);
            }
            case ROD -> {
                Block requiredBlock = ctx.requiredState.getBlock();
                Direction facing = ctx.requiredState.getValue(EndRodBlock.FACING);

                // 如果前面朝向自己的末地烛，而放置方式相反，那么反向放置
                if (requiredBlock instanceof EndRodBlock) {
                    BlockState forwardState = ctx.level.getBlockState(ctx.blockPos.relative(facing));
                    BlockState forwardStateSchematic = ctx.level.getBlockState(ctx.blockPos.relative(facing));
                    if (forwardState.is(requiredBlock) && forwardState.getValue(EndRodBlock.FACING) == facing.getOpposite()) {
                        return new Action().setSides(facing);
                    }
                    // 如果投影中后面有相同朝向的末地烛，则先跳过放置
                    if (forwardStateSchematic.is(requiredBlock) && forwardStateSchematic.getValue(EndRodBlock.FACING) == facing) {
                        // 但是这个投影已经被正确填装时可以打印
                        if (forwardStateSchematic == forwardState) return new Action().setSides(facing.getOpposite());
                        return null;
                    }
                }
                return new Action().setSides(facing.getOpposite());
            }
            case TRIPWIRE_HOOK -> {
                Direction facing = ctx.requiredState.getValue(TripWireHookBlock.FACING);
                Direction lookDirection = facing.getOpposite();
                return new Action()
                        .setSides(lookDirection)
                        .setLookDirection(lookDirection)
                        .setRequiresSupport();
            }
            case RAIL -> {
                Action action = new Action();
                RailShape shape;
                if (ctx.requiredState.getBlock() instanceof RailBlock)
                    shape = ctx.requiredState.getValue(RailBlock.SHAPE);
                else shape = ctx.requiredState.getValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT);

                switch (shape) {
                    case EAST_WEST, ASCENDING_EAST -> action.setLookDirection(Direction.EAST);
                    case NORTH_SOUTH, ASCENDING_NORTH -> action.setLookDirection(Direction.NORTH);
                    case ASCENDING_WEST -> action.setLookDirection(Direction.WEST);
                    case ASCENDING_SOUTH -> action.setLookDirection(Direction.SOUTH);
                }
                if (ctx.requiredState.getBlock() instanceof RailBlock) {
                    if (shape == RailShape.SOUTH_EAST) {
                        return action;
                    }
                    // TODO)) 完成这非常恶心的铁轨算法
                }
                return action;
            }
            case PISTON -> {
                Direction facing = ctx.requiredState.getValue(BlockStateProperties.FACING);
                // 侦测器安全放置
                if (Configs.Print.SAFELY_OBSERVER.getBooleanValue()) {
                    // 活塞四周
                    for (Direction direction : Direction.values()) {
                        SchematicBlockContext temp = ctx.offset(direction);
                        while (temp.requiredState.getBlock() instanceof ObserverBlock) {
                            @Nullable Direction tempObserverFacing = temp.getRequiredStateProperty(ObserverBlock.FACING).orElse(null);
                            if (tempObserverFacing != null) {
                                SchematicBlockContext offset = temp.offset(tempObserverFacing);
                                if (tempObserverFacing == direction) {
                                    if (BlockMatchingType.get(offset) != BlockMatchingType.CORRECT) {
                                        return null;
                                    }
                                }
                                temp = offset;
                            }
                        }
                    }

                }
                return new Action().setLookDirection(facing.getOpposite()).setNeedWaitModifyLook();
            }
            case SIGN -> {
                Block signBlock = ctx.requiredState.getBlock();
                // 站立告示牌：处理0-15的16方向旋转值
                if (signBlock instanceof StandingSignBlock) {
                    int rotation = ctx.requiredState.getValue(StandingSignBlock.ROTATION);
                    return new Action()
                            .setSides(Direction.DOWN)
                            .setLookRotation(rotation)
                            .setShift()
                            .setRequiresSupport();
                }
                // 墙告示牌
                if (signBlock instanceof WallSignBlock) {
                    Direction facing = ctx.requiredState.getValue(WallSignBlock.FACING);
                    return new Action()
                            .setSides(facing.getOpposite())
                            .setLookDirection(facing.getOpposite())
                            .setShift()
                            .setRequiresSupport();
                }
                // 天花板悬挂告示牌
                //#if MC >= 12002
                if (signBlock instanceof WallHangingSignBlock) {
                    Direction facing = ctx.requiredState.getValue(WallHangingSignBlock.FACING);
                    List<Direction> sides = new ArrayList<>();
                    if (facing.getAxis() == Direction.Axis.X) {
                        sides.add(Direction.NORTH);
                        sides.add(Direction.SOUTH);
                    } else if (facing.getAxis() == Direction.Axis.Z) {
                        sides.add(Direction.EAST);
                        sides.add(Direction.WEST);
                    }
                    return new Action()
                            .setSides(sides.toArray(new Direction[0]))
                            .setLookDirection(facing.getOpposite())
                            .setShift()
                            .setRequiresSupport();
                }
                if (signBlock instanceof CeilingHangingSignBlock) {
                    int rotation = ctx.requiredState.getValue(CeilingHangingSignBlock.ROTATION);
                    return new Action()
                            .setShift(true)
                            .setSides(Direction.UP)
                            .setLookRotation(rotation)
                            .setRequiresSupport();
                }
                //#endif
                return null;
            }
            case BANNER -> {
                if (ctx.requiredState.getBlock() instanceof BannerBlock) {
                    int rotation = ctx.requiredState.getValue(BannerBlock.ROTATION);
                    return new Action()
                            .setSides(Direction.DOWN)
                            .setLookRotation(rotation)
                            .setRequiresSupport();
                } else if (ctx.requiredState.getBlock() instanceof WallBannerBlock) {
                    Direction facing = ctx.requiredState.getValue(WallBannerBlock.FACING);
                    return new Action()
                            .setSides(facing.getOpposite())
                            .setLookDirection(facing.getOpposite())
                            .setRequiresSupport();
                }
            }
            case SKULL -> {
                if (ctx.requiredState.getBlock() instanceof SkullBlock) {
                    int rotation = ctx.requiredState.getValue(SkullBlock.ROTATION);
                    return new Action()
                            .setSides(Direction.DOWN)
                            .setLookRotation(BlockUtils.getOppositeRotation(rotation))
                            .setRequiresSupport();
                } else if (ctx.requiredState.getBlock() instanceof WallSkullBlock) {
                    Direction facing = ctx.requiredState.getValue(WallSkullBlock.FACING);
                    return new Action()
                            .setSides(facing.getOpposite())
                            .setLookDirection(facing.getOpposite())
                            .setRequiresSupport();
                }
            }
            case CROPS -> {
                String blockKey = BlockUtils.getKeyString(ctx.requiredState.getBlock());
                if (blockKey.contains("pumpkin")) {
                    return new Action()
                            .setItem(Items.PUMPKIN_SEEDS)
                            .setRequiresSupport();
                }
                if (blockKey.contains("melon")) {
                    return new Action()
                            .setItem(Items.MELON_SEEDS)
                            .setRequiresSupport();
                }
                return new Action();
            }
            case SKIP -> {
                return null;
            }
            default -> {
                Block block = ctx.requiredState.getBlock();
                Identifier blockId1 = BlockUtils.getKey(block);
                if (blockId1.toString().contains("coral")) {
                    boolean isLiveCoral = !blockId1.toString().contains("dead_");
                    boolean isBlock = blockId1.toString().contains("block");

                    // 活珊瑚需要水环境，否则即使没开启 SKIP_WATERLOGGED_BLOCK 也不放（#162）：
                    // - 珊瑚块：自身或相邻六面任意存在水流体（水源、流动水、含水方块等）即可存活
                    // - 珊瑚/珊瑚扇/墙上的珊瑚扇：必须放置在水中（水源或含水状态）才能存活
                    if (isLiveCoral) {
                        boolean hasWater = BlockUtils.isWaterSource(ctx.currentState)
                                || BlockUtils.isWaterlogged(ctx.currentState);
                        if (isBlock && !hasWater) {
                            if (ctx.currentState.getFluidState().is(FluidTags.WATER)) {
                                hasWater = true;
                            } else {
                                for (Direction dir : Direction.values()) {
                                    if (ctx.level.getBlockState(ctx.blockPos.relative(dir)).getFluidState().is(FluidTags.WATER)) {
                                        hasWater = true;
                                        break;
                                    }
                                }
                            }
                        }
                        if (!hasWater) {
                            return null;
                        }
                    }

                    Identifier blockId2 = of(blockId1.toString().replace("dead_", ""));
                    List<Item> items = new ArrayList<>();
                    items.add(block.asItem());
                    if (Configs.Print.REPLACE_CORAL.getBooleanValue()) {
                        if (!blockId1.equals(blockId2)) {
                            items.add(BlockUtils.getBlock(blockId2).asItem());
                        }
                    }
                    Action action = new Action().setItems(items.toArray(new Item[0]));
                    if (!isBlock) {
                        boolean isWallFan = block instanceof BaseCoralWallFanBlock;
                        Direction facing = isWallFan ? ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite() : Direction.DOWN;
                        action.setSides(facing).setRequiresSupport();
                    }
                    return action;
                }
                Action action = new Action();
                if (block instanceof FaceAttachedHorizontalDirectionalBlock) {
                    Direction side = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING);
                    AttachFace face = ctx.requiredState.getValue(BlockStateProperties.ATTACH_FACE);
                    // 简化方向判断逻辑 三元运算符 Direction.UP那报错？ 应该可以正常运行但是还是换了switch格式
                    //Direction sidePitch = face == AttachFace.CEILING ? Direction.UP : face == AttachFace.FLOOR ? Direction.DOWN : side;
                    Direction sidePitch = switch (face) {
                        case CEILING -> Direction.UP;
                        case FLOOR   -> Direction.DOWN;
                        default      -> side;
                    };
                    if (face != AttachFace.WALL) {
                        side = side.getOpposite();
                    }
                    return new Action().setSides(side).setLookDirection(side.getOpposite(), sidePitch).setNeedWaitModifyLook();
                }
                if (block instanceof HorizontalDirectionalBlock || block instanceof StonecutterBlock
                        // @formatter:off
                        //#if MC >= 11904
                        || block instanceof
                            //#if MC >= 12105
                            FlowerBedBlock
                            //#else
                            //$$ PinkPetalsBlock
                            //#endif
                        //#endif
                        //#if MC >= 12105
                        || block instanceof LeafLitterBlock
                        //#endif
                        // @formatter:on
                ) {
                    Direction facing = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING);
                    if (block instanceof FenceGateBlock) // 栅栏门
                        facing = facing.getOpposite();
                    action.setLookDirection(facing.getOpposite());
                }
                if (block instanceof BaseEntityBlock) {
                    Direction facing;
                    if (ctx.requiredState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                        facing = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING);
                        if (
                        //#if MC >= 11904
                        block instanceof DecoratedPotBlock ||
                        //#endif
                        block instanceof CampfireBlock) facing = facing.getOpposite();
                        action.setSides(facing).setLookDirection(facing.getOpposite());
                    }
                    if (ctx.requiredState.hasProperty(BlockStateProperties.FACING)) {
                        facing = ctx.requiredState.getValue(BlockStateProperties.FACING);
                        if (ctx.requiredState.getBlock() instanceof ShulkerBoxBlock) {
                            facing = facing.getOpposite();
                            action.setShift();
                        }
                        if (ctx.requiredState.getBlock() instanceof BarrelBlock)
                            action.setNeedWaitModifyLook();
                        action.setSides(facing).setLookDirection(facing.getOpposite());
                        if (block instanceof DispenserBlock)
                            action.setNeedWaitModifyLook();
                    }
                }
                //方块型珊瑚的替换
                if (Configs.Print.REPLACE_CORAL.getBooleanValue() && block.getDescriptionId().endsWith("_coral_block")) {
                    //例子：block.minecraft.dead_tube_coral
                    String type = block.getDescriptionId().replace("block.minecraft.dead_", "").replace("_coral_block", "");
                    switch (type) {
                        case "tube" -> action.setItem(Items.TUBE_CORAL_BLOCK);
                        case "brain" -> action.setItem(Items.BRAIN_CORAL_BLOCK);
                        case "bubble" -> action.setItem(Items.BUBBLE_CORAL_BLOCK);
                        case "fire" -> action.setItem(Items.FIRE_CORAL_BLOCK);
                        case "horn" -> action.setItem(Items.HORN_CORAL_BLOCK);
                    }
                    action.setRequiresSupport();
                }
                return action;
            }
        }
        return null;
    }

    /*** 状态错误：方块类型相同，但方块状态（如朝向、亮度等）不一致 ***/
    private @Nullable Action buildActionErrorBlockState(SchematicBlockContext ctx, ClassHook requiredType, AtomicReference<Boolean> skip) {
        boolean printBreakWrongStateBlock = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();

        switch (requiredType) {
            case TALL_GRASS -> {
                if (!isTallGrassOrFern(ctx.requiredState)) {
                    skip.set(true);
                    return null;
                }
                // 高草/高蕨只有 HALF 属性，状态不一致无法通过点击修正，只能破坏
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case WEEPING_VINES -> {
                if (ctx.requiredState.getBlock() instanceof WeepingVinesBlock
                        && ctx.currentState.getBlock() instanceof WeepingVinesBlock) {
                    int requiredAge = ctx.requiredState.getValue(WeepingVinesBlock.AGE);
                    int currentAge = ctx.currentState.getValue(WeepingVinesBlock.AGE);
                    if (requiredAge == 25 && currentAge < 25) {
                        return new ClickAction().setItem(Items.SHEARS);
                    }
                }
            }
            case TWISTING_VINES -> {
                if (ctx.requiredState.getBlock() instanceof TwistingVinesBlock
                        && ctx.currentState.getBlock() instanceof TwistingVinesBlock) {
                    int requiredAge = ctx.requiredState.getValue(TwistingVinesBlock.AGE);
                    int currentAge = ctx.currentState.getValue(TwistingVinesBlock.AGE);
                    if (requiredAge == 25 && currentAge < 25) {
                        return new ClickAction().setItem(Items.SHEARS);
                    }
                }
            }
            case CAVE_VINES -> {
                if (ctx.requiredState.getBlock() instanceof CaveVinesBlock
                        && ctx.currentState.getBlock() instanceof CaveVinesBlock) {
                    int requiredAge = ctx.requiredState.getValue(CaveVinesBlock.AGE);
                    int currentAge = ctx.currentState.getValue(CaveVinesBlock.AGE);
                    if (requiredAge == 25 && currentAge < 25) {
                        return new ClickAction().setItem(Items.SHEARS);
                    }
                }
            }
            case KELP -> {
                // 顶部 kelp：投影要求 age=25，当前是 kelp 但 age 不足 → 用剪刀右键阻止生长
                if (ctx.requiredState.getBlock() instanceof KelpBlock
                        && ctx.currentState.getBlock() instanceof KelpBlock) {
                    int requiredAge = ctx.requiredState.getValue(KelpBlock.AGE);
                    int currentAge = ctx.currentState.getValue(KelpBlock.AGE);
                    if (requiredAge == 25 && currentAge < 25) {
                        return new ClickAction().setItem(Items.SHEARS);
                    }
                }
            }
            case TURTLE_EGG -> {
                if (!(ctx.currentState.getBlock() instanceof TurtleEggBlock)) return null;

                int currentEggs = ctx.currentState.getValue(TurtleEggBlock.EGGS);
                int requiredEggs = ctx.requiredState.getValue(TurtleEggBlock.EGGS);

                // 当前蛋数少于目标 → 点击放置更多蛋
                if (currentEggs < requiredEggs) {
                    return new ClickAction().setItem(Items.TURTLE_EGG);
                }

                // 当前蛋数 >= 目标，或 HATCH 状态不对：无法通过点击修正，跳过
                return null;
            }
            case SLAB -> {
                if (ctx.requiredState.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
                    Direction requiredHalf = ctx.currentState.getValue(SlabBlock.TYPE) == SlabType.BOTTOM ? Direction.DOWN : Direction.UP;
                    return new Action().setSides(requiredHalf);
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case SNOW -> {
                int layers = ctx.currentState.getValue(SnowLayerBlock.LAYERS);
                if (layers < ctx.requiredState.getValue(SnowLayerBlock.LAYERS)) {
                    Map<Direction, Vec3> sides = new HashMap<>() {{
                        put(Direction.UP, new Vec3(0, (layers / 8d) - 1, 0));
                    }};
                    return new ClickAction().setItem(Items.SNOW).setSides(sides);
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case DOOR, TRAPDOOR -> {
                //判断门是不是铁制的，如果是就直接返回
                if (ctx.requiredState.is(Blocks.IRON_DOOR) || ctx.requiredState.is(Blocks.IRON_TRAPDOOR)) {
                    break;
                }
                if (ctx.requiredState.getValue(BlockStateProperties.OPEN) != ctx.currentState.getValue(BlockStateProperties.OPEN)) {
                    return new ClickAction();
                }
                if (printBreakWrongStateBlock) {
                    boolean facingDiff = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING)
                            != ctx.currentState.getValue(BlockStateProperties.HORIZONTAL_FACING);
                    boolean alignDiff = false;
                    if (ctx.requiredState.hasProperty(TrapDoorBlock.HALF)) {
                        alignDiff = ctx.requiredState.getValue(TrapDoorBlock.HALF)
                                != ctx.currentState.getValue(TrapDoorBlock.HALF);
                    }
                    if (ctx.requiredState.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                        alignDiff |= ctx.requiredState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF)
                                != ctx.currentState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
                    }
                    if (ctx.requiredState.hasProperty(DoorBlock.HINGE)) {
                        alignDiff |= ctx.requiredState.getValue(DoorBlock.HINGE)
                                != ctx.currentState.getValue(DoorBlock.HINGE);
                    }
                    if (facingDiff || alignDiff) {
                        BreakUtils.INSTANCE.add(ctx);
                    }
                }
            }
            case FENCE_GATE -> {
                Direction facing = ctx.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING);
                if (facing.getOpposite() == ctx.currentState.getValue(BlockStateProperties.HORIZONTAL_FACING)
                        || ctx.requiredState.getValue(BlockStateProperties.OPEN) != ctx.currentState.getValue(BlockStateProperties.OPEN)
                ) {
                    return new ClickAction().setSides(facing.getOpposite()).setLookDirection(facing);
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case LEVER -> {
                if (ctx.requiredState.getValue(LeverBlock.POWERED) != ctx.currentState.getValue(LeverBlock.POWERED)) {
                    return new ClickAction();
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case CANDLES -> {
                if (ctx.currentState.getValue(BlockStateProperties.CANDLES) < ctx.requiredState.getValue(BlockStateProperties.CANDLES)) {
                    return new ClickAction().setItem(ctx.requiredState.getBlock().asItem());
                }
                if (!ctx.currentState.getValue(CandleBlock.LIT) && ctx.requiredState.getValue(CandleBlock.LIT)) {
                    return new ClickAction().setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE);
                }
                if (ctx.currentState.getValue(CandleBlock.LIT) && !ctx.requiredState.getValue(CandleBlock.LIT)) {
                    return new ClickAction();
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case PICKLES -> {
                if (ctx.currentState.getValue(SeaPickleBlock.PICKLES) < ctx.requiredState.getValue(SeaPickleBlock.PICKLES)) {
                    return new ClickAction().setItem(Items.SEA_PICKLE);
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case REPEATER -> {
                if (!ctx.requiredState.getValue(RepeaterBlock.DELAY).equals(ctx.currentState.getValue(RepeaterBlock.DELAY))) {
                    return new ClickAction();
                }
                if (printBreakWrongStateBlock &&
                        ctx.requiredState.getValue(RepeaterBlock.POWERED) == ctx.currentState.getValue(RepeaterBlock.POWERED) &&
                        ctx.requiredState.getValue(RepeaterBlock.LOCKED) == ctx.currentState.getValue(RepeaterBlock.LOCKED)
                ) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case COMPARATOR -> {
                if (ctx.requiredState.getValue(ComparatorBlock.MODE) != ctx.currentState.getValue(ComparatorBlock.MODE)) {
                    return new ClickAction();
                }
                if (printBreakWrongStateBlock) {
                    Direction requiredFacing = ctx.requiredState.getValue(ComparatorBlock.FACING);
                    Direction currentFacing = ctx.currentState.getValue(ComparatorBlock.FACING);
                    if (requiredFacing == currentFacing) {
                        SchematicBlockContext facingFirstBlockCtx = ctx.offset(requiredFacing);
                        // 检验输出信号
                        if (ctx.level.getSignal(ctx.blockPos, requiredFacing) != ctx.schematic.getSignal(ctx.blockPos, requiredFacing)) {
                            // 检验输入端是否为"能输出比较器信号方块"
                            if (facingFirstBlockCtx.requiredState.hasAnalogOutputSignal()) {
                                return null;
                            }
                            // 检验输入端非透明方块
                            if (facingFirstBlockCtx.requiredState.isRedstoneConductor(facingFirstBlockCtx.level, facingFirstBlockCtx.blockPos)) {
                                SchematicBlockContext facingSecondBlockCtx = facingFirstBlockCtx.offset(requiredFacing);
                                // 仿照原版检验物品展示框
                                BlockPos blockPos = facingSecondBlockCtx.blockPos;
                                List<ItemFrame> itemFrameList = facingSecondBlockCtx.schematic.getEntitiesOfClass(
                                        ItemFrame.class,
                                        new AABB(blockPos),
                                        (itemFrame) -> itemFrame.getDirection() == requiredFacing
                                );
                                // 隔非透明方块检验容器
                                if (facingSecondBlockCtx.requiredState.hasAnalogOutputSignal()) {
                                    return null;
                                }
                                // 隔非透明方块检验物品展示框
                                if (!itemFrameList.isEmpty()) {
                                    return null;
                                }
                            }
                        }
                    }
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case CROPS -> {
                if (!Configs.Print.BONEMEAL_CROPS.getBooleanValue()) {
                    return null;
                }
                Block currentBlock = ctx.currentState.getBlock();
                Block requiredBlock = ctx.requiredState.getBlock();
                if (currentBlock == requiredBlock && InventoryUtils.playerHasAccessToItem(mc.player, Items.BONE_MEAL)) {
                    int maxAge = requiredBlock instanceof BeetrootBlock ? 3 : 7;
                    int requiredAge = ctx.requiredState.getValue(requiredBlock instanceof BeetrootBlock ? BeetrootBlock.AGE : StemBlock.AGE);
                    int currentAge = ctx.currentState.getValue(requiredBlock instanceof BeetrootBlock ? BeetrootBlock.AGE : StemBlock.AGE);
                    if (requiredAge == maxAge && currentAge < maxAge) {
                        return new ClickAction().setItem(Items.BONE_MEAL);
                    }
                }
            }
            case NOTE_BLOCK -> {
                if (Configs.Print.NOTE_BLOCK_TUNING.getBooleanValue() && !Objects.equals(ctx.requiredState.getValue(NoteBlock.NOTE), ctx.currentState.getValue(NoteBlock.NOTE))) {
                    return new ClickAction();
                }
            }
            case CAMPFIRE -> {
                if (!ctx.requiredState.getValue(CampfireBlock.LIT) && ctx.currentState.getValue(CampfireBlock.LIT)) {
                    return new ClickAction().setItems(Reference.SHOVEL_ITEMS).setSides(Direction.UP);
                }
                if (ctx.requiredState.getValue(CampfireBlock.LIT) && !ctx.currentState.getValue(CampfireBlock.LIT)) {
                    return new ClickAction().setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE);
                }
                if (printBreakWrongStateBlock && ctx.requiredState.getValue(CampfireBlock.FACING) != ctx.currentState.getValue(CampfireBlock.FACING)) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case END_PORTAL_FRAME -> {
                if (ctx.requiredState.getValue(EndPortalFrameBlock.HAS_EYE) && !ctx.currentState.getValue(EndPortalFrameBlock.HAS_EYE)) {
                    return new ClickAction().setItem(Items.ENDER_EYE);
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            //#if MC >= 11904
            case FLOWERBED -> {
                if (ctx.currentState.getValue(BlockStateProperties.FLOWER_AMOUNT) <= ctx.requiredState.getValue(BlockStateProperties.FLOWER_AMOUNT)) {
                    return new ClickAction().setItem(ctx.requiredState.getBlock().asItem());
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            //#endif
            //#if MC >= 12105
            case LEAF_LITTER -> {
                if (ctx.currentState.getValue(BlockStateProperties.SEGMENT_AMOUNT) <= ctx.requiredState.getValue(BlockStateProperties.SEGMENT_AMOUNT)) {
                    return new ClickAction().setItem(ctx.requiredState.getBlock().asItem());
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            //#endif
            case RED_STONE_WIRE -> {
                // 在Java版中，对于没有连接到任何红石元件的十字形的红石线，可以按使用键使其变为点状，从而不与任何方向连接，再按一次可以恢复。
                boolean allNoneRequired = ctx.requiredState.getValue(RedStoneWireBlock.NORTH) == RedstoneSide.NONE &&
                        ctx.requiredState.getValue(RedStoneWireBlock.SOUTH) == RedstoneSide.NONE &&
                        ctx.requiredState.getValue(RedStoneWireBlock.EAST) == RedstoneSide.NONE &&
                        ctx.requiredState.getValue(RedStoneWireBlock.WEST) == RedstoneSide.NONE;

                boolean allSideCurrent = ctx.currentState.getValue(RedStoneWireBlock.NORTH) == RedstoneSide.SIDE &&
                        ctx.currentState.getValue(RedStoneWireBlock.SOUTH) == RedstoneSide.SIDE &&
                        ctx.currentState.getValue(RedStoneWireBlock.EAST) == RedstoneSide.SIDE &&
                        ctx.currentState.getValue(RedStoneWireBlock.WEST) == RedstoneSide.SIDE;

                if (allNoneRequired && allSideCurrent) {
                    return new ClickAction().setItem(Items.AIR);
                }
            }
            case VINES, GLOW_LICHEN -> {
                for (Direction direction : Direction.values()) {
                    if (direction == Direction.DOWN) continue;
                    if ((Boolean) BlockUtils.getPropertyByName(ctx.requiredState, direction.name())) {
                        return new Action()
                                .setSides(direction)
                                .setLookDirection(direction)
                                .setNeedWaitModifyLook();
                    }
                }
                if (printBreakWrongStateBlock) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case CAULDRON -> {
                if (ctx.currentState.getValue(LayeredCauldronBlock.LEVEL) > ctx.requiredState.getValue(LayeredCauldronBlock.LEVEL)) {
                    if (InventoryUtils.playerHasAccessToItem(mc.player, Items.GLASS_BOTTLE)) {
                        return new ClickAction().setItem(Items.GLASS_BOTTLE);
                    } else {
                        MessageUtils.setOverlayMessage(I18n.BREWINGSTAND_LOWER.getName(getNameFromItem(Items.GLASS_BOTTLE)));
                    }
                }
                if (ctx.currentState.getValue(LayeredCauldronBlock.LEVEL) < ctx.requiredState.getValue(LayeredCauldronBlock.LEVEL))
                    if (InventoryUtils.playerHasAccessToItem(mc.player, Items.POTION)) {
                        return new ClickAction().setItem(Items.POTION);
                    } else {
                        MessageUtils.setOverlayMessage(I18n.BREWINGSTAND_RAISE.getName(getNameFromItem(Items.GLASS_BOTTLE)));
                    }
            }
            case DAYLIGHT_DETECTOR -> {
                if (ctx.currentState.getValue(DaylightDetectorBlock.INVERTED) != ctx.requiredState.getValue(DaylightDetectorBlock.INVERTED)) {
                    return new ClickAction();
                }
            }
            case FIRE -> {
                if (!ctx.requiredState.getValue(FireBlock.AGE).equals(ctx.currentState.getValue(FireBlock.AGE))) {
                    return null;
                }
                if (ctx.requiredState.getBlock() instanceof SoulFireBlock) return null;
                for (Direction direction : Direction.values()) {
                    if (direction == Direction.DOWN) continue;
                    if ((Boolean) BlockUtils.getPropertyByName(ctx.requiredState, direction.name())) {
                        return new Action().setSides(direction).setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
                    }
                }
                return new Action().setSides(Direction.DOWN).setItems(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE).setRequiresSupport();
            }
            case COMPOSTER -> {
                if (!Configs.Print.FILL_COMPOSTER.getBooleanValue()) {
                    return null;
                }
                if (ctx.currentState.getValue(ComposterBlock.LEVEL) >= ctx.requiredState.getValue(ComposterBlock.LEVEL)) {
                    return null;
                }
                List<String> whitelist = Configs.Print.FILL_COMPOSTER_WHITELIST.getStrings();
                if (!whitelist.equals(compostWhitelistCache)) {
                    compostWhitelistCache = new ArrayList<>(whitelist);
                    List<Item> whitelistItems = new ArrayList<>();
                    for (Item item : Reference.COMPOSTABLE_ITEMS) {
                        for (String rule : whitelist) {
                            if (MatchUtils.matches(rule, new ItemStack(item))) {
                                whitelistItems.add(item);
                                break;
                            }
                        }
                    }
                    whitelistItemsCache = whitelistItems.toArray(Item[]::new);
                }
                Item[] finalItems = whitelistItemsCache.length > 0 ? whitelistItemsCache : Reference.COMPOSTABLE_ITEMS;
                if (finalItems.length > 0) {
                    return new ClickAction().setItems(finalItems);
                }
            }
            case STAIR -> {
                if (printBreakWrongStateBlock &&
                        (ctx.requiredState.getValue(StairBlock.FACING) != ctx.currentState.getValue(StairBlock.FACING) ||
                                ctx.requiredState.getValue(StairBlock.HALF) != ctx.currentState.getValue(StairBlock.HALF))) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case DEFAULT -> {
                Class<?>[] ignored = new Class<?>[]
                        {FenceBlock.class,
                                WallBlock.class,
                                IronBarsBlock.class,
                                PressurePlateBlock.class,
                                StainedGlassPaneBlock.class
                        };
                if (printBreakWrongStateBlock && !Arrays.asList(ignored).contains(ctx.requiredState.getBlock().getClass())) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
        }
        return null;
    }

    /*** 方块错误：方块类型完全不同，且不满足缺失/状态错误的条件 ***/
    private @Nullable Action buildActionErrorBlock(SchematicBlockContext ctx, ClassHook requiredType, AtomicReference<Boolean> skip) {
        switch (requiredType) {
            case FARMLAND -> {
                Block[] soilBlocks = new Block[]{Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.DIRT_PATH, Blocks.COARSE_DIRT};
                for (Block soilBlock : soilBlocks) {
                    if (ctx.currentState.getBlock().equals(soilBlock)) {
                        return new ClickAction().setItems(Reference.HOE_ITEMS);
                    }
                }
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx);
            }
            case DIRT_PATH -> {
                Block[] soilBlocks = new Block[]{Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT, Blocks.MYCELIUM, Blocks.PODZOL};
                for (Block soilBlock : soilBlocks) {
                    if (ctx.currentState.getBlock().equals(soilBlock)) {
                        return new ClickAction().setItems(Reference.SHOVEL_ITEMS);
                    }
                }
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx);
            }
            case FLOWER_POT -> {
                if (ctx.requiredState.getBlock() instanceof FlowerPotBlock potBlock) {
                    Block content = potBlock.getPotted();
                    if (content != Blocks.AIR) {
                        return new ClickAction().setItem(content.asItem());
                    }
                }
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx);
            }
            case CAULDRON -> {
                if (Arrays.asList(requiredType.classes).contains(ctx.currentState.getBlock().getClass())) {
                    return null;
                }
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case STRIP_LOG -> {
                Block stripped = STRIPPED_LOGS.get(ctx.currentState.getBlock());
                if (stripped != null && stripped == ctx.requiredState.getBlock()) {
                    return new ClickAction().setItems(Reference.AXE_ITEMS);
                }
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx);
            }
            case SIGN -> {
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && BreakUtils.canBreakBlock(ctx.blockPos)) {
                    boolean isLegitimateSign = ctx.currentState.getBlock() instanceof StandingSignBlock
                            || ctx.currentState.getBlock() instanceof WallSignBlock
                            //#if MC >= 12002
                            || ctx.currentState.getBlock() instanceof WallHangingSignBlock
                            || ctx.currentState.getBlock() instanceof CeilingHangingSignBlock
                            //#endif
                            ;
                    if (!isLegitimateSign) {
                        BreakUtils.INSTANCE.add(ctx);
                    }
                }
            }
            case SEAGRASS -> {
                // 目标是高海草的下半部分，当前是普通海草 → 用骨粉催熟
                if (ctx.requiredState.getBlock() instanceof TallSeagrassBlock
                        && ctx.requiredState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                        && ctx.currentState.getBlock() instanceof SeagrassBlock) {
                    return new ClickAction().setItem(Items.BONE_MEAL);
                }
                // 其他错误方块走默认破坏逻辑
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue()
                        && BreakUtils.canBreakBlock(ctx.blockPos)) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case LILY_PAD -> {
                // 睡莲位置被其他方块占用 → 走默认破坏逻辑
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue()
                        && BreakUtils.canBreakBlock(ctx.blockPos)) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case TALL_GRASS -> {
                if (!isTallGrassOrFern(ctx.requiredState)) {
                    skip.set(true);
                    return null;
                }
                // 目标下半部分是高草/高蕨，当前是对应的矮方块 → 骨粉催熟
                boolean isLower = ctx.requiredState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;
                boolean isTallGrass = ctx.requiredState.getBlock() == Blocks.TALL_GRASS;

                //#if MC >= 12003
                Block smallBlock = isTallGrass ? Blocks.SHORT_GRASS : Blocks.FERN;
                //#else
                //$$ Block smallBlock = isTallGrass ? Blocks.GRASS : Blocks.FERN;
                //#endif
                boolean isSmallCorrect = ctx.currentState.getBlock() == smallBlock;

                if (isLower && isSmallCorrect) {
                    return new ClickAction().setItem(Items.BONE_MEAL);
                }

                // 其他错误方块走默认破坏逻辑
                if (Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue()
                        && BreakUtils.canBreakBlock(ctx.blockPos)) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            case CROPS -> {
                String requiredBlockKey = BlockUtils.getKeyString(ctx.requiredState.getBlock());
                String currentBlockKey = BlockUtils.getKeyString(ctx.currentState.getBlock());
                if (requiredBlockKey.contains("pumpkin_stem") && !currentBlockKey.contains("pumpkin_stem")) {
                    BreakUtils.INSTANCE.add(ctx);
                } else if (requiredBlockKey.contains("melon_stem") && !currentBlockKey.contains("melon_stem")) {
                    BreakUtils.INSTANCE.add(ctx);
                }
            }
            default -> {
                if (Configs.Print.REPLACE_CORAL.getBooleanValue() && ctx.requiredState.getBlock().getDescriptionId().contains("coral")) {
                    break;
                }
                if ((Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue() && !ctx.requiredState.isAir())
                        || (Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue() && ctx.requiredState.isAir())) {
                    if (BreakUtils.canBreakBlock(ctx.blockPos)) BreakUtils.INSTANCE.add(ctx);
                }
            }
        }
        return null;
    }

    enum ClassHook {
        // 放置
        TALL_GRASS(DoublePlantBlock.class),     // 高草/高蕨（TallGrassBlock 实为矮草/蕨）
        TORCH(
                //#if MC > 12002
                BaseTorchBlock.class
                //#else
                //$$ TorchBlock.class
                //#endif
        ),                                      // 火把
        SLAB(SlabBlock.class),                  // 台阶
        STAIR(StairBlock.class),                // 楼梯
        TRAPDOOR(TrapDoorBlock.class),          // 活板门
        STRIP_LOG(RotatedPillarBlock.class),    // 去皮原木
        ANVIL(AnvilBlock.class),                // 铁砧
        HOPPER(HopperBlock.class),              // 漏斗
        CAMPFIRE(CampfireBlock.class),          // 营火
        BED(BedBlock.class),                    // 床
        BELL(BellBlock.class),                  // 钟
        AMETHYST(AmethystClusterBlock.class),   // 紫水晶
        DOOR(DoorBlock.class),                  // 门
        COCOA(CocoaBlock.class),                // 可可豆
        //#if MC >= 12003
        CRAFTER(CrafterBlock.class),            // 合成器
        //#endif
        CHEST(ChestBlock.class),                // 箱子
        OBSERVER(ObserverBlock.class),          // 侦测器
        LADDER(LadderBlock.class),              // 梯子
        LANTERN(LanternBlock.class),            // 灯笼
        ROD(RodBlock.class),                    // 末地烛 避雷针
        TRIPWIRE_HOOK(TripWireHookBlock.class), // 绊线钩
        RAIL(BaseRailBlock.class),              // 铁轨
        PISTON(PistonBaseBlock.class),          // 活塞 （为了避免被破坏错误状态破坏）
        SIGN(
                StandingSignBlock.class,
                WallSignBlock.class
                //#if MC >= 12002
                , WallHangingSignBlock.class
                , CeilingHangingSignBlock.class
                //#endif
        ),
        BANNER(AbstractBannerBlock.class),      // 旗帜
        SKULL(AbstractSkullBlock.class),        // 头颅
        CROPS(AttachedStemBlock.class, StemBlock.class, CropBlock.class, BeetrootBlock.class),          // 农作物(茎)
        TURTLE_EGG(TurtleEggBlock.class),                                                               // 海龟蛋
        SEAGRASS(SeagrassBlock.class, TallSeagrassBlock.class),                                         // 海草 / 高海草
        KELP(KelpBlock.class, KelpPlantBlock.class),                                                    // 海带
        LILY_PAD(
                //#if MC >= 260100
                //$$ LilyPadBlock.class
                //#else
                WaterlilyBlock.class
                //#endif
        ),                                                                                              // 睡莲

        // 点击
        FLOWER_POT(FlowerPotBlock.class),               // 花盆
        BIG_DRIPLEAF_STEM(BigDripleafStemBlock.class),  // 大垂叶茎
        SMALL_DRIPLEAF(SmallDripleafBlock.class),       // 小垂滴叶
        CAVE_VINES(CaveVinesBlock.class, CaveVinesPlantBlock.class),                // 洞穴藤蔓
        WEEPING_VINES(WeepingVinesBlock.class, WeepingVinesPlantBlock.class),       // 垂泪藤
        TWISTING_VINES(TwistingVinesBlock.class, TwistingVinesPlantBlock.class),    // 缠怨藤
        SNOW(SnowLayerBlock.class),                     // 雪
        CANDLES(CandleBlock.class),                     // 蜡烛
        REPEATER(RepeaterBlock.class),                  // 中继器
        COMPARATOR(ComparatorBlock.class),              // 比较器
        PICKLES(SeaPickleBlock.class),                  // 海泡菜
        NOTE_BLOCK(NoteBlock.class),                    // 音符盒
        END_PORTAL_FRAME(EndPortalFrameBlock.class),    // 末地传送门框架
        //#if MC >= 11904
        FLOWERBED(
                //#if MC >= 12105
                FlowerBedBlock.class
                //#else
                //$$ PinkPetalsBlock.class
                //#endif
        ), // 花簇（ojng你看看你这是什么抽象命名）
        //#endif
        //#if MC >= 12105
        LEAF_LITTER(LeafLitterBlock.class),             // 落叶堆
        //#endif
        VINES(VineBlock.class),                         // 藤蔓
        GLOW_LICHEN(GlowLichenBlock.class),             // 发光地衣
        FIRE(FireBlock.class, SoulFireBlock.class),     // 火，灵魂火
        RED_STONE_WIRE(RedStoneWireBlock.class),        // 红石粉
        FENCE_GATE(FenceGateBlock.class),               // 栅栏门
        LEVER(LeverBlock.class),                        // 拉杆
        CAULDRON(CauldronBlock.class, LavaCauldronBlock.class, LayeredCauldronBlock.class), // 炼药锅
        DAYLIGHT_DETECTOR(DaylightDetectorBlock.class), // 阳光探测器
        COMPOSTER(ComposterBlock.class),                // 堆肥桶

        // 其他
        FARMLAND(FarmBlock.class),              // 耕地
        DIRT_PATH(DirtPathBlock.class),         // 土径
        NETHER_PORTAL(NetherPortalBlock.class), // 下界传送门
        SKIP(SkullBlock.class, LiquidBlock.class, BubbleColumnBlock.class), // 跳过
        DEFAULT; // 默认

        private final Class<?>[] classes;

        ClassHook(Class<?>... classes) {
            this.classes = classes;
        }
    }

    // 计算从眼睛看向目标点的视角（yaw/pitch）
    private static PlayerLook getLookAt(Vec3 eye, Vec3 target) {
        Vec3 delta = target.subtract(eye);
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = horizontal < 1.0E-4 ? 0.0F : (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
        return new PlayerLook(yaw, pitch);
    }

    // 用给定视角从眼睛射线检测，模拟服务端 PlaceOnWaterBlockItem 的判定（OUTLINE + SOURCE_ONLY），
    // 确认视线第一条命中的水源就是睡莲下方那格水
    private static boolean isLookingAtWater(SchematicBlockContext ctx, LocalPlayer player, PlayerLook look, BlockPos waterPos) {
        Vec3 eye = player.getEyePosition();
        Vec3 view = Vec3.directionFromRotation(look.pitch(), look.yaw());
        Vec3 end = eye.add(view.scale(PlayerUtils.getInteractionRange(4.5)));
        BlockHitResult hit = ctx.level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
        return hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(waterPos)
                && ctx.level.getFluidState(waterPos).getType() == Fluids.WATER;
    }

    // 判断是否为需要“先放矮方块再骨粉催熟”的高草/高蕨
    private static boolean isTallGrassOrFern(BlockState state) {
        return state.getBlock() == Blocks.TALL_GRASS || state.getBlock() == Blocks.LARGE_FERN;
    }

    // 辅助方法：获取物品名称（版本适配）
    private static Component getNameFromItem(Item item) {
        //#if MC >= 260100
        //$$ return item.getName(item.getDefaultInstance());
        //#elseif MC > 12101
        return item.getName();
        //#else
        //$$ return item.getDescription();
        //#endif
    }

    private static Identifier of(String string) {
        //#if MC > 12006
        return Identifier.parse(string);
        //#else
        //$$ return new ResourceLocation(string);
        //#endif
    }
}