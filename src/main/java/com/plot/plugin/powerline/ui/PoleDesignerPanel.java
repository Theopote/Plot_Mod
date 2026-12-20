package com.plot.plugin.powerline.ui;


import com.plot.ui.component.UIUtils;
import com.plot.core.material.MaterialMix;
import com.plot.plugin.powerline.design.TowerArmAttachmentBinding;
import com.plot.plugin.powerline.ui.tower.TowerAdvancedParametersPanel;
import com.plot.plugin.powerline.ui.tower.TowerAppearanceQuickPanel;
import com.plot.plugin.powerline.ui.tower.TowerBasicParametersPanel;
import com.plot.plugin.powerline.ui.tower.TowerDesignerContext;
import com.plot.plugin.powerline.ui.tower.TowerDesignerSession;
import com.plot.plugin.powerline.ui.tower.TowerDesignerUiState;
import com.plot.plugin.powerline.ui.tower.TowerManualStructurePanel;
import com.plot.plugin.powerline.ui.tower.TowerParameterStatusPanel;
import com.plot.plugin.powerline.ui.tower.TowerProfileUiCatalog;
import com.plot.plugin.powerline.design.parametric.TowerGeneratorConfig;
import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.design.PoleDesignCatalog;
import com.plot.plugin.powerline.design.PoleDesignResolver;
import com.plot.plugin.powerline.design.PoleLayer;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.LinePoleDesignOverrides;
import com.plot.plugin.powerline.style.ParametricFootprintSync;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.dialog.DialogLayoutHelper;
import com.plot.ui.dialog.DialogStyleManager;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;


/** 杆塔分层设计器独立窗口（居中弹出、可拖动、不参与 DockSpace 停靠）。 */
public final class PoleDesignerPanel {
    private static final int DESIGNER_WINDOW_FLAGS =
        ImGuiWindowFlags.NoDocking
            | ImGuiWindowFlags.NoSavedSettings
            | ImGuiWindowFlags.NoScrollbar
            | ImGuiWindowFlags.NoScrollWithMouse;
    private static final int NAME_BUFFER_CAPACITY = 128;

    private final PowerLineUiContext ctx;
    private PoleDesign draft;
    private final ImString designNameBuffer = new ImString(NAME_BUFFER_CAPACITY);
    private final ImString saveAsNameBuffer = new ImString(NAME_BUFFER_CAPACITY);
    private boolean closeConfirmPending = false;
    private String openedBaselineJson = "";
    private final ImBoolean designerWindowOpen = new ImBoolean(false);
    private boolean focusOnNextRender;
    private final TowerDesignerUiState towerUiState = new TowerDesignerUiState();
    private final TowerDesignerSession towerSession;
    private PoleDesignerEditScope editScope = PoleDesignerEditScope.DESIGN_TEMPLATE;
    private String activeFamilyId = "";
    private String activeFamilyBaseDesignId = "";
    private String pendingRoleSwitchDesignId = "";
    private String cachedFamilyId = "";
    private com.plot.plugin.powerline.design.family.TowerFamily cachedFamily;
    private long draftRevision = 0L;
    private final TowerBasicParametersPanel towerBasicPanel = new TowerBasicParametersPanel();
    private final TowerAppearanceQuickPanel towerAppearancePanel = new TowerAppearanceQuickPanel();
    private final TowerAdvancedParametersPanel towerAdvancedPanel = new TowerAdvancedParametersPanel();
    private final PowerLineOrbitPreviewRenderer designerOrbitPreview = new PowerLineOrbitPreviewRenderer();
    private boolean use3dPreview = true;
    private final TowerManualStructurePanel towerManualPanel = new TowerManualStructurePanel();
    private final TowerParameterStatusPanel towerStatusPanel = new TowerParameterStatusPanel();
    private final PoleDesignerLayoutPanel layoutPanel = new PoleDesignerLayoutPanel();
    private final PoleDesignerToolbar toolbar = new PoleDesignerToolbar();
    private final PoleDesignerLayerPanel layerPanel = new PoleDesignerLayerPanel();
    private final PoleDesignerTowerStructurePanel towerStructurePanel = new PoleDesignerTowerStructurePanel();
    private final PoleDesignerAttachmentPanel attachmentPanel = new PoleDesignerAttachmentPanel();
    private final PoleDesignerFamilyRolePicker familyRolePicker = new PoleDesignerFamilyRolePicker();

