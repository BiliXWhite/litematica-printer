package me.aleksilassila.litematica.printer.utils;

import com.google.common.collect.Lists;
import com.google.common.primitives.Shorts;
import com.google.common.primitives.SignedBytes;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import lombok.Getter;
import lombok.Setter;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ShulkerSource;
import me.aleksilassila.litematica.printer.compat.QuickShulkerCompat;
import me.aleksilassila.litematica.printer.compat.TakeItOutCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import org.jetbrains.annotations.Nullable;

//#if MC >= 12105
import net.minecraft.network.HashedStack;
//#endif

import java.util.*;

public class QuickShulkerUtils {
    private static final Minecraft mc = Minecraft.getInstance();

    @Getter @Setter
    private static boolean isOpenHandler;
    @Setter
    @Getter
    private static int shulkerCooldown;
    @Getter @Setter
    private static int shulkerBoxSlot = -1;
    @Getter
    private static final Set<Item> lastNeedItemList = new HashSet<>();
    private static final LinkedList<ReturnRequest> itemsToReturn = new LinkedList<>();
    private static final List<TrackedShulker> trackedShulkers = new ArrayList<>();
    private static ReturnRequest activeReturnRequest;
    private static TrackedShulker activeShulker;
    private static final int OPERATION_TIMEOUT_TICKS = 100;
    private static int operationTicks;
    private static LocalPlayer operationPlayer;
    private static PendingTransfer pendingTransfer;
    private static boolean unavailableReported;

    private QuickShulkerUtils() {}

    public static void tick() {
        if (operationPlayer != null && operationPlayer != mc.player) {
            resetOperation();
            itemsToReturn.clear();
            trackedShulkers.clear();
            resetUnavailableNotice();
        }
        if (shulkerCooldown > 0) shulkerCooldown--;
        if (!isOpenHandler) return;

        LocalPlayer player = mc.player;
        if (pendingTransfer != null && player != null) {
            if (player.containerMenu != pendingTransfer.container()) {
                failOperation(player);
                return;
            }
            if (pendingTransfer.isConfirmed(player.getInventory())) {
                if (activeShulker != null) {
                    activeShulker.updateContents(getContainerContents(player.containerMenu,
                            player.containerMenu.slots.size() - 36));
                }
                if (activeReturnRequest != null) {
                    itemsToReturn.removeFirstOccurrence(activeReturnRequest);
                } else if (activeShulker != null) {
                    itemsToReturn.addLast(new ReturnRequest(pendingTransfer.item(), activeShulker));
                }
                finishShulkerOperation(player);
                return;
            }
        }
        if (++operationTicks >= OPERATION_TIMEOUT_TICKS) failOperation(player);
    }

    private static void failOperation(LocalPlayer player) {
        // 只有已发出的转移结果未确认时才停机。
        if (pendingTransfer != null) {
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            MessageUtils.addMessage(I18n.SHULKER_SYNC_TIMEOUT.getName());
        } else {
            MessageUtils.addMessage(I18n.SHULKER_TRANSFER_NOT_STARTED.getName());
        }
        finishShulkerOperation(player);
    }

    public static void addLastNeedItem(Item item) {
        lastNeedItemList.add(item);
    }

    public static void clearLastNeedItems() {
        lastNeedItemList.clear();
    }

    // ========== 可用性判断 ==========

    /**
     * 当前环境实际能用的开箱方式，null 表示都不可用。
     */
    @Nullable
    public static ShulkerSource resolveSource() {
        return ShulkerSource.resolve(configuredSource(), QuickShulkerCompat.isAvailable(), takeItOutAvailable());
    }

    private static boolean takeItOutAvailable() {
        //#if MC >= 260102
        return TakeItOutCompat.isAvailable();
        //#else
        //$$ return false;
        //#endif
    }

    private static ShulkerSource configuredSource() {
        Object value = Configs.Print.SHULKER_SOURCE.getOptionListValue();
        return value instanceof ShulkerSource source ? source : ShulkerSource.AUTO;
    }

    public static void resetUnavailableNotice() {
        unavailableReported = false;
    }

