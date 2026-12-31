package com.plot.ui.component;

import imgui.ImGui;
import imgui.flag.*;
import imgui.type.ImString;
import com.plot.core.material.MaterialMix;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.theme.UITheme;
import com.plot.ui.dialog.BlockConfigDialog.BlockConfigManager;
import com.plot.ui.screen.BlockConfigNativeScreen;
import com.plot.ui.screen.PlotScreen;
import com.plot.ui.screen.PlotScreenState;
import com.plot.utils.PlotI18n;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import com.plot.utils.ImGuiUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.plot.ui.theme.ThemeManager;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * UI 工具类，提供通用的 UI 相关方法
 */
public class UIUtils {
    private static final int BUTTON_HEIGHT = 24;
    private static final int BUTTON_PADDING = 4;

    /**
     * 悬停提示最大宽度（相对字号）。过长文案在此宽度内自动换行，避免横贯半个视口。
     */
    public static final float TOOLTIP_WRAP_WIDTH_EM = 28f;

    private static final Logger LOGGER = LoggerFactory.getLogger(UIUtils.class);
    


    /**
     * 创建分隔符
     */
    public static void separator() {
        ImGui.dummy(BUTTON_PADDING, 0);
        ImGui.separator();
        ImGui.dummy(BUTTON_PADDING, 0);
    }

