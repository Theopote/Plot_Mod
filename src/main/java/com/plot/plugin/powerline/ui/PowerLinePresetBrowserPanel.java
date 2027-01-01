package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.PoleSpacingProfile;
import com.plot.plugin.powerline.style.PowerLineStyleEditor;
import com.plot.plugin.powerline.style.PowerLineStylePreset;
import com.plot.plugin.powerline.style.PowerLineStylePresetCatalog;
import com.plot.plugin.powerline.style.PowerLineStylePreviewBinding;
import com.plot.plugin.powerline.style.StyleCategory;
import com.plot.plugin.powerline.style.UserPoleDesignTemplateCatalog;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.dialog.DialogStyleManager;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.ImGuiViewport;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 独立杆塔预设浏览器浮动窗口（Master-Detail 布局）：
 * <ul>
 *     <li>顶部：分类标签页 + 搜索框 + 当前作用目标徽章 + “选择后自动关闭”开关</li>
 *     <li>左侧：自适应多列立面图卡片网格，单击即实时试穿（默认不关窗）</li>
 *     <li>右侧：正/侧双视图大图 + 塔高/导线/档距/四角色/参数化规格检验栏</li>
 * </ul>
 */
public final class PowerLinePresetBrowserPanel {
    public enum FilterTab {
        ALL("plugin.powerline.browser.tab.all", null),
        UTILITY(StyleCategory.UTILITY.sectionKey(), StyleCategory.UTILITY),
        TRANSMISSION(StyleCategory.TRANSMISSION.sectionKey(), StyleCategory.TRANSMISSION),
        INDUSTRIAL(StyleCategory.INDUSTRIAL.sectionKey(), StyleCategory.INDUSTRIAL),
        FANTASY(StyleCategory.FANTASY.sectionKey(), StyleCategory.FANTASY),
        USER_TEMPLATES("plugin.powerline.style.section.user_templates", null);

        private final String labelKey;
        private final StyleCategory category;

        FilterTab(String labelKey, StyleCategory category) {
            this.labelKey = labelKey;
            this.category = category;
        }

        public String labelKey() {
            return labelKey;
        }

        public StyleCategory category() {
            return category;
        }
    }

    private static final float DETAIL_PANE_MIN_WIDTH = 240f;
    private static final float DETAIL_PANE_RATIO = 0.32f;

    private final PowerLineUiContext ctx;
    private final Consumer<PoleDesign> deleteTemplateHandler;
    private final PowerLineOrbitPreviewRenderer orbitPreview = new PowerLineOrbitPreviewRenderer();
    private final ImBoolean open = new ImBoolean(false);
    private final ImBoolean autoCloseOnSelect = new ImBoolean(false);
    private final ImString searchInput = new ImString(96);
    private FilterTab activeTab = FilterTab.ALL;
    private String inspectedPresetId;
    private String inspectedUserDesignId;
    private boolean focusPending;

    public PowerLinePresetBrowserPanel(PowerLineUiContext ctx, Consumer<PoleDesign> deleteTemplateHandler) {
        this.ctx = ctx;
        this.deleteTemplateHandler = deleteTemplateHandler;
    }

    public boolean isOpen() {
        return open.get();
    }

    public void open(PowerLineStylePreset initialPreset) {
        if (initialPreset != null) {
            this.inspectedPresetId = initialPreset.getId();
            this.inspectedUserDesignId = null;
        }
        this.open.set(true);
        this.focusPending = true;
    }

    public void toggle(PowerLineStylePreset initialPreset) {
        if (open.get()) {
            close();
        } else {
            open(initialPreset);
        }
    }

    public void close() {
        open.set(false);
        focusPending = false;
    }