    private static void reportUnavailable() {
        if (unavailableReported) return;
        unavailableReported = true;
        boolean wrongMod = ModUtils.isQuickShulkerLoaded();
        // 自动模式且什么都没装时不唠叨，用户本来就没打算用；装错模组或手动指定了来源才提示。
        if (!wrongMod && configuredSource() == ShulkerSource.AUTO) return;
        if (wrongMod) {
            QuickShulkerCompat.warnWrongImplementation();
            MessageUtils.addMessage(I18n.SHULKER_WRONG_IMPLEMENTATION.getName());
        } else {
            MessageUtils.addMessage(I18n.SHULKER_UNAVAILABLE.getName());
        }
    }

    // ========== 统一取物入口 ==========

    /**
     * 根据 ShulkerSource 配置分发潜影盒取物请求。
     * @return true 已发起请求（调用方应等待），false 无法处理
     */
    public static boolean requestShulkerItem(LocalPlayer player, Item[] items) {
        if (items == null || items.length == 0) return false;
        if (!Configs.Print.USE_QUICK_SHULKER.getBooleanValue()) return false;

        ShulkerSource source = resolveSource();
        if (source == null) {
            reportUnavailable();
            return false;
        }

        //#if MC >= 260102
        if (source == ShulkerSource.TAKE_IT_OUT) {
            return TakeItOutCompat.tryExtract(player, items);
        }
        //#endif

        if (isOpenHandler || shulkerCooldown > 0 || player.containerMenu != player.inventoryMenu) return false;

        Inventory inventory = player.getInventory();
        if (isInventoryFull(inventory)) return openForReturn(inventory, source);
        return openForExtraction(player, inventory, items, source);
    }

    private static boolean openForExtraction(LocalPlayer player, Inventory inventory,
                                             Item[] items, ShulkerSource source) {
        for (Item item : items) {
            int shulkerSlot = findShulkerWithItem(player, item);
            if (shulkerSlot == -1) continue;

            ItemStack shulkerStack = inventory.getItem(shulkerSlot);
            TrackedShulker shulker = findTrackedShulker(shulkerStack);
            if (shulker == null) {
                shulker = new TrackedShulker(shulkerStack.getItem(), getShulkerContents(shulkerStack));
                trackedShulkers.add(shulker);
            }
            shulker.setLastKnownSlot(shulkerSlot);
            activeReturnRequest = null;
            activeShulker = shulker;
            clearLastNeedItems();
            addLastNeedItem(item);
            return openSelectedShulker(inventory, shulkerSlot, source);
        }
        return false;
    }

    private static boolean openForReturn(Inventory inventory, ShulkerSource source) {
        ReturnRequest returnRequest = itemsToReturn.peekFirst();
        if (returnRequest == null) return false;

        boolean exact = Configs.Print.RETURN_TO_SHULKER_WHEN_FULL.getBooleanValue();
        int shulkerSlot = findReturnShulker(inventory, returnRequest, exact);
        if (shulkerSlot == -1) return false;

        activeReturnRequest = returnRequest;
        activeShulker = exact ? returnRequest.shulker() : null;
        return openSelectedShulker(inventory, shulkerSlot, source);
    }

    private static boolean openSelectedShulker(Inventory inventory, int shulkerSlot, ShulkerSource source) {
        ItemStack shulkerStack = inventory.getItem(shulkerSlot);
        // 先确认真能把开箱请求发出去，再把自己挂成等待状态，否则会一直卡住整个打印机。
        if (source == ShulkerSource.MOD) {
            if (!QuickShulkerCompat.openShulker(shulkerStack, shulkerSlot)) return false;
        } else if (source != ShulkerSource.PLUGIN) {
            return false;
        }

        setShulkerBoxSlot(shulkerSlot);
        ModUtils.closeScreen++;
        setOpenHandler(true);
        operationPlayer = mc.player;
        operationTicks = 0;
        setShulkerCooldown(Configs.Print.SHULKER_COOLDOWN.getIntegerValue());

        if (source == ShulkerSource.PLUGIN) openShulkerByRightClick(shulkerSlot);
        return true;
    }

    // ========== 容器槽位点击 ==========

