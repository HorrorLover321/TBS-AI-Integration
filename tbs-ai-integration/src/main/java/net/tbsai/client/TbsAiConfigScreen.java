package net.tbsai.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.tbsai.client.ConfigDraftSession.ResettableField;
import net.tbsai.config.ProviderType;
import net.tbsai.memory.TbsAiMemoryData;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Thin NeoForge configuration screen rendering widgets bound to {@link ConfigDraftSession}.
 */
public class TbsAiConfigScreen extends Screen {
    private final Screen parent;
    private final ConfigDraftSession session;

    private ConfigList list;
    private EditBox apiKeyBox;
    private EditBox baseUrlBox;
    private EditBox modelBox;
    private Button resetAllButton;

    private final Map<ResettableField, Button> resetButtons = new EnumMap<>(ResettableField.class);
    private final List<Runnable> resettableRefreshers = new ArrayList<>();

    private String statusMessage = "";
    private int statusColor = 0xFFFFFF;

    public TbsAiConfigScreen(Screen parent) {
        super(Component.translatable("tbsai.config.title"));
        this.parent = parent;
        this.session = ConfigDraftSession.fromActiveConfig();
    }

    @Override
    protected void init() {
        resetButtons.clear();
        resettableRefreshers.clear();

        int listWidth = this.width;
        int listHeight = this.height - 84;
        int listY = 32;

        int contentWidth = Math.min(460, Math.max(360, this.width - 28));
        int left = (this.width - contentWidth) / 2;
        int controlAreaWidth = Math.min(246, contentWidth - 150);
        int controlX = left + contentWidth - controlAreaWidth;
        int maxLabelWidth = controlX - left - 8;

        int resetBtnWidth = 60;
        int resetGap = 4;
        int resettableControlWidth = controlAreaWidth - resetBtnWidth - resetGap;
        int resetBtnX = controlX + resettableControlWidth + resetGap;

        list = new ConfigList(this.minecraft, listWidth, listHeight, listY, 26, contentWidth, maxLabelWidth);
        this.addWidget(list);

        // 1. Provider row (non-resettable)
        CycleButton<ProviderType> providerButton = CycleButton.<ProviderType>builder(p -> Component.literal(p.getDisplayName()))
                .withValues(ProviderType.values())
                .withInitialValue(session.getSelectedProvider())
                .displayOnlyValue()
                .create(controlX, 0, controlAreaWidth, 20, Component.translatable("tbsai.config.provider"), (btn, val) -> {
                    session.selectProvider(val);
                    syncProviderBoundFields();
                });
        list.addRow(Component.translatable("tbsai.config.provider"), List.of(providerButton));

        // 2. API Key row (non-resettable)
        int showBtnWidth = 60;
        int apiKeyWidth = controlAreaWidth - showBtnWidth - 4;
        apiKeyBox = new EditBox(this.font, controlX, 0, apiKeyWidth, 20, Component.translatable("tbsai.config.api_key"));
        apiKeyBox.setMaxLength(512);
        apiKeyBox.setValue(session.getApiKey());
        apiKeyBox.setResponder(session::setApiKey);
        updateApiKeyFormatter();

        Button toggleKeyButton = Button.builder(getToggleKeyLabel(), b -> {
            session.toggleShowApiKey();
            b.setMessage(getToggleKeyLabel());
            updateApiKeyFormatter();
        }).bounds(controlX + apiKeyWidth + 4, 0, showBtnWidth, 20).build();
        list.addRow(Component.translatable("tbsai.config.api_key"), List.of(apiKeyBox, toggleKeyButton));

        // 3. Base URL row (non-resettable)
        baseUrlBox = new EditBox(this.font, controlX, 0, controlAreaWidth, 20, Component.translatable("tbsai.config.base_url"));
        baseUrlBox.setMaxLength(512);
        baseUrlBox.setValue(session.getBaseUrl());
        baseUrlBox.setResponder(session::setBaseUrl);
        list.addRow(Component.translatable("tbsai.config.base_url"), List.of(baseUrlBox));

        // 4. Model row (non-resettable)
        int selectModelBtnWidth = 106;
        int modelBoxWidth = controlAreaWidth - selectModelBtnWidth - 4;
        modelBox = new EditBox(this.font, controlX, 0, modelBoxWidth, 20, Component.translatable("tbsai.config.model"));
        modelBox.setMaxLength(128);
        modelBox.setValue(session.getModel());
        modelBox.setResponder(session::setModel);

        Button selectModelButton = Button.builder(Component.translatable("tbsai.config.model_select"), b ->
                this.minecraft.setScreen(new ModelSelectScreen(
                        this,
                        session,
                        picked -> {
                            statusMessage = Component.translatable("tbsai.config.model_select.selected", picked).getString();
                            statusColor = 0x55FF55;
                            if (modelBox != null) {
                                modelBox.setValue(session.getModel());
                            }
                        },
                        () -> {
                            if (modelBox != null && !modelBox.getValue().equals(session.getModel())) {
                                modelBox.setValue(session.getModel());
                            }
                        }
                ))
        ).bounds(controlX + modelBoxWidth + 4, 0, selectModelBtnWidth, 20).build();
        list.addRow(Component.translatable("tbsai.config.model"), List.of(modelBox, selectModelButton));

        // 5-14. Resettable numeric & boolean rows
        addResettableTextRow("tbsai.config.temperature", ResettableField.TEMPERATURE, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.max_tokens", ResettableField.MAX_TOKENS, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableBoolRow("tbsai.config.events_enabled", ResettableField.EVENTS_ENABLED, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.event_chance", ResettableField.EVENT_CHANCE, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.event_cooldown", ResettableField.EVENT_COOLDOWN_MINUTES, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.max_events_per_hour", ResettableField.MAX_EVENTS_PER_HOUR, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.cave_sound_chance", ResettableField.CAVE_SOUND_CHANCE, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableBoolRow("tbsai.config.respect_native", ResettableField.RESPECT_NATIVE_RESPONSES, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableBoolRow("tbsai.config.memory_enabled", ResettableField.MEMORY_ENABLED, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);
        addResettableTextRow("tbsai.config.summary_every", ResettableField.SUMMARY_EVERY, controlX, resettableControlWidth, resetBtnX, resetBtnWidth);

        // 15. System Prompt (resettable)
        Button editPromptButton = Button.builder(Component.translatable("tbsai.config.edit"), b ->
                this.minecraft.setScreen(new SystemPromptEditScreen(
                        this,
                        session.getTextValue(ResettableField.SYSTEM_PROMPT_OVERRIDE),
                        savedPrompt -> session.setTextValue(ResettableField.SYSTEM_PROMPT_OVERRIDE, savedPrompt)
                ))
        ).bounds(controlX, 0, resettableControlWidth, 20).build();
        Button resetPromptButton = createResetButton(
                resetBtnX,
                resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_prompt_tooltip")),
                () -> {
                    session.resetField(ResettableField.SYSTEM_PROMPT_OVERRIDE);
                    updateResetButtonStates();
                }
        );
        resetButtons.put(ResettableField.SYSTEM_PROMPT_OVERRIDE, resetPromptButton);
        list.addRow(Component.translatable("tbsai.config.system_prompt"), List.of(editPromptButton, resetPromptButton));

        // 16. Action buttons row: Test Connection & Reset Memory
        int actionGap = 8;
        int leftActionWidth = (contentWidth - actionGap) / 2;
        int rightActionWidth = contentWidth - leftActionWidth - actionGap;

        Button testConnButton = Button.builder(Component.translatable("tbsai.config.test_connection"), b -> testConnectionAsync())
                .bounds(left, 0, leftActionWidth, 20).build();
        Button resetMemButton = Button.builder(Component.translatable("tbsai.config.reset_memory"), b -> resetMemoryAction())
                .bounds(left + leftActionWidth + actionGap, 0, rightActionWidth, 20).build();
        list.addRow(null, List.of(testConnButton, resetMemButton));

        // Bottom action buttons: Done, Reset All, Cancel
        int btnY = this.height - 30;
        int doneWidth = 110;
        int resetAllWidth = 130;
        int cancelWidth = 110;
        int footerGap = 8;
        int totalFooterWidth = doneWidth + footerGap + resetAllWidth + footerGap + cancelWidth;
        int footerLeft = (this.width - totalFooterWidth) / 2;

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> saveAndClose())
                .bounds(footerLeft, btnY, doneWidth, 20).build());