    public void render() {
        if (!open.get()) {
            return;
        }
        List<PowerLineFootprint> targets = ctx.selection().resolve(ctx.project());
        if (targets.isEmpty()) {
            close();
            return;
        }

        DialogStyleManager.DialogStyleScope styleScope = DialogStyleManager.applyDialogStyle();
        try {
            ImGuiViewport vp = ImGui.getMainViewport();
            float vw = Math.max(800f, vp.getWorkSizeX());
            float vh = Math.max(600f, vp.getWorkSizeY());
            float initW = Math.min(vw * 0.85f, Math.max(700f, vw * 0.56f));
            float initH = Math.min(vh * 0.85f, Math.max(460f, vh * 0.62f));
            ImGui.setNextWindowSize(initW, initH, ImGuiCond.FirstUseEver);
            ImGui.setNextWindowSizeConstraints(620f, 400f, vw * 0.92f, vh * 0.90f);
            ImGui.setNextWindowBgAlpha(1.0f);
            if (focusPending) {
                float posX = vp.getWorkPosX() + (vw - initW) * 0.45f;
                float posY = vp.getWorkPosY() + (vh - initH) * 0.50f;
                ImGui.setNextWindowPos(posX, posY, ImGuiCond.Appearing);
                ImGui.setNextWindowFocus();
                focusPending = false;
            }

            String title = PlotI18n.tr("plugin.powerline.browser.title") + "###powerline_preset_browser";
            int flags = ImGuiWindowFlags.NoCollapse | ImGuiWindowFlags.NoDocking;
            if (!ImGui.begin(title, open, flags)) {
                ImGui.end();
                return;
            }

            try {
                PowerLineFootprint singleLine = targets.size() == 1 ? targets.get(0) : null;
                String sharedPresetId = resolveSharedBasePresetId(targets);
                renderHeaderBar(targets);
                ImGui.separator();

                float totalW = ImGui.getContentRegionAvail().x;
                float footerH = ImGui.getFrameHeightWithSpacing() + 8f;
                float bodyH = Math.max(180f, ImGui.getContentRegionAvail().y - footerH);
                float detailW = Math.max(DETAIL_PANE_MIN_WIDTH, totalW * DETAIL_PANE_RATIO);
                float gridW = Math.max(260f, totalW - detailW - 8f);

                if (ImGui.beginChild("##preset_browser_grid", gridW, bodyH, true)) {
                    renderCardGrid(targets, singleLine, sharedPresetId);
                }
                ImGui.endChild();

                ImGui.sameLine(0f, 8f);

                if (ImGui.beginChild("##preset_browser_detail", detailW, bodyH, true)) {
                    renderDetailPane(targets, singleLine, sharedPresetId);
                }
                ImGui.endChild();

                renderFooterBar();
            } finally {
                ImGui.end();
            }
        } finally {
            DialogStyleManager.popDialogStyle(styleScope);
        }
    }

    private void renderHeaderBar(List<PowerLineFootprint> targets) {
        String targetText = targets.size() == 1
            ? PlotI18n.tr("plugin.powerline.browser.target_single", targets.get(0).getName())
            : PlotI18n.tr("plugin.powerline.browser.target_multi", targets.size());
        PowerLineUiWidgets.textColored(PluginUiColors.ACCENT_BLUE, targetText);

        String autoCloseLabel = PlotI18n.tr("plugin.powerline.browser.auto_close");
        float autoCloseW = ImGui.getFrameHeight() + ImGui.getStyle().getItemInnerSpacingX() + ImGui.calcTextSize(autoCloseLabel).x;
        float clearBtnW = searchInput.get().isBlank() ? 0f : ImGui.calcTextSize("×").x + ImGui.getStyle().getFramePaddingX() * 2f + 4f;
        float availW = ImGui.getContentRegionAvailX();
        float searchW = Math.min(240f, Math.max(120f, availW - autoCloseW - clearBtnW - 12f));
        ImGui.setNextItemWidth(searchW);
        ImGui.inputTextWithHint(
            "##preset_browser_search",
            PlotI18n.tr("plugin.powerline.browser.search_hint"),
            searchInput);
        if (!searchInput.get().isBlank()) {
            ImGui.sameLine(0f, 4f);
            if (ImGui.smallButton("×##clear_preset_search")) {
                searchInput.set("");
            }
        }
        float rowRightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        if (ImGui.getItemRectMaxX() + 12f + autoCloseW <= rowRightEdge) {
            ImGui.sameLine(0f, 12f);
        }
        ImGui.checkbox(autoCloseLabel, autoCloseOnSelect);

        // 分类标签条（窄窗口自动折行）
        float pillsRightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        for (int i = 0; i < FilterTab.values().length; i++) {
            FilterTab tab = FilterTab.values()[i];
            String visibleLabel = PlotI18n.tr(tab.labelKey());
            float tabW = ImGui.calcTextSize(visibleLabel).x + ImGui.getStyle().getFramePaddingX() * 2f;
            if (i > 0 && ImGui.getItemRectMaxX() + 4f + tabW <= pillsRightEdge) {
                ImGui.sameLine(0f, 4f);
            }
            boolean selected = activeTab == tab;
            if (selected) {
                ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
            }
            if (ImGui.button(visibleLabel + "##tab_" + tab.name())) {
                activeTab = tab;
            }
            if (selected) {
                ImGui.popStyleColor();
            }
        }
    }

