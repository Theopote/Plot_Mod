package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.PowerLineStyleEditor;
import com.plot.plugin.powerline.style.PowerLineStylePreset;
import com.plot.plugin.powerline.style.PowerLineStylePresetCatalog;
import com.plot.plugin.powerline.style.StyleCategory;
import com.plot.plugin.powerline.style.UserPoleDesignTemplateCatalog;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiTreeNodeFlags;

/** 样式 Tab：预设 → 预览 → 快速微调 → 高级设置。 */
public final class PowerLineStylePanel {
    private final PowerLineUiContext ctx;
    private final PowerLineStyleControls styleControls;
    private final PoleDesignerPanel poleDesignerPanel;
    private final PowerLineStyleQuickTunePanel quickTunePanel;

    public PowerLineStylePanel(PowerLineUiContext ctx, PoleDesignerPanel poleDesignerPanel) {
        this.ctx = ctx;
        this.styleControls = new PowerLineStyleControls(ctx);
        this.poleDesignerPanel = poleDesignerPanel;
        this.quickTunePanel = new PowerLineStyleQuickTunePanel(ctx, poleDesignerPanel);
    }

    public void render() {
        ctx.selection().retainExisting(ctx.project());
        PowerLineFootprint line = ctx.selection().primary(ctx.project());

        renderCurrentLineHeader();
        if (line == null) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.style.select_line_for_style"));
            return;
        }
        if (ctx.isMultiLineSelection()) {
            renderMultiLineBatchStyle();
            return;
        }

        PowerLineStylePreset base = PowerLineStyleEditor.resolveBasePreset(line, ctx.state().getDesignProject());

        // 当前样式预览与高频快速微调置顶，预设画廊置于下方
        ImGui.separator();
        if (base != null) {
            quickTunePanel.renderCurrentStyleSection(line, base, false);
            ImGui.spacing();
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.section.quick_customize"));
            quickTunePanel.renderLineQuickTune(line, base);
        } else {
            quickTunePanel.renderCustomFallback(line);
        }

        ImGui.separator();
        renderPresetGallery(line, base);

        renderAdvancedStyle(line);

