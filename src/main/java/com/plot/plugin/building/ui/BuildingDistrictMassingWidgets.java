package com.plot.plugin.building.ui;

import com.plot.plugin.building.BuildingHeightDistribution;
import com.plot.plugin.building.BuildingSelectionSet;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.model.BuildingProject;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** 片区 Massing 共享控件（Overview / Edit）。 */
public final class BuildingDistrictMassingWidgets {
    private BuildingDistrictMassingWidgets() {
    }

    /**
     * 片区 Massing 工具作用范围（显式语义，不受列表选中状态影响）。
     * <ul>
     *   <li>{@link #ALL} — Overview：始终作用于项目内全部建筑</li>
     *   <li>{@link #SELECTED_ONLY} — Edit：仅作用于当前选中</li>
     * </ul>
     */
    public enum DistrictMassingTarget {
        ALL,
        SELECTED_ONLY
    }

    /** Edit Tab 批量模式：高度分布、从主建筑批量套用。 */
    public static void renderBatchMode(BuildingUiContext ctx) {
        ImGui.pushID("batch");
        try {
            renderBatchScope(ctx);
            ImGui.spacing();
            renderHeightDistribution(ctx, batchTarget(ctx));
            ImGui.spacing();
            BuildingFootprint reference = ctx.selection().primary(ctx.project());
            if (reference != null) {
                renderBatchApply(ctx, reference);
            }
            ImGui.spacing();
            if (ImGui.button(PlotI18n.tr("plugin.building.clear_selection"), 0, 0)) {
                ctx.selection().clear();
            }
        } finally {
            ImGui.popID();
        }
    }

    private static DistrictMassingTarget batchTarget(BuildingUiContext ctx) {
        return ctx.batchScopeAll()
            ? DistrictMassingTarget.ALL
            : DistrictMassingTarget.SELECTED_ONLY;
    }