    public PoleDesignerPanel(PowerLineUiContext ctx) {
        this.ctx = ctx;
        this.towerSession = new TowerDesignerSession(ctx);
        PoleDesignerLayoutPanel.restorePreviewColumnWidth(ctx.state());
    }

    /** 从线路插件打开：调整选中线路上的杆塔参数，不可更换塔型种类。 */
    public void openLineInstance(String baseDesignId) {
        activeFamilyId = "";
        activeFamilyBaseDesignId = "";
        openLineInstanceInternal(baseDesignId);
    }

    private void openLineInstanceInFamily(String familyId, String baseDesignId) {
        activeFamilyId = familyId != null ? familyId : "";
        activeFamilyBaseDesignId = baseDesignId != null ? baseDesignId : "";
        openLineInstanceInternal(baseDesignId);
    }

    private void openLineInstanceInternal(String baseDesignId) {
        PowerLineFootprint line = ctx.selection().primary(ctx.project());
        String openId = LinePoleDesignOverrides.resolveOpenDesignId(
            line,
            baseDesignId,
            ctx.state().getDesignProject());
        openDesign(openId, PoleDesignerEditScope.LINE_INSTANCE, true);
    }

    /** 编辑共享造型模板（内置或用户造型库）。 */
    public void openTemplate(String designId) {
        activeFamilyId = "";
        activeFamilyBaseDesignId = "";
        if (designId == null || designId.isBlank()) {
            createTemplate();
            return;
        }
        openDesign(designId, PoleDesignerEditScope.DESIGN_TEMPLATE, false);
    }

    /** 新建空白共享造型模板。 */
    public void createTemplate() {
        activeFamilyId = "";
        activeFamilyBaseDesignId = "";
        openDesign(null, PoleDesignerEditScope.DESIGN_TEMPLATE, false);
    }

    private void openDesign(String designId, PoleDesignerEditScope scope, boolean applyLineOverrides) {
        editScope = scope;
        PoleDesignResolver resolver = ctx.designResolver();
        PoleDesign source = designId != null ? resolver.find(designId) : null;
        if (source != null) {
            draft = source.copy();
            ctx.state().setPoleDesignerEditingId(source.getId());
            if (applyLineOverrides) {
                applyLineParametricOverride(source.getId());
            }
        } else {
            draft = newBlankDesign();
            ctx.state().setPoleDesignerEditingId("");
        }
        TowerArmAttachmentBinding.inferArmBindings(draft);
        towerUiState.syncFromDraft(draft);
        towerSession.beginSession(draft);
        assignImString(designNameBuffer, draft.getName());
        ctx.state().getDesignDraftHistory().clear();
        captureOpenedBaseline();
        draftRevision++;
        designerWindowOpen.set(true);
        focusOnNextRender = true;
        ctx.state().setPoleDesignerOpen(true);
    }

    /**
     * 塔型族没有单一 {@code poleDesignId}：先选角色，再打开对应设计。
     * 不要用 {@link #createTemplate} 代替空设计——那会落到空白模板。
     */
    public void requestCustomizeFamily(String familyId) {
        activeFamilyId = familyId != null ? familyId : "";
        familyRolePicker.request(familyId);
    }

    public void render() {
        DialogStyleManager.DialogStyleScope styleScope = DialogStyleManager.applyDialogStyle();
        try {
            familyRolePicker.render(designId -> openLineInstanceInFamily(activeFamilyId, designId));
            if (draft != null) {
                renderCloseConfirmPopup();
            } else {
                closeConfirmPending = false;
                pendingRoleSwitchDesignId = "";
            }
            if (!ctx.state().isPoleDesignerOpen() || draft == null) {
                return;
            }
            renderDesignerWindowBody();
        } finally {
            DialogStyleManager.popDialogStyle(styleScope);
        }
    }

