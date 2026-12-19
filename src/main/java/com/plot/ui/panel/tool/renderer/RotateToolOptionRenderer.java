package com.plot.ui.panel.tool.renderer;


import com.plot.ui.component.UIUtils;
import com.plot.ui.tools.impl.modify.RotateTool;
import com.plot.ui.tools.impl.modify.strategy.RotateStrategy;
import com.plot.ui.dialog.DialogLayoutHelper;
import com.plot.ui.dialog.DialogStyleManager;
import com.plot.ui.theme.ThemeManager;
import com.plot.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import com.plot.PlotMod;
import com.plot.utils.PlotI18n;

/**
 * 旋转工具属性面板渲染器
 */
public class RotateToolOptionRenderer extends AbstractToolOptionRenderer {
    
    // 配置键常量
    private static final String CONFIG_KEY_ANGLE_STEP = "angleStep";
    private static final String CONFIG_KEY_SNAP_ANGLE = "snapAngle";
    
    private static final float MIN_ANGLE_STEP = 0.01f;
    private static final float MAX_ANGLE_STEP = 90.0f;
    private static final float ANGLE_STEP_EPSILON = 0.001f;
    
    // 当前配置状态 - 使用ImBoolean以支持ImGui的引用传递
    private final float[] angleStep = {15.00f};
    private final ImBoolean snapToAngle = new ImBoolean(true);
    
    // 预设角度步长值
    private static final float[] PRESET_ANGLE_STEPS = {15f, 30f, 45f, 60f, 90f};
    
    public RotateToolOptionRenderer() {
        super("rotate");
    }

    @Override
    public float render() {
        // 获取当前旋转工具实例
        RotateTool rotateTool = getCurrentTool();
        if (rotateTool == null) {
            // 如果当前工具不是RotateTool，显示提示信息
            ImGui.text(PlotI18n.tr("option.plot.select_rotate_tool"));
            return ImGui.getFrameHeightWithSpacing();
        }
        
        // 同步工具状态到UI
        syncToolState();
        
        float height = 0;
        ImGui.pushID("rotate_options");
        
        try {
            PlotMod.LOGGER.debug("RotateToolOptionRenderer: 开始渲染旋转工具选项");
            
            // 获取当前主题
            UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
            
            // 角度步长设置：滑动条 + 手动输入（保留两位小数）
            ImGui.tableNextRow();
            ImGui.tableNextColumn();
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("option.plot.angle_step"));
            
            ImGui.tableNextColumn();
            float availableWidth = ImGui.getContentRegionAvailX();
            float inputWidth = 72.0f;
            float spacing = ImGui.getStyle().getItemSpacingX();
            float sliderWidth = Math.max(40.0f, availableWidth - inputWidth - spacing);

            ImGui.pushItemWidth(sliderWidth);
            if (ImGui.sliderFloat("##angle_step", angleStep, MIN_ANGLE_STEP, MAX_ANGLE_STEP, "%.2f°")) {
                applyAngleStepValue(angleStep[0], "滑动条");
            }
            // 双击滑动条标记延迟打开弹窗（在 renderDeferredModals 同一 ID 作用域打开，修复弹窗永远打不开的 Bug）
            if (ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                pendingOpenAngleStepPopup = true;
            }
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.rotate.angle_step"));
            }
            ImGui.popItemWidth();