    private static void renderBatchScope(BuildingUiContext ctx) {
        ImGui.text(PlotI18n.tr("plugin.building.batch_scope"));
        int selectedCount = ctx.selection().size();
        int allCount = ctx.project().getBuildingCount();
        boolean useAll = ctx.batchScopeAll();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.building.batch_scope_selected", selectedCount),
                !useAll)) {
            ctx.setBatchScopeAll(false);
        }
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.building.batch_scope_all", allCount),
                useAll)) {
            ctx.setBatchScopeAll(true);
        }
        int targetCount = ctx.resolveBatchTargets().size();
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(
            useAll ? "plugin.building.batch_target_all" : "plugin.building.batch_target_selected",
            targetCount));
    }

    static void renderHeightDistribution(BuildingUiContext ctx, DistrictMassingTarget target) {
        List<BuildingFootprint> targets = resolveTargets(ctx, target);
        int count = targets.size();

        ImGui.textUnformatted(PlotI18n.tr("plugin.building.height_distribution"));
        if (target == DistrictMassingTarget.ALL) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.building.height_distribution_overview_hint", count));
        } else {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.building.height_distribution_hint", count));
        }

        BuildingHeightDistribution.Mode[] modes = BuildingHeightDistribution.Mode.values();
        String[] labels = new String[modes.length];
        int current = 0;
        for (int i = 0; i < modes.length; i++) {
            labels[i] = PlotI18n.tr("plugin.building.height_mode." + modes[i].name().toLowerCase());
            if (modes[i] == ctx.heightDistMode()) {
                current = i;
            }
        }
        ImInt modeIndex = new ImInt(current);
        BuildingUiWidgets.setNextFormInputWidth();
        if (ImGui.combo("##height_dist_mode", modeIndex, labels)) {
            int picked = modeIndex.get();
            if (picked >= 0 && picked < modes.length) {
                ctx.setHeightDistMode(modes[picked]);
            }
        }

        if (ctx.heightDistMode() == BuildingHeightDistribution.Mode.UNIFORM) {
            int[] floors = {ctx.heightDistMaxFloors()};
            if (BuildingUiWidgets.sliderIntWithRightLabel(
                    "##height_dist_uniform",
                    floors,
                    BuildingFootprint.MIN_FLOORS,
                    BuildingFootprint.MAX_FLOORS,
                    "plugin.building.label.floors",
                    BuildingUiWidgets.SliderValueFormat.INT)) {
                ctx.setHeightDistMinFloors(floors[0]);
                ctx.setHeightDistMaxFloors(floors[0]);
            }
        } else {
            int[] minFloors = {ctx.heightDistMinFloors()};
            int[] maxFloors = {ctx.heightDistMaxFloors()};
            if (BuildingUiWidgets.sliderIntWithRightLabel(
                    "##height_dist_min",
                    minFloors,
                    BuildingFootprint.MIN_FLOORS,
                    BuildingFootprint.MAX_FLOORS,
                    "plugin.building.label.height_min_floors",
                    BuildingUiWidgets.SliderValueFormat.INT)) {
                ctx.setHeightDistMinFloors(minFloors[0]);
                if (ctx.heightDistMaxFloors() < ctx.heightDistMinFloors()) {
                    ctx.setHeightDistMaxFloors(ctx.heightDistMinFloors());
                }
            }
            if (BuildingUiWidgets.sliderIntWithRightLabel(
                    "##height_dist_max",
                    maxFloors,
                    BuildingFootprint.MIN_FLOORS,
                    BuildingFootprint.MAX_FLOORS,
                    "plugin.building.label.height_max_floors",
                    BuildingUiWidgets.SliderValueFormat.INT)) {
                ctx.setHeightDistMaxFloors(maxFloors[0]);
                if (ctx.heightDistMinFloors() > ctx.heightDistMaxFloors()) {
                    ctx.setHeightDistMinFloors(ctx.heightDistMaxFloors());
                }
            }
        }

        if (ctx.heightDistMode() == BuildingHeightDistribution.Mode.RANDOM) {
            renderHeightDistSeedControls(ctx, targets);
        }

        boolean applyDisabled = count == 0;
        if (applyDisabled) {
            ImGui.beginDisabled();
        }
        String applyLabel = target == DistrictMassingTarget.ALL
            ? PlotI18n.tr("plugin.building.apply_height_distribution_all", count)
            : PlotI18n.tr("plugin.building.apply_height_distribution_selected", count);
        if (ImGui.button(
                applyLabel,
                ImGui.getContentRegionAvailX(),
                0)) {
            ctx.actions().applyHeightDistribution(targets);
        }
        if (applyDisabled) {
            ImGui.endDisabled();
        }
    }

    private static void renderHeightDistSeedControls(
            BuildingUiContext ctx,
            List<BuildingFootprint> targets) {
        long seed = ctx.resolveHeightDistSeed(targets);
        String seedText = Long.toString(seed);
        if (!seedText.equals(ctx.heightDistSeedBuffer().get()) && !ImGui.isAnyItemActive()) {
            ctx.heightDistSeedBuffer().set(seedText);
        }

        ImGui.textUnformatted(PlotI18n.tr("plugin.building.height_dist_seed"));
        UIUtils.renderEngineeringTooltip("hint.plot.building.height_dist_seed");
        String randomizeLabel = PlotI18n.tr("plugin.building.height_dist_seed_randomize");
        float randomizeWidth = ImGui.calcTextSize(randomizeLabel).x
            + ImGui.getStyle().getFramePaddingX() * 2.0f;
        ImGui.setNextItemWidth(Math.max(80.0f, ImGui.getContentRegionAvailX() - randomizeWidth - ImGui.getStyle().getItemSpacingX()));
        ImGui.inputText("##height_dist_seed", ctx.heightDistSeedBuffer(), imgui.flag.ImGuiInputTextFlags.CharsDecimal);
        if (ImGui.isItemDeactivatedAfterEdit()) {
            String raw = ctx.heightDistSeedBuffer().get().trim();
            try {
                if (!raw.isEmpty()) {
                    long parsed = Long.parseLong(raw);
                    ctx.setHeightDistSeed(parsed);
                    ctx.setHeightDistSeedManual(true);
                } else {
                    ctx.heightDistSeedBuffer().set(seedText);
                }
            } catch (NumberFormatException ignored) {
                ctx.heightDistSeedBuffer().set(seedText);
            }
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.height_dist_seed");
        ImGui.sameLine();
        if (ImGui.button(randomizeLabel)) {
            ctx.setHeightDistSeed(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE);
            ctx.heightDistSeedBuffer().set(Long.toString(ctx.heightDistSeed()));
            ctx.setHeightDistSeedManual(true);
        }
    }

    private static void renderBatchApply(BuildingUiContext ctx, BuildingFootprint primary) {
        List<BuildingFootprint> targets = ctx.resolveBatchTargets();
        int count = targets.size();
        ImGui.textUnformatted(PlotI18n.tr("plugin.building.section.copy_from_reference"));
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.building.batch_copy_hint", primary.getName(), count));

        ImBoolean floors = new ImBoolean(ctx.batchFieldMask().floors);
        ImBoolean floorHeight = new ImBoolean(ctx.batchFieldMask().floorHeight);
        ImBoolean wall = new ImBoolean(ctx.batchFieldMask().wallThickness);
        ImBoolean materials = new ImBoolean(ctx.batchFieldMask().materials);
        ImBoolean roof = new ImBoolean(ctx.batchFieldMask().roof);
        ImBoolean windows = new ImBoolean(ctx.batchFieldMask().windows);

        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_floors"), floors)) {
            ctx.batchFieldMask().floors = floors.get();
        }
        ImGui.sameLine();
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_floor_height"), floorHeight)) {
            ctx.batchFieldMask().floorHeight = floorHeight.get();
        }
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_wall"), wall)) {
            ctx.batchFieldMask().wallThickness = wall.get();
        }
        ImGui.sameLine();
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_materials"), materials)) {
            ctx.batchFieldMask().materials = materials.get();
        }
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_roof"), roof)) {
            ctx.batchFieldMask().roof = roof.get();
        }
        ImGui.sameLine();
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.batch_field_windows"), windows)) {
            ctx.batchFieldMask().windows = windows.get();
        }

        boolean applyDisabled = !ctx.batchFieldMask().anyEnabled();
        if (applyDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(
                PlotI18n.tr("plugin.building.apply_to_batch", count),
                ImGui.getContentRegionAvailX(),
                0)) {
            ctx.actions().applyMassingToSelected(primary, targets);
        }
        if (applyDisabled) {
            ImGui.endDisabled();
        }
    }

    static List<BuildingFootprint> resolveTargets(
            BuildingUiContext ctx,
            DistrictMassingTarget target) {
        return resolveTargets(ctx.project(), ctx.selection(), target);
    }

    static List<BuildingFootprint> resolveTargets(
            BuildingProject project,
            BuildingSelectionSet selection,
            DistrictMassingTarget target) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(target, "target");
        if (target == DistrictMassingTarget.ALL) {
            return new ArrayList<>(project.getBuildings().values());
        }
        return selection.resolve(project);
    }
}
