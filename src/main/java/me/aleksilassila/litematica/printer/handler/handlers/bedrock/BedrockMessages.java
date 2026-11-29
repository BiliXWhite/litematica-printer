package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.utils.MessageUtils;
import me.aleksilassila.litematica.printer.utils.MessageUtils;

public final class BedrockMessages {
    private BedrockMessages() {
    }

    public static void actionBar(String key) {
        MessageUtils.setOverlayMessage(MessageUtils.translatable(key), false);
    }
}
