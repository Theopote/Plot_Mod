package com.plot.plugin.pattern.ui;

import com.plot.plugin.pattern.model.ImagePatternConfig;
import com.plot.plugin.pattern.model.PatternCapabilities;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternSource;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImFloat;
import imgui.type.ImInt;

import java.nio.file.Path;

/** 图案设计 Tab：区域 → 来源 → 预设（仅程序化）→ 参数 → 边框。 */
public final class PatternDesignPanel {
    private final PatternUiContext ctx;
    private final PatternPresetPanel presetPanel;
    private final PatternPresetBrowserPanel presetBrowserPanel;
    private final PatternBorderPanel borderPanel;

    private int livePreviewHash = Integer.MIN_VALUE;
    private PatternPreviewBuckets livePreviewBuckets;

    public PatternDesignPanel(PatternUiContext ctx) {
        this.ctx = ctx;
        this.presetPanel = new PatternPresetPanel(ctx);
        this.presetBrowserPanel = new PatternPresetBrowserPanel(ctx);
        this.borderPanel = new PatternBorderPanel(ctx);
    }

    public void render() {
        PatternUiWidgets.ensurePrimaryFootprintSelected(ctx);
        ctx.selection().retainExisting(ctx.project());
        PatternFootprint footprint = ctx.selection().primary(ctx.project());
        if (footprint == null) {
            renderRegionSection(null);
            return;
        }

        renderRegionSection(footprint);
        ImGui.spacing();
        renderLiveDesignPreview(footprint);
        renderSourceSection(footprint);
        ImGui.separator();

        // 预设快捷栏（程序化与图片模式均可用）
        renderPresetLauncherBar();
        ImGui.spacing();
        Runnable beforeEdit = ctx::pushProjectHistory;
        Runnable invalidate = () -> ctx.actions().invalidatePreview();

        if (footprint.getSource() == PatternSource.IMAGE) {
            String imgSummary = footprint.getImagePattern().hasImage()
                ? imageDisplayName(footprint.getImagePattern())
                : null;
            PluginSectionCard.render(
                "##pattern_image_params",
                PlotI18n.tr("plugin.pattern.image_params_section"),
                imgSummary,
                PluginSectionCard.SectionTone.LEVEL_0,
                true,
                () -> renderImageEditor(footprint, beforeEdit, invalidate));
        } else {
            ProceduralPatternConfig cfg = footprint.getPattern();
            String procSummary = PatternUiWidgets.patternTypeLabel(cfg.getType()) + " · " + cfg.getMaterials().size();
            PluginSectionCard.render(
                "##pattern_procedural_params",
                PlotI18n.tr("plugin.pattern.procedural_params_section"),
                procSummary,
                PluginSectionCard.SectionTone.LEVEL_0,
                true,
                () -> renderProceduralEditor(footprint, beforeEdit, invalidate));
        }

        borderPanel.renderSection(footprint);
        renderInlinePreviewButton(footprint);
    }

    private void renderInlinePreviewButton(PatternFootprint footprint) {
        if (ctx.hasValidPreview() || ctx.isPreviewBusy()) {
            return;
        }
        int selectedCount = ctx.selection().size();
        String label = selectedCount > 1
            ? PlotI18n.tr("plugin.pattern.update_preview_selected", selectedCount)
            : PlotI18n.tr("plugin.pattern.update_preview");
        ImGui.spacing();
        if (ImGui.button(label + "##pattern_design_preview", ImGui.getContentRegionAvailX(), 0f)) {
            if (selectedCount > 1) {
                ctx.updatePreview(ctx.selection().resolve(ctx.project()));
            } else {
                ctx.updatePreview(footprint);
            }
        }
    }

    private void renderPresetLauncherBar() {
        float avail = ImGui.getContentRegionAvailX();
        float saveBtnW = Math.min(108f, Math.max(88f, avail * 0.36f));
        float browseBtnW = Math.max(100f, avail - saveBtnW - 6f);
        String browseLabel = presetBrowserPanel.isOpen()
            ? PlotI18n.tr("plugin.pattern.preset_browser.close_btn")
            : PlotI18n.tr("plugin.pattern.preset_browser.open_btn");
        if (ImGui.button(browseLabel + "##pattern_open_preset_browser", browseBtnW, 0f)) {
            presetBrowserPanel.toggle();
        }
        ImGui.sameLine(0f, 6f);
        if (ImGui.button(PlotI18n.tr("plugin.pattern.preset_browser.save_short") + "##pattern_quick_save_preset", saveBtnW, 0f)) {
            presetPanel.openSavePresetPopup();
        }
    }

