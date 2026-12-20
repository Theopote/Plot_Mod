package com.plot.ui.grid;

import com.plot.core.context.ApplicationContext;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.view.GridToggleEvent;
import com.plot.infrastructure.event.view.GridColorChangedEvent;
import com.plot.ui.dialog.DialogLayoutHelper;
import com.plot.ui.dialog.DialogStyleManager;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 网格管理器
 * 负责处理网格显示和设置相关的功能
 */
public class GridManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(GridManager.class);
    private static GridManager INSTANCE;
    
    private final EventBus eventBus;
    private boolean isEnabled = true;
    private boolean showSettings = false;
    private GridSettings settings;

    private GridManager() {
        this.eventBus = ApplicationContext.getInstance().getEventBus();
        this.settings = new GridSettings();
        this.isEnabled = true;
        LOGGER.debug("GridManager初始化完成，默认启用状态：{}", true);

        // 直接同步一次，再发事件（兼容已有监听器）
        applyVisibilityToCanvas(true);
        
        try {
            GridToggleEvent event = new GridToggleEvent(
                    true,
                this.settings,
                this
            );
            LOGGER.debug("准备发布初始网格状态事件: {}", event);
            eventBus.publish(event);
            LOGGER.debug("已发布初始网格状态事件，启用={}", isEnabled);
        } catch (Exception e) {
            LOGGER.error("发布初始网格状态事件时出错", e);
        }
    }

    public static synchronized GridManager getInstance() {
        if (INSTANCE == null) {
            INSTANCE = new GridManager();
            LOGGER.debug("创建了GridManager的新实例");
        }
        return INSTANCE;
    }

    /**
     * 获取当前的启用状态
     */
    public boolean isEnabled() {
        return isEnabled;
    }

    /**
     * 设置网格是否启用
     * @param enabled 是否启用
     */
    public void setEnabled(boolean enabled) {
        LOGGER.debug("设置网格启用状态: {} -> {}", this.isEnabled, enabled);
        
        // 只在状态变化时处理
        if (this.isEnabled != enabled) {
            // 更新状态
            this.isEnabled = enabled;

            // 直接同步画布网格可见性，避免仅依赖事件总线时开关失效
            applyVisibilityToCanvas(enabled);
            
            try {
                // 创建事件对象，包含完整的网格设置信息
                GridToggleEvent event = new GridToggleEvent(
                    this.isEnabled,  // 启用状态
                    this.settings,   // 网格设置
                    this            // 事件源
                );
                
                LOGGER.debug("准备发布网格状态变更事件: {}", event);
                eventBus.publish(event);
                LOGGER.debug("网格状态变更事件已发布");
            } catch (Exception e) {
                LOGGER.error("发布网格状态变更事件失败", e);
            }
        } else {
            LOGGER.debug("网格状态未变化，不发布事件");
        }
    }

    /**
     * 将网格开关状态直接应用到当前画布（事件路径的兜底）。
     */
    private void applyVisibilityToCanvas(boolean enabled) {
        try {
            com.plot.ui.canvas.Canvas canvas = com.plot.ui.canvas.CanvasAccess.get();
            if (canvas != null) {
                canvas.setGridVisible(enabled);
                LOGGER.debug("已直接同步 Canvas 网格可见性: {}", enabled);
            } else {
                LOGGER.warn("CanvasAccess 为空，无法直接同步网格可见性");
            }
        } catch (Exception e) {
            LOGGER.error("直接同步画布网格可见性失败", e);
        }
    }

    /**
     * 切换设置窗口的显示状态
     */
    public void toggleSettings() {
        try {
            boolean oldState = showSettings;
            showSettings = !showSettings;
            LOGGER.debug("切换设置窗口显示状态: {} -> {}", oldState, showSettings);
        } catch (Exception e) {
            LOGGER.error("切换设置窗口显示状态时出错", e);
        }
    }

    /**
     * 渲染设置窗口
     * 显示网格大小、透明度、线宽和颜色设置
     */
    public void renderSettingsWindow() {
        if (!showSettings) return;
        
        LOGGER.debug("开始渲染网格设置窗口");

        DialogStyleManager.DialogStyleScope styleScope = DialogStyleManager.applyDialogStyle();
        try {
            ImGui.setNextWindowSize(DialogStyleManager.DialogWidth.STANDARD.value, 0, ImGuiCond.Appearing);
            if (ImGui.begin(PlotI18n.tr("screen.plot.grid_settings") + "##GridSettings",
                    ImGuiWindowFlags.NoCollapse
                            | ImGuiWindowFlags.NoResize
                            | ImGuiWindowFlags.NoScrollbar
                            | ImGuiWindowFlags.NoSavedSettings
                            | ImGuiWindowFlags.AlwaysAutoResize)) {
                if (DialogStyleManager.renderTopRightCloseButton("grid_settings")) {
                    showSettings = false;
                }

                boolean settingsChanged = false;

                // 网格大小设置
                float[] gridSize = {settings.getGridSize()};
                if (ImGui.sliderFloat(PlotI18n.tr("grid.plot.grid_size"), gridSize, 8.0f, 64.0f, "%.1f")) {
                    settings.setGridSize(gridSize[0]);
                    settingsChanged = true;
                    LOGGER.debug("网格大小已更改为: {}", gridSize[0]);
                }

                // 透明度设置
                float[] opacity = {settings.getOpacity()};
                if (ImGui.sliderFloat(PlotI18n.tr("grid.plot.opacity"), opacity, 0.1f, 1.0f, "%.2f")) {
                    settings.setOpacity(opacity[0]);
                    settingsChanged = true;
                    LOGGER.debug("网格透明度已更改为: {}", opacity[0]);
                }

                // 线宽设置
                float[] lineWidth = {settings.getLineWidth()};
                if (ImGui.sliderFloat(PlotI18n.tr("grid.plot.line_width"), lineWidth, 0.5f, 3.0f, "%.1f")) {
                    settings.setLineWidth(lineWidth[0]);
                    settingsChanged = true;
                    LOGGER.debug("网格线宽已更改为: {}", lineWidth[0]);
                }

                // 颜色设置（使用 colorEdit3 与上方独立的透明度滑块配合，避免修改 Alpha 被静默丢弃）
                float[] color = settings.getColorComponents().clone();
                if (ImGui.colorEdit3(PlotI18n.tr("grid.plot.color"), color)) {
                    settings.setColorComponents(color[0], color[1], color[2]);
                    settingsChanged = true;
                    LOGGER.debug("网格颜色已更改为: R={}, G={}, B={}", color[0], color[1], color[2]);
                    eventBus.publish(new GridColorChangedEvent(color));
                    LOGGER.debug("已发布GridColorChangedEvent");
                }

                if (settingsChanged) {
                    eventBus.publish(new GridToggleEvent(isEnabled, settings, true));
                    LOGGER.debug("已发布GridToggleEvent：启用={}, 设置更新=true", isEnabled);
                }

                if (DialogLayoutHelper.isCancelShortcutPressed()) {
                    showSettings = false;
                    LOGGER.debug("关闭网格设置窗口（Esc）");
                }

                renderButtons();
            }
            ImGui.end();
        } catch (Exception e) {
            LOGGER.error("渲染网格设置窗口时出错", e);
        } finally {
            DialogStyleManager.popDialogStyle(styleScope);
        }

        // 如果窗口被关闭，确保设置被应用
        if (!showSettings) {
            eventBus.publish(new GridToggleEvent(isEnabled, settings, true));
            LOGGER.debug("设置窗口关闭，发布最终GridToggleEvent：启用={}, 设置更新=true", isEnabled);
        }
    }

    private void renderButtons() {
        // 不额外添加 footer 留白，保持与上方滑动条一致的默认控件间距。
        ImGui.separator();
        DialogLayoutHelper.FooterResult action =
                DialogLayoutHelper.footerConfirmCancelCentered(PlotI18n.tr("button.plot.reset"), PlotI18n.tr("button.plot.confirm"), DialogStyleManager.getContentWidth());

        if (action.confirmClicked()) {
            showSettings = false;
            LOGGER.debug("关闭网格设置窗口（点击确定按鈕）");
        }
        if (action.cancelClicked()) {
            settings = new GridSettings();
            eventBus.publish(new GridToggleEvent(isEnabled, settings, true));
            LOGGER.debug("重置网格设置为默认值并发布GridToggleEvent");
        }
    }

    public GridSettings getSettings() {
        return settings;
    }
} 