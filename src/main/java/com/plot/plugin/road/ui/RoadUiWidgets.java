package com.plot.plugin.road.ui;
import com.plot.plugin.ui.PluginUiColors;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.road.RoadMaterialUtils;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiDir;
import imgui.flag.ImGuiWindowFlags;

import java.util.function.Consumer;

/**
 * 道路 UI 通用控件。
 */
public final class RoadUiWidgets {

    private RoadUiWidgets() {
    }

    public static String stableSelectableLabel(String visibleLabel, String idSuffix) {
        return visibleLabel + "##" + idSuffix;
    }

    /** {@link ImGui#arrowButton} 为正方形，边长等于 FrameHeight。 */
    public static float roadNavButtonWidth() {
        return ImGui.getFrameHeight();
    }

    /** 居中箭头的上一道路按钮。 */
    public static boolean roadNavPrevButton(String id) {
        return ImGui.arrowButton(id, ImGuiDir.Left);
    }

    /** 居中箭头的下一道路按钮。 */
    public static boolean roadNavNextButton(String id) {
        return ImGui.arrowButton(id, ImGuiDir.Right);
    }

    /** 当前内容区右边界，供 {@link ImGui#pushTextWrapPos(float)} 使用。 */
    public static float wrapPos() {
        float avail = ImGui.getContentRegionAvailX();
        // 页签/子窗口首帧 avail 常接近 0；中文会逐字折行并撑出假纵向滚动条。
        // 预留滚动条宽度，避免「出现滚动条 → 更窄 → 更多折行」正反馈。
        float usable = avail - ImGui.getStyle().getScrollbarSize();
        float minWidth = ImGui.getFontSize() * 12f;
        return ImGui.getCursorPosX() + Math.max(minWidth, usable);
    }

    public static void textWrapped(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        ImGui.pushTextWrapPos(wrapPos());
        ImGui.textUnformatted(text);
        ImGui.popTextWrapPos();
    }

    public static void textWrappedColored(int color, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
        ImGui.pushTextWrapPos(wrapPos());
        ImGui.textUnformatted(text);
        ImGui.popTextWrapPos();
        ImGui.popStyleColor();
    }

    public static void textColoredInline(int color, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
        ImGui.textUnformatted(text);
        ImGui.popStyleColor();
    }

    public static boolean labeledCombo(String label, String hiddenId, imgui.type.ImInt index, String[] items) {
        ImGui.textUnformatted(label);
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        return ImGui.combo("##" + hiddenId, index, items);
    }

    public static boolean labeledSliderInt(String label, String hiddenId, int[] value, int min, int max) {
        ImGui.textUnformatted(label);
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        return ImGui.sliderInt("##" + hiddenId, value, min, max);
    }

    public static float wrappedTextHeight(String text, float width) {
        if (text == null || text.isBlank() || width <= 0f) {
            return ImGui.getTextLineHeight();
        }
        return ImGui.calcTextSize(text, false, width).y;
    }

