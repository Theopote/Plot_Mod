package com.plot.plugin.building.ui;

import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.model.BuildingFootprint.RoofType;
import com.plot.plugin.building.preset.BuildingPreset;
import com.plot.plugin.building.preset.BuildingPresetCatalog;
import com.plot.plugin.ui.PluginSelectableCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.dialog.DialogStyleManager;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 独立建筑样式预设浏览器浮动窗口（Master-Detail 布局）：
 * <ul>
 *     <li>顶部：作用目标徽章 + 分类筛选 + 搜索框 + 选择后自动关闭开关</li>
 *     <li>左侧：3D 体素缩略图卡片网格，单击实时套用到当前选中建筑（支持批量）</li>
 *     <li>右侧：交互式 3D 轨道预览 + 规格参数 + 建筑风格描述</li>
 * </ul>
 */
public final class BuildingPresetBrowserPanel {
    public enum FilterTab {
        ALL("plugin.building.preset.tab.all", null),
        RESIDENTIAL(BuildingPreset.Category.RESIDENTIAL.labelKey(), BuildingPreset.Category.RESIDENTIAL),
        COMMERCIAL(BuildingPreset.Category.COMMERCIAL.labelKey(), BuildingPreset.Category.COMMERCIAL),
        CIVIC(BuildingPreset.Category.CIVIC.labelKey(), BuildingPreset.Category.CIVIC),
        INDUSTRIAL(BuildingPreset.Category.INDUSTRIAL.labelKey(), BuildingPreset.Category.INDUSTRIAL);

        private final String labelKey;
        private final BuildingPreset.Category category;

        FilterTab(String labelKey, BuildingPreset.Category category) {
            this.labelKey = labelKey;
            this.category = category;
        }

        public String labelKey() {
            return labelKey;
        }

        public BuildingPreset.Category category() {
            return category;
        }
    }

    private static final float CARD_WIDTH = 128f;
    private static final float CARD_HEIGHT = 152f;
    private static final float CARD_PREVIEW_H = 104f;
    private static final float DETAIL_PANE_MIN_WIDTH = 250f;
    private static final float DETAIL_PANE_RATIO = 0.36f;

    private static final Map<String, BuildingFootprint> SAMPLE_FOOTPRINTS = new ConcurrentHashMap<>();

    private final BuildingUiContext ctx;
    private final BuildingOrbitPreviewRenderer detailOrbit = new BuildingOrbitPreviewRenderer();
    private final ImBoolean open = new ImBoolean(false);
    private final ImBoolean autoCloseOnSelect = new ImBoolean(false);
    private final ImString searchInput = new ImString(96);
    private FilterTab activeTab = FilterTab.ALL;
    private String selectedPresetId;
    private boolean focusPending;

    public BuildingPresetBrowserPanel(BuildingUiContext ctx) {
        this.ctx = ctx;
    }

    public boolean isOpen() {
        return open.get();
    }

    public void open(String initialPresetId) {
        if (initialPresetId != null && !initialPresetId.isBlank()) {
            selectedPresetId = initialPresetId;
        } else if (selectedPresetId == null && !BuildingPresetCatalog.all().isEmpty()) {
            selectedPresetId = BuildingPresetCatalog.all().get(0).id();
        }
        open.set(true);
        focusPending = true;
    }