    private void renderDesignerWindowBody() {
        {
            var center = ImGui.getMainViewport().getCenter();
            ImGui.setNextWindowPos(center.x, center.y, imgui.flag.ImGuiCond.Appearing, 0.5f, 0.5f);
            float viewportWidth = ImGui.getIO().getDisplaySizeX();
            float viewportHeight = ImGui.getIO().getDisplaySizeY();
            ImGui.setNextWindowSize(
                PoleDesignerWindowMetrics.initialWidth(viewportWidth),
                PoleDesignerWindowMetrics.initialHeight(viewportHeight),
                imgui.flag.ImGuiCond.Appearing);
            ImGui.setNextWindowSizeConstraints(
                PoleDesignerWindowMetrics.MIN_WIDTH,
                PoleDesignerWindowMetrics.MIN_HEIGHT,
                PoleDesignerWindowMetrics.maxWidth(viewportWidth),
                PoleDesignerWindowMetrics.maxHeight(viewportHeight));
            if (focusOnNextRender) {
                ImGui.setNextWindowFocus();
                focusOnNextRender = false;
            }
            designerWindowOpen.set(true);
            if (!ImGui.begin(
                    windowTitle(draft),
                    designerWindowOpen,
                    DESIGNER_WINDOW_FLAGS)) {
                ImGui.end();
                if (!designerWindowOpen.get()) {
                    handleCloseRequest();
                }
                return;
            }

            try {
                toolbar.render(
                    ctx.state().getDesignDraftHistory().canUndo(),
                    ctx.state().getDesignDraftHistory().canRedo(),
                    () -> applyDraftFromHistory(ctx.state().getDesignDraftHistory().undo(draft)),
                    () -> applyDraftFromHistory(ctx.state().getDesignDraftHistory().redo(draft)));
                renderFamilyRoleSwitcherBar();
                float footerHeight = footerReservedHeight();
                float bodyHeight = ImGui.getContentRegionAvail().y - footerHeight;
                if (bodyHeight >= 1f) {
                    layoutPanel.render(
                        ctx.state(),
                        bodyHeight,
                        this::renderDesignerPreviewPane,
                        () -> {
                            TowerDesignerContext towerContext = new TowerDesignerContext(
                                draft,
                                towerSession,
                                towerUiState,
                                this::pushDraftSnapshot,
                                editScope);
                            renderStructureSection(towerContext);
                            if (!draft.hasTowerStructure()) {
                                ImGui.separator();
                                layerPanel.render(draft, this::pushDraftSnapshot);
                            }
                            ImGui.separator();
                            attachmentPanel.render(draft, towerUiState, this::pushDraftSnapshot);
                            towerStatusPanel.render(towerContext);
                        });
                }
                renderFooter();
            } finally {
                ImGui.end();
                if (!designerWindowOpen.get()) {
                    handleCloseRequest();
                }
            }
        }
    }

    private void handleCloseRequest() {
        if (draft == null || !isDraftDirty()) {
            finalizeClose(false);
            return;
        }
        designerWindowOpen.set(true);
        closeConfirmPending = true;
    }

    private void renderFamilyRoleSwitcherBar() {
        if (editScope != PoleDesignerEditScope.LINE_INSTANCE
                || activeFamilyId == null
                || activeFamilyId.isBlank()) {
            return;
        }
        com.plot.plugin.powerline.design.family.TowerFamily family = resolveCachedActiveFamily();
        java.util.Map<com.plot.plugin.powerline.model.TowerRole, String> roles =
            PoleDesignerFamilyRolePicker.editableFamilyRoles(family);
        if (roles.size() <= 1) {
            return;
        }
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.design.family_role_switcher"));
        for (java.util.Map.Entry<com.plot.plugin.powerline.model.TowerRole, String> entry : roles.entrySet()) {
            ImGui.sameLine();
            boolean current = entry.getValue().equals(activeFamilyBaseDesignId);
            if (current) {
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
            }
            String label = switch (entry.getKey()) {
                case ANGLE -> PlotI18n.tr("plugin.powerline.design.family_role_corner");
                case DEAD_END -> PlotI18n.tr("plugin.powerline.design.family_role_dead_end");
                case TERMINAL -> PlotI18n.tr("plugin.powerline.design.family_role_terminal");
                default -> PlotI18n.tr("plugin.powerline.design.family_role_regular");
            };
            if (ImGui.button(label + "##in_designer_role_" + entry.getKey().name(), 0, 0) && !current) {
                requestRoleSwitch(entry.getValue());
            }
            if (current) {
                ImGui.popStyleColor();
            }
        }
        ImGui.separator();
    }

    private com.plot.plugin.powerline.design.family.TowerFamily resolveCachedActiveFamily() {
        if (!activeFamilyId.equals(cachedFamilyId)) {
            cachedFamilyId = activeFamilyId;
            cachedFamily = new com.plot.plugin.powerline.design.family.TowerFamilyResolver().find(activeFamilyId);
        }
        return cachedFamily;
    }

