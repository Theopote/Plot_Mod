package com.plot.ui.toolbar.group;

import com.plot.api.world.GhostBlockOwners;
import com.plot.core.command.commands.ProjectGhostBlocksCommand;
import com.plot.core.context.ApplicationContext;
import com.plot.core.model.Shape;
import com.plot.core.state.AppState;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.block.GhostBlockManager;
import com.plot.infrastructure.event.block.BlockProjectionEvent;
import com.plot.infrastructure.event.block.LineToBlockEvent;
import com.plot.ui.component.ControlPanelIcons;
import com.plot.ui.dialog.LineToBlockSettingsDialog;
import com.plot.ui.dialog.ProjectionSettingsDialog;
import com.plot.ui.screen.BlockConfigNativeScreen;
import com.plot.ui.screen.PlotScreen;
import com.plot.ui.screen.PlotScreenState;
import com.plot.ui.theme.ThemeManager;
import com.plot.ui.toolbar.ToolbarUIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import net.minecraft.client.MinecraftClient;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 方块操作组
 * 包含方块配置、线转方块、投影方块等方块相关操作
 */
public class BlockOperationGroup extends AbstractToolbarGroup {
    
    private final LineToBlockSettingsDialog lineToBlockSettingsDialog;
    private final ProjectionSettingsDialog projectionSettingsDialog;
    
    public BlockOperationGroup(AppState appState, EventBus eventBus,
                               LineToBlockSettingsDialog lineToBlockSettingsDialog,
                               ProjectionSettingsDialog projectionSettingsDialog) {
        super("toolbar.plot.group.block_ops", appState, eventBus);
        this.lineToBlockSettingsDialog = lineToBlockSettingsDialog;
        this.projectionSettingsDialog = projectionSettingsDialog;
    }
    
    @Override
    protected void renderGroupContent() {
        pushButtonStyles();
        
        try {
            renderBlockConfigButton();
            addButtonSpacing();
            
            renderLineToBlockButton();
            addButtonSpacing();
            
            renderProjectionButton();
            
        } catch (Exception e) {
            LOGGER.error("Error rendering block operation group", e);
        } finally {
            popButtonStyles();
        }
    }
    
    /**
     * 渲染方块配置按钮
     */
    private void renderBlockConfigButton() {
        if (ToolbarUIUtils.renderToolbarButton(
                ControlPanelIcons.getIdentifier(ControlPanelIcons.BLOCK_CONFIG),
                null)) {
            try {
                LOGGER.debug("方块配置按钮被点击，准备打开对话框...");
                MinecraftClient client = MinecraftClient.getInstance();
                if (client != null) {
                    client.execute(() -> {
                        if (client.currentScreen instanceof PlotScreen) {
                            PlotScreenState.markSwitchingToPlotSubScreen();
                        }
                        client.setScreen(new BlockConfigNativeScreen(client.currentScreen));
                    });
                    LOGGER.debug("原生方块配置面板打开成功");
                } else {
                    LOGGER.error("MinecraftClient 为 null，无法打开方块配置面板");
                    // TODO: 显示警告消息
                }
            } catch (Exception e) {
                LOGGER.error("打开方块配置对话框时发生错误", e);
                // TODO: 显示警告消息
            }
        }

        if (ImGui.isItemHovered()) {
            ToolbarUIUtils.renderThemedTooltip(PlotI18n.tr("toolbar.plot.block_config_tooltip"));
        }
    }
    
