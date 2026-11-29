package me.aleksilassila.litematica.printer.integration.litematica;

import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.LitematicaUtils;
import net.minecraft.core.BlockPos;

import java.util.List;

/** Litematica capability boundary used by the bedrock feature. */
public final class LitematicaAdapter {

    public boolean isSchematicBlock(BlockPos pos) {
        return LitematicaUtils.isSchematicBlock(pos);
    }

    public List<PrinterBox> createSelectionBoxes() {
        return LitematicaUtils.getCurrentSelectionBoxes();
    }

    public boolean isWithinSelectionRange(BlockPos pos) {
        return LitematicaUtils.inSelection(pos);
    }
}
