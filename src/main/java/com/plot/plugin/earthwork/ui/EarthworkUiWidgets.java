package com.plot.plugin.earthwork.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.earthwork.*;
import com.plot.plugin.earthwork.volume.EarthworkVolumeReport;
import com.plot.plugin.earthwork.geometry.EarthworkGeometryUtils;
import com.plot.plugin.earthwork.model.*;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.Canvas;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;
import net.minecraft.client.MinecraftClient;
import net.minecraft.world.World;

import java.util.function.Consumer;


/** 土方 UI 共享控件与辅助方法。 */
public final class EarthworkUiWidgets {
    private EarthworkUiWidgets() {
    }

        public static int[] worldHeightRange() {
            World world = getClientWorld();
            return world != null
                ? new int[] {world.getBottomY(), world.getBottomY() + world.getHeight() - 1}
                : new int[] {-64, 319};
        }

        public static String shortBlockName(String blockId) {
            if (blockId == null || blockId.isBlank()) {
                return "";
            }
            return blockId.startsWith("minecraft:") ? blockId.substring("minecraft:".length()) : blockId;
        }

        /** 标签在上方、下拉框全宽，避免 ImGui 右侧标签被 setNextItemWidth(availX) 挤出裁切。 */
        public static boolean labeledCombo(String label, String hiddenId, ImInt index, String[] items) {
            ImGui.textUnformatted(label);
            ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
            return ImGui.combo("##" + hiddenId, index, items);
        }

        /** 标签在上方、自定义 beginCombo 全宽。 */
        public static boolean labeledBeginCombo(String label, String hiddenId, String previewValue) {
            ImGui.textUnformatted(label);
            ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
            return ImGui.beginCombo("##" + hiddenId, previewValue);
        }

        public static void renderRegionSelector(EarthworkUiContext ctx) {
            if (ctx.project().getRegionCount() == 0) {
                return;
            }
            String[] labels = ctx.project().getRegions().values().stream()
                .map(GradingRegion::getName)
                .toArray(String[]::new);
            String[] ids = ctx.project().getRegions().keySet().toArray(String[]::new);
            int current = 0;
            for (int i = 0; i < ids.length; i++) {
                if (ids[i].equals(ctx.selectedRegionId())) {
                    current = i;
                    break;
                }
            }
            ImInt regionIndex = ctx.regionIndex();
            regionIndex.set(current);
            if (labeledCombo(PlotI18n.tr("plugin.earthwork.select_region"), "ew_select_region", regionIndex, labels)) {
                ctx.setSelectedRegionId(ids[regionIndex.get()]);
            }
        }

        public static void renderPlayerCutFill(EarthworkVolumeReport volumes, int platformY, boolean sloped, int yMin, int yMax) {
            renderPlayerCutFill(volumes, platformY, sloped, yMin, yMax, false);
        }

        public static void renderPlayerCutFill(
                EarthworkVolumeReport volumes,
                int platformY,
                boolean sloped,
                int yMin,
                int yMax,
                boolean compact) {
            renderPlayerCutFill(volumes, platformY, sloped, yMin, yMax, compact, true);
        }

        public static void renderPlayerCutFill(
                EarthworkVolumeReport volumes, int platformY, boolean sloped, int yMin, int yMax,
                boolean compact, boolean showElevation) {
            EarthworkVolumeReport safe = volumes != null ? volumes : EarthworkVolumeReport.empty();
            long cut = safe.geometricCutVolume();
            long fill = safe.geometricFillVolume();
            long net = cut - fill;
            long work = cut + fill;
            double balance = work <= 0L ? 100.0 : 100.0 * (1.0 - (Math.abs(net) / (double) work));
            if (!showElevation) {
                // 标高由调用方结合自动/手动与预览状态标注。
            } else if (sloped) {
                ImGui.text(PlotI18n.tr("plugin.earthwork.resolved_elevation_slope_result", yMin, yMax));
            } else if (compact) {
                ImGui.text(PlotI18n.tr("plugin.earthwork.quick.summary_y", platformY));
            } else {
                ImGui.text(PlotI18n.tr("plugin.earthwork.platform_height", platformY));
            }
            ImGui.text(PlotI18n.tr("plugin.earthwork.cut_blocks", cut));
            ImGui.text(PlotI18n.tr("plugin.earthwork.fill_blocks", fill));
            if (compact) {
                ImGui.text(PlotI18n.tr("plugin.earthwork.diff_blocks", Math.abs(net)));
                ImGui.text(PlotI18n.tr(
                    "plugin.earthwork.balance_percent",
                    String.format(java.util.Locale.ROOT, "%.0f", balance)));
                ImGui.text(PlotI18n.tr("plugin.earthwork.expected_edits", work));
                return;
            }
            ImGui.text(PlotI18n.tr("plugin.earthwork.net_blocks", net));
            ImGui.text(PlotI18n.tr(
                "plugin.earthwork.balance_percent",
                String.format(java.util.Locale.ROOT, "%.0f", balance)));
            ImGui.text(PlotI18n.tr("plugin.earthwork.work_blocks", work));
        }

