package com.example.taczmeshloader.config;

import com.example.taczmeshloader.config.TmlClientConfig.ArMode;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * TML の設定画面（Mod Menu の「設定」ボタンから開く）。
 *
 * <p>Minecraft 標準の部品だけで作っているので、追加の前提 MOD は要らない。
 * 「完了」を押すか Esc で閉じると、その場で反映して
 * config/taczmeshloader-client.properties に保存する。</p>
 */
public class TmlConfigScreen extends Screen {

    private static final String K = "taczmeshloader.config.";

    private final Screen parent;

    private ArMode arMode;
    private ArMode arModeWithShaders;
    private boolean arForScopes;
    private boolean renderMeshShadows;
    private boolean debugStats;

    public TmlConfigScreen(Screen parent) {
        super(Component.translatable(K + "title"));
        this.parent = parent;
        this.arMode = TmlClientConfig.getArMode();
        this.arModeWithShaders = TmlClientConfig.getArModeWithShaders();
        this.arForScopes = TmlClientConfig.getArForScopes();
        this.renderMeshShadows = TmlClientConfig.getRenderMeshShadows();
        this.debugStats = TmlClientConfig.getDebugStats();
    }

    private static Component modeName(ArMode m) {
        return Component.translatable(K + "armode." + m.name().toLowerCase(java.util.Locale.ROOT));
    }

    @Override
    protected void init() {
        int w = 310;
        int x = this.width / 2 - w / 2;
        int y = this.height / 6;
        int step = 24;

        addRenderableWidget(CycleButton.builder(TmlConfigScreen::modeName)
                .withValues(ArMode.values())
                .withInitialValue(arMode)
                .withTooltip(v -> Tooltip.create(Component.translatable(K + "arMode.tooltip")))
                .create(x, y, w, 20, Component.translatable(K + "arMode"), (b, v) -> arMode = v));
        y += step;

        addRenderableWidget(CycleButton.builder(TmlConfigScreen::modeName)
                .withValues(ArMode.values())
                .withInitialValue(arModeWithShaders)
                .withTooltip(v -> Tooltip.create(Component.translatable(K + "arModeWithShaders.tooltip")))
                .create(x, y, w, 20, Component.translatable(K + "arModeWithShaders"), (b, v) -> arModeWithShaders = v));
        y += step;

        addRenderableWidget(CycleButton.onOffBuilder(arForScopes)
                .withTooltip(v -> Tooltip.create(Component.translatable(K + "arForScopes.tooltip")))
                .create(x, y, w, 20, Component.translatable(K + "arForScopes"), (b, v) -> arForScopes = v));
        y += step;

        addRenderableWidget(CycleButton.onOffBuilder(renderMeshShadows)
                .withTooltip(v -> Tooltip.create(Component.translatable(K + "renderMeshShadows.tooltip")))
                .create(x, y, w, 20, Component.translatable(K + "renderMeshShadows"), (b, v) -> renderMeshShadows = v));
        y += step;

        addRenderableWidget(CycleButton.onOffBuilder(debugStats)
                .withTooltip(v -> Tooltip.create(Component.translatable(K + "debugStats.tooltip")))
                .create(x, y, w, 20, Component.translatable(K + "debugStats"), (b, v) -> debugStats = v));

        // 下段：「初期値に戻す」と「完了」
        int by = this.height - 28;
        addRenderableWidget(Button.builder(Component.translatable(K + "reset"), b -> {
            arMode = ArMode.MESH;
            arModeWithShaders = ArMode.MESH;
            arForScopes = false;
            renderMeshShadows = false;
            debugStats = true;
            rebuildWidgets();
        }).bounds(this.width / 2 - 155, by, 150, 20).build());

        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 + 5, by, 150, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // 1.20.1 では背景を自分で先に描く必要がある
        renderBackground(g);
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 15, 0xFFFFFF);
    }

    @Override
    public void onClose() {
        TmlClientConfig.applyAndSave(arMode, arModeWithShaders, arForScopes, renderMeshShadows, debugStats);
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }
}
