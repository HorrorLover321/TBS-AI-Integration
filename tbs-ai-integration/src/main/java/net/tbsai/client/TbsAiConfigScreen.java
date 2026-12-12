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
import net.tbsai.config.ProviderType;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmManager;
import net.tbsai.memory.TbsAiMemoryData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class TbsAiConfigScreen extends Screen {
    private final Screen parent;

    // Session cached models per provider
    private static final Map<ProviderType, List<String>> SESSION_MODEL_CACHE = new EnumMap<>(ProviderType.class);

    // Working values; kept across screen re-initialisation (e.g. returning from child screens)
    private ProviderType selectedProvider;
    private boolean showApiKey = false;
    private String systemPromptOverride;
    private String apiKeyValue;
    private String baseUrlValue;
    private String customBaseUrlValue;
    private String modelValue;
    private String temperatureValue;
    private String maxTokensValue;
    private boolean eventsEnabledValue;
    private String eventChanceValue;
    private String cooldownValue;
    private String maxPerHourValue;
    private String caveSoundChanceValue;
    private boolean respectNativeValue;
    private boolean memoryEnabledValue;
    private String summaryEveryValue;

    // Widgets
    private ConfigList list;
    private CycleButton<ProviderType> providerButton;
    private EditBox apiKeyBox;
    private Button toggleKeyButton;
    private EditBox baseUrlBox;
    private EditBox modelBox;
    private EditBox tempBox;
    private EditBox maxTokensBox;

    private CycleButton<Boolean> eventsEnabledButton;
    private EditBox eventChanceBox;
    private EditBox cooldownBox;
    private EditBox maxPerHourBox;
    private EditBox caveSoundChanceBox;

    private CycleButton<Boolean> respectNativeButton;
    private CycleButton<Boolean> memoryEnabledButton;
    private EditBox summaryEveryBox;

    // Individual & global reset buttons
    private Button resetTempButton;
    private Button resetMaxTokensButton;
    private Button resetEventsEnabledButton;
    private Button resetEventChanceButton;
    private Button resetCooldownButton;
    private Button resetMaxPerHourButton;
    private Button resetCaveSoundChanceButton;
    private Button resetRespectNativeButton;
    private Button resetMemoryEnabledButton;
    private Button resetSummaryEveryButton;
    private Button resetPromptButton;
    private Button resetAllButton;

    private String statusMessage = "";
    private int statusColor = 0xFFFFFF;

    public TbsAiConfigScreen(Screen parent) {
        super(Component.translatable("tbsai.config.title"));
        this.parent = parent;
        this.selectedProvider = TbsAiConfig.PROVIDER.get();
        this.systemPromptOverride = TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.get();
        this.apiKeyValue = TbsAiConfig.API_KEY.get();
        this.customBaseUrlValue = TbsAiConfig.BASE_URL.get();
        this.baseUrlValue = this.selectedProvider.isCustomBaseUrl()
                ? this.customBaseUrlValue
                : this.selectedProvider.getDefaultBaseUrl();
        this.modelValue = TbsAiConfig.MODEL.get();
        this.temperatureValue = String.valueOf(TbsAiConfig.TEMPERATURE.get());
        this.maxTokensValue = String.valueOf(TbsAiConfig.MAX_TOKENS.get());
        this.eventsEnabledValue = TbsAiConfig.EVENTS_ENABLED.get();
        this.eventChanceValue = String.valueOf(TbsAiConfig.EVENT_CHANCE.get());
        this.cooldownValue = String.valueOf(TbsAiConfig.EVENT_COOLDOWN_MINUTES.get());
        this.maxPerHourValue = String.valueOf(TbsAiConfig.MAX_EVENTS_PER_HOUR.get());
        this.caveSoundChanceValue = String.valueOf(TbsAiConfig.CAVE_SOUND_CHANCE.get());
        this.respectNativeValue = TbsAiConfig.RESPECT_NATIVE_RESPONSES.get();
        this.memoryEnabledValue = TbsAiConfig.MEMORY_ENABLED.get();
        this.summaryEveryValue = String.valueOf(TbsAiConfig.SUMMARY_EVERY.get());
    }

    @Override
    protected void init() {
        int listWidth = this.width;
        int listHeight = this.height - 70;
        int listY = 32;

        Font font = this.font;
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
        providerButton = CycleButton.<ProviderType>builder(p -> Component.literal(p.getDisplayName()))
                .withValues(ProviderType.values())
                .withInitialValue(selectedProvider)
                .displayOnlyValue()
                .create(controlX, 0, controlAreaWidth, 20, Component.translatable("tbsai.config.provider"), (btn, val) -> {
                    ProviderType previous = selectedProvider;
                    if (previous.isCustomBaseUrl()) {
                        customBaseUrlValue = baseUrlBox.getValue();
                    }
                    selectedProvider = val;
                    baseUrlBox.setValue(val.isCustomBaseUrl() ? customBaseUrlValue : val.getDefaultBaseUrl());
                    String currentModel = modelBox.getValue().trim();
                    if (currentModel.isEmpty() || currentModel.equals(previous.getDefaultModel())) {
                        modelBox.setValue(val.getDefaultModel());
                    }
                    updateFieldStates();
                });
        list.addRow(Component.translatable("tbsai.config.provider"), List.of(providerButton));

        // 2. API Key row (non-resettable)
        int showBtnWidth = 60;
        int apiKeyWidth = controlAreaWidth - showBtnWidth - 4;
        apiKeyBox = new EditBox(font, controlX, 0, apiKeyWidth, 20, Component.translatable("tbsai.config.api_key"));
        apiKeyBox.setMaxLength(512);
        apiKeyBox.setValue(apiKeyValue);
        updateApiKeyFormatter();

        toggleKeyButton = Button.builder(getToggleKeyLabel(), b -> {
            showApiKey = !showApiKey;
            b.setMessage(getToggleKeyLabel());
            updateApiKeyFormatter();
        }).bounds(controlX + apiKeyWidth + 4, 0, showBtnWidth, 20).build();
        list.addRow(Component.translatable("tbsai.config.api_key"), List.of(apiKeyBox, toggleKeyButton));

        // 3. Base URL row (non-resettable)
        baseUrlBox = new EditBox(font, controlX, 0, controlAreaWidth, 20, Component.translatable("tbsai.config.base_url"));
        baseUrlBox.setMaxLength(512);
        baseUrlBox.setValue(baseUrlValue);
        list.addRow(Component.translatable("tbsai.config.base_url"), List.of(baseUrlBox));

        // 4. Model row (non-resettable)
        int selectModelBtnWidth = 106;
        int modelBoxWidth = controlAreaWidth - selectModelBtnWidth - 4;
        modelBox = new EditBox(font, controlX, 0, modelBoxWidth, 20, Component.translatable("tbsai.config.model"));
        modelBox.setMaxLength(128);
        modelBox.setValue(modelValue);

        Button selectModelButton = Button.builder(Component.translatable("tbsai.config.model_select"), b -> {
            captureWorkingValues();
            this.minecraft.setScreen(new ModelSelectScreen(this));
        }).bounds(controlX + modelBoxWidth + 4, 0, selectModelBtnWidth, 20).build();
        list.addRow(Component.translatable("tbsai.config.model"), List.of(modelBox, selectModelButton));

        // 5. Temperature (resettable)
        tempBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.temperature"));
        tempBox.setValue(temperatureValue);
        tempBox.setResponder(s -> updateResetButtonStates());
        resetTempButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.TEMPERATURE.getDefault()))),
                () -> {
                    temperatureValue = String.valueOf(TbsAiConfig.TEMPERATURE.getDefault());
                    tempBox.setValue(temperatureValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.temperature"), List.of(tempBox, resetTempButton));

        // 6. Max Tokens (resettable)
        maxTokensBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.max_tokens"));
        maxTokensBox.setValue(maxTokensValue);
        maxTokensBox.setResponder(s -> updateResetButtonStates());
        resetMaxTokensButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.MAX_TOKENS.getDefault()))),
                () -> {
                    maxTokensValue = String.valueOf(TbsAiConfig.MAX_TOKENS.getDefault());
                    maxTokensBox.setValue(maxTokensValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.max_tokens"), List.of(maxTokensBox, resetMaxTokensButton));

        // 7. Events Enabled (resettable)
        eventsEnabledButton = CycleButton.onOffBuilder(eventsEnabledValue)
                .displayOnlyValue()
                .create(controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.events_enabled"), (btn, val) -> {
                    eventsEnabledValue = val;
                    updateResetButtonStates();
                });
        resetEventsEnabledButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", formatBoolDefault(TbsAiConfig.EVENTS_ENABLED.getDefault()))),
                () -> {
                    boolean def = TbsAiConfig.EVENTS_ENABLED.getDefault();
                    eventsEnabledValue = def;
                    eventsEnabledButton.setValue(def);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.events_enabled"), List.of(eventsEnabledButton, resetEventsEnabledButton));

        // 8. Event Chance (%) (resettable)
        eventChanceBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.event_chance"));
        eventChanceBox.setValue(eventChanceValue);
        eventChanceBox.setResponder(s -> updateResetButtonStates());
        resetEventChanceButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.EVENT_CHANCE.getDefault()))),
                () -> {
                    eventChanceValue = String.valueOf(TbsAiConfig.EVENT_CHANCE.getDefault());
                    eventChanceBox.setValue(eventChanceValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.event_chance"), List.of(eventChanceBox, resetEventChanceButton));

        // 9. Event Cooldown (min) (resettable)
        cooldownBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.event_cooldown"));
        cooldownBox.setValue(cooldownValue);
        cooldownBox.setResponder(s -> updateResetButtonStates());
        resetCooldownButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault()))),
                () -> {
                    cooldownValue = String.valueOf(TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault());
                    cooldownBox.setValue(cooldownValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.event_cooldown"), List.of(cooldownBox, resetCooldownButton));

        // 10. Max Events / Hour (resettable)
        maxPerHourBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.max_events_per_hour"));
        maxPerHourBox.setValue(maxPerHourValue);
        maxPerHourBox.setResponder(s -> updateResetButtonStates());
        resetMaxPerHourButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault()))),
                () -> {
                    maxPerHourValue = String.valueOf(TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault());
                    maxPerHourBox.setValue(maxPerHourValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.max_events_per_hour"), List.of(maxPerHourBox, resetMaxPerHourButton));

        // 11. Cave Sound Chance (%) (resettable)
        caveSoundChanceBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.cave_sound_chance"));
        caveSoundChanceBox.setValue(caveSoundChanceValue);
        caveSoundChanceBox.setResponder(s -> updateResetButtonStates());
        resetCaveSoundChanceButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.CAVE_SOUND_CHANCE.getDefault()))),
                () -> {
                    caveSoundChanceValue = String.valueOf(TbsAiConfig.CAVE_SOUND_CHANCE.getDefault());
                    caveSoundChanceBox.setValue(caveSoundChanceValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.cave_sound_chance"), List.of(caveSoundChanceBox, resetCaveSoundChanceButton));

        // 12. Respect Native Responses (resettable)
        respectNativeButton = CycleButton.onOffBuilder(respectNativeValue)
                .displayOnlyValue()
                .create(controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.respect_native"), (btn, val) -> {
                    respectNativeValue = val;
                    updateResetButtonStates();
                });
        resetRespectNativeButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", formatBoolDefault(TbsAiConfig.RESPECT_NATIVE_RESPONSES.getDefault()))),
                () -> {
                    boolean def = TbsAiConfig.RESPECT_NATIVE_RESPONSES.getDefault();
                    respectNativeValue = def;
                    respectNativeButton.setValue(def);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.respect_native"), List.of(respectNativeButton, resetRespectNativeButton));

        // 13. Memory Enabled (resettable)
        memoryEnabledButton = CycleButton.onOffBuilder(memoryEnabledValue)
                .displayOnlyValue()
                .create(controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.memory_enabled"), (btn, val) -> {
                    memoryEnabledValue = val;
                    updateResetButtonStates();
                });
        resetMemoryEnabledButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", formatBoolDefault(TbsAiConfig.MEMORY_ENABLED.getDefault()))),
                () -> {
                    boolean def = TbsAiConfig.MEMORY_ENABLED.getDefault();
                    memoryEnabledValue = def;
                    memoryEnabledButton.setValue(def);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.memory_enabled"), List.of(memoryEnabledButton, resetMemoryEnabledButton));

        // 14. Summary Interval (resettable)
        summaryEveryBox = new EditBox(font, controlX, 0, resettableControlWidth, 20, Component.translatable("tbsai.config.summary_every"));
        summaryEveryBox.setValue(summaryEveryValue);
        summaryEveryBox.setResponder(s -> updateResetButtonStates());
        resetSummaryEveryButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_tooltip", String.valueOf(TbsAiConfig.SUMMARY_EVERY.getDefault()))),
                () -> {
                    summaryEveryValue = String.valueOf(TbsAiConfig.SUMMARY_EVERY.getDefault());
                    summaryEveryBox.setValue(summaryEveryValue);
                    updateResetButtonStates();
                });
        list.addRow(Component.translatable("tbsai.config.summary_every"), List.of(summaryEveryBox, resetSummaryEveryButton));

        // 15. System Prompt (resettable)
        Button editPromptButton = Button.builder(Component.translatable("tbsai.config.edit"), b -> {
            captureWorkingValues();
            this.minecraft.setScreen(new SystemPromptEditScreen(this, systemPromptOverride, savedPrompt -> {
                this.systemPromptOverride = savedPrompt;
            }));
        }).bounds(controlX, 0, resettableControlWidth, 20).build();
        resetPromptButton = createResetButton(resetBtnX, resetBtnWidth,
                Tooltip.create(Component.translatable("tbsai.config.reset_prompt_tooltip")),
                () -> {
                    systemPromptOverride = TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.getDefault();
                    updateResetButtonStates();
                });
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

        resetAllButton = Button.builder(Component.translatable("tbsai.config.reset_all"), b -> resetAllResettableToDefaults())
                .bounds(footerLeft + doneWidth + footerGap, btnY, resetAllWidth, 20).build();
        this.addRenderableWidget(resetAllButton);

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(footerLeft + doneWidth + footerGap + resetAllWidth + footerGap, btnY, cancelWidth, 20).build());

        updateFieldStates();
        updateResetButtonStates();
    }

    private Component getToggleKeyLabel() {
        return Component.translatable(showApiKey ? "tbsai.config.hide_key" : "tbsai.config.show_key");
    }

    private Button createResetButton(int x, int width, Tooltip tooltip, Runnable onReset) {
        return Button.builder(Component.translatable("tbsai.config.reset"), b -> onReset.run())
                .bounds(x, 0, width, 20)
                .tooltip(tooltip)
                .build();
    }

    private static Component formatBoolDefault(boolean value) {
        return value ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF;
    }

    private static boolean isDoubleDefault(String text, double defaultVal) {
        try {
            return Math.abs(Double.parseDouble(text.trim()) - defaultVal) < 1e-9;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isIntDefault(String text, int defaultVal) {
        try {
            return Integer.parseInt(text.trim()) == defaultVal;
        } catch (Exception e) {
            return false;
        }
    }

    private void updateResetButtonStates() {
        if (resetAllButton == null) {
            return;
        }

        boolean tempIsDef = isDoubleDefault(tempBox.getValue(), TbsAiConfig.TEMPERATURE.getDefault());
        boolean maxTokensIsDef = isIntDefault(maxTokensBox.getValue(), TbsAiConfig.MAX_TOKENS.getDefault());
        boolean eventsEnabledIsDef = eventsEnabledButton.getValue().equals(TbsAiConfig.EVENTS_ENABLED.getDefault());
        boolean eventChanceIsDef = isIntDefault(eventChanceBox.getValue(), TbsAiConfig.EVENT_CHANCE.getDefault());
        boolean cooldownIsDef = isIntDefault(cooldownBox.getValue(), TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault());
        boolean maxPerHourIsDef = isIntDefault(maxPerHourBox.getValue(), TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault());
        boolean caveSoundIsDef = isIntDefault(caveSoundChanceBox.getValue(), TbsAiConfig.CAVE_SOUND_CHANCE.getDefault());
        boolean respectNativeIsDef = respectNativeButton.getValue().equals(TbsAiConfig.RESPECT_NATIVE_RESPONSES.getDefault());
        boolean memoryEnabledIsDef = memoryEnabledButton.getValue().equals(TbsAiConfig.MEMORY_ENABLED.getDefault());
        boolean summaryEveryIsDef = isIntDefault(summaryEveryBox.getValue(), TbsAiConfig.SUMMARY_EVERY.getDefault());
        String trimmedPrompt = systemPromptOverride == null ? "" : systemPromptOverride.trim();
        boolean promptIsDef = trimmedPrompt.equals(TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.getDefault());

        resetTempButton.active = !tempIsDef;
        resetMaxTokensButton.active = !maxTokensIsDef;
        resetEventsEnabledButton.active = !eventsEnabledIsDef;
        resetEventChanceButton.active = !eventChanceIsDef;
        resetCooldownButton.active = !cooldownIsDef;
        resetMaxPerHourButton.active = !maxPerHourIsDef;
        resetCaveSoundChanceButton.active = !caveSoundIsDef;
        resetRespectNativeButton.active = !respectNativeIsDef;
        resetMemoryEnabledButton.active = !memoryEnabledIsDef;
        resetSummaryEveryButton.active = !summaryEveryIsDef;
        resetPromptButton.active = !promptIsDef;

        boolean anyModified = !tempIsDef || !maxTokensIsDef || !eventsEnabledIsDef || !eventChanceIsDef
                || !cooldownIsDef || !maxPerHourIsDef || !caveSoundIsDef || !respectNativeIsDef
                || !memoryEnabledIsDef || !summaryEveryIsDef || !promptIsDef;
        resetAllButton.active = anyModified;
    }

    private void resetAllResettableToDefaults() {
        temperatureValue = String.valueOf(TbsAiConfig.TEMPERATURE.getDefault());
        tempBox.setValue(temperatureValue);

        maxTokensValue = String.valueOf(TbsAiConfig.MAX_TOKENS.getDefault());
        maxTokensBox.setValue(maxTokensValue);

        eventsEnabledValue = TbsAiConfig.EVENTS_ENABLED.getDefault();
        eventsEnabledButton.setValue(eventsEnabledValue);

        eventChanceValue = String.valueOf(TbsAiConfig.EVENT_CHANCE.getDefault());
        eventChanceBox.setValue(eventChanceValue);

        cooldownValue = String.valueOf(TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault());
        cooldownBox.setValue(cooldownValue);

        maxPerHourValue = String.valueOf(TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault());
        maxPerHourBox.setValue(maxPerHourValue);

        caveSoundChanceValue = String.valueOf(TbsAiConfig.CAVE_SOUND_CHANCE.getDefault());
        caveSoundChanceBox.setValue(caveSoundChanceValue);

        respectNativeValue = TbsAiConfig.RESPECT_NATIVE_RESPONSES.getDefault();
        respectNativeButton.setValue(respectNativeValue);

        memoryEnabledValue = TbsAiConfig.MEMORY_ENABLED.getDefault();
        memoryEnabledButton.setValue(memoryEnabledValue);

        summaryEveryValue = String.valueOf(TbsAiConfig.SUMMARY_EVERY.getDefault());
        summaryEveryBox.setValue(summaryEveryValue);

        systemPromptOverride = TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.getDefault();

        updateResetButtonStates();
        statusMessage = Component.translatable("tbsai.config.reset_all_done").getString();
        statusColor = 0x55FF55;
    }

    private void updateApiKeyFormatter() {
        apiKeyBox.setFormatter((text, firstPos) -> {
            if (showApiKey) {
                return FormattedCharSequence.forward(text, Style.EMPTY);
            } else {
                return FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY);
            }
        });
    }

    private void updateFieldStates() {
        boolean isCustomUrl = selectedProvider.isCustomBaseUrl();
        baseUrlBox.setEditable(isCustomUrl);
        baseUrlBox.setTextColor(isCustomUrl ? 0xE0E0E0 : 0x707070);
    }

    // Session cache accessors shared with ModelSelectScreen
    static List<String> getSessionModels(ProviderType provider) {
        return SESSION_MODEL_CACHE.getOrDefault(provider, Collections.emptyList());
    }

    static void updateSessionModels(ProviderType provider, List<String> models) {
        SESSION_MODEL_CACHE.put(provider, new ArrayList<>(models));
    }

    ProviderType getSelectedProvider() {
        return selectedProvider;
    }

    String getApiKeyInput() {
        return apiKeyBox.getValue().trim();
    }

    String getBaseUrlInput() {
        return baseUrlBox.getValue().trim();
    }

    String getModelInput() {
        return modelBox.getValue().trim();
    }

    void onModelPicked(String model) {
        modelValue = model;
        modelBox.setValue(model);
        statusMessage = Component.translatable("tbsai.config.model_select.selected", model).getString();
        statusColor = 0x55FF55;
    }

    void applyScannedDefaultModel(List<String> models) {
        // Fill the first scanned model only when the field is empty; manual input is never overwritten
        if (!models.isEmpty() && modelBox.getValue().isBlank() && modelValue.isBlank()) {
            modelValue = models.get(0);
            modelBox.setValue(modelValue);
        }
    }

    // Copy current widget values into working fields so they survive returning from child screens
    private void captureWorkingValues() {
        if (apiKeyBox == null) {
            return;
        }
        apiKeyValue = apiKeyBox.getValue();
        baseUrlValue = baseUrlBox.getValue();
        if (selectedProvider.isCustomBaseUrl()) {
            customBaseUrlValue = baseUrlValue;
        }
        modelValue = modelBox.getValue();
        temperatureValue = tempBox.getValue();
        maxTokensValue = maxTokensBox.getValue();
        eventsEnabledValue = eventsEnabledButton.getValue();
        eventChanceValue = eventChanceBox.getValue();
        cooldownValue = cooldownBox.getValue();
        maxPerHourValue = maxPerHourBox.getValue();
        caveSoundChanceValue = caveSoundChanceBox.getValue();
        respectNativeValue = respectNativeButton.getValue();
        memoryEnabledValue = memoryEnabledButton.getValue();
        summaryEveryValue = summaryEveryBox.getValue();
    }

    private void testConnectionAsync() {
        statusMessage = "Testing connection...";
        statusColor = 0xFFFF55;

        double temp;
        try {
            temp = Double.parseDouble(tempBox.getValue().trim());
        } catch (Exception e) {
            temp = TbsAiConfig.TEMPERATURE.getDefault();
        }

        int tokens;
        try {
            tokens = Integer.parseInt(maxTokensBox.getValue().trim());
        } catch (Exception e) {
            tokens = TbsAiConfig.MAX_TOKENS.getDefault();
        }

        LlmClient testClient = LlmManager.createClient(
                selectedProvider,
                apiKeyBox.getValue().trim(),
                baseUrlBox.getValue().trim(),
                modelBox.getValue().trim(),
                temp,
                tokens
        );

        long start = System.currentTimeMillis();
        testClient.testConnection().whenComplete((resp, err) -> {
            Minecraft.getInstance().execute(() -> {
                if (err != null) {
                    statusMessage = "Connection failed: " + TbsAiConfig.sanitize(err.getMessage());
                    statusColor = 0xFF5555;
                } else {
                    long latency = resp.latencyMs() > 0 ? resp.latencyMs() : (System.currentTimeMillis() - start);
                    statusMessage = String.format("Success! HTTP %d (%d ms)", resp.httpStatusCode(), latency);
                    statusColor = 0x55FF55;
                }
            });
        });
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
        captureWorkingValues();

        TbsAiConfig.PROVIDER.set(selectedProvider);
        TbsAiConfig.API_KEY.set(apiKeyValue.trim());
        TbsAiConfig.BASE_URL.set((selectedProvider.isCustomBaseUrl() ? baseUrlValue : selectedProvider.getDefaultBaseUrl()).trim());
        TbsAiConfig.MODEL.set(modelValue.trim());

        try {
            double temp = Double.parseDouble(temperatureValue.trim());
            TbsAiConfig.TEMPERATURE.set(Math.max(0.0, Math.min(1.5, temp)));
        } catch (Exception ignored) {
        }

        try {
            int tokens = Integer.parseInt(maxTokensValue.trim());
            TbsAiConfig.MAX_TOKENS.set(Math.max(64, Math.min(1024, tokens)));
        } catch (Exception ignored) {
        }

        TbsAiConfig.EVENTS_ENABLED.set(eventsEnabledValue);

        try {
            int chance = Integer.parseInt(eventChanceValue.trim());
            TbsAiConfig.EVENT_CHANCE.set(Math.max(0, Math.min(100, chance)));
        } catch (Exception ignored) {
        }

        try {
            int cd = Integer.parseInt(cooldownValue.trim());
            TbsAiConfig.EVENT_COOLDOWN_MINUTES.set(Math.max(0, cd));
        } catch (Exception ignored) {
        }

        try {
            int maxHour = Integer.parseInt(maxPerHourValue.trim());
            TbsAiConfig.MAX_EVENTS_PER_HOUR.set(Math.max(1, maxHour));
        } catch (Exception ignored) {
        }

        try {
            int caveChance = Integer.parseInt(caveSoundChanceValue.trim());
            TbsAiConfig.CAVE_SOUND_CHANCE.set(Math.max(0, Math.min(100, caveChance)));
        } catch (Exception ignored) {
        }

        TbsAiConfig.RESPECT_NATIVE_RESPONSES.set(respectNativeValue);
        TbsAiConfig.MEMORY_ENABLED.set(memoryEnabledValue);

        try {
            int summary = Integer.parseInt(summaryEveryValue.trim());
            TbsAiConfig.SUMMARY_EVERY.set(Math.max(5, summary));
        } catch (Exception ignored) {
        }

        TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.set(systemPromptOverride != null ? systemPromptOverride.trim() : "");

        TbsAiConfig.SPEC.save();
        LlmManager.recreateClient();

        this.minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        list.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);

        if (!statusMessage.isEmpty()) {
            graphics.drawCenteredString(this.font, Component.literal(statusMessage), this.width / 2, this.height - 45, statusColor);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    // List container for options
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
