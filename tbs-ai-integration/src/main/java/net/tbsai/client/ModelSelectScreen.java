package net.tbsai.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

/**
 * Thin model picker screen backed entirely by {@link ConfigDraftSession}
 * with zero direct widget coupling to {@link TbsAiConfigScreen}.
 */
public class ModelSelectScreen extends Screen {
    private final Screen parent;
    private final ConfigDraftSession session;
    private final Consumer<String> onModelPicked;
    private final Runnable onModelAutoFilled;

    private ModelList list;
    private Button scanButton;
    private boolean scanning = false;

    private String statusMessage = "";
    private int statusColor = 0xFFFFFF;

    public ModelSelectScreen(
            Screen parent,
            ConfigDraftSession session,
            Consumer<String> onModelPicked,
            Runnable onModelAutoFilled
    ) {
        super(Component.translatable("tbsai.config.model_select.title"));
        this.parent = parent;
        this.session = session;
        this.onModelPicked = onModelPicked;
        this.onModelAutoFilled = onModelAutoFilled;
    }

    @Override
    protected void init() {
        int listHeight = this.height - 92;
        int listY = 32;
        list = new ModelList(this.minecraft, this.width, listHeight, listY, 24);
        this.addWidget(list);
        refreshList();

        int btnWidth = 120;
        int btnY = this.height - 30;
        scanButton = Button.builder(Component.translatable("tbsai.config.scan"), b -> scanModelsAsync())
                .bounds(this.width / 2 - btnWidth - 5, btnY, btnWidth, 20).build();
        this.addRenderableWidget(scanButton);

        this.addRenderableWidget(Button.builder(Component.translatable("tbsai.config.model_select.back"), b -> onClose())
                .bounds(this.width / 2 + 5, btnY, btnWidth, 20).build());

        scanButton.active = !scanning;

        // Auto-scan on open when cache for the active provider/baseUrl is empty
        if (!scanning && session.getCachedModels().isEmpty()) {
            scanModelsAsync();
        }
    }

    private void refreshList() {
        list.clearModels();
        String currentModel = session.getModel().trim();
        for (String model : session.getCachedModels()) {
            list.addModel(model, model.equals(currentModel), this::selectModel);
        }
    }

    private void selectModel(String model) {
        session.pickModel(model);
        if (onModelPicked != null) {
            onModelPicked.accept(model);
        }
        onClose();
    }

    private void scanModelsAsync() {
        scanning = true;
        scanButton.active = false;
        statusMessage = Component.translatable("tbsai.config.model_select.scanning").getString();
        statusColor = 0xFFFF55;

        session.scanModels().whenComplete((result, err) -> Minecraft.getInstance().execute(() -> {
            scanning = false;
            scanButton.active = true;
            if (err != null) {
                statusMessage = Component.translatable("tbsai.config.model_select.error",
                        session.sanitizeError(err.getMessage())).getString();
                statusColor = 0xFF5555;
            } else if (!result.success()) {
                statusMessage = Component.translatable("tbsai.config.model_select.error",
                        result.errorMessage()).getString();
                statusColor = 0xFF5555;
            } else {
                if (result.autoFilledModel() && onModelAutoFilled != null) {
                    onModelAutoFilled.run();
                }
                statusMessage = Component.translatable("tbsai.config.model_select.scanned", result.models().size()).getString();
                statusColor = 0x55FF55;
                if (list != null) {
                    refreshList();
                }
            }
        }));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        list.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);

        if (!list.hasEntries()) {
            graphics.drawCenteredString(this.font,
                    Component.translatable("tbsai.config.model_select.empty"),
                    this.width / 2, this.height / 2 - 10, 0xFFAA00);
        }

        if (!statusMessage.isEmpty()) {
            graphics.drawCenteredString(this.font, Component.literal(statusMessage), this.width / 2, this.height - 45, statusColor);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    // Scrollable list of models; each row is a button that picks the model
    public static class ModelList extends ContainerObjectSelectionList<ModelList.Entry> {
        public ModelList(Minecraft mc, int width, int height, int y, int itemHeight) {
            super(mc, width, height, y, itemHeight);
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        public void clearModels() {
            clearEntries();
        }

        public boolean hasEntries() {
            return !children().isEmpty();
        }

        public void addModel(String model, boolean current, Consumer<String> onSelect) {
            Component label = current
                    ? Component.translatable("tbsai.config.model_select.current", model)
                    : Component.literal(model);
            Button button = Button.builder(label, b -> onSelect.accept(model))
                    .bounds(0, 0, getRowWidth(), 20).build();
            addEntry(new Entry(button));
        }

        public static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
            private final AbstractWidget widget;

            public Entry(AbstractWidget widget) {
                this.widget = widget;
            }

            @Override
            public List<? extends GuiEventListener> children() {
                return List.of(widget);
            }

            @Override
            public List<? extends NarratableEntry> narratables() {
                return List.of((NarratableEntry) widget);
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean isHovered, float partialTick) {
                widget.setX(left);
                widget.setY(top + (height - widget.getHeight()) / 2);
                widget.setWidth(width);
                widget.render(graphics, mouseX, mouseY, partialTick);
            }
        }
    }
}