    public static void clickSlot(AbstractContainerMenu container, int slotIndex, int button, ClickType type) {
        ClientPacketListener connection = mc.getConnection();
        if (connection == null || mc.player == null) return;

        NonNullList<Slot> slots = container.slots;
        int totalSlots = slots.size();
        List<ItemStack> copies = Lists.newArrayListWithCapacity(totalSlots);
        for (Slot slotItem : slots) {
            copies.add(slotItem.getItem().copy());
        }

        //#if MC >= 12105
        Int2ObjectMap<HashedStack> snapshot = new Int2ObjectOpenHashMap<>();
        //#else
        //$$ Int2ObjectMap<ItemStack> snapshot = new Int2ObjectOpenHashMap<>();
        //#endif

        for (int j = 0; j < totalSlots; j++) {
            ItemStack original = copies.get(j);
            ItemStack current = slots.get(j).getItem();
            if (!ItemStack.isSameItem(original, current)) {
                //#if MC >= 12105
                snapshot.put(j, HashedStack.create(current, connection.decoratedHashOpsGenenerator()));
                //#else
                //$$ snapshot.put(j, current.copy());
                //#endif
            }
        }

        //#if MC >= 12105
        HashedStack carried = HashedStack.create(container.getCarried(), connection.decoratedHashOpsGenenerator());
        connection.send(new ServerboundContainerClickPacket(
                container.containerId,
                container.getStateId(),
                Shorts.checkedCast(slotIndex),
                SignedBytes.checkedCast(button),
                type,
                snapshot,
                carried
        ));
        //#else
        //$$ connection.send(new ServerboundContainerClickPacket(
        //$$         container.containerId,
        //$$         container.getStateId(),
        //$$         slotIndex,
        //$$         button,
        //$$         type,
        //$$         container.getCarried().copy(),
        //$$         snapshot
        //$$ ));
        //#endif

        container.clicked(slotIndex, button, type, mc.player);
    }

    public static void pickupSlot(AbstractContainerMenu container, int slotIndex) {
        clickSlot(container, slotIndex, 0, ClickType.PICKUP);
    }

    /** button 即目标快捷栏槽位 0-8 */
    public static void swapWithHotbar(AbstractContainerMenu container, int slotIndex, int hotbarSlot) {
        clickSlot(container, slotIndex, hotbarSlot, ClickType.SWAP);
    }

    // ========== 插件服右键开箱 ==========

    public static void openShulkerByRightClick(int inventorySlot) {
        if (mc.player == null || mc.gameMode == null) return;
        mc.gameMode.handleInventoryMouseClick(
                mc.player.containerMenu.containerId,
                inventorySlot,
                1, // 右键
                ClickType.PICKUP,
                mc.player);
    }

    // ========== 潜影盒取物逻辑 ==========
    /**
     * 收到 ContainerSetContent 包时调用。
     * 背包满时只执行归还；背包未满时执行正常取物。
     */
    public static void switchFromShulker() {
        LocalPlayer player = mc.player;
        if (!isOpenHandler || pendingTransfer != null || player == null
                || player.containerMenu == player.inventoryMenu) return;

        AbstractContainerMenu container = player.containerMenu;
        Inventory inventory = player.getInventory();
        int ownSlots = container.slots.size() - 36;
        if (!container.getCarried().isEmpty()) {
            failOperation(player);
            return;
        }

        if (activeReturnRequest != null) {
            for (int i = 0; i < Math.min(inventory.getContainerSize(), 36); i++) {
                if (inventory.getItem(i).is(activeReturnRequest.item())) {
                    beginTransfer(container, i < 9 ? ownSlots + 27 + i : ownSlots + i - 9, inventory);
                    return;
                }
            }
            itemsToReturn.removeFirstOccurrence(activeReturnRequest);
        } else {
            for (int slotIndex = 0; slotIndex < ownSlots; slotIndex++) {
                ItemStack stack = container.slots.get(slotIndex).getItem();
                if (!stack.isEmpty() && lastNeedItemList.contains(stack.getItem())) {
                    beginTransfer(container, slotIndex, inventory);
                    return;
                }
            }
        }
        finishShulkerOperation(player);
    }