    /** Truncate label to fit ImGui text width, appending ellipsis when needed. */
    public static String truncateToWidth(String text, float maxWidth) {
        if (text == null || text.isBlank() || maxWidth <= 0f) {
            return text != null ? text : "";
        }
        if (ImGui.calcTextSize(text).x <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        float ellipsisWidth = ImGui.calcTextSize(ellipsis).x;
        if (ellipsisWidth >= maxWidth) {
            return ellipsis;
        }
        int end = text.length();
        while (end > 0) {
            end--;
            if (ImGui.calcTextSize(text.substring(0, end) + ellipsis).x <= maxWidth) {
                return text.substring(0, end) + ellipsis;
            }
        }
        return ellipsis;
    }

    /**
     * 按内容区宽度自动折行排列按钮；窄面板时改为垂直堆叠，避免 sameLine 溢出。
     */
    public static void flowButtons(String[] labels, Runnable[] actions) {
        if (labels == null || actions == null || labels.length == 0) {
            return;
        }
        int count = Math.min(labels.length, actions.length);
        float avail = ImGui.getContentRegionAvailX();
        float spacing = ImGui.getStyle().getItemSpacingX();
        float used = 0f;
        boolean firstInRow = true;
        for (int i = 0; i < count; i++) {
            String label = labels[i];
            if (label == null || label.isBlank()) {
                continue;
            }
            float width = ImGui.calcTextSize(label).x + ImGui.getStyle().getFramePaddingX() * 2f;
            if (!firstInRow && used + spacing + width <= avail) {
                ImGui.sameLine(0f, spacing);
                used += spacing + width;
            } else {
                used = width;
                firstInRow = false;
            }
            if (ImGui.button(label) && actions[i] != null) {
                actions[i].run();
            }
            firstInRow = false;
        }
    }

    @FunctionalInterface
    public interface MaterialSetter {
        void set(String material);
    }

    @FunctionalInterface
    public interface MaterialMixSetter {
        void set(MaterialMix material);
    }

    public static void renderBlockMaterialPicker(
            RoadUiContext ctx,
            String buttonId,
            String label,
            String currentValue,
            MaterialSetter setter,
            boolean pushHistoryOnChange) {
        renderBlockMaterialPicker(
            ctx,
            buttonId,
            label,
            currentValue,
            setter,
            pushHistoryOnChange ? () -> ctx.networkManager().pushHistory() : null);
    }

    public static void renderBlockMaterialPicker(
            RoadUiContext ctx,
            String buttonId,
            String label,
            String currentValue,
            MaterialSetter setter,
            Runnable beforeChange) {
        textWrappedColored(PluginUiColors.HINT_GRAY, label);
        String displayName = RoadMaterialUtils.getDisplayName(currentValue);
        float swatchGap = 5f;
        float buttonWidth = UIUtils.materialPickerButtonWidth(swatchGap, 0f);
        renderMaterialSwatch(currentValue, ImGui.getFrameHeight());
        ImGui.sameLine(0f, swatchGap);
        if (ImGui.button(displayName + buttonId, buttonWidth, 0)) {
            UIUtils.openBlockPicker(currentValue, blockId -> {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                setter.set(blockId);
            });
        }
        if (ImGui.isItemHovered()) {
            String hint = PlotI18n.tr("plugin.road.select_block_hint");
            String tip = (currentValue != null && !currentValue.isBlank())
                ? currentValue + "\n" + hint
                : hint;
            UIUtils.setTooltip(tip);
        }
    }

    public static void renderMaterialSwatch(String blockId, float frameHeight) {
        int argb = com.plot.core.material.BlockColorRegistry.colorFor(blockId);
        int abgr = ((argb >>> 24) << 24)
            | ((argb & 0xFF) << 16)
            | (((argb >> 8) & 0xFF) << 8)
            | ((argb >> 16) & 0xFF);
        imgui.ImVec2 sp = ImGui.getCursorScreenPos();
        float size = Math.max(12f, frameHeight);
        ImGui.getWindowDrawList().addRectFilled(sp.x, sp.y, sp.x + size, sp.y + size, abgr, 2f);
        ImGui.getWindowDrawList().addRect(sp.x, sp.y, sp.x + size, sp.y + size, 0x88FFFFFF, 2f);
        ImGui.dummy(size, size);
    }

    public static void renderMaterialMixPicker(
            RoadUiContext ctx,
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMixSetter setter,
            boolean pushHistoryOnChange) {
        renderMaterialMixPicker(
            ctx,
            buttonId,
            label,
            currentValue,
            setter,
            pushHistoryOnChange ? () -> ctx.networkManager().pushHistory() : null);
    }

    public static void renderMaterialMixPicker(
            RoadUiContext ctx,
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMixSetter setter,
            Runnable beforeChange) {
        renderMaterialMixPicker(ctx, buttonId, label, currentValue, setter, beforeChange, null);
    }

    public static void renderMaterialMixPicker(
            RoadUiContext ctx,
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMixSetter setter,
            Runnable beforeChange,
            Runnable inlineAfterButton) {
        MaterialMix defaultMix = MaterialMix.single(RoadMaterialUtils.DEFAULT_ROAD_BLOCK);
        UIUtils.renderMaterialMixPicker(
            buttonId,
            label,
            currentValue,
            defaultMix,
            setter::set,
            beforeChange,
            null,
            inlineAfterButton);
    }

    public static void openBlockPicker(String currentBlockId, Consumer<String> onSelected) {
        UIUtils.openBlockPicker(currentBlockId, onSelected);
    }

    public static void renderEngineeringTooltip(String i18nKey) {
        UIUtils.renderEngineeringTooltip(i18nKey);
    }

    public static void renderRoadVisibilityWarning(RoadUiContext ctx) {
        String message = ctx.previewManager().formatVisibilityWarning();
        if (!message.isBlank()) {
            textWrappedColored(PluginUiColors.WARNING, message);
        }
    }

    /** 字段处于继承默认态时在控件下方显示灰色提示。 */
    public static void renderInheritanceHint(boolean inherited, String inheritedLabel) {
        if (!inherited || inheritedLabel == null || inheritedLabel.isBlank()) {
            return;
        }
        textWrappedColored(PluginUiColors.HINT_GRAY, inheritedLabel);
    }

    /**
     * 继承态显示灰色提示；覆盖态在当前控件同一行右侧显示与按钮等高的「恢复继承」。
     */
    public static void renderInlineOverrideReset(
            boolean inherited,
            String inheritedLabel,
            String resetId,
            Runnable onReset) {
        if (inherited) {
            renderInheritanceHint(true, inheritedLabel);
            return;
        }
        String resetLabel = PlotI18n.tr("plugin.road.reset_to_inherit");
        float btnW = ImGui.calcTextSize(resetLabel).x + ImGui.getStyle().getFramePaddingX() * 2f;
        float rightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        if (ImGui.getItemRectMaxX() + ImGui.getStyle().getItemSpacingX() + btnW <= rightEdge) {
            ImGui.sameLine();
        }
        if (ImGui.button(resetLabel + "##" + resetId)) {
            if (onReset != null) {
                onReset.run();
            }
        }
    }

    /**
     * 继承态显示灰色提示；覆盖态显示「恢复继承」小按钮。
     */
    public static void renderOverrideFooter(
            boolean inherited,
            String inheritedLabel,
            String resetId,
            Runnable onReset) {
        if (inherited) {
            renderInheritanceHint(true, inheritedLabel);
            return;
        }
        if (ImGui.smallButton(PlotI18n.tr("plugin.road.reset_to_inherit") + "##" + resetId)) {
            if (onReset != null) {
                onReset.run();
            }
        }
    }

    /**
     * Deferred modal popup: {@code openRequest} only triggers {@link ImGui#openPopup} once;
     * ImGui keeps the modal open until the user closes it.
     * <p>
     * 出现时强制最小宽度：{@code AlwaysAutoResize} 搭配 {@code textWrapped} 时，
     * 首帧可用宽度≈0 会把中文逐字折成竖条窄窗。
     *
     * @return true when the modal is visible this frame (caller must {@link ImGui#endPopup()})
     */
    public static boolean beginDeferredPopupModal(
            String popupId,
            boolean openRequest,
            Runnable onOpenRequested) {
        return beginDeferredPopupModal(
            popupId, openRequest, onOpenRequested, DEFERRED_MODAL_MIN_WIDTH, Float.MAX_VALUE);
    }

    /**
     * 同 {@link #beginDeferredPopupModal(String, boolean, Runnable)}，但锁死水平宽度、高度仍可自动增高。
     * 适合「宽度刚好放下按钮行、正文按宽换行」的确认框。
     */
    public static boolean beginDeferredPopupModalFixedWidth(
            String popupId,
            boolean openRequest,
            Runnable onOpenRequested,
            float width) {
        float w = Math.max(1f, width);
        return beginDeferredPopupModal(popupId, openRequest, onOpenRequested, w, w);
    }

    public static boolean beginDeferredPopupModal(
            String popupId,
            boolean openRequest,
            Runnable onOpenRequested,
            float minWidth,
            float maxWidth) {
        if (openRequest) {
            ImGui.openPopup(popupId);
            if (onOpenRequested != null) {
                onOpenRequested.run();
            }
        }
        float minW = Math.max(1f, minWidth);
        float maxW = Math.max(minW, maxWidth);
        ImGui.setNextWindowSize(minW, 0f, ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(minW, 0f, maxW, Float.MAX_VALUE);
        float cx = ImGui.getIO().getDisplaySizeX() * 0.5f;
        float cy = ImGui.getIO().getDisplaySizeY() * 0.5f;
        ImGui.setNextWindowPos(cx, cy, ImGuiCond.Appearing, 0.5f, 0.5f);
        return ImGui.beginPopupModal(popupId, ImGuiWindowFlags.AlwaysAutoResize);
    }

    /** 确认类弹窗最小宽度，避免 AlwaysAutoResize 首帧折成竖条。 */
    private static final float DEFERRED_MODAL_MIN_WIDTH = 420f;
}
