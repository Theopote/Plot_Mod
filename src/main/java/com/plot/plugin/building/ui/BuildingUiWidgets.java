package com.plot.plugin.building.ui;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.building.BuildingListHelper;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.List;
import java.util.function.Consumer;

/** 建筑插件共享 ImGui 控件。 */
public final class BuildingUiWidgets {
    private BuildingUiWidgets() {
    }

    public static String stableSelectableLabel(String visibleLabel, String idSuffix) {
        return visibleLabel + "##" + idSuffix;
    }

    public static void renderBuildingSelector(BuildingUiContext ctx, String labelKey) {
        if (ctx.project().getBuildingCount() == 0) {
            return;
        }
        List<BuildingFootprint> buildings = BuildingListHelper.sorted(
            ctx.project(),
            ctx.buildingSortMode(),
            ctx.currentProjection(),
            ctx.blockCountCache());
        String[] labels = buildings.stream()
            .map(BuildingFootprint::getName)
            .toArray(String[]::new);
        String[] ids = buildings.stream()
            .map(BuildingFootprint::getId)
            .toArray(String[]::new);
        String primaryId = ctx.selection().primaryId();
        int current = 0;
        for (int i = 0; i < ids.length; i++) {
            if (ids[i].equals(primaryId)) {
                current = i;
                break;
            }
        }
        ImInt buildingIndex = new ImInt(current);
        if (comboWithRightLabel("##building_selector", labelKey, buildingIndex, labels)) {
            ctx.selection().select(ids[buildingIndex.get()], false);
        }
    }

    /** 重置编辑面板表单列宽（内容区宽度变化时才重算）。 */
    public static void beginFormPanel() {
        float contentWidth = ImGui.getWindowContentRegionMaxX() - ImGui.getWindowContentRegionMinX();
        if (formRightLabelWidth >= 0f && Math.abs(contentWidth - cachedContentRegionWidth) <= 0.5f) {
            return;
        }
        cachedContentRegionWidth = contentWidth;
        formRightLabelWidth = -1f;
    }

    public static boolean comboWithRightLabel(String id, String labelKey, ImInt index, String[] items) {
        ensureFormColumns();
        setNextFormInputWidth();
        boolean changed = ImGui.combo(id, index, items);
        ImGui.sameLine(formRightLabelStartX());
        ImGui.alignTextToFramePadding();
        ImGui.text(PlotI18n.tr(labelKey));
        return changed;
    }

    public static void setNextFormInputWidth() {
        ImGui.setNextItemWidth(formInputWidth());
    }

    private static float formRightLabelWidth = -1f;
    private static float cachedContentRegionWidth = -1f;

    private static final String[] FORM_RIGHT_LABEL_KEYS = {
        "plugin.building.building_name",
        "plugin.building.roof_type",
        "plugin.building.label.floors",
        "plugin.building.label.floor_height",
        "plugin.building.label.wall_thickness",
        "plugin.building.label.roof_pitch",
        "plugin.building.label.roof_eaves",
        "plugin.building.label.base_elevation",
        "plugin.building.label.floor_plate_tower_start",
        "plugin.building.label.floor_plate_inset",
        "plugin.building.label.window_width",
        "plugin.building.label.window_pier_width",
        "plugin.building.label.window_height",
        "plugin.building.label.window_sill",
        "plugin.building.label.window_balcony_depth",
        "plugin.building.label.height_min_floors",
        "plugin.building.label.height_max_floors",
    };

    private static void ensureFormColumns() {
        if (formRightLabelWidth >= 0f) {
            return;
        }
        float spacing = ImGui.getStyle().getItemInnerSpacingX();
        formRightLabelWidth = spacing * 2f;
        for (String key : FORM_RIGHT_LABEL_KEYS) {
            formRightLabelWidth = Math.max(
                formRightLabelWidth,
                ImGui.calcTextSize(PlotI18n.tr(key)).x + spacing * 2f);
        }
    }

    private static float formInputWidth() {
        ensureFormColumns();
        float inputEndX = ImGui.getWindowContentRegionMaxX() - formRightLabelWidth;
        return Math.max(80f, inputEndX - ImGui.getCursorStartPosX());
    }

    private static float formRightLabelStartX() {
        ensureFormColumns();
        return formInputWidth() + ImGui.getStyle().getItemInnerSpacingX();
    }

    public static void renderMaterialMixButton(
            BuildingUiContext ctx,
            String label,
            MaterialMix currentMix,
            Consumer<MaterialMix> onSelected) {
        MaterialMix mix = currentMix != null
            ? currentMix
            : MaterialMix.single(BuildingFootprint.DEFAULT_WALL_MATERIAL);
        String displayName = UIUtils.getBlockDisplayName(mix.getPrimaryMaterial());
        if (mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank()) {
            displayName += " + " + UIUtils.getBlockDisplayName(mix.getAccentMaterial());
        }
        ImGui.text(label);
        ImGui.sameLine();
        drawBlockSwatch(mix.getPrimaryMaterial(), mix.getAccentMaterial());
        ImGui.sameLine(0f, 4f);
        if (ImGui.button(displayName + "##" + label, 0, 0)) {
            List<String> initial = new java.util.ArrayList<>();
            if (mix.getPrimaryMaterial() != null && !mix.getPrimaryMaterial().isBlank()) {
                initial.add(mix.getPrimaryMaterial());
            }
            if (mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank()) {
                initial.add(mix.getAccentMaterial());
            }
            UIUtils.openPalettePicker(initial, blockIds ->
                onSelected.accept(UIUtils.fromPaletteSelection(
                    blockIds,
                    mix.getAccentRatio(),
                    MaterialMix.single(BuildingFootprint.DEFAULT_WALL_MATERIAL))));
        }

        boolean hasAccentMaterial = mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank();
        if (hasAccentMaterial) {
            UIUtils.renderAccentRatioSlider(mix, onSelected::accept, label, null);
        }
    }

