package me.aleksilassila.litematica.printer.utils;

//#if MC >= 12005
import net.minecraft.core.component.DataComponents;
//#endif
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 识别「虚空仓库」触发物：改名成「虚空仓库」的工作台。 */
public final class VoidWarehouseTriggerItem {
    public static final String NAME_ZH = "虚空仓库";
    public static final String NAME_EN = "Void Warehouse";

    private VoidWarehouseTriggerItem() {
    }

    public static boolean isTrigger(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (stack.getItem() != Items.CRAFTING_TABLE) {
            return false;
        }
        //#if MC >= 12005
        Component customName = stack.get(DataComponents.CUSTOM_NAME);
        //#else
        //$$ Component customName = stack.hasCustomHoverName() ? stack.getHoverName() : null;
        //#endif
        if (customName == null) {
            return false;
        }
        String name = customName.getString();
        if (NAME_ZH.equals(name)) {
            return true;
        }
        return NAME_EN.equalsIgnoreCase(name.trim());
    }

    public static boolean isUsableAsMaterial(ItemStack stack) {
        return !isTrigger(stack);
    }
}