    private static void beginTransfer(AbstractContainerMenu container, int sourceSlot, Inventory inventory) {
        ItemStack stack = container.slots.get(sourceSlot).getItem();
        PendingTransfer transfer = new PendingTransfer(container, sourceSlot, stack.getItem(), stack.getCount(),
                countItem(inventory, stack.getItem()), countContainerItem(container, stack.getItem()),
                activeReturnRequest != null);
        // 使用一次服务端转移，避免两次 PICKUP 之间的鼠标持物状态。
        if (quickMoveWithoutPrediction(container, sourceSlot)) {
            pendingTransfer = transfer;
            operationTicks = 0;
        } else {
            failOperation(mc.player);
        }
    }

    private static boolean quickMoveWithoutPrediction(AbstractContainerMenu container, int sourceSlot) {
        ClientPacketListener connection = mc.getConnection();
        if (connection == null || mc.player == null) return false;

        // 不预测库存变动，让服务端回传变动槽位后再确认取货或回塞。
        //#if MC >= 12105
        connection.send(new ServerboundContainerClickPacket(
                container.containerId, container.getStateId(), Shorts.checkedCast(sourceSlot),
                (byte) 0, ClickType.QUICK_MOVE, new Int2ObjectOpenHashMap<>(),
                HashedStack.create(container.getCarried(), connection.decoratedHashOpsGenenerator())));
        //#else
        //$$ connection.send(new ServerboundContainerClickPacket(
        //$$         container.containerId, container.getStateId(), sourceSlot, 0, ClickType.QUICK_MOVE,
        //$$         container.getCarried().copy(), new Int2ObjectOpenHashMap<>()));
        //#endif
        return true;
    }