    public void toggle(String initialPresetId) {
        if (open.get()) {
            close();
        } else {
            open(initialPresetId);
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
        List<BuildingFootprint> targets = ctx.selection().resolve(ctx.project());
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

            String title = PlotI18n.tr("plugin.building.browser.title") + "###building_preset_browser";
            int flags = ImGuiWindowFlags.NoCollapse | ImGuiWindowFlags.NoDocking;
            if (!ImGui.begin(title, open, flags)) {
                ImGui.end();
                return;
            }

            try {
                String sharedId = resolveSharedPresetId(targets);
                renderHeaderBar(targets);
                ImGui.separator();

                float totalW = ImGui.getContentRegionAvailX();
                float footerH = ImGui.getFrameHeightWithSpacing() + 8f;
                float bodyH = Math.max(180f, ImGui.getContentRegionAvailY() - footerH);
                float detailW = Math.max(DETAIL_PANE_MIN_WIDTH, totalW * DETAIL_PANE_RATIO);
                float gridW = Math.max(260f, totalW - detailW - 8f);

                if (ImGui.beginChild("##building_preset_grid", gridW, bodyH, true)) {
                    renderCardGrid(targets, sharedId);
                }
                ImGui.endChild();

                ImGui.sameLine(0f, 8f);

                if (ImGui.beginChild("##building_preset_detail", detailW, bodyH, true)) {
                    renderDetailPane(sharedId);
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

    private void renderHeaderBar(List<BuildingFootprint> targets) {
        String targetText = targets.size() == 1
            ? PlotI18n.tr("plugin.building.browser.target_single", targets.get(0).getName())
            : PlotI18n.tr("plugin.building.browser.target_multi", targets.size());
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.ACCENT_BLUE, targetText);

        String autoCloseLabel = PlotI18n.tr("plugin.building.browser.auto_close");
        float autoCloseW = ImGui.getFrameHeight() + ImGui.getStyle().getItemInnerSpacingX() + ImGui.calcTextSize(autoCloseLabel).x;
        float clearBtnW = searchInput.get().isBlank() ? 0f : ImGui.calcTextSize("×").x + ImGui.getStyle().getFramePaddingX() * 2f + 4f;
        float availW = ImGui.getContentRegionAvailX();
        float searchW = Math.min(240f, Math.max(120f, availW - autoCloseW - clearBtnW - 12f));
        ImGui.setNextItemWidth(searchW);
        ImGui.inputTextWithHint(
            "##building_preset_search",
            PlotI18n.tr("plugin.building.browser.search_hint"),
            searchInput);
        if (!searchInput.get().isBlank()) {
            ImGui.sameLine(0f, 4f);
            if (ImGui.smallButton("×##clear_building_search")) {
                searchInput.set("");
            }
        }
        float rowRightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        if (ImGui.getItemRectMaxX() + 12f + autoCloseW <= rowRightEdge) {
            ImGui.sameLine(0f, 12f);
        }
        ImGui.checkbox(autoCloseLabel, autoCloseOnSelect);

        float pillsRightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        for (int i = 0; i < FilterTab.values().length; i++) {
            FilterTab tab = FilterTab.values()[i];
            String tabLabel = PlotI18n.tr(tab.labelKey());
            float tabW = ImGui.calcTextSize(tabLabel).x + ImGui.getStyle().getFramePaddingX() * 2f;
            if (i > 0 && ImGui.getItemRectMaxX() + 4f + tabW <= pillsRightEdge) {
                ImGui.sameLine(0f, 4f);
            }
            boolean selected = activeTab == tab;
            if (selected) {
                ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
            }
            if (ImGui.button(tabLabel + "##btab_" + tab.name())) {
                activeTab = tab;
            }
            if (selected) {
                ImGui.popStyleColor();
            }
        }
    }

    private void renderCardGrid(List<BuildingFootprint> targets, String sharedId) {
        List<BuildingPreset> presets = filterPresets(activeTab, searchInput.get());
        if (presets.isEmpty()) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.browser.empty_result"));
            return;
        }
        float spacing = ImGui.getStyle().getItemSpacingX();
        int columns = Math.max(1, (int) ((ImGui.getContentRegionAvailX() + spacing) / (CARD_WIDTH + spacing)));
        ImDrawList draw = ImGui.getWindowDrawList();

        for (int i = 0; i < presets.size(); i++) {
            if (i > 0 && i % columns != 0) {
                ImGui.sameLine(0f, spacing);
            }
            BuildingPreset preset = presets.get(i);
            boolean selected = preset.id().equals(sharedId)
                || (sharedId == null && preset.id().equals(selectedPresetId));
            PluginSelectableCard.Frame frame = PluginSelectableCard.begin(
                "##bpreset_card_" + preset.id(), CARD_WIDTH, CARD_HEIGHT, 4f, selected);
            BuildingFootprint sample = SAMPLE_FOOTPRINTS.computeIfAbsent(
                preset.id(), k -> preset.createPreviewFootprint());
            BuildingOrbitPreviewRenderer.renderStaticThumbnail(
                sample,
                "bpreset_thumb:" + preset.id(),
                draw,
                frame.x0() + 3f,
                frame.y0() + 3f,
                frame.x1() - 3f,
                frame.y0() + CARD_PREVIEW_H);
            float labelY = frame.y0() + CARD_PREVIEW_H + 4f;
            PluginSelectableCard.drawCenteredLabel(
                draw, PlotI18n.tr(preset.labelKey()), frame.x0(), labelY, CARD_WIDTH, frame.labelColor(), 4f);
            String sub = PlotI18n.tr(
                "plugin.building.browser.card_sub",
                preset.floors(),
                roofLabel(preset.roofType()));
            PluginSelectableCard.drawCenteredLabel(
                draw, sub, frame.x0(), labelY + ImGui.getFontSize() + 2f, CARD_WIDTH, frame.secondaryTextColor(), 4f);

            if (frame.clicked()) {
                selectedPresetId = preset.id();
                applyPresetToTargets(targets, preset);
                if (autoCloseOnSelect.get()) {
                    close();
                }
            }
        }
        ImGui.newLine();
    }

    private void renderDetailPane(String sharedId) {
        BuildingPreset preset = BuildingPresetCatalog.find(selectedPresetId);
        if (preset == null && sharedId != null) {
            preset = BuildingPresetCatalog.find(sharedId);
        }
        if (preset == null) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.browser.detail_placeholder"));
            return;
        }
        ImGui.textUnformatted(PlotI18n.tr(preset.labelKey()));
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(preset.category().labelKey()));
        ImGui.spacing();

        detailOrbit.renderToolbar();
        float previewH = Math.max(200f, ImGui.getContentRegionAvailY() * 0.54f);
        BuildingPreset resolved = preset;
        BuildingFootprint sample = SAMPLE_FOOTPRINTS.computeIfAbsent(
            resolved.id(), k -> resolved.createPreviewFootprint());
        detailOrbit.render(sample, "bpreset_detail:" + preset.id(), previewH);
        ImGui.spacing();

        ImGui.textUnformatted(PlotI18n.tr("plugin.building.browser.spec_massing",
            preset.floors(), preset.floorHeight(), preset.floors() * preset.floorHeight()));
        ImGui.textUnformatted(PlotI18n.tr("plugin.building.browser.spec_roof", roofLabel(preset.roofType())));
        if (preset.setbackEnabled()) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.ACCENT_BLUE, PlotI18n.tr(
                "plugin.building.browser.badge_setback",
                preset.setbackStartFloor() + 1,
                preset.setbackInsetBlocks()));
        }
        if (preset.parapetEnabled()) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.ACCENT_BLUE, PlotI18n.tr(
                "plugin.building.browser.badge_parapet", preset.parapetHeight()));
        }
        if (preset.windowBalconyDepth() > 0) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.ACCENT_BLUE, PlotI18n.tr(
                "plugin.building.browser.badge_balcony", preset.windowBalconyDepth()));
        }
        ImGui.separator();
        BuildingUiWidgets.textWrappedSafe(PlotI18n.tr(preset.descriptionKey()));
    }

    private void renderFooterBar() {
        ImGui.separator();
        float closeW = 96f;
        float rightEdge = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.browser.footer_hint"));
        if (ImGui.getItemRectMaxX() + 12f + closeW <= rightEdge) {
            ImGui.sameLine(Math.max(ImGui.getCursorStartPosX(), ImGui.getWindowContentRegionMaxX() - closeW));
        } else {
            ImGui.setCursorPosX(Math.max(ImGui.getCursorStartPosX(), ImGui.getWindowContentRegionMaxX() - closeW));
        }
        if (ImGui.button(PlotI18n.tr("plugin.building.browser.done") + "##close_building_browser", closeW, 0f)) {
            close();
        }
    }

    private void applyPresetToTargets(List<BuildingFootprint> targets, BuildingPreset preset) {
        if (targets.isEmpty() || preset == null) {
            return;
        }
        ctx.pushProjectHistory();
        for (BuildingFootprint building : targets) {
            BuildingCanvasScale scale = BuildingCanvasScale.capture(
                ctx.coordinates(), building.getOuterPoints());
            preset.applyTo(building, scale);
        }
        ctx.invalidatePreview();
    }

    private static String roofLabel(RoofType type) {
        if (type == null) {
            return PlotI18n.tr("plugin.building.roof_flat");
        }
        return switch (type) {
            case FLAT -> PlotI18n.tr("plugin.building.roof_flat");
            case GABLE -> PlotI18n.tr("plugin.building.roof_gable");
            case HIP -> PlotI18n.tr("plugin.building.roof_hip");
            case NONE -> PlotI18n.tr("plugin.building.roof_none");
        };
    }

    static List<BuildingPreset> filterPresets(FilterTab tab, String rawQuery) {
        List<BuildingPreset> source = (tab == null || tab == FilterTab.ALL)
            ? BuildingPresetCatalog.all()
            : BuildingPresetCatalog.byCategory(tab.category());
        if (rawQuery == null || rawQuery.isBlank()) {
            return source;
        }
        String needle = rawQuery.trim().toLowerCase(Locale.ROOT);
        List<BuildingPreset> out = new ArrayList<>();
        for (BuildingPreset preset : source) {
            if (preset.id().toLowerCase(Locale.ROOT).contains(needle)
                    || PlotI18n.tr(preset.labelKey()).toLowerCase(Locale.ROOT).contains(needle)
                    || PlotI18n.tr(preset.descriptionKey()).toLowerCase(Locale.ROOT).contains(needle)) {
                out.add(preset);
            }
        }
        return out;
    }

    static String resolveSharedPresetId(List<BuildingFootprint> targets) {
        if (targets == null || targets.isEmpty()) {
            return null;
        }
        String first = targets.get(0).getPresetId();
        if (first == null || first.isBlank()) {
            return null;
        }
        for (int i = 1; i < targets.size(); i++) {
            if (!first.equals(targets.get(i).getPresetId())) {
                return null;
            }
        }
        return first;
    }
}