    public static void renderMaterialButton(
            BuildingUiContext ctx,
            String label,
            String currentBlockId,
            Consumer<String> onSelected) {
        ImGui.text(label);
        ImGui.sameLine();
        drawBlockSwatch(currentBlockId, null);
        ImGui.sameLine(0f, 4f);
        String display = UIUtils.getBlockDisplayName(currentBlockId);
        if (ImGui.button(display + "##" + label, 0, 0)) {
            openBlockPicker(currentBlockId, onSelected);
        }
    }

    private static void drawBlockSwatch(String primaryBlockId, String accentBlockId) {
        float size = Math.max(12f, ImGui.getFrameHeight() - 4f);
        imgui.ImVec2 pos = ImGui.getCursorScreenPos();
        float y = pos.y + 2f;
        imgui.ImDrawList draw = ImGui.getWindowDrawList();
        int primaryAbgr = argbToAbgr(com.plot.core.material.BlockColorRegistry.colorFor(primaryBlockId));
        if (accentBlockId != null && !accentBlockId.isBlank()) {
            int accentAbgr = argbToAbgr(com.plot.core.material.BlockColorRegistry.colorFor(accentBlockId));
            draw.addRectFilled(pos.x, y, pos.x + size * 0.55f, y + size, primaryAbgr, 2f);
            draw.addRectFilled(pos.x + size * 0.55f, y, pos.x + size, y + size, accentAbgr, 2f);
        } else {
            draw.addRectFilled(pos.x, y, pos.x + size, y + size, primaryAbgr, 2f);
        }
        draw.addRect(pos.x, y, pos.x + size, y + size, 0x99CCCCCC, 2f, 0, 1f);
        ImGui.dummy(size, size + 4f);
    }

    private static int argbToAbgr(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    public static void openBlockPicker(String currentBlockId, Consumer<String> onSelected) {
        UIUtils.openBlockPicker(currentBlockId, onSelected);
    }

    /** ImGui 滑条数值格式（勿经 {@link PlotI18n}，避免 % 占位符被 MC 翻译层消费）。 */
    public enum SliderValueFormat {
        INT,
        GRID,
        ROOF_PITCH,
        ELEVATION_Y
    }

    static String sliderValueFormat(SliderValueFormat format) {
        return switch (format) {
            case INT -> "%d";
            case GRID -> "%d " + escapePrintfLiteral(PlotI18n.tr("plugin.building.unit.grid"));
            case ROOF_PITCH -> "%d:1";
            case ELEVATION_Y -> "Y=%d";
        };
    }

    private static String escapePrintfLiteral(String text) {
        return text.replace("%", "%%");
    }

    /** 右侧标签整数滑条交互结果：在滑条本体上采样激活/结束编辑状态，避免被右侧静态文本覆盖 LastItem。 */
    public record SliderResult(boolean changed, boolean activated, boolean deactivatedAfterEdit) {
    }

    /**
     * 整数滑条：数值与单位显示在滑条上，参数名称在滑条右侧。
     */
    public static boolean sliderIntWithRightLabel(
            String id,
            int[] value,
            int min,
            int max,
            String labelKey,
            SliderValueFormat valueFormat) {
        return sliderIntWithRightLabelResult(id, value, min, max, labelKey, valueFormat, null).changed();
    }

    /**
     * 整数滑条（完整交互态）：滑条与右侧标签任一悬停均显示工程提示，
     * 并返回滑条本体的 {@code changed / activated / deactivatedAfterEdit}。
     */
    public static SliderResult sliderIntWithRightLabelResult(
            String id,
            int[] value,
            int min,
            int max,
            String labelKey,
            SliderValueFormat valueFormat,
            String tooltipKey) {
        String label = PlotI18n.tr(labelKey);
        ensureFormColumns();
        setNextFormInputWidth();
        boolean changed = ImGui.sliderInt(id, value, min, max, sliderValueFormat(valueFormat));
        boolean activated = ImGui.isItemActivated();
        boolean deactivatedAfterEdit = ImGui.isItemDeactivatedAfterEdit();
        boolean sliderHovered = ImGui.isItemHovered();
        ImGui.sameLine(formRightLabelStartX());
        ImGui.alignTextToFramePadding();
        ImGui.text(label);
        if (tooltipKey != null && !tooltipKey.isBlank() && (sliderHovered || ImGui.isItemHovered())) {
            com.plot.ui.component.UIUtils.setTooltip(PlotI18n.tr(tooltipKey));
        }
        return new SliderResult(changed, activated, deactivatedAfterEdit);
    }
}