    private void requestRoleSwitch(String targetDesignId) {
        if (targetDesignId == null || targetDesignId.isBlank()) {
            return;
        }
        if (draft != null && isDraftDirty()) {
            pendingRoleSwitchDesignId = targetDesignId;
            closeConfirmPending = true;
            return;
        }
        if (draft != null) {
            towerSession.endSession(false, draft);
        }
        openLineInstanceInFamily(activeFamilyId, targetDesignId);
    }

    private void finalizeClose(boolean committed) {
        activeFamilyId = "";
        activeFamilyBaseDesignId = "";
        dismissCloseConfirmPopup();
        if (draft != null) {
            towerSession.endSession(committed, draft);
        }
        ctx.state().setPoleDesignerOpen(false);
        ctx.state().setPoleDesignerEditingId("");
        draft = null;
        openedBaselineJson = "";
        editScope = PoleDesignerEditScope.DESIGN_TEMPLATE;
        designerWindowOpen.set(false);
    }

    private void dismissCloseConfirmPopup() {
        closeConfirmPending = false;
        if (ImGui.isPopupOpen("##pole_design_close_confirm")) {
            ImGui.closeCurrentPopup();
        }
    }

    private void captureOpenedBaseline() {
        openedBaselineJson = PoleDesignerDraftBaseline.capture(draft);
    }

    private boolean isDraftDirty() {
        return PoleDesignerDraftBaseline.isDirty(draft, openedBaselineJson);
    }