        ImGui.separator();
        renderQuickPreviewFooter(line);
    }

    private void renderCurrentLineHeader() {
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.route.current_line"));
        ImGui.sameLine();
        float width = ImGui.getContentRegionAvail().x;
        if (width > 0f) {
            ImGui.setNextItemWidth(width);
        }
        if (!PowerLineUiWidgets.renderLineSelector(ctx, false)) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.route.current_line_empty"));
        }
    }

    private void renderQuickPreviewFooter(PowerLineFootprint line) {
        boolean hasPreview = ctx.hasValidPreview(line);
        String label = hasPreview
            ? PlotI18n.tr("plugin.powerline.build.refresh_preview")
            : PlotI18n.tr("plugin.powerline.build.generate_preview");
        if (ImGui.button(label + "##style_quick_preview", ImGui.getContentRegionAvailX(), 0)) {
            ctx.calculatePreview(line, true);
        }
    }

    private void renderMultiLineBatchStyle() {
        java.util.List<PowerLineFootprint> targets = ctx.selection().resolve(ctx.project());
        ImGui.separator();
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.batch.header", targets.size()));
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.batch.style_preset_hint"));
        ImGui.spacing();
        for (StyleCategory category : PowerLineStylePresetCatalog.galleryCategories()) {
            ImGui.setNextItemOpen(category == StyleCategory.UTILITY, ImGuiCond.FirstUseEver);
            if (ImGui.collapsingHeader(
                    PlotI18n.tr(category.sectionKey()) + "##batch_cat_" + category.name(),
                    ImGuiTreeNodeFlags.None)) {
                java.util.List<PowerLineStylePreset> presets = PowerLineStylePresetCatalog.presetsByCategory(category);
                int columns = computePresetColumns();
                float spacing = ImGui.getStyle().getItemSpacingX();
                PowerLineFootprint previewRef = targets.isEmpty() ? null : targets.get(0);
                for (int i = 0; i < presets.size(); i++) {
                    if (i > 0 && i % columns != 0) {
                        ImGui.sameLine(0f, spacing);
                    }
                    PowerLineStylePreset preset = presets.get(i);
                    String label = PlotI18n.tr(preset.getLabelKey());
                    if (PowerLineStyleCardRenderer.renderStyleCard(preset, label, false, previewRef, ctx.designResolver())) {
                        ctx.actions().applyStylePresetToSelected(preset);
                    }
                }
                ImGui.newLine();
            }
        }
    }

    private void renderPresetGallery(PowerLineFootprint line, PowerLineStylePreset base) {
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.section.presets"));
        ImGui.spacing();
        renderStyleGallery(line, base);
    }

    private void renderStyleGallery(PowerLineFootprint line, PowerLineStylePreset base) {
        StyleCategory activeCategory = base != null ? base.getCategory() : null;
        StyleCategory forceOpen = ctx.state().getStyleGalleryOpenCategory();
        for (StyleCategory category : PowerLineStylePresetCatalog.galleryCategories()) {
            if (category == forceOpen) {
                ImGui.setNextItemOpen(true, ImGuiCond.Always);
            } else ImGui.setNextItemOpen(forceOpen == null && category == activeCategory, ImGuiCond.FirstUseEver);
            if (ImGui.collapsingHeader(
                    PlotI18n.tr(category.sectionKey()),
                    ImGuiTreeNodeFlags.None)) {
                renderStylePresetGrid(
                    line,
                    PowerLineStylePresetCatalog.presetsByCategory(category));
            }
        }
        if (forceOpen != null) {
            ctx.state().clearStyleGalleryOpenCategory();
        }
        renderUserTemplateGallery(line);
    }

    public void renderDeleteTemplateConfirmPopup() {
        renderDeleteTemplateConfirm();
    }

    private void renderUserTemplateGallery(PowerLineFootprint line) {
        java.util.List<PoleDesign> templates = UserPoleDesignTemplateCatalog.listTemplates(
            ctx.state().getDesignProject());
        if (templates.isEmpty()) {
            return;
        }
        if (ctx.state().isStyleGalleryOpenCustomTemplates()) {
            ImGui.setNextItemOpen(true, ImGuiCond.Always);
        } else {
            boolean hasSelectedTemplate = templates.stream()
                .anyMatch(design -> UserPoleDesignTemplateCatalog.isTemplateSelected(line, design));
            ImGui.setNextItemOpen(hasSelectedTemplate, ImGuiCond.FirstUseEver);
        }
        if (!ImGui.collapsingHeader(
                PlotI18n.tr("plugin.powerline.style.section.user_templates"),
                ImGuiTreeNodeFlags.None)) {
            if (ctx.state().isStyleGalleryOpenCustomTemplates()) {
                ctx.state().clearStyleGalleryOpenCustomTemplates();
            }
            return;
        }
        if (ctx.state().isStyleGalleryOpenCustomTemplates()) {
            ctx.state().clearStyleGalleryOpenCustomTemplates();
        }
        renderUserTemplateGrid(line, templates);
    }

    private void renderUserTemplateGrid(PowerLineFootprint line, java.util.List<PoleDesign> templates) {
        int columns = computePresetColumns();
        float spacing = ImGui.getStyle().getItemSpacingX();
        for (int i = 0; i < templates.size(); i++) {
            if (i > 0 && i % columns != 0) {
                ImGui.sameLine(0f, spacing);
            }
            PoleDesign design = templates.get(i);
            boolean selected = UserPoleDesignTemplateCatalog.isTemplateSelected(line, design);
            PowerLineStyleCardRenderer.UserTemplateCardResult result =
                PowerLineStyleCardRenderer.renderUserTemplateCard(design, selected, line);
            if (result.clicked()) {
                ctx.pushEditSnapshot();
                PowerLineStyleEditor.selectUserTemplate(line, design, ctx.state().getDesignProject());
                ctx.invalidatePreview();
            } else if (result.deleteRequested()) {
                ctx.state().requestDeleteUserTemplate(design.getId());
            }
        }
        ImGui.newLine();
    }

    private void renderDeleteTemplateConfirm() {
        String designId = ctx.state().getPendingDeleteUserTemplateId();
        PoleDesign design = ctx.state().getDesignProject().getDesign(designId);
        String designName = design != null ? design.getName() : designId;
        if (PowerLineUiWidgets.beginDeferredPopupModal(
                "##powerline_delete_user_template_confirm",
                ctx.state().isDeleteUserTemplateConfirmPending(),
                () -> ctx.state().setDeleteUserTemplateConfirmPending(false))) {
            int usageCount = ctx.actions().countUserTemplateReferences(designId);
            PowerLineUiWidgets.text(PlotI18n.tr(
                "plugin.powerline.style.delete_user_template_confirm",
                designName));
            if (usageCount > 0) {
                PowerLineUiWidgets.textColored(
                    PluginUiColors.WARNING,
                    PlotI18n.tr("plugin.powerline.style.delete_user_template_in_use_hint", usageCount));
            }
            if (ImGui.button(PlotI18n.tr("button.plot.confirm"), 120, 0)) {
                ctx.actions().deleteUserPoleDesignTemplate(designId);
                ctx.state().clearDeleteUserTemplateRequest();
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine();
            if (ImGui.button(PlotI18n.tr("button.plot.cancel"), 120, 0)) {
                ctx.state().clearDeleteUserTemplateRequest();
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private int computePresetColumns() {
        float cardW = PowerLineStyleCardRenderer.cardWidth();
        float spacing = ImGui.getStyle().getItemSpacingX();
        float avail = ImGui.getContentRegionAvail().x;
        return Math.max(1, (int) ((avail + spacing) / (cardW + spacing)));
    }

    private void renderStylePresetGrid(
            PowerLineFootprint line,
            java.util.List<PowerLineStylePreset> presets) {
        PowerLineStylePreset base = PowerLineStyleEditor.resolveBasePreset(line, ctx.state().getDesignProject());
        int columns = computePresetColumns();
        float spacing = ImGui.getStyle().getItemSpacingX();

        for (int i = 0; i < presets.size(); i++) {
            if (i > 0 && i % columns != 0) {
                ImGui.sameLine(0f, spacing);
            }
            PowerLineStylePreset preset = presets.get(i);
            boolean selected = base != null && base.getId().equals(preset.getId());
            String label = PlotI18n.tr(preset.getLabelKey());
            if (PowerLineStyleCardRenderer.renderStyleCard(preset, label, selected, line, ctx.designResolver())) {
                ctx.pushEditSnapshot();
                PowerLineStyleEditor.selectPreset(line, preset);
                ctx.state().notifyStyleGalleryCategory(preset.getCategory());
                ctx.invalidatePreview();
            }
        }
        ImGui.newLine();
    }

    private void renderAdvancedStyle(PowerLineFootprint line) {
        ImGui.separator();
        ImGui.setNextItemOpen(false, ImGuiCond.FirstUseEver);
        if (!ImGui.collapsingHeader(
                PlotI18n.tr("plugin.powerline.style.edit_design"),
                ImGuiTreeNodeFlags.None)) {
            return;
        }
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.style.advanced_hint"));
        styleControls.renderAdvancedStyleControls(line, poleDesignerPanel);
    }
}
