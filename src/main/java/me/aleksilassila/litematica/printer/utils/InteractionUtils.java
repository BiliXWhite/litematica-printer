package me.aleksilassila.litematica.printer.utils;

import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.mixin.extension.MultiPlayerGameModeExtension;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;

/** Client interaction entry point backed by the existing game-mode extension. */
public final class InteractionUtils {
    private static final InteractionUtils INSTANCE = new InteractionUtils();

    private InteractionUtils() {
    }

    public static InteractionUtils getRuntime() {
        return INSTANCE;
    }

    public InteractionResult useItemOn(boolean localPrediction, InteractionHand hand, BlockHitResult hitResult) {
        if (!(Reference.MINECRAFT.gameMode instanceof MultiPlayerGameModeExtension extension)) {
            return InteractionResult.FAIL;
        }
        return extension.litematica_printer$useItemOn(localPrediction, hand, hitResult);
    }
}