    private void renderCloseConfirmPopup() {
        if (draft == null) {
            dismissCloseConfirmPopup();
            return;
        }
        if (!PowerLineUiWidgets.beginDeferredPopupModal(
                "##pole_design_close_confirm",
                closeConfirmPending,
                () -> closeConfirmPending = false)) {
            return;
        }
        try {
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.close_confirm"));
            boolean saveBlocked = !towerSession.canSaveDraft(draft);
            boolean lineInstance = editScope == PoleDesignerEditScope.LINE_INSTANCE;
            String confirmSaveLabel = lineInstance
                ? PlotI18n.tr("plugin.powerline.design.apply_to_line")
                : PlotI18n.tr("plugin.powerline.design.save");
            if (saveBlocked) {
                ImGui.beginDisabled();
            }
            if (ImGui.button(confirmSaveLabel + "##close_confirm_save", 120, 0)) {
                if (saveDraft(false)) {
                    completeCloseOrRoleSwitch(true);
                }
                return;
            }
            if (saveBlocked) {
                ImGui.endDisabled();
                if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                    UIUtils.setTooltip(PlotI18n.tr("plugin.powerline.design.tower_status_save_blocked_tooltip"));
                }
            }
            ImGui.sameLine();
            if (ImGui.button(PlotI18n.tr("plugin.powerline.design.discard"), 120, 0)) {
                completeCloseOrRoleSwitch(false);
                return;
            }
            ImGui.sameLine();
            if (ImGui.button(PlotI18n.tr("button.plot.cancel"), 120, 0)) {
                pendingRoleSwitchDesignId = "";
                dismissCloseConfirmPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void completeCloseOrRoleSwitch(boolean committed) {
        String nextRoleDesignId = pendingRoleSwitchDesignId;
        pendingRoleSwitchDesignId = "";
        dismissCloseConfirmPopup();
        if (nextRoleDesignId != null && !nextRoleDesignId.isBlank()) {
            if (draft != null) {
                towerSession.endSession(committed, draft);
            }
            openLineInstanceInFamily(activeFamilyId, nextRoleDesignId);
            return;
        }
        finalizeClose(committed);
    }

    private float footerReservedHeight() {
        float height = ImGui.getFrameHeight() + DialogStyleManager.ITEM_SPACING;
        if (editScope != PoleDesignerEditScope.LINE_INSTANCE) {
            height += ImGui.getFrameHeight() + DialogStyleManager.ITEM_SPACING;
        }
        return height;
    }

    private void renderFooter() {
        ImGui.separator();
        float width = DialogStyleManager.getContentWidth();

        if (editScope != PoleDesignerEditScope.LINE_INSTANCE
                && DialogLayoutHelper.beginForm("##designer_footer_form")) {
            DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.name"));
            boolean nameChanged = ImGui.inputText("##design_name", designNameBuffer);
            if (ImGui.isItemActivated()) {
                pushDraftSnapshot();
            }
            if (nameChanged) {
                draft.setName(designNameBuffer.get());
            }
            DialogLayoutHelper.endForm();
        }

        boolean lineInstance = editScope == PoleDesignerEditScope.LINE_INSTANCE;
        String saveLabel = lineInstance
            ? PlotI18n.tr("plugin.powerline.design.apply_to_line")
            : PlotI18n.tr("plugin.powerline.design.save");
        String saveAsLabel = lineInstance
            ? PlotI18n.tr("plugin.powerline.design.save_as_template")
            : PlotI18n.tr("plugin.powerline.design.save_as");
        String cancelLabel = PlotI18n.tr("button.plot.cancel");
        float buttonWidth = DialogStyleManager.getStandardButtonWidth(width, 3, saveLabel, saveAsLabel, cancelLabel);
        float buttonsTotal = buttonWidth * 3f + DialogStyleManager.FOOTER_BUTTON_GAP * 2f;
        ImGui.setCursorPosX(DialogStyleManager.getContentStartX() + Math.max(0f, width - buttonsTotal));

        boolean saveBlocked = !towerSession.canSaveDraft(draft);
        if (saveBlocked) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(saveLabel + "##footer_save", buttonWidth, 0)) {
            saveDraft(false);
        }
        if (saveBlocked && ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.powerline.design.tower_status_save_blocked_tooltip"));
        }
        ImGui.sameLine(0, DialogStyleManager.FOOTER_BUTTON_GAP);
        if (ImGui.button(saveAsLabel + "##footer_save_as", buttonWidth, 0)) {
            assignImString(saveAsNameBuffer, defaultSaveAsName());
            ImGui.openPopup("##pole_design_save_as");
        }
        if (saveBlocked) {
            ImGui.endDisabled();
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                UIUtils.setTooltip(PlotI18n.tr("plugin.powerline.design.tower_status_save_blocked_tooltip"));
            }
        }
        ImGui.sameLine(0, DialogStyleManager.FOOTER_BUTTON_GAP);
        if (ImGui.button(cancelLabel, buttonWidth, 0)) {
            handleCloseRequest();
        }

        if (ImGui.beginPopup("##pole_design_save_as")) {
            if (DialogLayoutHelper.beginForm("##pole_design_save_as_form")) {
                DialogLayoutHelper.formRowLabel(PlotI18n.tr("plugin.powerline.design.save_as_name"));
                ImGui.inputText("##pole_design_save_as_name", saveAsNameBuffer);
                DialogLayoutHelper.endForm();
            }
            if (saveBlocked) {
                ImGui.beginDisabled();
            }
            if (ImGui.button(PlotI18n.tr("button.plot.confirm"), 120, 0)) {
                if (editScope != PoleDesignerEditScope.LINE_INSTANCE) {
                    draft.setName(saveAsNameBuffer.get());
                    assignImString(designNameBuffer, draft.getName());
                }
                if (saveDraft(true)) {
                    ImGui.closeCurrentPopup();
                }
            }
            if (saveBlocked) {
                ImGui.endDisabled();
            }
            ImGui.sameLine();
            if (ImGui.button(PlotI18n.tr("button.plot.cancel"), 120, 0)) {
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void pushDraftSnapshot() {
        if (draft != null) {
            ctx.state().getDesignDraftHistory().push(draft);
            draftRevision++;
        }
    }

    private void applyDraftFromHistory(PoleDesign restored) {
        draft = restored;
        draftRevision++;
        assignImString(designNameBuffer, draft.getName());
        towerUiState.syncFromDraft(draft);
        towerSession.afterDraftRestored(draft);
    }

    private void renderDesignerPreviewPane() {
        boolean mode3d = use3dPreview;
        if (mode3d) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(PlotI18n.tr("plugin.powerline.design.preview_mode_3d") + "##preview_mode_3d")) {
            use3dPreview = true;
        }
        if (mode3d) {
            ImGui.popStyleColor();
        }
        ImGui.sameLine(0f, 4f);
        if (!mode3d) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(PlotI18n.tr("plugin.powerline.design.preview_mode_2d") + "##preview_mode_2d")) {
            use3dPreview = false;
        }
        if (!mode3d) {
            ImGui.popStyleColor();
        }

        String liveKey = fastDraftPreviewKey(draft, draftRevision);
        if (use3dPreview) {
            if (towerSession.previewShowsLastValidStructure()) {
                PowerLineUiWidgets.textColored(
                    PluginUiColors.WARNING,
                    PlotI18n.tr("plugin.powerline.design.tower_preview_last_valid"));
            }
            designerOrbitPreview.renderToolbar();
            float footerLineH = ImGui.getTextLineHeightWithSpacing() + 4f;
            float availH = Math.max(80f, ImGui.getContentRegionAvail().y - footerLineH);
            designerOrbitPreview.render(draft, liveKey, availH);
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.total_height", draft.totalHeight()));
        } else {
            PoleDesignPreviewRenderer.renderVerticalStack(
                draft,
                liveKey,
                ImGui.getContentRegionAvail().x,
                ImGui.getContentRegionAvail().y,
                towerSession.previewShowsLastValidStructure());
        }
    }

    private static String fastDraftPreviewKey(PoleDesign design, long revision) {
        if (design == null) {
            return "empty";
        }
        int h = Long.hashCode(revision);
        h = 31 * h + Integer.hashCode(design.totalHeight());
        h = 31 * h + Integer.hashCode(design.getLayers().size());
        h = 31 * h + Integer.hashCode(design.getAttachments().size());
        if (design.getGeneratorConfig() != null && design.getGeneratorConfig().parameters() != null) {
            h = 31 * h + design.getGeneratorConfig().parameters().hashCode();
        }
        if (design.hasTowerStructure()) {
            var s = design.getTowerStructure();
            h = 31 * h + Double.hashCode(s.getBracingAspectRatio());
            h = 31 * h + s.getStations().size();
            h = 31 * h + s.getArms().size();
            h = 31 * h + s.getBays().size();
            if (s.getPrimaryMaterial() != null) {
                h = 31 * h + String.valueOf(s.getPrimaryMaterial().getPrimaryMaterial()).hashCode();
            }
            if (s.getBraceMaterial() != null) {
                h = 31 * h + String.valueOf(s.getBraceMaterial().getPrimaryMaterial()).hashCode();
            }
            if (!s.getArms().isEmpty()) {
                var a0 = s.getArms().get(0);
                h = 31 * h + String.valueOf(a0.getShape()).hashCode();
                if (a0.getMaterial() != null) {
                    h = 31 * h + String.valueOf(a0.getMaterial().getPrimaryMaterial()).hashCode();
                }
            }
            if (!s.getBays().isEmpty()) {
                h = 31 * h + String.valueOf(s.getBays().get(0).getFrontBackBracing()).hashCode();
            }
        }
        return "draft:" + design.getId() + ":" + revision + ":" + h;
    }

    private void renderStructureSection(TowerDesignerContext towerContext) {
        if (editScope == PoleDesignerEditScope.LINE_INSTANCE) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.design.line_instance_hint"));
            ImGui.separator();
        }

        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.structure"));
        if (editScope == PoleDesignerEditScope.LINE_INSTANCE) {
            renderLockedStructureKind();
        } else {
            renderStructureModeRadios();
        }

        towerBasicPanel.render(towerContext);
        towerAppearancePanel.render(towerContext);
        towerAdvancedPanel.render(towerContext);

        if (draft.isLayerMode()) {
            return;
        }

        boolean structureReadOnly = draft.isParametricMode() && !draft.isManualStructureMode();
        towerManualPanel.renderIfVisible(
            towerContext,
            ignored -> renderTowerStructureEditor(structureReadOnly));
    }