    private static int countItem(Inventory inventory, Item item) {
        int count = 0;
        for (int i = 0; i < Math.min(inventory.getContainerSize(), 36); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static int countContainerItem(AbstractContainerMenu container, Item item) {
        int count = 0;
        for (int i = 0; i < container.slots.size() - 36; i++) {
            ItemStack stack = container.slots.get(i).getItem();
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private record PendingTransfer(AbstractContainerMenu container, int sourceSlot, Item item,
                                   int sourceCount, int inventoryCount, int containerCount, boolean returning) {
        private boolean isConfirmed(Inventory inventory) {
            ItemStack source = container.slots.get(sourceSlot).getItem();
            if (!source.isEmpty() && !source.is(item)) return false;
            int moved = sourceCount - (source.is(item) ? source.getCount() : 0);
            int inventoryDelta = countItem(inventory, item) - inventoryCount;
            int containerDelta = countContainerItem(container, item) - containerCount;
            return moved > 0 && inventoryDelta == (returning ? -moved : moved)
                    && containerDelta == -inventoryDelta && container.getCarried().isEmpty();
        }
    }

    private static void finishShulkerOperation(LocalPlayer player) {
        boolean wasReturn = activeReturnRequest != null;
        if (player != null && player.containerMenu != player.inventoryMenu
                && (pendingTransfer == null || player.containerMenu == pendingTransfer.container())) {
            player.closeContainer();
        }
        resetOperation();
        if (itemsToReturn.isEmpty()) trackedShulkers.clear();
        if (wasReturn) shulkerCooldown = 0;
    }

    private static void resetOperation() {
        shulkerBoxSlot = -1;
        isOpenHandler = false;
        activeReturnRequest = null;
        activeShulker = null;
        pendingTransfer = null;
        operationPlayer = null;
        operationTicks = 0;
        lastNeedItemList.clear();
        ModUtils.closeScreen = 0;
    }

    /** 在玩家背包（跳过快捷栏）中找到装着目标物品的潜影盒，返回背包槽位索引，未找到返回 -1 */
    public static int findShulkerWithItem(LocalPlayer player, Item target) {
        Inventory inventory = player.getInventory();
        for (int i = 9; i < Math.min(inventory.getContainerSize(), 36); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!isShulkerBox(stack)) continue;
            if (getShulkerContents(stack).stream().anyMatch(s -> s.is(target))) return i;
        }
        return -1;
    }

    private static int findTrackedShulker(Inventory inventory, TrackedShulker trackedShulker) {
        for (int i = 9; i < Math.min(inventory.getContainerSize(), 36); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.getItem().equals(trackedShulker.boxItem())
                    && sameContents(getShulkerContents(stack), trackedShulker.contents())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 三级查找回塞目标潜影盒：精确内容匹配 → 记录的槽位仍同类 → 装有同种物品且有空位。
     * 关闭精确回塞时只看"有空位"。
     */
    private static int findReturnShulker(Inventory inventory, ReturnRequest request, boolean requireSameItem) {
        TrackedShulker tracked = request.shulker();
        if (requireSameItem && tracked != null) {
            int slot = findTrackedShulker(inventory, tracked);
            if (slot != -1) return slot;

            int lastSlot = tracked.lastKnownSlot();
            if (lastSlot >= 9 && lastSlot < inventory.getContainerSize()
                    && inventory.getItem(lastSlot).getItem().equals(tracked.boxItem())) {
                return lastSlot;
            }
        }

        for (int i = 9; i < Math.min(inventory.getContainerSize(), 36); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!isShulkerBox(stack) || !hasEmptyBoxSlot(stack)) continue;
            if (!requireSameItem || getShulkerContents(stack).stream().anyMatch(s -> s.is(request.item()))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isShulkerBox(ItemStack stack) {
        if (stack.isEmpty() || stack.getCount() != 1) return false;
        if (stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof ShulkerBoxBlock) {
            return true;
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().contains("shulker_box");
    }

    private static boolean hasEmptyBoxSlot(ItemStack box) {
        List<ItemStack> contents = getShulkerContents(box);
        if (contents.size() < 27) return true;
        for (ItemStack stack : contents) {
            if (stack.getCount() < stack.getMaxStackSize()) return true;
        }
        return false;
    }

    private static TrackedShulker findTrackedShulker(ItemStack stack) {
        List<ItemStack> contents = getShulkerContents(stack);
        for (TrackedShulker trackedShulker : trackedShulkers) {
            if (stack.getItem().equals(trackedShulker.boxItem())
                    && sameContents(contents, trackedShulker.contents())) {
                return trackedShulker;
            }
        }
        return null;
    }

    private static List<ItemStack> getShulkerContents(ItemStack stack) {
        return copyNonEmptyStacks(fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(stack, -1));
    }

    private static List<ItemStack> getContainerContents(AbstractContainerMenu container, int ownSlots) {
        List<ItemStack> contents = new ArrayList<>();
        for (int i = 0; i < ownSlots; i++) {
            ItemStack stack = container.slots.get(i).getItem();
            if (!stack.isEmpty()) contents.add(stack.copy());
        }
        return contents;
    }

    private static List<ItemStack> copyNonEmptyStacks(List<ItemStack> stacks) {
        List<ItemStack> copies = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) copies.add(stack.copy());
        }
        return copies;
    }

    private static boolean sameContents(List<ItemStack> first, List<ItemStack> second) {
        if (first.size() != second.size()) return false;

        boolean[] matched = new boolean[second.size()];
        for (ItemStack firstStack : first) {
            boolean found = false;
            for (int i = 0; i < second.size(); i++) {
                if (!matched[i] && fi.dy.masa.malilib.util.InventoryUtils
                        .areStacksEqual(firstStack, second.get(i))) {
                    matched[i] = true;
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static boolean isInventoryFull(Inventory inventory) {
        for (int i = 0; i < Math.min(inventory.getContainerSize(), 36); i++) {
            if (inventory.getItem(i).isEmpty()) return false;
        }
        return true;
    }

    public record ReturnRequest(Item item, TrackedShulker shulker) {}

    public static final class TrackedShulker {
        private final Item boxItem;
        private List<ItemStack> contents;
        private int lastKnownSlot = -1;

        private TrackedShulker(Item boxItem, List<ItemStack> contents) {
            this.boxItem = boxItem;
            this.contents = contents;
        }

        private Item boxItem() {
            return boxItem;
        }

        private List<ItemStack> contents() {
            return contents;
        }

        private int lastKnownSlot() {
            return lastKnownSlot;
        }

        private void setLastKnownSlot(int slot) {
            this.lastKnownSlot = slot;
        }

        private void updateContents(List<ItemStack> contents) {
            this.contents = contents;
        }
    }
}
