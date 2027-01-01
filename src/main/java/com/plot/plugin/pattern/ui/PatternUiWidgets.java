package com.plot.plugin.pattern.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.pattern.PatternGeometryUtils;
import com.plot.plugin.pattern.model.ImagePatternConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternSource;
import com.plot.plugin.pattern.model.PatternTypeCatalog;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 图案插件共享 ImGui 控件。 */
public final class PatternUiWidgets {
    private static final PatternPendingEdit PENDING_EDIT = new PatternPendingEdit();

    private PatternUiWidgets() {
    }

    public static float wrapPos() {
        return ImGui.getCursorPosX() + ImGui.getContentRegionAvailX();
    }

    public static String stableSelectableLabel(String visibleLabel, String idSuffix) {
        return visibleLabel + "##" + idSuffix;
    }

    /** 安全换行带色文本（走 textUnformatted，避免 % 触发 printf 崩溃）。 */
    public static void textColoredWrapped(int color, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
        try {
            float avail = ImGui.getContentRegionAvailX();
            if (avail >= 8f) {
                ImGui.pushTextWrapPos(ImGui.getCursorPosX() + avail);
                try {
                    ImGui.textUnformatted(text);
                } finally {
                    ImGui.popTextWrapPos();
                }
            } else {
                ImGui.textUnformatted(text);
            }
        } finally {
            ImGui.popStyleColor();
        }
    }

    /** 安全单行带色文本（不换行、不走 printf，适合 sameLine 场景）。 */
    public static void textColoredSafe(int color, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
        try {
            ImGui.textUnformatted(text);
        } finally {
            ImGui.popStyleColor();
        }
    }

    /** 标签置顶 + 全宽下拉框，避免窄侧栏下右侧标签被挤出裁切。 */
    public static boolean labeledCombo(String label, String hiddenId, ImInt index, String[] items) {
        if (label != null && !label.isEmpty()) {
            ImGui.textUnformatted(label);
        }
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        return ImGui.combo("##" + hiddenId, index, items);
    }

    /** 标签置顶 + 全宽 beginCombo。 */
    public static boolean labeledBeginCombo(String label, String hiddenId, String previewValue) {
        if (label != null && !label.isEmpty()) {
            ImGui.textUnformatted(label);
        }
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        return ImGui.beginCombo("##" + hiddenId, previewValue);
    }