    public void renderDeferredModals() {
        presetBrowserPanel.render();
        presetPanel.renderSavePresetPopup();
    }

    private void renderRegionSection(PatternFootprint footprint) {
        if (footprint == null) {
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.select_footprint_hint"));
            return;
        }
        if (ctx.selection().size() > 1) {
            PatternUiWidgets.renderSelectionSummary(ctx);
            if (ImGui.button(
                    PlotI18n.tr("plugin.pattern.batch_apply_btn", ctx.selection().size()) + "##pattern_batch_apply",
                    ImGui.getContentRegionAvailX(), 0f)) {
                ctx.actions().applyDesignToSelected(footprint);
            }
        }
    }

    private void renderLiveDesignPreview(PatternFootprint footprint) {
        PluginSectionCard.render(
            "##pattern_live_preview",
            PlotI18n.tr("plugin.pattern.live_preview_section"),
            PatternUiWidgets.sourceLabel(footprint),
            PluginSectionCard.SectionTone.NEUTRAL,
            true,
            () -> renderLiveDesignPreviewBody(footprint));
    }

    private void renderLiveDesignPreviewBody(PatternFootprint footprint) {
        int hash = com.plot.plugin.pattern.PatternPreviewFingerprint.footprintHash(footprint);
        if (hash != livePreviewHash || livePreviewBuckets == null) {
            Path dataDir = ctx.actions().getPresetLibrary() != null
                ? ctx.actions().getPresetLibrary().getPluginDataDir()
                : null;
            livePreviewBuckets = PatternPresetThumbnailGenerator.renderFootprintPreview(footprint, dataDir, 64);
            livePreviewHash = hash;
        }
        float availW = Math.max(140f, ImGui.getContentRegionAvailX());
        float previewH = Math.min(156f, Math.max(108f, availW * 0.56f));
        imgui.ImVec2 p0 = ImGui.getCursorScreenPos();
        imgui.ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(p0.x, p0.y, p0.x + availW, p0.y + previewH, 0xFF1A1F26, 4f);
        if (livePreviewBuckets != null && livePreviewBuckets.width() > 0 && livePreviewBuckets.height() > 0) {
            float boxW = availW - 10f;
            float boxH = previewH - 10f;
            float aspect = livePreviewBuckets.width() / (float) livePreviewBuckets.height();
            float drawW = boxW;
            float drawH = boxW / aspect;
            if (drawH > boxH) {
                drawH = boxH;
                drawW = boxH * aspect;
            }
            float dx0 = p0.x + 5f + (boxW - drawW) * 0.5f;
            float dy0 = p0.y + 5f + (boxH - drawH) * 0.5f;
            PatternPreviewRasterDraw.drawBuckets(draw, livePreviewBuckets, dx0, dy0, dx0 + drawW, dy0 + drawH);
        }
        draw.addRect(p0.x, p0.y, p0.x + availW, p0.y + previewH, PluginUiColors.PANEL_BORDER, 4f);
        ImGui.dummy(availW, previewH);
    }

    private void renderSourceSection(PatternFootprint footprint) {
        ImGui.text(PlotI18n.tr("plugin.pattern.section.source"));
        Runnable beforeEdit = ctx::pushProjectHistory;
        Runnable invalidate = () -> ctx.actions().invalidatePreview();
        if (PatternUiWidgets.renderSourceRadio(footprint, beforeEdit, invalidate)) {
            presetPanel.resetSelection();
        }
    }