    private void renderCardGrid(
            List<PowerLineFootprint> targets,
            PowerLineFootprint singleLine,
            String sharedPresetId) {
        String query = searchInput.get();
        int columns = computeColumns();
        float spacing = ImGui.getStyle().getItemSpacingX();
        PowerLineFootprint previewRef = singleLine != null ? singleLine : targets.get(0);

        int rendered = 0;
        if (activeTab != FilterTab.USER_TEMPLATES) {
            List<PowerLineStylePreset> filtered = filterPresets(activeTab, query);
            for (PowerLineStylePreset preset : filtered) {
                if (rendered > 0 && rendered % columns != 0) {
                    ImGui.sameLine(0f, spacing);
                }
                boolean selected = preset.getId().equals(sharedPresetId);
                String label = PlotI18n.tr(preset.getLabelKey());
                boolean clicked = PowerLineStyleCardRenderer.renderStyleCard(
                    preset, label, selected, previewRef, ctx.designResolver());
                if (clicked) {
                    inspectedPresetId = preset.getId();
                    inspectedUserDesignId = null;
                    applyPresetToTargets(targets, preset);
                    if (autoCloseOnSelect.get()) {
                        close();
                    }
                }
                rendered++;
            }
        }

        if (activeTab == FilterTab.ALL || activeTab == FilterTab.USER_TEMPLATES) {
            List<PoleDesign> templates = filterUserTemplates(
                UserPoleDesignTemplateCatalog.listTemplates(ctx.state().getDesignProject()),
                query);
            if (!templates.isEmpty() && activeTab == FilterTab.ALL && rendered > 0) {
                ImGui.newLine();
                ImGui.separator();
                PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.section.user_templates"));
                rendered = 0;
            }
            for (PoleDesign template : templates) {
                if (rendered > 0 && rendered % columns != 0) {
                    ImGui.sameLine(0f, spacing);
                }
                PowerLineStylePreset asPreset = UserPoleDesignTemplateCatalog.toPreset(template, previewRef);
                boolean selected = asPreset.getId().equals(sharedPresetId);
                PowerLineStyleCardRenderer.UserTemplateCardResult result =
                    PowerLineStyleCardRenderer.renderUserTemplateCard(
                        template,
                        selected,
                        previewRef);
                if (result.clicked()) {
                    inspectedPresetId = null;
                    inspectedUserDesignId = template.getId();
                    applyUserTemplateToTargets(targets, template);
                    if (autoCloseOnSelect.get()) {
                        close();
                    }
                }
                if (result.deleteRequested()) {
                    ctx.state().requestDeleteUserTemplate(template.getId());
                    if (deleteTemplateHandler != null) {
                        deleteTemplateHandler.accept(template);
                    }
                }
                rendered++;
            }
        }

        if (rendered == 0) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.browser.empty_result"));
        } else {
            ImGui.newLine();
        }
    }

    private void renderDetailPane(
            List<PowerLineFootprint> targets,
            PowerLineFootprint singleLine,
            String sharedPresetId) {
        PoleDesign userDesign = resolveInspectedUserDesign();
        PowerLineStylePreset preset = resolveInspectedPreset(sharedPresetId);
        if (userDesign != null) {
            PowerLineStylePreset asPreset = UserPoleDesignTemplateCatalog.toPreset(
                userDesign,
                singleLine != null ? singleLine : targets.get(0));
            PowerLineUiWidgets.text(userDesign.getName());
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.style.section.user_templates"));
            ImGui.spacing();
            orbitPreview.renderToolbar();
            float previewH = Math.max(220f, ImGui.getContentRegionAvail().y * 0.56f);
            orbitPreview.render(userDesign, "user:" + userDesign.getId(), previewH);
            ImGui.spacing();
            renderSpecs(asPreset, userDesign);
            return;
        }
        if (preset == null) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.browser.detail_placeholder"));
            return;
        }

        PowerLineUiWidgets.text(PlotI18n.tr(preset.getLabelKey()));
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr(preset.getCategory().sectionKey()));
        ImGui.spacing();

        PoleDesign previewDesign = PowerLineStylePreviewBinding.previewDesign(preset);
        orbitPreview.renderToolbar();
        float previewH = Math.max(220f, ImGui.getContentRegionAvail().y * 0.56f);
        orbitPreview.render(previewDesign, "preset:" + preset.getId(), previewH);
        ImGui.spacing();
        renderSpecs(preset, previewDesign);
        ImGui.separator();
        PowerLineUiWidgets.text(PlotI18n.tr(preset.getDescriptionKey()));
    }

    private void renderSpecs(PowerLineStylePreset preset, PoleDesign design) {
        if (design != null) {
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.preview_height", design.totalHeight()));
        }
        if (preset != null) {
            PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.style.preview_wires", preset.attachmentChannelCount()));
            PoleSpacingProfile sp = preset.getSpacingProfile();
            PowerLineUiWidgets.text(PlotI18n.tr(
                "plugin.powerline.browser.spec_spacing",
                (int) Math.round(sp.denseMaxSpacing()),
                (int) Math.round(sp.preferred()),
                (int) Math.round(sp.sparseMaxSpacing())));
            boolean hasFamily = preset.getTowerFamilyId() != null && !preset.getTowerFamilyId().isBlank();
            boolean parametric = preset.getDefinition() != null && preset.getDefinition().hasParametricConfig();
            if (hasFamily) {
                PowerLineUiWidgets.textColored(
                    PluginUiColors.ACCENT_BLUE,
                    PlotI18n.tr("plugin.powerline.browser.badge_family"));
            }
            if (parametric) {
                PowerLineUiWidgets.textColored(
                    PluginUiColors.ACCENT_BLUE,
                    PlotI18n.tr("plugin.powerline.browser.badge_parametric"));
            }
        }
    }

    private void renderFooterBar() {
        ImGui.separator();
        float closeW = 96f;
        float rightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.browser.footer_hint"));
        if (ImGui.getItemRectMaxX() + 12f + closeW <= rightEdge) {
            ImGui.sameLine(Math.max(ImGui.getCursorStartPosX(), ImGui.getWindowContentRegionMaxX() - closeW));
        } else {
            ImGui.setCursorPosX(Math.max(ImGui.getCursorStartPosX(), ImGui.getWindowContentRegionMaxX() - closeW));
        }
        if (ImGui.button(PlotI18n.tr("plugin.powerline.browser.done") + "##close_browser", closeW, 0f)) {
            close();
        }
    }

    private void applyPresetToTargets(List<PowerLineFootprint> targets, PowerLineStylePreset preset) {
        if (targets.size() == 1) {
            PowerLineFootprint line = targets.get(0);
            ctx.pushEditSnapshot();
            PowerLineStyleEditor.selectPreset(line, preset);
            ctx.state().notifyStyleGalleryCategory(preset.getCategory());
            ctx.invalidatePreview();
        } else {
            ctx.actions().applyStylePresetToSelected(preset);
        }
    }

    private void applyUserTemplateToTargets(List<PowerLineFootprint> targets, PoleDesign template) {
        if (targets.isEmpty() || template == null) {
            return;
        }
        ctx.pushEditSnapshot();
        for (PowerLineFootprint line : targets) {
            PowerLineStyleEditor.selectUserTemplate(line, template, ctx.state().getDesignProject());
        }
        ctx.invalidatePreview();
    }

    private PoleDesign resolveInspectedUserDesign() {
        if (inspectedUserDesignId == null || inspectedUserDesignId.isBlank()) {
            return null;
        }
        for (PoleDesign d : UserPoleDesignTemplateCatalog.listTemplates(ctx.state().getDesignProject())) {
            if (inspectedUserDesignId.equals(d.getId())) {
                return d;
            }
        }
        return null;
    }

    private PowerLineStylePreset resolveInspectedPreset(String sharedPresetId) {
        if (inspectedPresetId != null) {
            PowerLineStylePreset found = PowerLineStylePresetCatalog.find(inspectedPresetId);
            if (found != null) {
                return found;
            }
        }
        if (sharedPresetId != null) {
            return PowerLineStylePresetCatalog.find(sharedPresetId);
        }
        return null;
    }

    private static int computeColumns() {
        float cardW = PowerLineStyleCardRenderer.cardWidth();
        float spacing = ImGui.getStyle().getItemSpacingX();
        float avail = ImGui.getContentRegionAvail().x;
        return Math.max(1, (int) ((avail + spacing) / (cardW + spacing)));
    }

    static List<PowerLineStylePreset> filterPresets(FilterTab tab, String rawQuery) {
        List<PowerLineStylePreset> source = (tab == null || tab == FilterTab.ALL)
            ? PowerLineStylePresetCatalog.defaultPresets()
            : (tab.category() != null
                ? PowerLineStylePresetCatalog.presetsByCategory(tab.category())
                : List.of());
        if (rawQuery == null || rawQuery.isBlank()) {
            return source;
        }
        String needle = rawQuery.trim().toLowerCase(Locale.ROOT);
        List<PowerLineStylePreset> out = new ArrayList<>();
        for (PowerLineStylePreset preset : source) {
            if (matchesSearch(preset, needle)) {
                out.add(preset);
            }
        }
        return out;
    }

    static boolean matchesSearch(PowerLineStylePreset preset, String normalizedNeedle) {
        if (preset == null || normalizedNeedle == null || normalizedNeedle.isBlank()) {
            return true;
        }
        if (preset.getId().toLowerCase(Locale.ROOT).contains(normalizedNeedle)) {
            return true;
        }
        String label = PlotI18n.tr(preset.getLabelKey()).toLowerCase(Locale.ROOT);
        if (label.contains(normalizedNeedle)) {
            return true;
        }
        String desc = PlotI18n.tr(preset.getDescriptionKey()).toLowerCase(Locale.ROOT);
        return desc.contains(normalizedNeedle);
    }

    static List<PoleDesign> filterUserTemplates(List<PoleDesign> templates, String rawQuery) {
        if (templates == null || templates.isEmpty()) {
            return List.of();
        }
        if (rawQuery == null || rawQuery.isBlank()) {
            return templates;
        }
        String needle = rawQuery.trim().toLowerCase(Locale.ROOT);
        List<PoleDesign> out = new ArrayList<>();
        for (PoleDesign design : templates) {
            if (design != null && design.getName() != null
                    && design.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                out.add(design);
            }
        }
        return out;
    }

    static String resolveSharedBasePresetId(List<PowerLineFootprint> targets) {
        if (targets == null || targets.isEmpty()) {
            return null;
        }
        String first = targets.get(0).getStylePresetId();
        if (first == null || first.isBlank()) {
            return null;
        }
        for (int i = 1; i < targets.size(); i++) {
            if (!first.equals(targets.get(i).getStylePresetId())) {
                return null;
            }
        }
        return first;
    }
}