    public static void renderSelectionSummary(PatternUiContext ctx) {
        if (ctx.selection().isEmpty()) {
            textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.pattern.selection_empty"));
            return;
        }
        ImGui.textUnformatted(PlotI18n.tr(
            "plugin.pattern.selection_summary",
            ctx.selection().size(),
            ctx.selection().totalBlockCount(ctx.project(), ctx.currentProjection())));
        PatternFootprint primary = ctx.selection().primary(ctx.project());
        if (primary != null && ctx.selection().size() > 1) {
            textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                "plugin.pattern.selection_primary", primary.getName()));
        }
    }

    public static void renderFootprintSelector(PatternUiContext ctx) {
        if (ctx.project().getFootprintCount() == 0) {
            return;
        }
        ensurePrimaryFootprintSelected(ctx);
        List<PatternFootprint> footprints = new ArrayList<>(ctx.project().getFootprints().values());
        String[] labels = footprints.stream().map(PatternFootprint::getName).toArray(String[]::new);
        String[] ids = footprints.stream().map(PatternFootprint::getId).toArray(String[]::new);
        String primaryId = ctx.selection().primaryId();
        int current = 0;
        for (int i = 0; i < ids.length; i++) {
            if (ids[i].equals(primaryId)) {
                current = i;
                break;
            }
        }
        ImInt index = new ImInt(current);
        if (labeledCombo(PlotI18n.tr("plugin.pattern.select_footprint"), "pattern_select_fp", index, labels)) {
            ctx.selectFootprint(ids[index.get()], false);
        }
    }

    /**
     * 下拉框会默认显示第一项，但 selection 可能仍为空；与建筑插件行为对齐，自动选中首个区域。
     */
    public static void ensurePrimaryFootprintSelected(PatternUiContext ctx) {
        ctx.selection().retainExisting(ctx.project());
        if (ctx.selection().isEmpty() && ctx.project().getFootprintCount() > 0) {
            String firstId = ctx.project().getFootprints().keySet().iterator().next();
            ctx.selectFootprint(firstId, false);
        }
    }

    public static void renderMaterialList(
            PatternUiContext ctx,
            ProceduralPatternConfig pattern,
            Runnable beforeChange,
            Runnable onChanged) {
        List<String> materials = new ArrayList<>(pattern.getMaterials());
        ImGui.textUnformatted(PlotI18n.tr("plugin.pattern.materials"));
        float smallBtnW = ImGui.calcTextSize("×").x + ImGui.getStyle().getFramePaddingX() * 2f + 4f;
        for (int i = 0; i < materials.size(); i++) {
            ImGui.pushID(i);
            final int index = i;
            String material = materials.get(index);

            // 材质颜色块（与按钮等高）
            UIUtils.renderMaterialSwatch(material);
            ImGui.sameLine(0f, 5f);

            // 预留右侧 ↑ / ↓ / × 按钮宽度，避免长方块名将操作按钮挤出侧栏
            int actionCount = 1 + (index > 0 ? 1 : 0) + (index < materials.size() - 1 ? 1 : 0);
            float reserveW = actionCount * smallBtnW + actionCount * 3f;
            float matBtnW = Math.max(64f, ImGui.getContentRegionAvailX() - reserveW);
            String displayName = UIUtils.getBlockDisplayName(material);
            if (ImGui.button(displayName + "##mat", matBtnW, 0)) {
                openBlockPickerIfChanged(material, beforeChange, blockId -> {
                    materials.set(index, blockId);
                    pattern.setMaterials(materials);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                });
            }
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(displayName + " (" + material + ")");
            }
            if (index > 0) {
                ImGui.sameLine(0f, 3f);
                if (ImGui.smallButton("↑##up")) {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    java.util.Collections.swap(materials, index, index - 1);
                    pattern.setMaterials(materials);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                }
            }
            if (index < materials.size() - 1) {
                ImGui.sameLine(0f, 2f);
                if (ImGui.smallButton("↓##dn")) {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    java.util.Collections.swap(materials, index, index + 1);
                    pattern.setMaterials(materials);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                }
            }
            ImGui.sameLine(0f, 3f);
            boolean canRemove = materials.size() > 2;
            if (!canRemove) {
                ImGui.beginDisabled();
            }
            if (ImGui.smallButton("×##rm")) {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                materials.remove(index);
                pattern.setMaterials(materials);
                if (onChanged != null) {
                    onChanged.run();
                }
            }
            if (!canRemove) {
                ImGui.endDisabled();
            }
            ImGui.popID();
        }
        if (materials.size() < 6) {
            String addLabel = PlotI18n.tr("plugin.pattern.add_material");
            float addW = ImGui.calcTextSize(addLabel).x + ImGui.getStyle().getFramePaddingX() * 2f;
            boolean stackCombo = ImGui.getContentRegionAvailX() - addW - 6f < 110f;
            if (ImGui.button(addLabel, stackCombo ? ImGui.getContentRegionAvailX() : 0, 0)) {
                UIUtils.openBlockPicker(ProceduralPatternConfig.DEFAULT_MATERIAL_A, blockId -> {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    materials.add(blockId);
                    pattern.setMaterials(materials);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                });
            }
            if (!stackCombo) {
                ImGui.sameLine(0f, 6f);
            }
        }
        renderQuickPaletteSwapCombo(pattern, beforeChange, onChanged);
    }

    private record QuickPalette(String labelKey, List<String> blocks) {
    }

    private static final List<QuickPalette> QUICK_PALETTES = List.of(
        new QuickPalette("plugin.pattern.quick_palette.stone",
            List.of("minecraft:stone", "minecraft:stone_bricks", "minecraft:andesite")),
        new QuickPalette("plugin.pattern.quick_palette.deepslate",
            List.of("minecraft:polished_deepslate", "minecraft:deepslate_bricks", "minecraft:deepslate_tiles")),
        new QuickPalette("plugin.pattern.quick_palette.sandstone",
            List.of("minecraft:smooth_sandstone", "minecraft:sandstone", "minecraft:cut_sandstone")),
        new QuickPalette("plugin.pattern.quick_palette.brick",
            List.of("minecraft:bricks", "minecraft:terracotta", "minecraft:orange_terracotta")),
        new QuickPalette("plugin.pattern.quick_palette.wood",
            List.of("minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:dark_oak_planks")),
        new QuickPalette("plugin.pattern.quick_palette.prismarine",
            List.of("minecraft:prismarine", "minecraft:prismarine_bricks", "minecraft:dark_prismarine")),
        new QuickPalette("plugin.pattern.quick_palette.quartz_bw",
            List.of("minecraft:smooth_quartz", "minecraft:polished_blackstone"))
    );

    private static void renderQuickPaletteSwapCombo(
            ProceduralPatternConfig pattern,
            Runnable beforeChange,
            Runnable onChanged) {
        ImGui.setNextItemWidth(Math.max(100f, ImGui.getContentRegionAvailX()));
        if (ImGui.beginCombo("##pattern_quick_palette", PlotI18n.tr("plugin.pattern.quick_palette.title"))) {
            for (QuickPalette qp : QUICK_PALETTES) {
                if (ImGui.selectable(PlotI18n.tr(qp.labelKey()) + "##qp_" + qp.labelKey())) {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    pattern.setMaterials(qp.blocks());
                    if (onChanged != null) {
                        onChanged.run();
                    }
                }
            }
            ImGui.endCombo();
        }
    }

    public static void renderPatternTypeCombo(
            ProceduralPatternConfig pattern,
            Runnable beforeChange,
            Runnable onChanged) {
        ProceduralPatternConfig.PatternType current = pattern.getType();
        if (labeledBeginCombo(PlotI18n.tr("plugin.pattern.pattern_type"), "pattern_type_combo", patternTypeLabel(current))) {
            boolean firstGroup = true;
            for (PatternTypeCatalog.Category category : PatternTypeCatalog.categories()) {
                if (!firstGroup) {
                    ImGui.spacing();
                }
                firstGroup = false;
                ImGui.textDisabled(PlotI18n.tr(category.labelKey()));
                for (ProceduralPatternConfig.PatternType type : category.types()) {
                    boolean selected = type == current;
                    if (ImGui.selectable(
                            stableSelectableLabel(patternTypeLabel(type), type.name()),
                            selected)) {
                        if (type != current) {
                            if (beforeChange != null) {
                                beforeChange.run();
                            }
                            pattern.setType(type);
                            com.plot.plugin.pattern.model.PatternConfigSanitizer.sanitizeForType(pattern);
                            if (onChanged != null) {
                                onChanged.run();
                            }
                        }
                    }
                    if (selected) {
                        ImGui.setItemDefaultFocus();
                    }
                }
            }
            ImGui.endCombo();
        }
    }

    public static String patternTypeLabel(ProceduralPatternConfig.PatternType type) {
        return PlotI18n.tr("plugin.pattern.type." + type.name().toLowerCase());
    }

    /**
     * X/Z 双值输入：整组共享一次 Undo 快照，首次改值时 capture，X↔Z 切换不重复 push。
     */
    public static boolean renderVec2Input(
            String groupId,
            String labelX,
            String labelZ,
            Vec2d current,
            float step,
            float stepFast,
            String format,
            Runnable beforeChange,
            Consumer<Vec2d> onChanged) {
        ImFloat valueX = new ImFloat((float) current.x);
        ImFloat valueZ = new ImFloat((float) current.y);

        ImGui.pushID(groupId);
        try {
            boolean xChanged = ImGui.inputFloat(labelX, valueX, step, stepFast, format);
            boolean xActivated = ImGui.isItemActivated();
            boolean xActive = ImGui.isItemActive();

            boolean zChanged = ImGui.inputFloat(labelZ, valueZ, step, stepFast, format);
            boolean zActivated = ImGui.isItemActivated();
            boolean zActive = ImGui.isItemActive();

            PENDING_EDIT.trackVec2(
                groupId,
                xActivated,
                xChanged,
                xActive,
                zActivated,
                zChanged,
                zActive,
                beforeChange);

            boolean changed = xChanged || zChanged;
            if (changed && onChanged != null) {
                onChanged.accept(new Vec2d(valueX.get(), valueZ.get()));
            }
            return changed;
        } finally {
            ImGui.popID();
        }
    }

    public static void renderPatternCenterControl(
            PatternFootprint footprint,
            ProceduralPatternConfig pattern,
            Runnable beforeChange,
            Runnable onChanged) {
        ImBoolean useRegionCenter = new ImBoolean(pattern.getCenterOverride() == null);
        if (ImGui.checkbox(PlotI18n.tr("plugin.pattern.center_use_region"), useRegionCenter)) {
            if (beforeChange != null) {
                beforeChange.run();
            }
            if (useRegionCenter.get()) {
                pattern.setCenterOverride(null);
            } else {
                pattern.setCenterOverride(footprint.computeCentroid());
            }
            if (onChanged != null) {
                onChanged.run();
            }
        }
        if (!useRegionCenter.get()) {
            Vec2d center = pattern.getCenterOverride();
            if (center == null) {
                center = footprint.computeCentroid();
                pattern.setCenterOverride(center);
            }
            renderVec2Input(
                "pattern_center",
                PlotI18n.tr("plugin.pattern.center_x"),
                PlotI18n.tr("plugin.pattern.center_z"),
                center,
                0.5f,
                1.0f,
                "%.1f",
                beforeChange,
                updated -> {
                    pattern.setCenterOverride(updated);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                });
            if (ImGui.button(PlotI18n.tr("plugin.pattern.center_reset"), 0, 0)) {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                pattern.setCenterOverride(null);
                if (onChanged != null) {
                    onChanged.run();
                }
            }
            textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.pattern.center_hint"));
        }
    }

    public static String sourceLabel(PatternFootprint footprint) {
        if (footprint.getSource() == PatternSource.IMAGE) {
            return PlotI18n.tr("plugin.pattern.source.image");
        }
        return patternTypeLabel(footprint.getPattern().getType());
    }

    /** @return {@code true} 当内置/我的预设切换发生变化 */
    public static boolean renderPresetScopeRadio(imgui.type.ImBoolean showUserPresets) {
        boolean userScope = showUserPresets.get();
        boolean changed = false;

        if (ImGui.radioButton(PlotI18n.tr("plugin.pattern.preset_scope_builtin"), !userScope)) {
            if (userScope) {
                showUserPresets.set(false);
                changed = true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(PlotI18n.tr("plugin.pattern.preset_scope_user"), userScope)) {
            if (!userScope) {
                showUserPresets.set(true);
                changed = true;
            }
        }
        return changed;
    }

    public static boolean renderSourceRadio(
            PatternFootprint footprint,
            Runnable beforeChange,
            Runnable onChanged) {
        PatternSource current = footprint.getSource();
        boolean changed = false;

        if (ImGui.radioButton(
                PlotI18n.tr("plugin.pattern.source.procedural"),
                current == PatternSource.PROCEDURAL)) {
            if (current != PatternSource.PROCEDURAL) {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                footprint.setSource(PatternSource.PROCEDURAL);
                changed = true;
            }
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.pattern.source.procedural_hint"));
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.pattern.source.image"),
                current == PatternSource.IMAGE)) {
            if (current != PatternSource.IMAGE) {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                footprint.setSource(PatternSource.IMAGE);
                changed = true;
            }
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.pattern.source.image_hint"));
        }

        if (changed && onChanged != null) {
            onChanged.run();
        }
        return changed;
    }

    public static void renderImagePaletteList(
            ImagePatternConfig imagePattern,
            Runnable beforeChange,
            Runnable onChanged) {
        List<String> palette = new ArrayList<>(imagePattern.getPaletteBlocks());
        ImGui.textUnformatted(PlotI18n.tr("plugin.pattern.image_palette"));
        String rmLabel = PlotI18n.tr("plugin.pattern.remove_material");
        float rmW = ImGui.calcTextSize(rmLabel).x + ImGui.getStyle().getFramePaddingX() * 2f + 6f;
        for (int i = 0; i < palette.size(); i++) {
            ImGui.pushID(i);
            final int index = i;
            String blockId = palette.get(index);
            UIUtils.renderMaterialSwatch(blockId);
            ImGui.sameLine(0f, 5f);
            float matW = Math.max(64f, ImGui.getContentRegionAvailX() - rmW);
            String displayName = UIUtils.getBlockDisplayName(blockId);
            if (ImGui.button(displayName + "##palette", matW, 0)) {
                openBlockPickerIfChanged(blockId, beforeChange, selected -> {
                    palette.set(index, selected);
                    imagePattern.setPaletteBlocks(palette);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                });
            }
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(displayName + " (" + blockId + ")");
            }
            ImGui.sameLine();
            boolean canRemove = palette.size() > 2;
            if (!canRemove) {
                ImGui.beginDisabled();
            }
            if (ImGui.button(rmLabel + "##palette_rm", 0, 0)) {
                if (beforeChange != null) {
                    beforeChange.run();
                }
                palette.remove(index);
                imagePattern.setPaletteBlocks(palette);
                if (onChanged != null) {
                    onChanged.run();
                }
            }
            if (!canRemove) {
                ImGui.endDisabled();
            }
            ImGui.popID();
        }
        if (palette.size() < 64) {
            String addLabel = PlotI18n.tr("plugin.pattern.add_palette_block");
            float addW = ImGui.calcTextSize(addLabel).x + ImGui.getStyle().getFramePaddingX() * 2f;
            boolean stackCombo = ImGui.getContentRegionAvailX() - addW - 6f < 110f;
            if (ImGui.button(addLabel, stackCombo ? ImGui.getContentRegionAvailX() : 0, 0)) {
                UIUtils.openBlockPicker("minecraft:white_wool", selected -> {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    palette.add(selected);
                    imagePattern.setPaletteBlocks(palette);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                });
            }
            if (!stackCombo) {
                ImGui.sameLine(0f, 6f);
            }
        }
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        if (ImGui.beginCombo("##pattern_img_palette_cat", PlotI18n.tr("plugin.pattern.image_palette_fill"))) {
            String[][] cats = {
                {"concrete", "plugin.pattern.image_palette_cat.concrete"},
                {"terracotta", "plugin.pattern.image_palette_cat.terracotta"},
                {"wool", "plugin.pattern.image_palette_cat.wool"},
                {"stone", "plugin.pattern.image_palette_cat.stone"},
                {"wood", "plugin.pattern.image_palette_cat.wood"}
            };
            for (String[] cat : cats) {
                if (ImGui.selectable(PlotI18n.tr(cat[1]) + "##img_pcat_" + cat[0])) {
                    if (beforeChange != null) {
                        beforeChange.run();
                    }
                    imagePattern.setPaletteBlocks(
                        com.plot.core.material.BlockColorRegistry.pavingPaletteByCategory(cat[0]));
                    if (onChanged != null) {
                        onChanged.run();
                    }
                }
            }
            ImGui.endCombo();
        }
    }

    public static void renderImageFitModeCombo(
            ImagePatternConfig imagePattern,
            Runnable beforeChange,
            Runnable onChanged) {
        ImagePatternConfig.FitMode[] modes = ImagePatternConfig.FitMode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            labels[i] = PlotI18n.tr("plugin.pattern.image_fit." + modes[i].name().toLowerCase());
        }
        ImInt current = new ImInt(imagePattern.getFitMode().ordinal());
        if (labeledCombo(PlotI18n.tr("plugin.pattern.image_fit_mode"), "pattern_img_fit", current, labels)) {
            if (beforeChange != null) {
                beforeChange.run();
            }
            imagePattern.setFitMode(modes[current.get()]);
            if (onChanged != null) {
                onChanged.run();
            }
        }
    }

    public static void renderFootprintGeometrySection(
            PatternUiContext ctx,
            PatternFootprint footprint,
            Runnable invalidate) {
        List<List<Vec2d>> holes = footprint.getHoles();
        if (!holes.isEmpty()) {
            ImGui.text(PlotI18n.tr("plugin.pattern.geometry_hole_count", holes.size()));
        }
        ImGui.spacing();

        boolean clearDisabled = holes.isEmpty();
        if (clearDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.pattern.geometry_clear_holes"), 0, 0)) {
            ctx.actions().clearFootprintHoles(footprint);
            invalidate.run();
        }
        if (clearDisabled) {
            ImGui.endDisabled();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.pattern.geometry_holes");

        if (holes.isEmpty()) {
            ImGui.spacing();
            return;
        }

        ImGui.beginChild("pattern_footprint_holes", 0, 72, true);
        for (int i = 0; i < holes.size(); i++) {
            ImGui.pushID("pattern_hole_" + i);
            List<Vec2d> hole = holes.get(i);
            ImGui.text(PlotI18n.tr(
                "plugin.pattern.geometry_hole_item",
                i + 1,
                hole.size(),
                PatternGeometryUtils.countProjectedWorldBlocks(hole, List.of(), ctx.currentProjection())));
            ImGui.sameLine();
            if (ImGui.smallButton(PlotI18n.tr("plugin.pattern.delete"))) {
                ctx.actions().removeFootprintHole(footprint, i);
                invalidate.run();
                ImGui.popID();
                break;
            }
            ImGui.popID();
        }
        ImGui.endChild();
        ImGui.spacing();
    }

    private static void openBlockPickerIfChanged(
            String currentBlockId,
            Runnable beforeChange,
            Consumer<String> onChanged) {
        UIUtils.openBlockPicker(currentBlockId, selected -> {
            if (selected.equals(currentBlockId)) {
                return;
            }
            if (beforeChange != null) {
                beforeChange.run();
            }
            onChanged.accept(selected);
        });
    }
}