    private String windowTitle(PoleDesign draft) {
        String title = editScope == PoleDesignerEditScope.LINE_INSTANCE
            ? PlotI18n.tr("plugin.powerline.design.window_line_tune", draft.getName())
            : PlotI18n.tr("plugin.powerline.design.window", draft.getName());
        return title + "###pole_designer_window";
    }

    private void renderStructureModeRadios() {
        StructureKind current = currentStructureKind();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.powerline.design.structure_layer_mode"),
                current == StructureKind.LAYER_MODE)) {
            if (current != StructureKind.LAYER_MODE) {
                pushDraftSnapshot();
                towerSession.syncStructureMode(draft, false);
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.powerline.design.structure_parametric"),
                current == StructureKind.PARAMETRIC)) {
            if (current != StructureKind.PARAMETRIC) {
                pushDraftSnapshot();
                towerSession.switchToParametricTower(draft);
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.powerline.design.structure_manual"),
                current == StructureKind.MANUAL)) {
            if (current != StructureKind.MANUAL) {
                pushDraftSnapshot();
                towerSession.switchToManualTower(draft);
                towerUiState.showAdvancedStructure.set(true);
            }
        }
    }

    private StructureKind currentStructureKind() {
        if (draft.isLayerMode()) {
            return StructureKind.LAYER_MODE;
        }
        if (draft.isManualStructureMode()) {
            return StructureKind.MANUAL;
        }
        return StructureKind.PARAMETRIC;
    }

    private enum StructureKind {
        LAYER_MODE,
        PARAMETRIC,
        MANUAL
    }

    private void renderLockedStructureKind() {
        if (draft.isLayerMode()) {
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.structure_kind_layer_mode"));
            return;
        }
        if (draft.isManualStructureMode()) {
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.structure_kind_manual_structure"));
            return;
        }
        if (draft.isParametricMode() && draft.getGeneratorConfig() != null) {
            String profileLabel = TowerProfileUiCatalog.labelFor(draft.getGeneratorConfig().profileId());
            PowerLineUiWidgets.text(PlotI18n.tr(
                "plugin.powerline.design.structure_kind_parametric",
                profileLabel));
            return;
        }
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.design.structure_tower"));
    }

    private void renderTowerStructureEditor(boolean readOnly) {
        if (readOnly) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.design.tower_structure_readonly_hint"));
            towerStructurePanel.renderInspectSummary(draft);
            ImGui.checkbox(
                PlotI18n.tr("plugin.powerline.design.tower_structure_expand_geometry"),
                towerUiState.expandGeneratedGeometry);
            if (towerUiState.expandGeneratedGeometry.get()) {
                towerStructurePanel.renderInspectDetails(draft);
            }
            return;
        }
        towerStructurePanel.render(draft, this::pushDraftSnapshot);
    }

    private void applyLineParametricOverride(String designId) {
        if (draft == null || !draft.hasTowerStructure()) {
            return;
        }
        PowerLineFootprint line = ctx.selection().primary(ctx.project());
        if (line == null || !line.hasParametricTowerConfig()) {
            return;
        }
        TowerGeneratorConfig lineConfig = line.getParametricTowerConfig();
        if (lineConfig == null || !targetsLineParametricOverride(line, designId, lineConfig)) {
            return;
        }
        TowerGeneratorConfig draftConfig = draft.getGeneratorConfig();
        if (draftConfig != null && draft.isParametricMode()
                && draftConfig.profileId().equals(lineConfig.profileId())) {
            draft.setGeneratorConfig(draftConfig.withParameters(lineConfig.parameters()));
        } else if (lineConfig.isParametric()) {
            draft.setGeneratorConfig(lineConfig.copy());
        }
    }

    private boolean targetsLineParametricOverride(
            PowerLineFootprint line,
            String designId,
            TowerGeneratorConfig lineConfig) {
        if (line.hasPoleDesign() && designId != null && designId.equals(line.getPoleDesignId())) {
            return true;
        }
        if (!line.hasTowerFamily()) {
            return false;
        }
        TowerGeneratorConfig draftConfig = draft.getGeneratorConfig();
        if (draftConfig != null && draft.isParametricMode()) {
            return lineConfig.profileId().equals(draftConfig.profileId());
        }
        return lineConfig.isParametric();
    }

    private boolean saveDraft(boolean forceNewId) {
        if (draft == null) {
            return false;
        }
        if (!towerSession.canSaveDraft(draft)) {
            return false;
        }
        if (editScope == PoleDesignerEditScope.LINE_INSTANCE) {
            if (forceNewId) {
                return saveAsSharedTemplate();
            }
            return applyLineInstanceDraft();
        }
        return saveSharedDesignDraft(forceNewId);
    }

    private boolean applyLineInstanceDraft() {
        PowerLineFootprint line = ctx.selection().primary(ctx.project());
        if (ParametricFootprintSync.usesParametricTower(draft)) {
            towerSession.syncParametricConfigToSelectedLine(draft);
            if (line != null && hasCustomAppearanceOrAttachments(draft)) {
                ctx.actions().saveLineInstancePoleDesign(line, draft);
                String instanceId = LinePoleDesignOverrides.lineInstanceDesignId(line);
                ctx.state().setPoleDesignerEditingId(instanceId);
            }
        } else if (line != null) {
            ctx.actions().saveLineInstancePoleDesign(line, draft);
            String instanceId = LinePoleDesignOverrides.lineInstanceDesignId(line);
            ctx.state().setPoleDesignerEditingId(instanceId);
            PoleDesign saved = ctx.designResolver().find(instanceId);
            if (saved != null) {
                draft = saved.copy();
            }
        }
        towerSession.commitFootprintBaselineAfterSave();
        assignImString(designNameBuffer, draft.getName());
        ctx.state().getDesignDraftHistory().clear();
        captureOpenedBaseline();
        draftRevision++;
        ctx.state().setProjectStatus(
            PlotI18n.tr("plugin.powerline.design.applied_to_line"),
            ProjectStatusSeverity.SUCCESS);
        return true;
    }

    private static boolean hasCustomAppearanceOrAttachments(PoleDesign draft) {
        if (draft == null || !draft.isParametricMode() || draft.getGeneratorConfig() == null) {
            return false;
        }
        PoleDesign pure = com.plot.plugin.powerline.style.PowerLineStyleParametricCatalog
            .compileRepresentative(draft.getGeneratorConfig());
        if (pure == null || !pure.hasTowerStructure() || !draft.hasTowerStructure()) {
            return false;
        }
        if (!java.util.Objects.equals(pure.getTowerStructure().toJson(), draft.getTowerStructure().toJson())) {
            return true;
        }
        return pure.getAttachments().size() != draft.getAttachments().size();
    }

    private boolean saveAsSharedTemplate() {
        PoleDesign saved = new PoleDesign(saveAsNameBuffer.get());
        saved.setLayers(draft.getLayers());
        saved.setAttachments(draft.getAttachments());
        saved.setTowerStructure(draft.getTowerStructure());
        saved.setGeneratorConfig(draft.getGeneratorConfig());
        ctx.actions().savePoleDesign(saved);
        ctx.state().notifyStyleGalleryOpenCustomTemplates();
        ctx.state().setProjectStatus(
            PlotI18n.tr("plugin.powerline.design.saved_as_template", saved.getName()),
            ProjectStatusSeverity.SUCCESS);
        return true;
    }

    private boolean saveSharedDesignDraft(boolean forceNewId) {
        if (forceNewId || PoleDesignCatalog.isBuiltinId(draft.getId())) {
            PoleDesign saved = new PoleDesign(draft.getName());
            saved.setLayers(draft.getLayers());
            saved.setAttachments(draft.getAttachments());
            saved.setTowerStructure(draft.getTowerStructure());
            saved.setGeneratorConfig(draft.getGeneratorConfig());
            ctx.actions().savePoleDesign(saved);
            ctx.state().setPoleDesignerEditingId(saved.getId());
            draft = saved.copy();
        } else {
            ctx.actions().savePoleDesign(draft);
        }
        towerSession.syncParametricConfigToSelectedLine(draft);
        towerSession.commitFootprintBaselineAfterSave();
        assignImString(designNameBuffer, draft.getName());
        ctx.state().getDesignDraftHistory().clear();
        captureOpenedBaseline();
        return true;
    }

    private static PoleDesign newBlankDesign() {
        PoleDesign design = new PoleDesign(PlotI18n.tr("plugin.powerline.design.new_name"));
        design.addLayer(new PoleLayer(
            PoleLayer.Shape.COLUMN,
            4,
            MaterialMix.single(PowerLineFootprint.DEFAULT_POLE_MATERIAL)));
        return design;
    }

    private String defaultSaveAsName() {
        String base = draft != null ? draft.getName() : "";
        if (editScope == PoleDesignerEditScope.LINE_INSTANCE) {
            base = PlotI18n.tr("plugin.powerline.design.new_name");
        }
        return base + " Copy";
    }

    private static void assignImString(ImString buffer, String text) {
        String value = text != null ? text : "";
        if (value.length() >= NAME_BUFFER_CAPACITY) {
            value = value.substring(0, NAME_BUFFER_CAPACITY - 1);
        }
        buffer.set(value);
    }
}
