package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.HighlightType;
import me.aleksilassila.litematica.printer.handler.Module;
import me.aleksilassila.litematica.printer.mixin.extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.mixin.extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.BlockPosCooldownManager;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.search.SearchSpec;
import me.aleksilassila.litematica.printer.utils.BlockUtils;
import me.aleksilassila.litematica.printer.utils.BreakUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.LitematicaUtils;
import me.aleksilassila.litematica.printer.utils.MessageUtils;
import me.aleksilassila.litematica.printer.utils.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 苔藓挖掘（移植自 LPCTools 的「苔藓盾构」）。
 * <p>
 * 原理：对苔藓块使用骨粉时，会把周围（水平半径至多 3、垂直范围 5 格内）顶部暴露的
 * {@code #moss_replaceable}（石头、深板岩、凝灰岩、泥土等）转化为苔藓块，而苔藓块用锄可以瞬间挖掉。
 * 于是每一刻：
 * <ol>
 *     <li>挖掉选区内可以秒破的方块（苔藓植被等）和除「种子」以外的全部苔藓块；</li>
 *     <li>对「种子」苔藓块使用骨粉，把周围的石头/深板岩继续转化成苔藓。</li>
 * </ol>
 * 额外特性：
 * <ul>
 *     <li>只挖掘投影选区内的方块，但允许催熟选区外「可以蔓延进选区」的苔藓块；</li>
 *     <li>挑选种子时在客户端模拟骨粉的最大蔓延范围，优先选择不会把苔藓蔓延到选区外的种子
 *     （「严格边界」开启时，可能蔓延到选区外的种子一律不催熟）；</li>
 *     <li>没有骨粉时停止破坏苔藓块并弹出文字提醒；</li>
 *     <li>发现孤立深板岩数量超过阈值（默认 &gt; 10）且无苔藓可蔓延时，自动在合适位置补放苔藓块。</li>
 * </ul>
 * 该模式完全独立于原有的「挖掘」模式，不修改其任何行为。
 */
public class MossMine extends Module {
    public final static String NAME = "mossMine";
    private final static String BONEMEAL_COOLDOWN_ID = NAME + ".bonemeal";
    private final static String MOSS_PLACE_COOLDOWN_ID = NAME + ".placeMoss";

    /** 骨粉苔藓地毯特征：xzRadius = UniformInt(1, 2) + 1，最大为 3。 */
    private static final int SPREAD_RADIUS = 3;
    /** 骨粉苔藓地毯特征：verticalRange = 5。 */
    private static final int SPREAD_VERTICAL_RANGE = 5;
    /** 每刻最多评估的种子数量，避免大量苔藓时卡顿。 */
    private static final int MAX_SEED_EVALUATIONS = 64;
    /** 缺少骨粉文字提醒的节流间隔（毫秒）。 */
    private static final long NO_BONEMEAL_NOTICE_INTERVAL_MS = 1500L;

    /** 本刻计划催熟的种子（可能位于选区内，也可能位于选区外但可蔓延至选区内）。 */
    @Nullable
    private BlockPos plannedSeed = null;
    /** 本刻计划自动补放苔藓块的位置。 */
    @Nullable
    private BlockPos plannedPlacePos = null;
    /** 本刻保留不挖的选区内苔藓（种子或储备种子）。 */
    @Nullable
    private BlockPos keptMoss = null;
    private int breaksThisTick = 0;
    private long lastNoBoneMealNoticeMs = 0L;

    public MossMine() {
        super(NAME, Configs.MossMine.ENABLED, Configs.MossMine.MOSS_MINE_SELECTION_TYPE, true);
    }

    @Override
    protected int getTickInterval() {
        return Configs.Break.BREAK_INTERVAL.getIntegerValue();
    }

    /** 挖掘数量在 {@link #executeIteration} 中自行限制，保证骨粉/补放动作不被挖掘数量上限挤掉。 */
    @Override
    protected int getMaxExecutions() {
        return -1;
    }

    /** 苔藓挖掘每刻自行规划候选，不参与后台异步搜索。 */
    @Override
    public @Nullable SearchSpec buildSearchSpec() {
        return null;
    }

    @Override
    protected boolean isPosInConfiguredSelection(BlockPos pos) {
        // 允许催熟位于选区外但可蔓延进选区的苔藓种子
        if (pos != null && pos.equals(plannedSeed)) return true;
        return super.isPosInConfiguredSelection(pos);
    }

    @Override
    public boolean canProcessPos(BlockPos pos) {
        if (pos.equals(plannedSeed) || pos.equals(plannedPlacePos)) return true;
        if (isOnCooldown(pos) || BlockPosCooldownManager.INSTANCE.isOnCooldown(level, FluidRemoval.NAME, pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (shouldSkipVegetation(state)) return false;
        return BreakUtils.canBreakBlock(pos) && BreakUtils.breakRestriction(state);
    }

    @Override
    public boolean isCorrectBlock(BlockPos pos) {
        if (pos.equals(plannedPlacePos)) return false;
        return level.getBlockState(pos).isAir();
    }

    // ===================== 规划 =====================

    @Override
    protected @Nullable Iterable<BlockPos> getCustomIterationPositions(PrinterBox box) {
        plannedSeed = null;
        plannedPlacePos = null;
        keptMoss = null;
        breaksThisTick = 0;
        if (box == null || box.isEmpty() || level == null || player == null) return List.of();
        PrinterBox selection = LitematicaUtils.getSelectionBounds();
        if (selection == null) return List.of();

        int minX = Math.max(box.minX, selection.minX), maxX = Math.min(box.maxX, selection.maxX);
        int minY = Math.max(box.minY, selection.minY), maxY = Math.min(box.maxY, selection.maxY);
        int minZ = Math.max(box.minZ, selection.minZ), maxZ = Math.min(box.maxZ, selection.maxZ);
        if (minX > maxX || minY > maxY || minZ > maxZ) return List.of();

        Vec3 eye = player.getEyePosition();
        List<BlockPos> fast = new ArrayList<>();
        List<BlockPos> mossInside = new ArrayList<>();
        List<BlockPos> others = new ArrayList<>();
        List<BlockPos> deepslates = new ArrayList<>();

        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!isWorkPos(pos)) continue;
                    if (!PlayerUtils.canInteracted(pos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (shouldSkipVegetation(state)) continue;
                    if (!BreakUtils.canBreakBlock(pos) || !BreakUtils.breakRestriction(state)) continue;
                    if (state.is(Blocks.MOSS_BLOCK)) {
                        mossInside.add(pos);
                    } else if (isFastBreak(state)) {
                        fast.add(pos);
                    } else {
                        others.add(pos);
                        if (state.is(Blocks.DEEPSLATE)) {
                            deepslates.add(pos);
                        }
                    }
                }
            }
        }

        // 收集所有可作为催熟种子的苔藓块（包括选区外但在蔓延范围内、且玩家可交互的苔藓块）
        List<BlockPos> seedCandidates = new ArrayList<>(mossInside);
        int sMinX = Math.max(box.minX, selection.minX - SPREAD_RADIUS);
        int sMaxX = Math.min(box.maxX, selection.maxX + SPREAD_RADIUS);
        int sMinY = Math.max(box.minY, selection.minY - SPREAD_VERTICAL_RANGE);
        int sMaxY = Math.min(box.maxY, selection.maxY + SPREAD_VERTICAL_RANGE);
        int sMinZ = Math.max(box.minZ, selection.minZ - SPREAD_RADIUS);
        int sMaxZ = Math.min(box.maxZ, selection.maxZ + SPREAD_RADIUS);
        for (int y = sMaxY; y >= sMinY; y--) {
            for (int x = sMinX; x <= sMaxX; x++) {
                for (int z = sMinZ; z <= sMaxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (isWorkPos(pos)) continue; // 选区内的已在 mossInside 中
                    if (!PlayerUtils.canInteracted(pos)) continue;
                    if (level.getBlockState(pos).is(Blocks.MOSS_BLOCK)) {
                        seedCandidates.add(pos);
                    }
                }
            }
        }

        // 自上而下、由近及远
        Comparator<BlockPos> topDownNearest = Comparator
                .comparingInt((BlockPos p) -> -p.getY())
                .thenComparingDouble(p -> distSqr(p, eye));
        fast.sort(topDownNearest);
        mossInside.sort(topDownNearest);
        others.sort(topDownNearest);

        boolean breakOthers = Configs.MossMine.BREAK_OTHERS.getBooleanValue();
        boolean hasBoneMeal = hasBoneMeal();
        int deepslateThreshold = Configs.MossMine.ISOLATED_DEEPSLATE_THRESHOLD.getIntegerValue();

        // 规则 1：没有骨粉时，停止破坏选区内的苔藓块并文字提醒
        if (!hasBoneMeal) {
            if (!seedCandidates.isEmpty() || deepslates.size() > deepslateThreshold) {
                recordMissingItem(Items.BONE_MEAL);
                notifyNoBoneMeal();
            }
            List<BlockPos> result = new ArrayList<>(fast.size() + others.size());
            result.addAll(fast);
            if (breakOthers) result.addAll(others);
            return result;
        }

        // 规则 3：优先从选区内外的苔藓块中挑选可蔓延进选区的种子
        BlockPos seed = seedCandidates.isEmpty() ? null : chooseSeed(seedCandidates, eye);

        List<BlockPos> result = new ArrayList<>(fast.size() + mossInside.size() + others.size() + 1);
        result.addAll(fast);
        if (seed != null) {
            // 有可用的种子：只挖秒破方块与选区内其他苔藓，石头/深板岩交给苔藓转化
            keptMoss = seed;
            for (BlockPos p : mossInside) if (!p.equals(seed)) result.add(p);
            plannedSeed = seed;
            result.add(seed);
            return result;
        }

        // 规则 2：无苔藓可蔓延，但选区内发现孤立深板岩数量 > 阈值时，自动补放苔藓块
        if (Configs.MossMine.AUTO_PLACE_MOSS.getBooleanValue() && deepslates.size() > deepslateThreshold) {
            BlockPos placePos = chooseMossPlacePos(deepslates, eye);
            if (placePos != null) {
                if (hasMossBlock()) {
                    plannedPlacePos = placePos;
                    for (BlockPos p : mossInside) result.add(p);
                    result.add(placePos);
                    return result;
                } else {
                    recordMissingItem(Items.MOSS_BLOCK);
                }
            }
        }

        // 暂时没有可用种子：保留一块储备苔藓，等普通挖掘暴露出新的可转化方块后再继续催熟
        boolean hasOtherWork = !fast.isEmpty() || (breakOthers && !others.isEmpty());
        BlockPos reserve = hasOtherWork ? chooseReserve(mossInside, eye) : null;
        keptMoss = reserve;
        for (BlockPos p : mossInside) if (!p.equals(reserve)) result.add(p);
        if (breakOthers) result.addAll(others);
        return result;
    }

    private boolean isWorkPos(BlockPos pos) {
        return LitematicaUtils.inSelection(pos) && super.isPosInConfiguredSelection(pos);
    }

    private boolean shouldSkipVegetation(BlockState state) {
        return Configs.MossMine.SKIP_MOSS_VEGETATION.getBooleanValue() && isSkippableVegetation(state);
    }

    private static boolean isSkippableVegetation(BlockState state) {
        return state.is(Blocks.MOSS_CARPET)
                || state.is(Blocks.AZALEA)
                || state.is(Blocks.FLOWERING_AZALEA)
                || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS);
    }

    private boolean isFastBreak(BlockState state) {
        if (state.is(Blocks.MOSS_CARPET)) return true;
        if (state.getBlock().defaultDestroyTime() == 0.0F) return true;
        return PlayerUtils.getDestroyProgress(player, state) >= 1.0F;
    }

    private static double distSqr(BlockPos p, Vec3 eye) {
        double dx = p.getX() + 0.5 - eye.x;
        double dy = p.getY() + 0.5 - eye.y;
        double dz = p.getZ() + 0.5 - eye.z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 选出最适合催熟的种子（包含选区内和选区外）：顶部为空气，且模拟的最大蔓延范围里有选区内可转化的方块。
     * 排序：蔓延到选区外的方块数升序 → 选区内可转化数降序 → 选区内优先 → 低处优先 → 近处优先。
     */
    @Nullable
    private BlockPos chooseSeed(List<BlockPos> moss, Vec3 eye) {
        boolean strict = Configs.MossMine.STRICT_BORDER.getBooleanValue();
        List<BlockPos> candidates = new ArrayList<>(moss);
        candidates.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).thenComparingDouble(p -> distSqr(p, eye)));

        BlockPos best = null;
        int bestInside = 0, bestOutside = Integer.MAX_VALUE;
        boolean bestInSelection = false;
        int evaluated = 0;
        for (BlockPos pos : candidates) {
            if (evaluated >= MAX_SEED_EVALUATIONS) break;
            if (!level.getBlockState(pos.above()).isAir()) continue; // 原版：苔藓上方必须是空气才能催熟
            evaluated++;
            int[] spread = estimateSpread(pos);
            int inside = spread[0], outside = spread[1];
            if (inside <= 0) continue;
            if (strict && outside > 0) continue;
            boolean inSelection = LitematicaUtils.inSelection(pos);
            if (outside < bestOutside
                    || (outside == bestOutside && inside > bestInside)
                    || (outside == bestOutside && inside == bestInside && inSelection && !bestInSelection)) {
                best = pos;
                bestInside = inside;
                bestOutside = outside;
                bestInSelection = inSelection;
            }
        }
        return best;
    }

    /**
     * 为孤立的深板岩区域挑选一个自动补放苔藓块的位置：
     * 必须位于选区内、可交互、当前为空/可替换、上方为空气、不与玩家碰撞、有放置支撑面，且放下去后可蔓延到选区内方块。
     */
    @Nullable
    private BlockPos chooseMossPlacePos(List<BlockPos> deepslates, Vec3 eye) {
        boolean strict = Configs.MossMine.STRICT_BORDER.getBooleanValue();
        Set<BlockPos> checked = new HashSet<>();
        List<BlockPos> candidates = new ArrayList<>();
        Direction[] offsets = {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (BlockPos d : deepslates) {
            for (Direction dir : offsets) {
                BlockPos p = d.relative(dir);
                if (!checked.add(p)) continue;
                if (!isWorkPos(p)) continue;
                if (!PlayerUtils.canInteracted(p)) continue;
                if (BlockPosCooldownManager.INSTANCE.isOnCooldown(level, MOSS_PLACE_COOLDOWN_ID, p)) continue;
                BlockState state = level.getBlockState(p);
                if (!state.isAir() && !BlockUtils.isReplaceable(state)) continue;
                if (!level.getBlockState(p.above()).isAir()) continue;
                if (player.getBoundingBox().intersects(new AABB(p))) continue;
                if (new Action().getValidSide(level, p) == null) continue;
                candidates.add(p);
            }
        }
        if (candidates.isEmpty()) return null;

        candidates.sort(Comparator.comparingDouble(p -> distSqr(p, eye)));
        BlockPos best = null;
        int bestInside = 0, bestOutside = Integer.MAX_VALUE;
        int evaluated = 0;
        for (BlockPos pos : candidates) {
            if (evaluated >= MAX_SEED_EVALUATIONS) break;
            evaluated++;
            int[] spread = estimateSpread(pos);
            int inside = spread[0], outside = spread[1];
            if (inside <= 0) continue;
            if (strict && outside > 0) continue;
            if (outside < bestOutside || (outside == bestOutside && inside > bestInside)) {
                best = pos;
                bestInside = inside;
                bestOutside = outside;
            }
        }
        return best;
    }

    /** 没有可用种子时保留的储备苔藓：优先顶部为空气，其次低处、近处。 */
    @Nullable
    private BlockPos chooseReserve(List<BlockPos> moss, Vec3 eye) {
        BlockPos best = null;
        boolean bestOpen = false;
        int bestY = Integer.MAX_VALUE;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : moss) {
            boolean open = level.getBlockState(pos.above()).isAir();
            double dist = distSqr(pos, eye);
            boolean better;
            if (best == null) better = true;
            else if (open != bestOpen) better = open;
            else if (pos.getY() != bestY) better = pos.getY() < bestY;
            else better = dist < bestDist;
            if (better) {
                best = pos;
                bestOpen = open;
                bestY = pos.getY();
                bestDist = dist;
            }
        }
        return best;
    }

    /**
     * 在客户端模拟骨粉苔藓地毯（VegetationPatchFeature，地面模式）在最大半径下会转化的方块。
     *
     * @return {选区内会被转化的方块数, 选区外会被转化的方块数}
     */
    private int[] estimateSpread(BlockPos seed) {
        int inside = 0, outside = 0;
        BlockPos origin = seed.above();
        for (int dx = -SPREAD_RADIUS; dx <= SPREAD_RADIUS; dx++) {
            for (int dz = -SPREAD_RADIUS; dz <= SPREAD_RADIUS; dz++) {
                // 角落列永远不会被处理
                if (Math.abs(dx) == SPREAD_RADIUS && Math.abs(dz) == SPREAD_RADIUS) continue;
                BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(origin.getX() + dx, origin.getY(), origin.getZ() + dz);
                // 向下穿过空气，再向上穿过非空气，找到「上方为空气」的地面
                for (int k = 0; k < SPREAD_VERTICAL_RANGE && level.getBlockState(cursor).isAir(); k++) {
                    cursor.move(Direction.DOWN);
                }
                for (int k = 0; k < SPREAD_VERTICAL_RANGE && !level.getBlockState(cursor).isAir(); k++) {
                    cursor.move(Direction.UP);
                }
                if (!level.getBlockState(cursor).isAir()) continue;
                BlockPos floor = cursor.below();
                BlockState floorState = level.getBlockState(floor);
                if (!floorState.isFaceSturdy(level, floor, Direction.UP)) continue;
                if (!floorState.is(BlockTags.MOSS_REPLACEABLE)) continue;
                if (LitematicaUtils.inSelection(floor)) {
                    inside++;
                } else {
                    outside++;
                }
            }
        }
        return new int[]{inside, outside};
    }

    // ===================== 执行 =====================

    @Override
    protected void executeIteration(BlockPos pos, AtomicReference<Boolean> skipIteration) {
        if (pos.equals(plannedSeed)) {
            tryBonemeal(pos);
            return;
        }
        if (pos.equals(plannedPlacePos)) {
            tryPlaceMoss(pos, skipIteration);
            return;
        }
        if (pos.equals(keptMoss)) return;
        BlockState currentState = level.getBlockState(pos);
        if (shouldSkipVegetation(currentState)) return;
        // 安全兜底：没有骨粉时绝不破坏苔藓块
        if (!hasBoneMeal() && currentState.is(Blocks.MOSS_BLOCK)) return;

        int limit = Configs.Break.BREAK_BLOCKS_PER_TICK.getIntegerValue();
        if (limit > 0 && breaksThisTick >= limit) return;
        breaksThisTick++;

        // 挖掘可能在多个tick内持续，期间选区变化时必须停止
        BreakUtils.INSTANCE.setSelectionValidity(() -> isWorkPos(pos));
        BlockBreakResult result = BreakUtils.INSTANCE.continueDestroyBlock(pos);
        addHighlight(pos, HighlightType.BREAK);
        if (result == BlockBreakResult.IN_PROGRESS || result == BlockBreakResult.COMPLETED_WAIT) {
            skipIteration.set(true);
        }
        this.setCooldown(pos, getBreakCooldown());
    }

    private boolean hasBoneMeal() {
        return player.getOffhandItem().is(Items.BONE_MEAL)
                || player.getMainHandItem().is(Items.BONE_MEAL)
                || InventoryUtils.playerHasAccessToItem(player, Items.BONE_MEAL);
    }

    private boolean hasMossBlock() {
        return player.getMainHandItem().is(Items.MOSS_BLOCK)
                || player.getOffhandItem().is(Items.MOSS_BLOCK)
                || InventoryUtils.playerHasAccessToItem(player, Items.MOSS_BLOCK);
    }

    private void notifyNoBoneMeal() {
        long now = System.currentTimeMillis();
        if (now - lastNoBoneMealNoticeMs >= NO_BONEMEAL_NOTICE_INTERVAL_MS) {
            lastNoBoneMealNoticeMs = now;
            MessageUtils.setOverlayMessage(I18n.MOSS_MINE_NO_BONEMEAL.getName());
        }
    }

    private void tryPlaceMoss(BlockPos placePos, AtomicReference<Boolean> skipIteration) {
        if (BlockPosCooldownManager.INSTANCE.isOnCooldown(level, MOSS_PLACE_COOLDOWN_ID, placePos)) return;
        if (!isWorkPos(placePos) || !PlayerUtils.canInteracted(placePos)) return;
        BlockState state = level.getBlockState(placePos);
        if (!state.isAir() && !BlockUtils.isReplaceable(state)) return;
        if (!level.getBlockState(placePos.above()).isAir()) return;

        Action action = new Action();
        Direction validSide = action.getValidSide(level, placePos);
        if (validSide == null) return;

        if (!InventoryUtils.switchToItems(player, new Item[]{Items.MOSS_BLOCK})) {
            if (!InventoryUtils.playerHasAccessToItem(player, Items.MOSS_BLOCK)) {
                recordMissingItem(Items.MOSS_BLOCK);
            }
            return;
        }
        if (!player.getMainHandItem().is(Items.MOSS_BLOCK)) return;

        action.queueAction(placePos, validSide, false, player);
        addHighlight(placePos, HighlightType.PLACE);
        ActionManager.INSTANCE.setLook(action.getPlayerLook());
        ActionManager.INSTANCE.setNeedWaitModifyLookFromAction(action.getNeedWaitModifyLook());
        if (ActionManager.INSTANCE.sendQueue(player).needWaitModifyLook) {
            skipIteration.set(true);
        } else {
            int cooldown = Math.max(ConfigUtils.getPlaceCooldown(), 4);
            BlockPosCooldownManager.INSTANCE.setCooldown(level, MOSS_PLACE_COOLDOWN_ID, placePos, cooldown);
        }
    }

    private void tryBonemeal(BlockPos seed) {
        if (BlockPosCooldownManager.INSTANCE.isOnCooldown(level, BONEMEAL_COOLDOWN_ID, seed)) return;
        if (!PlayerUtils.canInteracted(seed)) return;
        if (!level.getBlockState(seed).is(Blocks.MOSS_BLOCK) || !level.getBlockState(seed.above()).isAir()) return;
        if (!(gameMode instanceof MultiPlayerGameModeExtension extension)) return;

        InteractionHand hand;
        if (player.getOffhandItem().is(Items.BONE_MEAL)) {
            // 推荐用法：副手骨粉，主手锄，无需来回切换
            hand = InteractionHand.OFF_HAND;
        } else {
            if (!player.getMainHandItem().is(Items.BONE_MEAL)) {
                if (!InventoryUtils.switchToItems(player, new Item[]{Items.BONE_MEAL})) {
                    if (!InventoryUtils.playerHasAccessToItem(player, Items.BONE_MEAL)) {
                        recordMissingItem(Items.BONE_MEAL);
                        notifyNoBoneMeal();
                    }
                    return;
                }
                if (!player.getMainHandItem().is(Items.BONE_MEAL)) return;
            }
            hand = InteractionHand.MAIN_HAND;
        }

        Vec3 hitVec = new Vec3(seed.getX() + 0.5, seed.getY() + 1.0, seed.getZ() + 0.5);
        BlockHitResult hitResult = new BlockHitResult(hitVec, Direction.UP, seed, false);
        boolean localPrediction = !Configs.Placement.PRINT_USE_PACKET.getBooleanValue();
        extension.litematica_printer$useItemOn(localPrediction, hand, hitResult);
        addHighlight(seed, HighlightType.ADJUST);

        int cooldown = Configs.MossMine.BONEMEAL_COOLDOWN.getIntegerValue();
        if (cooldown > 0) {
            BlockPosCooldownManager.INSTANCE.setCooldown(level, BONEMEAL_COOLDOWN_ID, seed, cooldown);
        }
    }

    private void recordMissingItem(Item item) {
        MissingMaterialTracker.getInstance().recordMissing(item,
                //#if MC >= 260100
                //$$ item.getName(item.getDefaultInstance())
                //#elseif MC > 12101
                item.getName()
                //#else
                //$$ item.getDescription()
                //#endif
        );
    }
}