        resetAllButton = Button.builder(Component.translatable("tbsai.config.reset_all"), b -> resetAllToDefaults())
                .bounds(footerLeft + doneWidth + footerGap, btnY, resetAllWidth, 20).build();
        this.addRenderableWidget(resetAllButton);

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(footerLeft + doneWidth + footerGap + resetAllWidth + footerGap, btnY, cancelWidth, 20).build());

        syncProviderBoundFields();
        updateResetButtonStates();
    }

    private void addResettableTextRow(
            String translationKey,
            ResettableField field,
            int controlX,
            int controlWidth,
            int resetBtnX,
            int resetBtnWidth
    ) {
        Component label = Component.translatable(translationKey);
        EditBox box = new EditBox(this.font, controlX, 0, controlWidth, 20, label);
        box.setValue(session.getTextValue(field));
        box.setResponder(val -> {
            session.setTextValue(field, val);
            updateResetButtonStates();
        });

        Runnable refresh = () -> box.setValue(session.getTextValue(field));
        resettableRefreshers.add(refresh);

        Button resetBtn = createResetButton(
                resetBtnX,
                resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", session.getTextDefault(field))),
                () -> {
                    session.resetField(field);
                    refresh.run();
                    updateResetButtonStates();
                }
        );
        resetButtons.put(field, resetBtn);
        list.addRow(label, List.of(box, resetBtn));
    }

    private void addResettableBoolRow(
            String translationKey,
            ResettableField field,
            int controlX,
            int controlWidth,
            int resetBtnX,
            int resetBtnWidth
    ) {
        Component label = Component.translatable(translationKey);
        CycleButton<Boolean> toggle = CycleButton.onOffBuilder(session.getBooleanValue(field))
                .displayOnlyValue()
                .create(controlX, 0, controlWidth, 20, label, (btn, val) -> {
                    session.setBooleanValue(field, val);
                    updateResetButtonStates();
                });

        Runnable refresh = () -> toggle.setValue(session.getBooleanValue(field));
        resettableRefreshers.add(refresh);

        Component defaultText = session.getBooleanDefault(field) ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF;
        Button resetBtn = createResetButton(
                resetBtnX,
                resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", defaultText)),
                () -> {
                    session.resetField(field);
                    refresh.run();
                    updateResetButtonStates();
                }
        );
        resetButtons.put(field, resetBtn);
        list.addRow(label, List.of(toggle, resetBtn));
    }

    private Component getToggleKeyLabel() {
        return Component.translatable(session.isShowApiKey() ? "tbsai.config.hide_key" : "tbsai.config.show_key");
    }

    private Button createResetButton(int x, int width, Tooltip tooltip, Runnable onReset) {
        return Button.builder(Component.translatable("tbsai.config.reset"), b -> onReset.run())
                .bounds(x, 0, width, 20)
                .tooltip(tooltip)
                .build();
    }

    private void updateResetButtonStates() {
        if (resetAllButton == null) {
            return;
        }
        for (Map.Entry<ResettableField, Button> entry : resetButtons.entrySet()) {
            entry.getValue().active = !session.isAtDefault(entry.getKey());
        }
        resetAllButton.active = session.hasAnyModifiedResettable();
    }

    private void resetAllToDefaults() {
        session.resetAllResettables();
        for (Runnable refresher : resettableRefreshers) {
            refresher.run();
        }
        updateResetButtonStates();
        statusMessage = Component.translatable("tbsai.config.reset_all_done").getString();
        statusColor = 0x55FF55;
    }

    private void updateApiKeyFormatter() {
        apiKeyBox.setFormatter((text, firstPos) -> session.isShowApiKey()
                ? FormattedCharSequence.forward(text, Style.EMPTY)
                : FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY));
    }

    private void syncProviderBoundFields() {
        if (!baseUrlBox.getValue().equals(session.getBaseUrl())) {
            baseUrlBox.setValue(session.getBaseUrl());
        }
        if (!modelBox.getValue().equals(session.getModel())) {
            modelBox.setValue(session.getModel());
        }
        boolean editable = session.isBaseUrlEditable();
        baseUrlBox.setEditable(editable);
        baseUrlBox.setTextColor(editable ? 0xE0E0E0 : 0x707070);
    }

    private void testConnectionAsync() {
        statusMessage = "Testing connection...";
        statusColor = 0xFFFF55;

        session.testConnection().whenComplete((result, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null) {
                statusMessage = "Connection failed: " + session.sanitizeError(err.getMessage());
                statusColor = 0xFF5555;
            } else if (!result.success()) {
                statusMessage = "Connection failed: " + result.errorMessage();
                statusColor = 0xFF5555;
            } else {
                statusMessage = String.format("Success! HTTP %d (%d ms)", result.httpStatusCode(), result.latencyMs());
                statusColor = 0x55FF55;
            }
        }));
    }

    private void resetMemoryAction() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer() && mc.player != null) {
            TbsAiMemoryData.get(mc.getSingleplayerServer(), mc.player.getUUID()).clear();
            statusMessage = "Memory cleared for singleplayer world!";
            statusColor = 0x55FF55;
        } else {
            statusMessage = "Memory can only be reset while loaded in a singleplayer world.";
            statusColor = 0xFFAA00;
        }
    }

    private void saveAndClose() {
        session.saveToConfig();
        this.minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        list.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);

        renderStatusLine(graphics, this.font, statusMessage, this.width, this.height - 44, statusColor, mouseX, mouseY);
    }

    static void renderStatusLine(
            GuiGraphics graphics,
            Font font,
            String message,
            int screenWidth,
            int y,
            int color,
            int mouseX,
            int mouseY
    ) {
        if (message == null || message.isEmpty()) {
            return;
        }
        String singleLine = ConfigDraftSession.normalizeSingleLine(message);
        if (singleLine.isEmpty()) {
            return;
        }
        int maxWidth = Math.max(40, screenWidth - 20);
        String display = singleLine;
        boolean truncated = false;
        if (font.width(display) > maxWidth) {
            String ellipsis = "...";
            int available = Math.max(0, maxWidth - font.width(ellipsis));
            display = font.plainSubstrByWidth(display, available) + ellipsis;
            truncated = true;
        }
        int drawnWidth = font.width(display);
        int left = (screenWidth - drawnWidth) / 2;
        graphics.drawString(font, Component.literal(display), left, y, color);

        if (truncated
                && mouseX >= left && mouseX <= left + drawnWidth
                && mouseY >= y - 2 && mouseY <= y + font.lineHeight + 2) {
            int tooltipWidth = Math.max(120, screenWidth - 40);
            graphics.renderTooltip(font, font.split(Component.literal(singleLine), tooltipWidth), mouseX, mouseY);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    public static class ConfigList extends ContainerObjectSelectionList<ConfigList.RowEntry> {
        private final int rowWidth;
        private final int maxLabelWidth;

        public ConfigList(Minecraft mc, int width, int height, int y, int itemHeight, int rowWidth, int maxLabelWidth) {
            super(mc, width, height, y, itemHeight);
            this.rowWidth = rowWidth;
            this.maxLabelWidth = maxLabelWidth;
        }

        public void addRow(Component label, List<AbstractWidget> widgets) {
            addEntry(new RowEntry(label, widgets, maxLabelWidth));
        }

        @Override
        public int getRowWidth() {
            return rowWidth;
        }

        @Override
        protected int getScrollbarPosition() {
            return this.getRowRight() + 6;
        }

        public static class RowEntry extends ContainerObjectSelectionList.Entry<RowEntry> {
            private final Component label;
            private final List<AbstractWidget> widgets;
            private final int maxLabelWidth;

            public RowEntry(Component label, List<AbstractWidget> widgets, int maxLabelWidth) {
                this.label = label;
                this.widgets = widgets;
                this.maxLabelWidth = maxLabelWidth;
            }

            @Override
            public List<? extends GuiEventListener> children() {
                return widgets;
            }

            @Override
            public List<? extends NarratableEntry> narratables() {
                return widgets;
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean isHovered, float partialTick) {
                if (label != null) {
                    Font font = Minecraft.getInstance().font;
                    int labelY = top + (height - 9) / 2;
                    if (font.width(label) <= maxLabelWidth) {
                        graphics.drawString(font, label, left, labelY, 0xFFFFFF);
                    } else {
                        String ellipsis = "...";
                        int available = Math.max(0, maxLabelWidth - font.width(ellipsis));
                        String truncated = font.plainSubstrByWidth(label.getString(), available) + ellipsis;
                        graphics.drawString(font, truncated, left, labelY, 0xFFFFFF);
                    }
                }
                for (AbstractWidget widget : widgets) {
                    widget.setY(top + (height - widget.getHeight()) / 2);
                    widget.render(graphics, mouseX, mouseY, partialTick);
                }
            }
        }
    }
}