    /**
     * 渲染线转方块按钮
     */
    private void renderLineToBlockButton() {
        List<Shape> shapes = appState.getSelectedShapes();
        boolean lineToBlockEnabled = !shapes.isEmpty();
        
        if (!lineToBlockEnabled) {
            int disabledColor = ThemeManager.getInstance().getCurrentTheme().disabledBackground;
            ImGui.pushStyleColor(ImGuiCol.Button, disabledColor);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, disabledColor);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, disabledColor);
        }
        try {
            if (ToolbarUIUtils.renderToolbarButton(
                    ControlPanelIcons.getIdentifier(ControlPanelIcons.LINE_TO_BLOCK),
                    null, !lineToBlockEnabled, false)) {
                // 执行线转方块逻辑
                executeLineToBlock(shapes);
            }
        } finally {
            if (!lineToBlockEnabled) {
                ImGui.popStyleColor(3);
            }
        }
        
        // 允许在禁用状态下悬停显示提示并右键打开线转方块设置窗口
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            if (ImGui.isMouseClicked(1)) {
                LOGGER.debug("线转方块按钮被右键点击，打开设置窗口");
                if (lineToBlockSettingsDialog != null) {
                    lineToBlockSettingsDialog.open();
                } else {
                    LOGGER.error("线转方块设置对话框实例为null");
                }
            }
            ToolbarUIUtils.renderThemedTooltip(PlotI18n.tr("toolbar.plot.line_to_block_tooltip"));
        }
    }
    
    /**
     * 渲染投影按钮
     */
    private void renderProjectionButton() {
        if (ToolbarUIUtils.renderToolbarButton(
                ControlPanelIcons.getIdentifier(ControlPanelIcons.PROJECTION),
                null)) {
            executeProjection();
        }
        
        if (ImGui.isItemHovered()) {
            if (ImGui.isMouseClicked(1)) {
                LOGGER.debug("投影方块按钮被右键点击，打开设置窗口");
                if (projectionSettingsDialog != null) {
                    projectionSettingsDialog.open();
                } else {
                    LOGGER.error("投影设置对话框实例为null");
                }
            }
            ToolbarUIUtils.renderThemedTooltip(PlotI18n.tr("toolbar.plot.projection_tooltip"));
        }
    }
    
    /**
     * 执行线转方块
     */
    private void executeLineToBlock(List<Shape> shapes) {
        if (shapes.isEmpty()) {
            return;
        }

        // 由处理器决定默认标高（优先玩家脚下），这里传入 NaN 表示“未显式指定标高”
        double canvasHeight = Double.NaN;
        
        // 发布线转方块事件（默认预览模式）
        LineToBlockSettingsDialog.ConversionMode conversionMode =
                lineToBlockSettingsDialog != null ? lineToBlockSettingsDialog.getConversionMode() : LineToBlockSettingsDialog.ConversionMode.FULL;
        float simplificationRatio =
                lineToBlockSettingsDialog != null ? lineToBlockSettingsDialog.getSimplificationRatio() : 0.5f;
        boolean fillClosedShapes =
                lineToBlockSettingsDialog != null && lineToBlockSettingsDialog.isFillClosedShapes();

        eventBus.publish(new LineToBlockEvent(shapes, conversionMode, simplificationRatio, canvasHeight, true, fillClosedShapes));
        LOGGER.debug("发布线转方块预览事件: 图形数量={}, 高度={}, 封闭填充={}", shapes.size(), canvasHeight, fillClosedShapes);
    }
    
    /**
     * 执行投影
     */
    private void executeProjection() {
        LOGGER.debug("执行投影操作...");

        var clientServices = com.plot.client.ClientServices.getInstance();
        var ghostBlockManager = clientServices.getGhostBlockManager();
        // 工具栏「投影方块」只处理线转方块预览，避免误投影道路/土方等插件 ghost
        List<GhostBlockManager.GhostBlock> visibleGhostBlocks =
                ghostBlockManager.getVisibleGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK);
        int ghostBlockCount = visibleGhostBlocks.size();
        
        if (ghostBlockCount == 0) {
            LOGGER.warn("没有线转方块幽灵需要投影");
            if (eventBus != null) {
                eventBus.publish(new com.plot.infrastructure.event.Events.StatusMessageEvent(
                        "BlockOperationGroup",
                        PlotI18n.status("status.plot.projection.no_ghost_blocks")));
            }
            return;
        }
        
        LOGGER.info("发现 {} 个幽灵方块需要投影", ghostBlockCount);
        ProjectGhostBlocksCommand projectionCommand = getProjectGhostBlocksCommand(visibleGhostBlocks, clientServices);
        appState.getCommandService().execute(projectionCommand);

        int projectedCount = projectionCommand.getProjectedCount();
        
        if (projectedCount > 0) {
            LOGGER.info("投影操作完成，共投影 {} 个方块", projectedCount);
        } else {
            LOGGER.warn("投影操作失败，没有方块被投影");
        }
    }

    private @NotNull ProjectGhostBlocksCommand getProjectGhostBlocksCommand(
            List<GhostBlockManager.GhostBlock> visibleGhostBlocks,
            com.plot.client.ClientServices clientServices) {
        BlockProjectionEvent.ProjectionMode projectionMode = BlockProjectionEvent.ProjectionMode.GROUND;
        Integer elevation = null;
        if (projectionSettingsDialog != null && projectionSettingsDialog.getProjectionMode() == ProjectionSettingsDialog.ProjectionMode.ELEVATION) {
            projectionMode = BlockProjectionEvent.ProjectionMode.ELEVATION;
            elevation = projectionSettingsDialog.getElevation();
        }

        return new ProjectGhostBlocksCommand(
                visibleGhostBlocks,
                projectionMode,
                elevation,
                clientServices.getGhostBlockManager(),
                clientServices.getBlockProjectionHandler(),
                ApplicationContext.getInstance().getEventBus()
        );
    }

    @Override
    public float getGroupWidth() {
        return calculateButtonGroupWidth(3); // 3个按钮（方块配置、线转方块、投影方块）
    }
}
