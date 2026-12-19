package com.plot.ui.toolbar.group;

import com.plot.camera.CameraManager;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.view.ViewLockEvent;
import com.plot.ui.camera.CameraSettingsManager;
import com.plot.ui.component.ControlPanelIcons;
import com.plot.ui.toolbar.ToolbarUIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/**
 * 视图工具组
 * 包含相机切换、视图锁定等视图控制功能
 */
public class ViewToolsGroup extends AbstractToolbarGroup {
    
    private final CameraSettingsManager cameraSettingsManager;
    
    public ViewToolsGroup(EventBus eventBus) {
        super("toolbar.plot.group.view_tools", null, eventBus);
        this.cameraSettingsManager = CameraSettingsManager.getInstance();
    }
    
    @Override
    protected void renderGroupContent() {
        pushButtonStyles();
        
        try {
            // 相机切换按钮（传 null 避免与下方动态 Tooltip 双重叠加）
            boolean isOrtho = CameraManager.getInstance().isOrthographic();
            if (ToolbarUIUtils.renderToolbarButton(
                    ControlPanelIcons.getIdentifier(
                        isOrtho ? ControlPanelIcons.CAMERA_ORTHO : ControlPanelIcons.CAMERA),
                    null)) {
                CameraManager.getInstance().toggleCamera();
            }
            
            // 处理相机按钮的悬停提示和右键点击
            if (ImGui.isItemHovered()) {
                ToolbarUIUtils.renderThemedTooltip(isOrtho ?
                    PlotI18n.tr("toolbar.plot.camera_ortho_tooltip") :
                    PlotI18n.tr("toolbar.plot.camera_persp_tooltip"));
                
                // 检查右键点击
                if (ImGui.isMouseClicked(1)) {
                    cameraSettingsManager.toggleSettings();
                }
            }
            addButtonSpacing();

            // 视图锁定按钮
            boolean isLocked = CameraManager.getInstance().getOrthographicCamera().isLocked();
            if (ToolbarUIUtils.renderToolbarButton(
                    ControlPanelIcons.getIdentifier(
                        isLocked ? ControlPanelIcons.LOCK_CLOSED : ControlPanelIcons.LOCK_OPEN),
                    null, false, isLocked)) {
                boolean newLockState = !isLocked;
                CameraManager.getInstance().getOrthographicCamera().setLocked(newLockState);
                if (eventBus != null) {
                    eventBus.publish(new ViewLockEvent(newLockState));
                }
            }
            
            if (ImGui.isItemHovered()) {
                ToolbarUIUtils.renderThemedTooltip(isLocked
                        ? PlotI18n.tr("toolbar.plot.unlock_view")
                        : PlotI18n.tr("toolbar.plot.lock_view"));
            }
            
        } catch (Exception e) {
            LOGGER.error("Error rendering view tools group", e);
        } finally {
            popButtonStyles();
        }
    }

    @Override
    public void renderDeferredWindows() {
        if (cameraSettingsManager != null) {
            cameraSettingsManager.renderSettingsWindow();
        }
    }
    
    @Override
    public float getGroupWidth() {
        return calculateButtonGroupWidth(2); // 2个按钮
    }
}