        /** 默认一行摘要：Y · 挖 · 填 · 差；斜坡时用区间代替单点 Y。 */
        public static void renderPlayerCutFillSummary(
                EarthworkVolumeReport volumes,
                int platformY,
                boolean sloped,
                int yMin,
                int yMax) {
            EarthworkUiPresentation.CutFillSummary summary =
                EarthworkUiPresentation.CutFillSummary.of(volumes, platformY);
            if (sloped) {
                ImGui.text(PlotI18n.tr(
                    "plugin.earthwork.quick.summary_line_slope",
                    yMin, yMax, summary.cut(), summary.fill(), summary.diff()));
            } else {
                ImGui.text(PlotI18n.tr(
                    "plugin.earthwork.quick.summary_line",
                    summary.platformY(), summary.cut(), summary.fill(), summary.diff()));
            }
        }

        /** 生成 Tab：预览网格示意与采样密度（与 {@link com.plot.plugin.earthwork.ui.EarthworkGeneratePanel} 内图表一致）。 */
        public static void renderPreviewDisplaySettings(EarthworkUiContext ctx, GradingRegion region) {
            if (region == null) {
                return;
            }
            PluginSectionCard.render(
                "##ew_preview_settings",
                PlotI18n.tr("plugin.earthwork.ui.preview_settings"),
                null,
                PluginSectionCard.SectionTone.NEUTRAL,
                false,
                () -> {
                    ImGui.text(PlotI18n.tr("plugin.earthwork.grid_settings"));
                    ctx.showGridRef().set(ctx.config().isShowGrid());
                    if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.show_grid"), ctx.showGridRef())) {
                        ctx.config().setShowGrid(ctx.showGridRef().get());
                        ctx.config().save();
                    }
                    int[] previewGridSize = {region.getPreviewGridSize()};
                    boolean previewGridChanged = ImGui.sliderInt("##preview_grid_size", previewGridSize, 1, 20,
                        PlotI18n.tr("plugin.earthwork.preview_grid_size", previewGridSize[0]));
                    if (ImGui.isItemActivated()) {
                        ctx.projectHistory().push(ctx.project());
                    }
                    if (previewGridChanged) {
                        region.setPreviewGridSize(previewGridSize[0]);
                        ctx.invalidatePreview();
                    }
                    UIUtils.renderEngineeringTooltip("hint.plot.earthwork.preview_grid_size");
                });
        }

        private static final String DEFAULT_CUT_SURFACE_REPLACE_BLOCK = "minecraft:stone";

        /** 挖方设计面：保留原方块，或替换为指定材质（仅替换时写入 {@link GradingRegion#setCutExposeMaterial}）。标题由编辑面板 Section Card 承担。 */
        public static void renderCutExposeMaterialSettings(EarthworkUiContext ctx, GradingRegion region) {
            ImGui.pushID("cut_surface_mode");
            boolean replace = region.getCutExposeMaterial() != null && !region.getCutExposeMaterial().isBlank();
            if (ImGui.radioButton(PlotI18n.tr("plugin.earthwork.cut_surface_keep"), !replace) && replace) {
                ctx.projectHistory().push(ctx.project());
                region.setCutExposeMaterial("");
                ctx.invalidatePreview();
            }
            UIUtils.renderEngineeringTooltip("hint.plot.earthwork.cut_surface");
            if (ImGui.radioButton(PlotI18n.tr("plugin.earthwork.cut_surface_replace"), replace)) {
                if (!replace) {
                    ctx.projectHistory().push(ctx.project());
                    region.setCutExposeMaterial(DEFAULT_CUT_SURFACE_REPLACE_BLOCK);
                    ctx.invalidatePreview();
                }
            }
            ImGui.popID();

            if (replace) {
                renderMaterialButton(
                    ctx,
                    PlotI18n.tr("plugin.earthwork.cut_surface_material"),
                    region.getCutExposeMaterial(),
                    blockId -> {
                        ctx.projectHistory().push(ctx.project());
                        region.setCutExposeMaterial(blockId);
                        ctx.invalidatePreview();
                    },
                    region.getCutExposeMaterial());
            }
        }

        public static void renderMaterialButton(EarthworkUiContext ctx, String label, String currentBlockId, Consumer<String> onSelected) {
            renderMaterialButton(
                ctx,
                label,
                currentBlockId,
                onSelected,
                PlotI18n.tr("plugin.earthwork.cut_material_air"));
        }

        public static void renderMaterialButton(
                EarthworkUiContext ctx,
                String label,
                String currentBlockId,
                Consumer<String> onSelected,
                String blankDisplay) {
            boolean hasBlock = currentBlockId != null && !currentBlockId.isBlank();
            String fullDisplay = hasBlock ? currentBlockId : blankDisplay;
            String shortDisplay = hasBlock ? shortBlockName(currentBlockId) : blankDisplay;
            String pickerSeed = hasBlock ? currentBlockId : "minecraft:stone";

            ImGui.textUnformatted(label);
            if (!EarthworkUiLayout.isNarrowPanel()) {
                ImGui.sameLine();
            }
            UIUtils.renderMaterialSwatch(pickerSeed);
            ImGui.sameLine(0f, 5f);
            float btnWidth = EarthworkUiLayout.isNarrowPanel()
                ? Math.max(1f, ImGui.getContentRegionAvailX())
                : 0f;
            if (ImGui.button(shortDisplay + "##" + label, btnWidth, 0)) {
                UIUtils.openBlockPicker(pickerSeed, onSelected);
            }
            if (ImGui.isItemHovered() && hasBlock && !shortDisplay.equals(fullDisplay)) {
                UIUtils.setTooltip(fullDisplay);
            }
        }

        public static void renderWallPresets(String currentBlockId, Consumer<String> onSelected) {
            float third = (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX() * 2.0f) / 3.0f;
            String current = currentBlockId == null || currentBlockId.isBlank()
                ? MinecraftWallBlock.DEFAULT_BLOCK_ID
                : currentBlockId;
            MinecraftWallBlock[] presets = MinecraftWallBlock.values();
            for (int i = 0; i < presets.length; i++) {
                MinecraftWallBlock preset = presets[i];
                boolean selected = preset.blockId().equals(current);
                if (selected) {
                    ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
                }
                if (ImGui.button(PlotI18n.tr(preset.i18nKey()) + "##wall_" + preset.name(), third, 0)
                    && onSelected != null) {
                    onSelected.accept(preset.blockId());
                }
                if (selected) {
                    ImGui.popStyleColor();
                }
                if (i < presets.length - 1) {
                    ImGui.sameLine();
                }
            }
        }

        public static void textWrappedSafe(String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            float avail = ImGui.getContentRegionAvailX();
            if (avail < 8f) {
                ImGui.textUnformatted(text);
                return;
            }
            ImGui.pushTextWrapPos(ImGui.getCursorPosX() + avail);
            ImGui.textUnformatted(text);
            ImGui.popTextWrapPos();
        }

        public static void textWrappedColored(int color, String text) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, color);
            textWrappedSafe(text);
            ImGui.popStyleColor();
        }

        public static void locateRegion(EarthworkUiContext ctx, GradingRegion region) {
            Vec2d centroid = EarthworkGeometryUtils.computeCentroid(region.getOuterPoints());
            Canvas canvas = com.plot.ui.canvas.CanvasAccess.get();
            if (canvas != null && canvas.getCamera() != null) {
                canvas.getCamera().setOffset(centroid);
                ctx.setSelectedRegionId(region.getId());
                ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.locate_success", region.getName()));
            }
        }

        public static void syncSelectedRegionAfterHistory(EarthworkUiContext ctx) {
            if (!ctx.selectedRegionId().isEmpty() && ctx.project().getRegion(ctx.selectedRegionId()) == null) {
                ctx.setSelectedRegionId(ctx.project().getRegions().isEmpty()
                    ? ""
                    : ctx.project().getRegions().keySet().iterator().next());
            }
        }

        public static World getClientWorld() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null ? client.world : null;
        }
}
