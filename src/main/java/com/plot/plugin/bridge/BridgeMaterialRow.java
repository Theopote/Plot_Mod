package com.plot.plugin.bridge;

import com.plot.core.material.BlockColorRegistry;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.BlockIconRenderer;
import com.plot.ui.component.UIUtils;
import com.plot.ui.imgui.GuiOverlayRenderer;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImString;

import java.util.function.BooleanSupplier;

/**
 * 桥梁插件统一的材质编辑行：方块色块 + 物品图标 + 文本输入 + 选方块弹窗。
 */
final class BridgeMaterialRow {
    private BridgeMaterialRow() {}

    static int swatchAbgr(String blockState) {
        if (blockState == null || blockState.isBlank()) {
            return PluginUiColors.PANEL_BORDER;
        }
        String stripped = blockState.strip();
        int bracket = stripped.indexOf('[');
        String id = bracket >= 0 ? stripped.substring(0, bracket).strip() : stripped;
        return PluginUiColors.argbToAbgr(BlockColorRegistry.colorFor(id));
    }

    /**
     * 渲染材质编辑行。
     *
     * @param idScope     唯一 ImGui ID
     * @param label       标签文字
     * @param field       方块状态缓冲
     * @param isStale     回调触发时检查是否已过期的断言
     * @param onPicked    弹窗选择后额外回调（可为 null）
     * @return 本帧是否发生编辑
     */
    static boolean render(String idScope, String label, ImString field,
                          BooleanSupplier isStale, Runnable onPicked) {
        boolean changed = false;
        ImGui.pushID(idScope);
        try {
            if (label != null && !label.isEmpty()) {
                BridgeUi.wrapColored(PluginUiColors.STATUS_INFO, label);
            }
            float iconX = ImGui.getCursorScreenPosX();
            float iconY = ImGui.getCursorScreenPosY();
            float swatchSize = Math.max(16f, ImGui.getFrameHeight());
            var draw = ImGui.getWindowDrawList();
            int swatch = swatchAbgr(field.get());
            draw.addRectFilled(iconX, iconY, iconX + swatchSize, iconY + swatchSize, swatch, 2f);
            draw.addRect(iconX, iconY, iconX + swatchSize, iconY + swatchSize, PluginUiColors.PANEL_BORDER, 2f);
            ImGui.dummy(swatchSize, swatchSize);
            if (ImGui.isItemVisible()) {
                try {
                    var block = BridgeSite.parse(field.get().strip()).getBlock();
                    var stack = BlockIconRenderer.getItemStackForBlock(block);
                    if (stack != null && !stack.isEmpty()) {
                        float pad = (swatchSize - 16f) * 0.5f;
                        GuiOverlayRenderer.queueItem(stack, iconX + pad, iconY + pad, 1f);
                    }
                } catch (RuntimeException incomplete) {
                    // Leave color swatch visible when block state is incomplete or running headless.
                }
            }
            ImGui.sameLine(0, 6);
            float pickerW = Math.max(66f, ImGui.calcTextSize(PlotI18n.tr("plugin.bridge.picker")).x + 16f);
            float avail = ImGui.getContentRegionAvailX();
            ImGui.setNextItemWidth(Math.max(80f, avail - pickerW - 6f));
            changed |= ImGui.inputText("##state", field);
            ImGui.sameLine(0, 6);
            if (ImGui.button(PlotI18n.tr("plugin.bridge.picker"), pickerW, 0)) {
                UIUtils.openBlockPicker(field.get(), id -> {
                    if ((isStale != null && isStale.getAsBoolean()) || id == null || id.isBlank()) return;
                    field.set(id);
                    if (onPicked != null) onPicked.run();
                });
            }
        } finally {
            ImGui.popID();
        }
        return changed;
    }
}
