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

    /** 重置编辑面板表单列宽（内容区宽度、字号或语言变化时重算）。 */
    public static void beginFormPanel() {
        float contentWidth = ImGui.getWindowContentRegionMaxX() - ImGui.getWindowContentRegionMinX();
        float fontSize = ImGui.getFontSize();
        String sampleLabel = PlotI18n.tr(FORM_RIGHT_LABEL_KEYS[0]);
        if (formRightLabelWidth >= 0f
                && Math.abs(contentWidth - cachedContentRegionWidth) <= 0.5f
                && Math.abs(fontSize - cachedFontSize) <= 0.1f
                && sampleLabel.equals(cachedSampleLabel)) {
            return;
        }
        cachedContentRegionWidth = contentWidth;
        cachedFontSize = fontSize;
        cachedSampleLabel = sampleLabel;
        formRightLabelWidth = -1f;
    }

    public static void textColoredWrapped(int color, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
        ImGui.pushTextWrapPos(0f);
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

    public static void textWrappedSafe(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ImGui.pushTextWrapPos(0f);
        ImGui.textUnformatted(text);
        ImGui.popTextWrapPos();
    }

    public static int[] worldHeightRange(BuildingUiContext ctx) {
        net.minecraft.world.World world = ctx != null ? ctx.getClientWorld() : null;
        return world != null
            ? new int[] {world.getBottomY(), world.getBottomY() + world.getHeight() - 1}
            : new int[] {-64, 319};
    }

    public static boolean comboWithRightLabel(String id, String labelKey, ImInt index, String[] items) {
        ensureFormColumns();
        setNextFormInputWidth();
        boolean changed = ImGui.combo(id, index, items);
        ImGui.sameLine(formRightLabelStartX());
        ImGui.alignTextToFramePadding();
        ImGui.textUnformatted(PlotI18n.tr(labelKey));
        return changed;
    }

    public static void setNextFormInputWidth() {
        ImGui.setNextItemWidth(formInputWidth());
    }

    private static float formRightLabelWidth = -1f;
    private static float cachedContentRegionWidth = -1f;
    private static float cachedFontSize = -1f;
    private static String cachedSampleLabel = "";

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
        float avail = ImGui.getContentRegionAvailX();
        float maxByRightLabel = avail - formRightLabelWidth;
        return Math.max(72f, Math.min(avail, maxByRightLabel));
    }

    private static float formRightLabelStartX() {
        ensureFormColumns();
        return ImGui.getCursorStartPosX() + formInputWidth() + ImGui.getStyle().getItemInnerSpacingX();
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
        boolean hasAccentMaterial = mix.getAccentMaterial() != null && !mix.getAccentMaterial().isBlank();
        if (hasAccentMaterial) {
            displayName += " + " + UIUtils.getBlockDisplayName(mix.getAccentMaterial());
        }
        ImGui.textUnformatted(label);
        drawBlockSwatch(mix.getPrimaryMaterial(), mix.getAccentMaterial());
        ImGui.sameLine(0f, 4f);
        float btnWidth = Math.max(1f, ImGui.getContentRegionAvailX());
        if (ImGui.button(displayName + "##" + label, btnWidth, 0f)) {
            List<String> initial = new java.util.ArrayList<>();
            if (mix.getPrimaryMaterial() != null && !mix.getPrimaryMaterial().isBlank()) {
                initial.add(mix.getPrimaryMaterial());
            }
            if (hasAccentMaterial) {
                initial.add(mix.getAccentMaterial());
            }
            UIUtils.openPalettePicker(initial, blockIds ->
                onSelected.accept(UIUtils.fromPaletteSelection(
                    blockIds,
                    mix.getAccentRatio(),
                    MaterialMix.single(BuildingFootprint.DEFAULT_WALL_MATERIAL))));
        }
        if (ImGui.isItemHovered()) {
            String tip = hasAccentMaterial
                ? mix.getPrimaryMaterial() + " + " + mix.getAccentMaterial()
                : mix.getPrimaryMaterial();
            if (tip != null && !tip.isBlank()) {
                UIUtils.setTooltip(tip);
            }
        }

        if (hasAccentMaterial) {
            UIUtils.renderAccentRatioSlider(mix, onSelected::accept, label, null);
        }
    }

    public static void renderMaterialButton(
            BuildingUiContext ctx,
            String label,
            String currentBlockId,
            Consumer<String> onSelected) {
        ImGui.textUnformatted(label);
        drawBlockSwatch(currentBlockId, null);
        ImGui.sameLine(0f, 4f);
        String display = UIUtils.getBlockDisplayName(currentBlockId);
        float btnWidth = Math.max(1f, ImGui.getContentRegionAvailX());
        if (ImGui.button(display + "##" + label, btnWidth, 0f)) {
            openBlockPicker(currentBlockId, onSelected);
        }
        if (ImGui.isItemHovered() && currentBlockId != null && !currentBlockId.isBlank()) {
            UIUtils.setTooltip(currentBlockId);
        }
    }

    private static void drawBlockSwatch(String primaryBlockId, String accentBlockId) {
        UIUtils.renderMaterialSwatch(primaryBlockId, accentBlockId);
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
        ImGui.textUnformatted(label);
        if (tooltipKey != null && !tooltipKey.isBlank() && (sliderHovered || ImGui.isItemHovered())) {
            com.plot.ui.component.UIUtils.setTooltip(PlotI18n.tr(tooltipKey));
        }
        return new SliderResult(changed, activated, deactivatedAfterEdit);
    }
}