    /**
     * 创建带标签的图标按钮
     * @param icon 图标
     * @param label 标签文本
     * @param selected 是否选中状态
     * @return 是否点击
     */
    public static boolean iconButton(String icon, String label, boolean selected) {
        UITheme.ThemeColors theme = ThemeManager.getInstance().getCurrentTheme();
        if (selected) {
            ImGui.pushStyleColor(ImGuiCol.Button, theme.buttonSelected);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, theme.buttonSelectedHovered);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, theme.buttonSelectedActive);
            ImGui.pushStyleColor(ImGuiCol.Text, theme.selectedText);
        }

        try {
            float width = ImGui.getWindowContentRegionMaxX() - ImGui.getCursorPosX() - 60;
            return ImGui.button(icon + " " + label, width, BUTTON_HEIGHT);
        } finally {
            if (selected) {
                ImGui.popStyleColor(4);
            }
        }
    }

    /**
     * 创建可选择的卡片
     * @param label 卡片标签
     * @param selected 是否选中
     * @param width 卡片宽度
     * @param height 卡片高度
     * @return 是否点击
     */
    public static boolean selectableCard(String label, boolean selected, float width, float height) {
        UITheme.ThemeColors theme = ThemeManager.getInstance().getCurrentTheme();
        ImGui.pushStyleColor(ImGuiCol.ChildBg, selected ? theme.buttonSelected : theme.childBackground);
        ImGui.pushStyleColor(ImGuiCol.Text, selected ? theme.selectedText : theme.text);
        ImGui.pushStyleColor(ImGuiCol.Border, selected ? theme.buttonActiveBorder : theme.border);
        try {
            ImGui.beginChild("##" + label, width, height, true);

            float textWidth = ImGui.calcTextSize(label).x;
            float textX = (width - textWidth) * 0.5f;
            float textY = (height - ImGui.getTextLineHeight()) * 0.5f;
            ImGui.setCursorPos(textX, textY);
            ImGui.text(label);

            return ImGui.isWindowHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Left);
        } finally {
            ImGui.endChild();
            ImGui.popStyleColor(3);
        }
    }

    /**
     * 创建图片按钮（基础方法）
     * @param icon 图标
     * @param tooltip 提示文本
     * @param width 按钮宽度
     * @param height 按钮高度
     * @param isSelected 是否选中状态
     * @param rounded 是否使用圆角
     * @return 是否点击
     */
    public static boolean imageButton(Identifier icon, String tooltip, float width, float height, boolean isSelected, boolean rounded) {
        boolean clicked = false;
        int styleVarCount = 0;
        int styleColorCount = 0;
        
        try {
            UITheme.ThemeColors currentTheme = ThemeManager.getInstance().getCurrentTheme();
            
            // 根据按钮状态设置边框和背景颜色
            int borderColor;
            int buttonColor;
            int hoveredColor;
            int activeColor;
            
            if (isSelected) {
                borderColor = currentTheme.buttonActiveBorder;
                buttonColor = currentTheme.buttonSelected;
                hoveredColor = currentTheme.buttonSelectedHovered;
                activeColor = currentTheme.buttonSelectedActive;
            } else {
                borderColor = currentTheme.buttonBorder;
                buttonColor = currentTheme.buttonNormal;
                hoveredColor = currentTheme.buttonHovered;
                activeColor = currentTheme.buttonActive;
            }
            
            // 设置按钮样式
            ImGui.pushStyleColor(ImGuiCol.Border, borderColor);
            styleColorCount++;
            ImGui.pushStyleColor(ImGuiCol.Button, buttonColor);
            styleColorCount++;
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, hoveredColor);
            styleColorCount++;
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, activeColor);
            styleColorCount++;
            
            // 设置按钮样式
            // PNG 图标按钮不保留内边距，保证图标铺满按钮可用区域
            ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 0, 0);
            styleVarCount++;
            ImGui.pushStyleVar(ImGuiStyleVar.FrameRounding, rounded ? currentTheme.toolbarControlRounding : 0);
            styleVarCount++;
            
            // 获取纹理ID并渲染按钮；PushID 避免同纹理按钮 ID 冲突导致点击无效
            int textureId = ImGuiUtils.getTextureId(icon);
            ImGui.pushID(icon != null ? icon.toString() : "image_button");
            try {
                if (ImGui.imageButton(textureId, width, height, 0, 0, 1, 1)) {
                    clicked = true;
                }
            } finally {
                ImGui.popID();
            }
            
            // 悬停提示：走统一换行提示，避免 setTooltip 的 printf 路径（名称中含 % 时会破坏 ImGui 状态）
            if (ImGui.isItemHovered() && tooltip != null && !tooltip.isEmpty()) {
                setTooltip(tooltip);
            }
            
        } catch (Exception e) {
            LOGGER.error("Error rendering image button for {}: {}", icon, e.getMessage());
        } finally {
            // 安全地弹出样式，使用实际计数避免栈不平衡
            if (styleVarCount > 0) {
                ImGui.popStyleVar(styleVarCount);
            }
            if (styleColorCount > 0) {
                ImGui.popStyleColor(styleColorCount);
            }
        }
        
        return clicked;
    }

    /**
     * 创建图片按钮（方形按钮）
     * @param icon 图标
     * @param tooltip 提示文本
     * @param size 按钮大小
     * @param isSelected 是否选中状态
     * @return 是否点击
     */
    public static boolean imageButton(Identifier icon, String tooltip, float size, boolean isSelected) {
        return imageButton(icon, tooltip, size, size, isSelected, true);  // 默认使用圆角
    }

    /**
     * 创建无内边距图片按钮（用于工具选项面板中的PNG按钮）
     * @param textureId 纹理ID
     * @param width 按钮宽度
     * @param height 按钮高度
     * @return 是否点击
     */
    public static boolean imageButtonNoPadding(int textureId, float width, float height) {
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 0, 0);
        try {
            return ImGui.imageButton(textureId, width, height);
        } finally {
            ImGui.popStyleVar();
        }
    }

    /**
     * 渲染带图标的输入框
     * @param id 输入框ID
     * @param icon 图标字符串
     * @param hint 提示文字
     * @param text ImString对象，用于存储输入的文本
     * @return 如果文本发生改变则返回true
     */
    public static boolean iconInput(String id, String icon, String hint, ImString text) {
        boolean changed;
        float iconWidth = ImGui.calcTextSize(icon).x;
        float spacing = 4.0f;  // 图标和输入框之间的间距
        
        // 开始一个组，这样图标和输入框会在同一行
        ImGui.beginGroup();
        
        // 渲染图标
        ImGui.textDisabled(icon);
        
        // 将输入框放在图标旁边
        ImGui.sameLine(0, spacing);
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX() - iconWidth - spacing);
        
        // 渲染输入框
        changed = ImGui.inputText(id, text);
        
        // 如果输入框为空，显示提示文字
        if (text.get().isEmpty() && !ImGui.isItemActive()) {
            float cursorPosY = ImGui.getCursorPosY();
            ImGui.setCursorPos(ImGui.getCursorPosX() - ImGui.getContentRegionAvailX() + iconWidth + spacing + 4, cursorPosY - ImGui.getFrameHeight());
            ImGui.textDisabled(hint);
        }
        
        ImGui.endGroup();
        
        return changed;
    }

    /**
     * 统一悬停提示：限制最大宽度并自动换行。替代 {@link ImGui#setTooltip(String)}，
     * 且使用 textUnformatted，避免文案中的 {@code %} 走 printf 破坏 ImGui 状态。
     */
    public static void setTooltip(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        pushTooltipStyle();
        try {
            ImGui.beginTooltip();
            try {
                pushTooltipTextWrap();
                try {
                    ImGui.textUnformatted(text);
                } finally {
                    popTooltipTextWrap();
                }
            } finally {
                ImGui.endTooltip();
            }
        } finally {
            popTooltipStyle();
        }
    }

    public static void pushTooltipStyle() {
        UITheme.ThemeColors theme = ThemeManager.getInstance().getCurrentTheme();
        ImGui.pushStyleColor(ImGuiCol.PopupBg, theme.tooltipBackground);
        ImGui.pushStyleColor(ImGuiCol.Text, theme.tooltipText);
        ImGui.pushStyleColor(ImGuiCol.Border, theme.tooltipBorder);
    }

    public static void popTooltipStyle() {
        ImGui.popStyleColor(3);
    }

    /** 自定义 {@link ImGui#beginTooltip()} 内容时推入统一换行宽度；须与 {@link #popTooltipTextWrap()} 成对。 */
    public static void pushTooltipTextWrap() {
        ImGui.pushTextWrapPos(ImGui.getFontSize() * TOOLTIP_WRAP_WIDTH_EM);
    }

    public static void popTooltipTextWrap() {
        ImGui.popTextWrapPos();
    }

    public static void renderEngineeringTooltip(String i18nKey) {
        if (ImGui.isItemHovered()) {
            setTooltip(PlotI18n.tr(i18nKey));
        }
    }

    public static void openBlockPicker(String currentBlockId, Consumer<String> onSelected) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            LOGGER.warn("MinecraftClient unavailable, cannot open block picker");
            return;
        }
        client.execute(() -> {
            if (client.currentScreen instanceof PlotScreen) {
                PlotScreenState.markSwitchingToPlotSubScreen();
            }
            client.setScreen(BlockConfigNativeScreen.forSingleSelection(
                client.currentScreen, currentBlockId, onSelected));
        });
    }

    @FunctionalInterface
    public interface MaterialMixSetter {
        void set(MaterialMix material);
    }

    /**
     * Tracks ImGui edit lifecycle so history can be captured on first value change instead of focus.
     */
    @FunctionalInterface
    public interface EditHistoryTracker {
        void track(boolean activated, boolean changed, boolean deactivatedAfterEdit);
    }

    public static void renderMaterialMixPicker(
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMix defaultMix,
            MaterialMixSetter setter,
            Runnable pushHistoryOnChange) {
        renderMaterialMixPicker(
            buttonId,
            label,
            currentValue,
            defaultMix,
            setter,
            pushHistoryOnChange,
            null);
    }

    public static void renderMaterialMixPicker(
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMix defaultMix,
            MaterialMixSetter setter,
            Runnable pushHistoryOnChange,
            EditHistoryTracker accentHistoryTracker) {
        renderMaterialMixPicker(
            buttonId,
            label,
            currentValue,
            defaultMix,
            setter,
            pushHistoryOnChange,
            accentHistoryTracker,
            null);
    }

    public static void renderMaterialMixPicker(
            String buttonId,
            String label,
            MaterialMix currentValue,
            MaterialMix defaultMix,
            MaterialMixSetter setter,
            Runnable pushHistoryOnChange,
            EditHistoryTracker accentHistoryTracker,
            Runnable inlineAfterButton) {
        MaterialMix mix = currentValue != null ? currentValue : defaultMix;
        ImGui.pushID(buttonId);
        ImGui.textColored(PluginUiColors.HINT_GRAY, label);
        renderMaterialMixPickerButton(mix, defaultMix, setter, pushHistoryOnChange, inlineAfterButton);
        boolean hasAccentMaterial = mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank();
        if (hasAccentMaterial) {
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.material.accent_ratio"));
            ImGui.setNextItemWidth(Math.max(120f, ImGui.getContentRegionAvailX() - 4f));
            renderAccentRatioSliderControl(mix, setter, "accent", pushHistoryOnChange, accentHistoryTracker);
        }
        ImGui.popID();
    }

    /**
     * 材质选择按钮（无独立标签行，供 DialogLayoutHelper 表单控件列使用）。
     */
    public static void renderMaterialMixPickerControl(
            String buttonId,
            MaterialMix currentValue,
            MaterialMix defaultMix,
            MaterialMixSetter setter,
            Runnable pushHistoryOnChange) {
        MaterialMix mix = currentValue != null ? currentValue : defaultMix;
        ImGui.pushID(buttonId);
        renderMaterialMixPickerButton(mix, defaultMix, setter, pushHistoryOnChange, null);
        ImGui.popID();
    }

    /**
     * 渲染与标准按钮等高（{@code ImGui.getFrameHeight()}）的正方形材质色块。
     */
    public static void renderMaterialSwatch(String blockId) {
        renderMaterialSwatch(blockId, null);
    }

    /**
     * 渲染与标准按钮等高的正方形材质色块；若存在点缀材质则左右双色切分。
     */
    public static void renderMaterialSwatch(String primaryBlockId, String accentBlockId) {
        float size = Math.max(12f, ImGui.getFrameHeight());
        imgui.ImVec2 pos = ImGui.getCursorScreenPos();
        imgui.ImDrawList draw = ImGui.getWindowDrawList();
        int primaryAbgr = PluginUiColors.argbToAbgr(
            com.plot.core.material.BlockColorRegistry.colorFor(primaryBlockId));
        if (accentBlockId != null && !accentBlockId.isBlank()) {
            int accentAbgr = PluginUiColors.argbToAbgr(
                com.plot.core.material.BlockColorRegistry.colorFor(accentBlockId));
            float splitX = pos.x + size * 0.55f;
            draw.addRectFilled(pos.x, pos.y, splitX, pos.y + size, primaryAbgr, 2f);
            draw.addRectFilled(splitX, pos.y, pos.x + size, pos.y + size, accentAbgr, 2f);
        } else {
            draw.addRectFilled(pos.x, pos.y, pos.x + size, pos.y + size, primaryAbgr, 2f);
        }
        draw.addRect(pos.x, pos.y, pos.x + size, pos.y + size, 0x88FFFFFF, 2f);
        ImGui.dummy(size, size);
    }

    /**
     * 计算「色块 + 材质选择按钮」组合中按钮的宽度，使组合右边缘与标准滑条（{@code ImGui.calcItemWidth()}）右边缘对齐。
     */
    public static float materialPickerButtonWidth(float swatchGap, float reserveTrailingWidth) {
        float avail = ImGui.getContentRegionAvailX();
        float itemW = ImGui.calcItemWidth();
        float targetTotal = (itemW > 40f && itemW <= avail) ? itemW : avail;
        if (reserveTrailingWidth > 0f) {
            float maxBeforeTrailing = avail - ImGui.getStyle().getItemSpacingX() - reserveTrailingWidth;
            if (maxBeforeTrailing > 40f) {
                targetTotal = Math.min(targetTotal, maxBeforeTrailing);
            }
        }
        float swatchSize = Math.max(12f, ImGui.getFrameHeight());
        return Math.max(48f, targetTotal - swatchSize - swatchGap);
    }

    private static void renderMaterialMixPickerButton(
            MaterialMix mix,
            MaterialMix defaultMix,
            MaterialMixSetter setter,
            Runnable pushHistoryOnChange,
            Runnable inlineAfterButton) {
        String displayName = getBlockDisplayName(mix.getPrimaryMaterial());
        if (mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank()) {
            displayName += " + " + getBlockDisplayName(mix.getAccentMaterial());
        }
        float swatchGap = 5f;
        float buttonW = materialPickerButtonWidth(swatchGap, 0f);
        renderMaterialSwatch(mix.getPrimaryMaterial(), mix.getAccentMaterial());
        ImGui.sameLine(0f, swatchGap);
        if (ImGui.button(displayName + "##pick", buttonW, 0)) {
            List<String> initial = new ArrayList<>();
            if (mix.getPrimaryMaterial() != null && !mix.getPrimaryMaterial().isBlank()) {
                initial.add(mix.getPrimaryMaterial());
            }
            if (mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank()) {
                initial.add(mix.getAccentMaterial());
            }
            openPalettePicker(initial, blockIds -> {
                if (pushHistoryOnChange != null) {
                    pushHistoryOnChange.run();
                }
                setter.set(fromPaletteSelection(blockIds, mix.getAccentRatio(), defaultMix));
            });
        }
        if (ImGui.isItemHovered()) {
            setTooltip(PlotI18n.tr("plugin.road.select_block_hint"));
        }
        if (inlineAfterButton != null) {
            inlineAfterButton.run();
        }
    }

    /**
     * 点缀比例滑条（无独立标签行，供表单控件列使用）。
     */
    public static boolean renderAccentRatioSliderControl(
            MaterialMix mix,
            MaterialMixSetter setter,
            String id,
            Runnable pushHistoryOnChange) {
        return renderAccentRatioSliderControl(mix, setter, id, pushHistoryOnChange, null);
    }

    public static boolean renderAccentRatioSliderControl(
            MaterialMix mix,
            MaterialMixSetter setter,
            String id,
            Runnable pushHistoryOnChange,
            EditHistoryTracker historyTracker) {
        MaterialMix current = mix;
        if (current.getAccentRatio() <= 0f) {
            MaterialMix updated = current.copy();
            updated.setAccentRatio(0.15f);
            setter.set(updated);
            current = updated;
        }

        float[] ratioPercent = {current.getAccentRatio() * 100f};
        ImGui.pushID(id);
        boolean ratioChanged = ImGui.sliderFloat("##accent_ratio", ratioPercent, 0f, 50f, "%.0f%%");
        if (historyTracker != null) {
            historyTracker.track(
                ImGui.isItemActivated(),
                ratioChanged,
                ImGui.isItemDeactivatedAfterEdit());
        } else if (ImGui.isItemActivated() && pushHistoryOnChange != null) {
            pushHistoryOnChange.run();
        }
        if (ratioChanged) {
            MaterialMix updated = current.copy();
            updated.setAccentRatio(ratioPercent[0] / 100f);
            setter.set(updated);
        }
        ImGui.popID();
        return ratioChanged;
    }

    /**
     * 点缀比例滑条（0–50%）。
     */
    public static void renderAccentRatioSlider(
            MaterialMix mix,
            MaterialMixSetter setter,
            String id,
            Runnable onActivated) {
        ImGui.pushID(id);
        ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.material.accent_ratio"));
        ImGui.setNextItemWidth(Math.max(120f, ImGui.getContentRegionAvailX() - 4f));
        renderAccentRatioSliderControl(mix, setter, "slider", onActivated);
        ImGui.popID();
    }

    public static MaterialMix fromPaletteSelection(
            List<String> blockIds,
            float existingRatio,
            MaterialMix defaultMix) {
        MaterialMix fallback = defaultMix != null ? defaultMix : MaterialMix.single("minecraft:stone");
        if (blockIds == null || blockIds.isEmpty()) {
            return fallback.copy();
        }
        if (blockIds.size() == 1) {
            return MaterialMix.single(blockIds.getFirst());
        }
        float ratio = existingRatio > 0f ? existingRatio : 0.15f;
        return new MaterialMix(blockIds.get(0), blockIds.get(1), ratio);
    }

    public static void openPalettePicker(List<String> initialBlockIds, Consumer<List<String>> onConfirm) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return;
        }
        client.execute(() -> {
            if (client.currentScreen instanceof PlotScreen) {
                PlotScreenState.markSwitchingToPlotSubScreen();
            }
            BlockConfigManager.getInstance().setPaletteFromBlockIds(initialBlockIds);
            client.setScreen(BlockConfigNativeScreen.forPaletteSelection(
                client.currentScreen, initialBlockIds, onConfirm));
        });
    }

    public static String getBlockDisplayName(String material) {
        String blockId = material != null && !material.isBlank() ? material : "minecraft:stone";
        try {
            Block block = Registries.BLOCK.get(Identifier.of(blockId));
            String name = block.getName().getString();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return blockId;
    }
}
