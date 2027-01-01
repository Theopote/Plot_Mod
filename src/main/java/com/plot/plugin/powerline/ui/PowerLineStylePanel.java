package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.PowerLineStyleEditor;
import com.plot.plugin.powerline.style.PowerLineStylePreset;
import com.plot.plugin.powerline.style.PowerLineStylePresetCatalog;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/** 样式 Tab：预设 → 预览 → 快速微调 → 高级设置。 */
public final class PowerLineStylePanel {
    private final PowerLineUiContext ctx;
    private final PowerLineStyleControls styleControls;
    private final PoleDesignerPanel poleDesignerPanel;
    private final PowerLinePresetBrowserPanel presetBrowserPanel;
    private final PowerLineStyleQuickTunePanel quickTunePanel;

    public PowerLineStylePanel(
            PowerLineUiContext ctx,
            PoleDesignerPanel poleDesignerPanel,
            PowerLinePresetBrowserPanel presetBrowserPanel) {
        this.ctx = ctx;
        this.styleControls = new PowerLineStyleControls(ctx);
        this.poleDesignerPanel = poleDesignerPanel;
        this.presetBrowserPanel = presetBrowserPanel;
        this.quickTunePanel = new PowerLineStyleQuickTunePanel(ctx, poleDesignerPanel);
    }

    public void render() {
        ctx.selection().retainExisting(ctx.project());
        PowerLineFootprint line = ctx.selection().primary(ctx.project());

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

        // 精简侧边栏：当前样式预览 + 独立预设浏览器入口 + 快速微调
        ImGui.separator();
        if (base != null) {
            quickTunePanel.renderCurrentStyleSection(line, base, false);
        } else {
            quickTunePanel.renderCustomFallback(line);
        }
        ImGui.spacing();
        String browseLabel = presetBrowserPanel.isOpen()
            ? PlotI18n.tr("plugin.powerline.browser.close_button")
            : PlotI18n.tr("plugin.powerline.browser.open_button");
        if (ImGui.button(browseLabel + "##open_preset_browser", ImGui.getContentRegionAvailX(), 0f)) {
            presetBrowserPanel.toggle(base);
        }

        if (base != null) {
            ImGui.separator();
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.section.quick_customize"));
            quickTunePanel.renderLineQuickTune(line, base);
        }

        renderAdvancedStyle(line);

        ImGui.separator();
        renderQuickPreviewFooter(line);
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
        String sharedId = PowerLinePresetBrowserPanel.resolveSharedBasePresetId(targets);
        PowerLineStylePreset sharedPreset = sharedId != null ? PowerLineStylePresetCatalog.find(sharedId) : null;
        if (sharedPreset != null) {
            ImGui.spacing();
            PowerLineStyleCardRenderer.renderPresetDetailPreview(sharedPreset, null);
        }
        ImGui.spacing();
        String browseLabel = presetBrowserPanel.isOpen()
            ? PlotI18n.tr("plugin.powerline.browser.close_button")
            : PlotI18n.tr("plugin.powerline.browser.open_batch_button", targets.size());
        if (ImGui.button(browseLabel + "##open_batch_preset_browser", ImGui.getContentRegionAvailX(), 0f)) {
            presetBrowserPanel.toggle(sharedPreset);
        }
    }

    public void renderDeleteTemplateConfirmPopup() {
        renderDeleteTemplateConfirm();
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

    private void renderAdvancedStyle(PowerLineFootprint line) {
        int overrides = PowerLineStyleControls.countManualRoleOverrides(line);
        String summary = overrides > 0
            ? PlotI18n.tr("plugin.powerline.summary.role_overrides", overrides)
            : null;
        PluginSectionCard.render(
            "##pl_style_advanced",
            PlotI18n.tr("plugin.powerline.style.edit_design"),
            summary,
            PluginSectionCard.SectionTone.LEVEL_1,
            false,
            () -> {
                PowerLineUiWidgets.textColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.powerline.style.advanced_hint"));
                styleControls.renderAdvancedStyleControls(line, poleDesignerPanel);
            });
    }
}