    private void renderProceduralEditor(
            PatternFootprint footprint,
            Runnable beforeEdit,
            Runnable invalidate) {
        ProceduralPatternConfig pattern = footprint.getPattern();
        PatternCapabilities capabilities = PatternCapabilities.forType(pattern.getType());
        Runnable commitPattern = () -> {
            footprint.setPattern(pattern);
            invalidate.run();
        };

        PatternUiWidgets.renderPatternTypeCombo(pattern, beforeEdit, commitPattern);
        if (pattern.getType() == ProceduralPatternConfig.PatternType.CHECKERBOARD) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.checkerboard_materials_hint"));
        }
        if (pattern.getType() == ProceduralPatternConfig.PatternType.HERRINGBONE) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.herringbone_geometry_hint"));
        }
        if (pattern.getType() == ProceduralPatternConfig.PatternType.CONCENTRIC_RINGS) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.ring_offset_hint"));
        }
        if (pattern.getType() == ProceduralPatternConfig.PatternType.RADIAL) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.radial_geometry_hint"));
        }
        if (pattern.getType() == ProceduralPatternConfig.PatternType.WINDMILL) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.windmill_geometry_hint"));
        }
        if (pattern.getType() == ProceduralPatternConfig.PatternType.FISH_SCALE) {
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.fish_scale_geometry_hint"));
        }
        PatternUiWidgets.renderMaterialList(ctx, pattern, beforeEdit, commitPattern);

        if (capabilities.tileSize()) {
            float minTileSize = pattern.getType() == ProceduralPatternConfig.PatternType.FISH_SCALE
                ? (float) ProceduralPatternConfig.MIN_FISH_SCALE_TILE_SIZE
                : 0.5f;
            ImFloat tileSize = new ImFloat((float) pattern.getTileSize());
            boolean tileChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.pattern.tile_size"),
                tileSize.getData(),
                minTileSize,
                (float) ProceduralPatternConfig.MAX_TILE_SIZE,
                "%.1f");
            if (ImGui.isItemActivated()) {
                beforeEdit.run();
            }
            if (tileChanged) {
                pattern.setTileSize(tileSize.get());
                commitPattern.run();
            }
        }

        if (capabilities.rotation()) {
            ImFloat angle = new ImFloat((float) pattern.getAngleDegrees());
            boolean angleChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.pattern.angle_degrees"),
                angle.getData(),
                0.0f,
                180.0f,
                "%.0f°");
            if (ImGui.isItemActivated()) {
                beforeEdit.run();
            }
            if (angleChanged) {
                pattern.setAngleDegrees(angle.get());
                commitPattern.run();
            }
        }

        if (capabilities.offset()) {
            renderOffsetControls(pattern, beforeEdit, commitPattern);
        }

        if (capabilities.density()) {
            renderDensityControl(pattern, beforeEdit, commitPattern);
        }

        if (capabilities.mosaicRatio()) {
            ImFloat ratio = new ImFloat((float) pattern.getMosaicPrimaryRatio());
            boolean ratioChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.pattern.mosaic_primary_ratio"),
                ratio.getData(),
                0.2f,
                0.9f,
                "%.2f");
            if (ImGui.isItemActivated()) {
                beforeEdit.run();
            }
            if (ratioChanged) {
                pattern.setMosaicPrimaryRatio(ratio.get());
                commitPattern.run();
            }
        }

        if (capabilities.radialSectorCount()) {
            renderRadialSectorCountControl(pattern, beforeEdit, commitPattern);
        }

        if (capabilities.centerOverride()) {
            PatternUiWidgets.renderPatternCenterControl(footprint, pattern, beforeEdit, commitPattern);
        }
    }

    private void renderRadialSectorCountControl(
            ProceduralPatternConfig pattern,
            Runnable beforeEdit,
            Runnable commitPattern) {
        ImInt sectorCount = new ImInt(pattern.getRadialSectorCount());
        boolean changed = ImGui.sliderInt(
            PlotI18n.tr("plugin.pattern.radial_sector_count"),
            sectorCount.getData(),
            ProceduralPatternConfig.MIN_RADIAL_SECTOR_COUNT,
            ProceduralPatternConfig.MAX_RADIAL_SECTOR_COUNT);
        if (ImGui.isItemActivated()) {
            beforeEdit.run();
        }
        if (changed) {
            pattern.setRadialSectorCount(sectorCount.get());
            commitPattern.run();
        }
        PatternUiWidgets.textColoredWrapped(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.pattern.radial_sector_angle_hint", pattern.radialSectorAngleDegrees()));
    }

    private void renderOffsetControls(
            ProceduralPatternConfig pattern,
            Runnable beforeEdit,
            Runnable commitPattern) {
        PatternUiWidgets.renderVec2Input(
            "pattern_offset",
            PlotI18n.tr("plugin.pattern.offset_x"),
            PlotI18n.tr("plugin.pattern.offset_z"),
            pattern.getOffset(),
            0.1f,
            0.5f,
            "%.1f",
            beforeEdit,
            updated -> {
                pattern.setOffset(updated);
                commitPattern.run();
            });
    }

    private void renderDensityControl(
            ProceduralPatternConfig pattern,
            Runnable beforeEdit,
            Runnable commitPattern) {
        ImFloat density = new ImFloat((float) pattern.getDensity());
        boolean densityChanged = ImGui.sliderFloat(
            PlotI18n.tr("plugin.pattern.density"),
            density.getData(),
            0.1f,
            3.0f,
            "%.2f");

        if (ImGui.isItemActivated()) {
            beforeEdit.run();
        }
        if (densityChanged) {
            pattern.setDensity(density.get());
            commitPattern.run();
        }

        PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.pattern.density_hint"));
    }

    private void renderImageEditor(
            PatternFootprint footprint,
            Runnable beforeEdit,
            Runnable invalidate) {
        ImagePatternConfig imagePattern = footprint.getImagePattern();
        Runnable commitImage = () -> {
            footprint.setImagePattern(imagePattern);
            invalidate.run();
        };

        if (ImGui.button(PlotI18n.tr("plugin.pattern.select_image"), 0, 0)) {
            ctx.importImageForFootprint(footprint);
        }
        if (imagePattern.hasImage()) {
            ImGui.textUnformatted(imageDisplayName(imagePattern));
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr(
                    "plugin.pattern.image_dimensions",
                    imagePattern.getImageWidth(),
                    imagePattern.getImageHeight()));
        } else {
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.image_missing"));
        }

        ImGui.spacing();
        String[] matchModeLabels = {
            PlotI18n.tr("plugin.pattern.image_match_auto"),
            PlotI18n.tr("plugin.pattern.image_match_custom")
        };
        ImInt matchMode = new ImInt(imagePattern.getMaterialMatchMode().ordinal());
        if (PatternUiWidgets.labeledCombo(PlotI18n.tr("plugin.pattern.image_match_mode"), "pattern_img_match", matchMode, matchModeLabels)) {
            beforeEdit.run();
            imagePattern.setMaterialMatchMode(
                ImagePatternConfig.MaterialMatchMode.values()[matchMode.get()]);
            commitImage.run();
        }

        PatternUiWidgets.renderImageFitModeCombo(imagePattern, beforeEdit, commitImage);
        // 图片抖动 / 旋转 / 镜像控制
        imgui.type.ImBoolean dither = new imgui.type.ImBoolean(imagePattern.isDitheringEnabled());
        if (ImGui.checkbox(PlotI18n.tr("plugin.pattern.image_dithering"), dither)) {
            beforeEdit.run();
            imagePattern.setDitheringEnabled(dither.get());
            commitImage.run();
        }
        if (ImGui.smallButton(PlotI18n.tr(
                "plugin.pattern.image_rotate_90",
                imagePattern.getRotationQuarterTurns() * 90) + "##img_rot90")) {
            beforeEdit.run();
            imagePattern.setRotationQuarterTurns(imagePattern.getRotationQuarterTurns() + 1);
            commitImage.run();
        }
        imgui.type.ImBoolean flipX = new imgui.type.ImBoolean(imagePattern.isFlipX());
        if (ImGui.checkbox(PlotI18n.tr("plugin.pattern.image_flip_x"), flipX)) {
            beforeEdit.run();
            imagePattern.setFlipX(flipX.get());
            commitImage.run();
        }
        ImGui.sameLine(0f, 8f);
        imgui.type.ImBoolean flipZ = new imgui.type.ImBoolean(imagePattern.isFlipZ());
        if (ImGui.checkbox(PlotI18n.tr("plugin.pattern.image_flip_z"), flipZ)) {
            beforeEdit.run();
            imagePattern.setFlipZ(flipZ.get());
            commitImage.run();
        }

        if (imagePattern.getFitMode() == ImagePatternConfig.FitMode.TILE) {
            ImFloat tileScale = new ImFloat((float) imagePattern.getTileScale());
            boolean tileScaleChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.pattern.image_tile_scale"),
                tileScale.getData(),
                0.25f,
                8.0f,
                "%.2f");
            if (ImGui.isItemActivated()) {
                beforeEdit.run();
            }
            if (tileScaleChanged) {
                imagePattern.setTileScale(tileScale.get());
                commitImage.run();
            }
        }

        ImInt alphaThreshold = new ImInt(imagePattern.getAlphaThreshold());
        boolean alphaChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.pattern.image_alpha_threshold"),
            alphaThreshold.getData(),
            0,
            255);
        if (ImGui.isItemActivated()) {
            beforeEdit.run();
        }
        if (alphaChanged) {
            imagePattern.setAlphaThreshold(alphaThreshold.get());
            commitImage.run();
        }

        if (imagePattern.getMaterialMatchMode() == ImagePatternConfig.MaterialMatchMode.CUSTOM) {
            PatternUiWidgets.renderImagePaletteList(imagePattern, beforeEdit, commitImage);
        } else {
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.image_palette_auto"));
        }
    }

    private static String imageDisplayName(ImagePatternConfig imagePattern) {
        String path = imagePattern.getImagePath();
        if (path == null || path.isBlank()) {
            return "";
        }
        Path fileName = Path.of(path).getFileName();
        return fileName != null ? fileName.toString() : path;
    }
}
