package me.aleksilassila.litematica.printer.gui;

import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase.ConfigOptionWrapper;
import fi.dy.masa.malilib.gui.widgets.WidgetListConfigOptions;

public class ConfigListWidget extends WidgetListConfigOptions {
    public ConfigListWidget(int x, int y, int width, int height, int configWidth, boolean useKeybindSearch, GuiConfigsBase parent) {
        super(x, y, width, height, configWidth, 0.f, useKeybindSearch, parent);
    }

    @Override
    protected boolean filterMatchesEmptyEntry(ConfigOptionWrapper entry) {
        return false;
    }
}
