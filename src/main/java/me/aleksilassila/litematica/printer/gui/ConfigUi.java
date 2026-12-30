package me.aleksilassila.litematica.printer.gui;

import com.google.common.collect.ImmutableList;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.gui.widgets.WidgetListConfigOptions;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.mixin.extension.ConfigExtension;
import me.aleksilassila.litematica.printer.config.ConfigSection;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.utils.ModUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public class ConfigUi extends GuiConfigsBase {
    private static Tab tab = Tab.CORE;

    public ConfigUi(@Nullable Screen parent) {
        super(10, 50, Reference.MOD_ID, parent, Reference.MOD_NAME + " " + ModUtils.LOCAL_VERSION + "   " + I18n.FREE_NOTICE.getName().getString());
    }

    public ConfigUi() {
        this(Minecraft.getInstance().screen);
    }

    public static void refresh() {
        if (Reference.MINECRAFT.screen instanceof ConfigUi gui) {
            gui.initGui();
        }
    }

    @Override
    public void initGui() {
        super.initGui();
        this.clearOptions();
        int x = 10;
        int y = 26;
        for (Tab tab : Tab.values()) {
            x += this.createButton(x, y, -1, tab);
        }
    }

    public void reset() {
        reCreateListWidget();
        Objects.requireNonNull(getListWidget()).resetScrollbarPosition();
        initGui();
    }

    @Override
    protected WidgetListConfigOptions createListWidget(int listX, int listY) {
        return new ConfigListWidget(listX, listY, this.getBrowserWidth(), this.getBrowserHeight(),
                this.getConfigWidth(), this.useKeybindSearch(), this);
    }

    private int createButton(int x, int y, int width, Tab tab) {
        ButtonGeneric button = new ButtonGeneric(x, y, width, 20, tab.getName(), tab.getComment());
        button.setEnabled(ConfigUi.tab != tab);
        this.addButton(button, new ButtonListener(tab, this));
        return button.getWidth() + 2;
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        ImmutableList.Builder<ConfigOptionWrapper> builder = ImmutableList.builder();
        boolean hasEntries = false;
        for (ConfigSection section : ConfigUi.tab.getSections()) {
            ImmutableList.Builder<ConfigOptionWrapper> entries = ImmutableList.builder();
            for (IConfigBase config : section.configs()) {
                if (isVisible(config)) {
                    entries.add(new ConfigOptionWrapper(config));
                }
            }
            ImmutableList<ConfigOptionWrapper> wrapped = entries.build();
            if (wrapped.isEmpty()) {
                continue;
            }
            if (section.labelKey() != null) {
                if (hasEntries) {
                    builder.add(new ConfigOptionWrapper(""));
                }
                String label = I18n.of(section.labelKey()).getConfigName().getString();
                builder.add(new ConfigOptionWrapper("§l" + label + "§r"));
            }
            builder.addAll(wrapped);
            hasEntries = true;
        }
        return builder.build();
    }

    private static boolean isVisible(IConfigBase config) {
        if (config instanceof ConfigExtension extension) {
            @Nullable BooleanSupplier visible = extension.litematica_printer$getVisible();
            return visible == null || visible.getAsBoolean();
        }
        return true;
    }

    public enum Tab {
        ALL(I18n.of("category.all")),
        CORE(I18n.of("category.core")),
        PLACEMENT(I18n.of("category.placement")),
        BREAK(I18n.of("category.break")),
        HOTKEYS(I18n.of("category.hotkeys")),
        PRINT(I18n.of("category.print")),
        EXCAVATE(I18n.of("category.mine")),
        MOSS_MINE(I18n.of("category.mossMine")),
        FILL(I18n.of("category.fill")),
        FLUID(I18n.of("category.fluid")),
        BEDROCK(I18n.of("category.bedrock")),
        HIGHLIGHT(I18n.of("category.highlight"));

        private final I18n i18n;

        Tab(I18n i18n) {
            this.i18n = i18n;
        }

        public String getName() {
            return i18n.getConfigName().getString();
        }

        public String getComment() {
            return i18n.getConfigDesc().getString();
        }

        public ImmutableList<ConfigSection> getSections() {
            return switch (this) {
                case ALL        -> ImmutableList.of(new ConfigSection(null, Configs.All));
                case CORE       -> Configs.Core.SECTIONS;
                case PLACEMENT  -> Configs.Placement.SECTIONS;
                case BREAK      -> Configs.Break.SECTIONS;
                case PRINT      -> Configs.Print.SECTIONS;
                case EXCAVATE   -> Configs.Mine.SECTIONS;
                case MOSS_MINE  -> Configs.MossMine.SECTIONS;
                case FILL       -> Configs.Fill.SECTIONS;
                case FLUID      -> Configs.Fluid.SECTIONS;
                case BEDROCK    -> Configs.Bedrock.SECTIONS;
                case HIGHLIGHT  -> Configs.Highlight.SECTIONS;
                case HOTKEYS    -> Configs.Hotkeys.SECTIONS;
            };
        }
    }

    public record ButtonListener(Tab tab, ConfigUi parent) implements IButtonActionListener {
        @Override
        public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
            ConfigUi.tab = this.tab;
            this.parent.reset();
        }
    }
}