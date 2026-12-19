package com.plot.ui.panel.tool.renderer;


import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 偏移工具属性面板渲染器 - 简化版
 * 仅保留“多重偏移”复选框和简短使用说明
 */
public class OffsetToolOptionRenderer extends AbstractToolOptionRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffsetToolOptionRenderer.class);

    private final ImBoolean multipleMode = new ImBoolean(false);

    public OffsetToolOptionRenderer() {
        super("offset");
        LOGGER.debug("OffsetToolOptionRenderer(简化) 已初始化");
    }

    @Override
    public float render() {
        float height = 0;
        syncFromTool();
        ImGui.pushID("offset_options");
        try {
            // 多重偏移
            ImGui.tableNextRow();
            ImGui.tableNextColumn();
            ImGui.alignTextToFramePadding();
            ImGui.text(PlotI18n.tr("option.plot.multiple_offset"));

            ImGui.tableNextColumn();
            if (ImGui.checkbox("##multiple_mode", multipleMode)) {
                updateToolConfig("multipleMode", String.valueOf(multipleMode.get()));
            }
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.offset.multiple"));
            }
            height += ImGui.getFrameHeightWithSpacing();
        } finally {
            ImGui.popID();
        }
        return height;
    }

    private void syncFromTool() {
        try {
            var tool = com.plot.core.context.ApplicationContext.getInstance().getToolManager().getTool("offset");
            if (tool instanceof com.plot.ui.tools.impl.modify.OffsetTool offsetTool) {
                multipleMode.set(offsetTool.isMultipleMode());
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void initialize() {
        syncFromTool();
        LOGGER.debug("OffsetToolOptionRenderer(简化) 初始化完成");
    }

    @Override
    public void cleanup() {
        // 无资源
    }
}


