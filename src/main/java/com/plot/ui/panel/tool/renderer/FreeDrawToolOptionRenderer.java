package com.plot.ui.panel.tool.renderer;

import com.plot.utils.PlotI18n;
import imgui.ImGui;

/**
 * 自由绘制工具选项渲染器
 */
public class FreeDrawToolOptionRenderer extends AbstractToolOptionRenderer {
    private static final String CONFIG_KEY_SMOOTHING = "smoothing";

    private static final float DEFAULT_SMOOTHING = 0.3f;
    private final float[] smoothing = {DEFAULT_SMOOTHING};     // 与 FreeDrawTool.DEFAULT_SMOOTHING = 0.3f 保持一致

    public FreeDrawToolOptionRenderer() {
        super("freedraw");
    }

    @Override
    public float render() {
        float height = 0;
        if (!ImGui.isAnyItemActive()) {
            syncFromTool();
        }
        ImGui.pushID("free_draw_options");
        
        try {
            // 平滑度滑动条
            ImGui.tableNextRow();
            ImGui.tableNextColumn();
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("option.plot.smoothing"));
            
            ImGui.tableNextColumn();
            ImGui.pushItemWidth(-1);
            if (ImGui.sliderFloat("##smoothing", smoothing, 0.0f, 1.0f, "%.2f")) {
                updateToolConfig(CONFIG_KEY_SMOOTHING, String.valueOf(smoothing[0]));
            }
            if (ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                smoothing[0] = DEFAULT_SMOOTHING;
                updateToolConfig(CONFIG_KEY_SMOOTHING, String.valueOf(DEFAULT_SMOOTHING));
            }
            ImGui.popItemWidth();
            height += ImGui.getFrameHeightWithSpacing();
            
        } finally {
            ImGui.popID();
        }
        
        return height;
    }

    private void syncFromTool() {
        try {
            var tool = com.plot.core.context.ApplicationContext.getInstance().getToolManager().getTool("freedraw");
            if (tool instanceof com.plot.ui.tools.impl.drawing.FreeDrawTool freeDrawTool) {
                smoothing[0] = (float) freeDrawTool.getSmoothing();
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void initialize() {
        syncFromTool();
    }

    @Override
    public void cleanup() {
        // 无需清理资源
    }
} 