            ImGui.sameLine();
            ImGui.pushItemWidth(inputWidth);
            if (!inlineAngleStepEditing) {
                inlineAngleStepDraft.set(angleStep[0]);
            }
            ImGui.inputFloat("##angle_step_input", inlineAngleStepDraft, 0.0f, 0.0f, "%.2f");
            inlineAngleStepEditing = ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit()) {
                applyAngleStepValue(inlineAngleStepDraft.get(), "输入框确认");
                inlineAngleStepDraft.set(angleStep[0]);
            }
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.rotate.angle_step_input"));
            }
            ImGui.popItemWidth();
            
            height += ImGui.getFrameHeightWithSpacing();
            
            // 预设值按钮
            ImGui.tableNextRow();
            ImGui.tableNextColumn();
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("option.plot.preset_values"));
            
            ImGui.tableNextColumn();
            renderPresetButtons(new float[]{height});
            
            height += ImGui.getFrameHeightWithSpacing();
            
            // 角度吸附开关
            ImGui.tableNextRow();
            ImGui.tableNextColumn();
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("option.plot.angle_snap"));
            
            ImGui.tableNextColumn();
            // 设置复选框样式，参考其他工具的实现
            ImGui.pushStyleColor(ImGuiCol.FrameBg, currentTheme.inputBackground);
            ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, currentTheme.inputBackgroundHovered);
            ImGui.pushStyleColor(ImGuiCol.FrameBgActive, currentTheme.inputBackgroundActive);
            ImGui.pushStyleColor(ImGuiCol.CheckMark, currentTheme.accent);
            ImGui.pushStyleColor(ImGuiCol.Border, currentTheme.buttonBorder);
            ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1.0f);
            ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 4.0f, 4.0f);
            
            if (ImGui.checkbox("##snap_angle", snapToAngle)) {
                updateToolConfig(CONFIG_KEY_SNAP_ANGLE, String.valueOf(snapToAngle.get()));
                PlotMod.LOGGER.debug("角度吸附已更新为: {}", snapToAngle.get());
            }
            
            ImGui.popStyleVar(2);
            ImGui.popStyleColor(5);
            
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.rotate.angle_snap"));
            }
            
            height += ImGui.getFrameHeightWithSpacing();

            
            PlotMod.LOGGER.debug("RotateToolOptionRenderer: 渲染完成，高度: {}", height);
            
        } finally {
            ImGui.popID();
        }
        
        return height;
    }

    @Override
    public void renderDeferredModals() {
        renderAngleStepInputPopup();
    }
    
    /**
     * 同步工具状态到UI
     */
    private void syncToolState() {
        try {
            // 正在编辑输入框时不要覆盖用户输入
            if (ImGui.isAnyItemActive()) {
                return;
            }
        } catch (Exception e) {
            // ImGui 尚未就绪时忽略
        }
        try {
            RotateTool tool = getCurrentTool();
            if (tool == null) {
                PlotMod.LOGGER.debug("RotateToolOptionRenderer: 无法获取工具状态，使用默认值");
                return;
            }

            angleStep[0] = clampAndRoundAngleStep((float) tool.getAngleStep());
            snapToAngle.set(tool.isSnapToAngleEnabled());

            PlotMod.LOGGER.debug("RotateToolOptionRenderer: 同步状态完成，角度步长={}°，角度吸附={}",
                angleStep[0], snapToAngle.get());
        } catch (Exception e) {
            PlotMod.LOGGER.warn("RotateToolOptionRenderer: 同步工具状态失败: {}", e.getMessage());
            // 如果获取工具状态失败，使用默认值
            // 这确保了UI不会因为工具状态获取失败而崩溃
        }
    }
    
    /**
     * 获取当前工具实例
     */
    private RotateTool getCurrentTool() {
        try {
            // 通过AppState获取当前激活的工具
            com.plot.core.state.AppState appState = com.plot.core.context.ApplicationContext.getInstance().getAppState();
            if (appState == null) {
                PlotMod.LOGGER.warn("AppState实例不存在");
                return null;
            }
            
            com.plot.api.tool.ITool currentTool = appState.getCurrentTool();
            if (currentTool instanceof RotateTool) {
                return (RotateTool) currentTool;
            }
            
            // 如果当前工具不是RotateTool，尝试通过工具ID查找
            if (currentTool != null) {
                com.plot.core.tool.ToolManager toolManager = com.plot.core.context.ApplicationContext.getInstance().getToolManager();
                com.plot.api.tool.ITool rotateTool = toolManager.getTool("rotate");
                if (rotateTool instanceof RotateTool) {
                    return (RotateTool) rotateTool;
                }
            }
            
            PlotMod.LOGGER.debug("当前工具不是RotateTool: {}", 
                currentTool != null ? currentTool.getClass().getSimpleName() : "null");
            return null;
        } catch (Exception e) {
            PlotMod.LOGGER.warn("获取RotateTool失败: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void initialize() {
        // 初始化时同步工具状态
        syncToolState();
    }

    @Override
    public void cleanup() {
        // 清理资源
    }
    
    /**
     * 渲染预设值按钮
     */
    private void renderPresetButtons(float[] height) {
        // 获取当前主题
        UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
        
        float buttonWidth = (ImGui.getContentRegionAvailX() - 8.0f) / 5.0f; // 5个按钮，减小间距
        float buttonHeight = ImGui.getFrameHeight();
        
        // 临时减少按钮间距
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, 2.0f, 0.0f);
        
        for (int i = 0; i < PRESET_ANGLE_STEPS.length; i++) {
            if (i > 0) ImGui.sameLine();
            
            float presetValue = PRESET_ANGLE_STEPS[i];
            String buttonLabel = formatAngleStep(presetValue) + "°";
            
            // 为每个按钮单独设置样式，避免样式栈问题
            if (Math.abs(angleStep[0] - presetValue) < ANGLE_STEP_EPSILON) {
                // 当前选中的按钮使用高亮样式
                ImGui.pushStyleColor(ImGuiCol.Button, currentTheme.buttonSelected);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered, currentTheme.buttonSelectedHovered);
                ImGui.pushStyleColor(ImGuiCol.ButtonActive, currentTheme.buttonSelectedActive);
                ImGui.pushStyleColor(ImGuiCol.Text, currentTheme.selectedText);
            } else {
                // 普通按钮使用默认样式
                ImGui.pushStyleColor(ImGuiCol.Button, currentTheme.controlBackground);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered, currentTheme.buttonHovered);
                ImGui.pushStyleColor(ImGuiCol.ButtonActive, currentTheme.buttonActive);
                ImGui.pushStyleColor(ImGuiCol.Text, currentTheme.text);
            }
            
            ImGui.pushItemWidth(buttonWidth);
            if (ImGui.button(buttonLabel + "##preset_" + presetValue, buttonWidth, buttonHeight)) {
                applyAngleStepValue(presetValue, "预设值");
            }
            ImGui.popItemWidth();
            
            // 恢复样式
            ImGui.popStyleColor(4);
            
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.rotate.preset_step", formatAngleStep(presetValue)));
            }
        }
        
        // 恢复原始间距
        ImGui.popStyleVar();
        
        height[0] += buttonHeight + ImGui.getStyle().getItemSpacingY();
    }
    
    private void applyAngleStepValue(float value, String source) {
        float clampedValue = clampAndRoundAngleStep(value);
        angleStep[0] = clampedValue;
        updateToolConfig(CONFIG_KEY_ANGLE_STEP, formatAngleStep(clampedValue));
        PlotMod.LOGGER.debug("角度步长已通过{}更新为: {}°", source, formatAngleStep(clampedValue));
    }

    private static float clampAndRoundAngleStep(float value) {
        float clamped = Math.max(MIN_ANGLE_STEP, Math.min(MAX_ANGLE_STEP, value));
        return Math.round(clamped * 100.0f) / 100.0f;
    }

    private static String formatAngleStep(float value) {
        return String.format("%.2f", clampAndRoundAngleStep(value));
    }

    private boolean pendingOpenAngleStepPopup = false;
    private boolean inlineAngleStepEditing = false;
    private final ImFloat inlineAngleStepDraft = new ImFloat(15.0f);
    private final ImFloat popupAngleStepDraft = new ImFloat(15.0f);

    /**
     * 渲染角度步长输入弹窗
     */
    private void renderAngleStepInputPopup() {
        if (pendingOpenAngleStepPopup) {
            popupAngleStepDraft.set(angleStep[0]);
            ImGui.openPopup("angle_step_input");
            pendingOpenAngleStepPopup = false;
        }
        if (!ImGui.isPopupOpen("angle_step_input")) {
            return;
        }
        DialogStyleManager.DialogStyleScope styleScope = DialogStyleManager.applyDialogStyle();
        try {
            ImGui.setNextWindowSize(DialogStyleManager.DialogWidth.COMPACT.value, 0, ImGuiCond.Appearing);

            int popupFlags = ImGuiWindowFlags.NoResize |
                    ImGuiWindowFlags.NoScrollbar |
                    ImGuiWindowFlags.NoSavedSettings;

            if (ImGui.beginPopupModal("angle_step_input", popupFlags)) {
                try {
                    if (DialogStyleManager.renderTopRightCloseButton("rotate_angle_input")) {
                        ImGui.closeCurrentPopup();
                        return;
                    }

                    DialogLayoutHelper.beginSection(PlotI18n.tr("dialog.plot.angle_step_title"));
                    DialogLayoutHelper.helpText(PlotI18n.tr("dialog.plot.angle_step_help"));
                    DialogLayoutHelper.endSection();

                    ImGui.pushItemWidth(-1);
                    ImGui.inputFloat("##angle_input", popupAngleStepDraft, 0.1f, 1.0f, "%.2f");
                    ImGui.popItemWidth();

                    if (ImGui.isItemDeactivatedAfterEdit()) {
                        float newValue = clampAndRoundAngleStep(popupAngleStepDraft.get());
                        popupAngleStepDraft.set(newValue);
                        applyAngleStepValue(newValue, "弹窗输入");
                    }

                    boolean confirmWithEnter = DialogLayoutHelper.isConfirmShortcutPressed();
                    boolean cancelWithEsc = DialogLayoutHelper.isCancelShortcutPressed();

                    if (cancelWithEsc) {
                        ImGui.closeCurrentPopup();
                    }

                    DialogLayoutHelper.beginFooter();
                    DialogLayoutHelper.FooterResult action =
                            DialogLayoutHelper.footerConfirmCancelCentered(PlotI18n.tr("button.plot.cancel"), PlotI18n.tr("button.plot.confirm"), DialogStyleManager.getContentWidth());

                    if (action.confirmClicked() || confirmWithEnter) {
                        applyAngleStepValue(popupAngleStepDraft.get(), action.confirmClicked() ? "确定按钮" : "回车键");
                        ImGui.closeCurrentPopup();
                    }
                    if (action.cancelClicked()) {
                        ImGui.closeCurrentPopup();
                    }
                } finally {
                    ImGui.endPopup();
                }
            }
        } finally {
            DialogStyleManager.popDialogStyle(styleScope);
        }
    }
}
