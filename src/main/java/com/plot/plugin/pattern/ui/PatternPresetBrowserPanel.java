package com.plot.plugin.pattern.ui;

import com.plot.core.material.BlockColorRegistry;
import com.plot.plugin.pattern.PatternPreviewFingerprint;
import com.plot.plugin.pattern.model.PatternBorderConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternPreset;
import com.plot.plugin.pattern.model.PatternPresetLibrary;
import com.plot.plugin.pattern.model.PatternSource;
import com.plot.plugin.pattern.model.PatternTypeCatalog;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.utils.ImStringUtf8;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 独立的图案预设浏览器浮窗（Master-Detail 布局）。
 * <p>
 * 顶部支持分类筛选、关键词搜索与「选择后自动关闭」；左侧网格单击卡片实时应用到当前选中区域；
 * 右侧大图实时把选中预设投影到当前真实区域轮廓（含孔洞与边框），并提供用户预设管理。
 */
public final class PatternPresetBrowserPanel {
    private static final float CARD_WIDTH = 122f;
    private static final float CARD_HEIGHT = 144f;
    private static final float CARD_SPACING = 8f;
    private static final float DETAIL_WIDTH = 278f;
    private static final int DETAIL_PREVIEW_CELLS = 64;

    private static final String FILTER_ALL = "all";
    private static final String FILTER_BORDERED = "bordered";
    private static final String FILTER_MINE = "mine";

    private static final int COLOR_WINDOW_BG = 0xFF181C22;
    private static final int COLOR_CHILD_BG = 0xFF1E232B;
    private static final int COLOR_CARD_BG = 0xFF252B35;
    private static final int COLOR_CARD_HOVER = 0xFF2D3542;
    private static final int COLOR_CARD_SELECTED = 0xFF243B55;
    private static final int COLOR_CARD_BORDER = 0xFF3A4352;
    private static final int COLOR_CARD_BORDER_SELECTED = 0xFF5FA8FF;

    private final PatternUiContext ctx;
    private final PatternPresetPreviewCache thumbCache = new PatternPresetPreviewCache();
    private final ImBoolean open = new ImBoolean(false);
    private final ImBoolean autoClose = new ImBoolean(false);
    private final ImString searchBuf = new ImString(128);
    private final ImString renameBuf = new ImString(64);

    private String activeFilter = FILTER_ALL;
    private String selectedPresetId;
    private String renamingPresetId;
    private String pendingDeletePresetId;
    private String pendingDeletePresetName;
    private boolean openDeleteConfirmNextFrame;

    private String cachedDetailKey;
    private PatternPreviewBuckets cachedDetailBuckets;

    public PatternPresetBrowserPanel(PatternUiContext ctx) {
        this.ctx = ctx;
    }

    public boolean isOpen() {
        return open.get();
    }

    public void open() {
        open.set(true);
        cachedDetailKey = null;
    }

    public void toggle() {
        if (open.get()) {
            open.set(false);
        } else {
            open();
        }
    }

    public void invalidateCache() {
        thumbCache.invalidate();
        cachedDetailKey = null;
    }

    public void render() {
        if (!open.get()) {
            return;
        }
        PatternPresetLibrary library = ctx.actions().getPresetLibrary();
        if (library == null) {
            return;
        }

        float vpW = ImGui.getMainViewport().getWorkSizeX();
        float vpH = ImGui.getMainViewport().getWorkSizeY();
        float vpX = ImGui.getMainViewport().getWorkPosX();
        float vpY = ImGui.getMainViewport().getWorkPosY();
        float winW = Math.max(660f, Math.min(vpW * 0.62f, 960f));
        float winH = Math.max(440f, Math.min(vpH * 0.68f, 700f));
        ImGui.setNextWindowPos(vpX + (vpW - winW) * 0.5f, vpY + (vpH - winH) * 0.5f, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(winW, winH, ImGuiCond.FirstUseEver);

        var sectionColors = com.plot.plugin.ui.PluginSectionColors.current();
        ImGui.pushStyleColor(ImGuiCol.WindowBg, sectionColors.surface);
        ImGui.pushStyleColor(ImGuiCol.ChildBg, sectionColors.headerBg);
        try {
            if (ImGui.begin(
                    PlotI18n.tr("plugin.pattern.preset_browser.title") + "##pattern_preset_browser",
                    open,
                    ImGuiWindowFlags.NoCollapse)) {
                renderTopBar();
                renderCategoryPills();
                ImGui.separator();

                List<PatternPreset> filtered = collectFilteredPresets(library);
                PatternPreset selected = resolveSelectedPreset(filtered, library);

                float footerH = ImGui.getFrameHeightWithSpacing() + 10f;
                float bodyH = Math.max(200f, ImGui.getContentRegionAvailY() - footerH);
                float leftW = Math.max(240f, ImGui.getContentRegionAvailX() - DETAIL_WIDTH - 8f);

                ImGui.beginChild("##pattern_preset_grid", leftW, bodyH, true);
                renderCardGrid(filtered, selected, library.getPluginDataDir());
                ImGui.endChild();

                ImGui.sameLine(0f, 8f);

                ImGui.beginChild("##pattern_preset_detail", DETAIL_WIDTH, bodyH, true);
                renderDetailPane(selected, library.getPluginDataDir());
                ImGui.endChild();

                renderFooter();
            }
            ImGui.end();
        } finally {
            ImGui.popStyleColor(2);
        }

        renderDeleteConfirmModal();
    }

    private void renderTopBar() {
        List<PatternFootprint> targets = ctx.selection().resolve(ctx.project());
        String targetText;
        if (targets.size() > 1) {
            targetText = PlotI18n.tr("plugin.pattern.preset_browser.target_multi", targets.size());
        } else {
            PatternFootprint primary = ctx.selection().primary(ctx.project());
            targetText = primary != null
                ? PlotI18n.tr("plugin.pattern.preset_browser.target_single", primary.getName())
                : PlotI18n.tr("plugin.pattern.preset_browser.target_none");
        }
        PatternUiWidgets.textColoredWrapped(PluginUiColors.ACCENT_BLUE, targetText);

        ImGui.setNextItemWidth(Math.min(240f, Math.max(120f, ImGui.getContentRegionAvailX() * 0.55f)));
        ImGui.inputTextWithHint(
            "##pattern_preset_search",
            PlotI18n.tr("plugin.pattern.preset_browser.search_hint"),
            searchBuf);
        if (!ImStringUtf8.read(searchBuf).isEmpty()) {
            ImGui.sameLine(0f, 4f);
            if (ImGui.smallButton("×##pattern_preset_clear_search")) {
                searchBuf.set("");
            }
        }
        ImGui.sameLine(0f, 12f);
        ImGui.checkbox(PlotI18n.tr("plugin.pattern.preset_browser.auto_close"), autoClose);
    }

    private void renderCategoryPills() {
        float pillMaxX = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        float padX = ImGui.getStyle().getFramePaddingX() * 2f;
        renderFilterPill(PlotI18n.tr("plugin.pattern.preset_browser.cat_all"), FILTER_ALL);
        for (PatternTypeCatalog.Category cat : PatternTypeCatalog.categories()) {
            String label = PlotI18n.tr(cat.labelKey());
            if (ImGui.getItemRectMaxX() + 4f + ImGui.calcTextSize(label).x + padX < pillMaxX) {
                ImGui.sameLine(0f, 4f);
            }
            renderFilterPill(label, cat.labelKey());
        }
        String borderedLabel = PlotI18n.tr("plugin.pattern.preset_browser.cat_bordered");
        if (ImGui.getItemRectMaxX() + 4f + ImGui.calcTextSize(borderedLabel).x + padX < pillMaxX) {
            ImGui.sameLine(0f, 4f);
        }
        renderFilterPill(borderedLabel, FILTER_BORDERED);
        String mineLabel = PlotI18n.tr("plugin.pattern.preset_browser.cat_mine");
        if (ImGui.getItemRectMaxX() + 4f + ImGui.calcTextSize(mineLabel).x + padX < pillMaxX) {
            ImGui.sameLine(0f, 4f);
        }
        renderFilterPill(mineLabel, FILTER_MINE);
    }

    private void renderFilterPill(String label, String key) {
        boolean active = key.equals(activeFilter);
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(label + "##pp_cat_" + key)) {
            activeFilter = key;
        }
        if (active) {
            ImGui.popStyleColor();
        }
    }

    private List<PatternPreset> collectFilteredPresets(PatternPresetLibrary library) {
        List<PatternPreset> sourceList = new ArrayList<>();
        if (FILTER_MINE.equals(activeFilter)) {
            sourceList.addAll(library.getUserPresets());
        } else {
            sourceList.addAll(library.getBuiltInPresets());
            sourceList.addAll(library.getUserPresets());
        }

        String query = ImStringUtf8.read(searchBuf).trim().toLowerCase(Locale.ROOT);
        List<PatternPreset> out = new ArrayList<>(sourceList.size());
        for (PatternPreset preset : sourceList) {
            if (!matchesCategory(preset, activeFilter)) {
                continue;
            }
            if (!query.isEmpty() && !matchesQuery(preset, query)) {
                continue;
            }
            out.add(preset);
        }
        return out;
    }

    private static boolean matchesCategory(PatternPreset preset, String filter) {
        if (FILTER_ALL.equals(filter)) {
            return true;
        }
        if (FILTER_MINE.equals(filter)) {
            return !preset.isBuiltIn();
        }
        if (FILTER_BORDERED.equals(filter)) {
            return preset.getBorderConfig().isEnabled();
        }
        if (preset.getSource() != PatternSource.PROCEDURAL) {
            return false;
        }
        ProceduralPatternConfig.PatternType type = preset.getProceduralConfig().getType();
        for (PatternTypeCatalog.Category cat : PatternTypeCatalog.categories()) {
            if (cat.labelKey().equals(filter)) {
                return cat.types().contains(type);
            }
        }
        return false;
    }

    private static boolean matchesQuery(PatternPreset preset, String query) {
        if (preset.getDisplayName().toLowerCase(Locale.ROOT).contains(query)) {
            return true;
        }
        if (preset.getDisplayDescription().toLowerCase(Locale.ROOT).contains(query)) {
            return true;
        }
        if (preset.getSource() == PatternSource.PROCEDURAL) {
            ProceduralPatternConfig cfg = preset.getProceduralConfig();
            String typeLabel = PatternUiWidgets.patternTypeLabel(cfg.getType()).toLowerCase(Locale.ROOT);
            if (typeLabel.contains(query)) {
                return true;
            }
            for (String mat : cfg.getMaterials()) {
                if (mat.toLowerCase(Locale.ROOT).contains(query)) {
                    return true;
                }
            }
        }
        return false;
    }

    private PatternPreset resolveSelectedPreset(List<PatternPreset> filtered, PatternPresetLibrary library) {
        if (selectedPresetId != null) {
            for (PatternPreset p : filtered) {
                if (selectedPresetId.equals(p.getId())) {
                    return p;
                }
            }
            PatternPreset fromLib = library.getPreset(selectedPresetId);
            if (fromLib != null) {
                return fromLib;
            }
        }
        if (!filtered.isEmpty()) {
            selectedPresetId = filtered.getFirst().getId();
            return filtered.getFirst();
        }
        return null;
    }

    private void renderCardGrid(List<PatternPreset> presets, PatternPreset selected, Path pluginDataDir) {
        if (presets.isEmpty()) {
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.preset_browser.empty"));
            return;
        }

        float availX = ImGui.getContentRegionAvailX();
        int columns = Math.max(1, (int) Math.floor((availX + CARD_SPACING) / (CARD_WIDTH + CARD_SPACING)));
        ImDrawList draw = ImGui.getWindowDrawList();

        for (int i = 0; i < presets.size(); i++) {
            PatternPreset preset = presets.get(i);
            if (i % columns != 0) {
                ImGui.sameLine(0f, CARD_SPACING);
            }
            boolean isSelected = selected != null && preset.getId().equals(selected.getId());
            ImVec2 cursor = ImGui.getCursorScreenPos();
            float x0 = cursor.x;
            float y0 = cursor.y;
            float x1 = x0 + CARD_WIDTH;
            float y1 = y0 + CARD_HEIGHT;

            ImGui.invisibleButton("##pp_card_" + preset.getId(), CARD_WIDTH, CARD_HEIGHT);
            boolean hovered = ImGui.isItemHovered();
            if (ImGui.isItemClicked(0)) {
                selectedPresetId = preset.getId();
                renamingPresetId = null;
                ctx.actions().loadPresetToSelected(preset);
                if (autoClose.get()) {
                    open.set(false);
                }
            }

            int bg = isSelected ? COLOR_CARD_SELECTED : (hovered ? COLOR_CARD_HOVER : COLOR_CARD_BG);
            int borderCol = isSelected ? COLOR_CARD_BORDER_SELECTED : COLOR_CARD_BORDER;
            draw.addRectFilled(x0, y0, x1, y1, bg, 5f);
            draw.addRect(x0, y0, x1, y1, borderCol, 5f, 0, isSelected ? 2f : 1f);

            // 缩略图区域
            float thumbPad = 7f;
            float thumbX0 = x0 + thumbPad;
            float thumbY0 = y0 + thumbPad;
            float thumbX1 = x1 - thumbPad;
            float thumbY1 = y0 + CARD_WIDTH - 20f;
            draw.addRectFilled(thumbX0, thumbY0, thumbX1, thumbY1, 0xFF14181E, 3f);
            PatternPreviewBuckets buckets = thumbCache.resolve(preset, pluginDataDir);
            PatternPreviewRasterDraw.drawBuckets(draw, buckets, thumbX0 + 1f, thumbY0 + 1f, thumbX1 - 1f, thumbY1 - 1f);
            draw.addRect(thumbX0, thumbY0, thumbX1, thumbY1, 0x44FFFFFF, 3f);

            // 带边框角标
            if (preset.getBorderConfig().isEnabled()) {
                draw.addRectFilled(thumbX1 - 28f, thumbY0 + 3f, thumbX1 - 3f, thumbY0 + 17f, 0xCC2B5B84, 3f);
                draw.addText(thumbX1 - 24f, thumbY0 + 3f, 0xFFEAF4FF, PlotI18n.tr("plugin.pattern.preset_browser.badge_border"));
            }

            // 名称与类型副标题
            String name = truncateText(preset.getDisplayName(), CARD_WIDTH - 12f);
            draw.addText(x0 + 6f, thumbY1 + 5f, 0xFFF0F4FA, name);
            String sub = preset.getSource() == PatternSource.IMAGE
                ? PlotI18n.tr("plugin.pattern.source.image")
                : PatternUiWidgets.patternTypeLabel(preset.getProceduralConfig().getType());
            draw.addText(x0 + 6f, thumbY1 + 21f, 0xFF98A4B3, truncateText(sub, CARD_WIDTH - 12f));
        }
    }

    private void renderDetailPane(PatternPreset selected, Path pluginDataDir) {
        if (selected == null) {
            PatternUiWidgets.textColoredWrapped(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.pattern.preset_browser.select_hint"));
            return;
        }

        ImGui.textUnformatted(selected.getDisplayName());
        String subLabel = selected.getSource() == PatternSource.IMAGE
            ? PlotI18n.tr("plugin.pattern.source.image")
            : PatternUiWidgets.patternTypeLabel(selected.getProceduralConfig().getType());
        PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, subLabel + (selected.isBuiltIn() ? "" : " · " + PlotI18n.tr("plugin.pattern.preset_scope_user")));
        ImGui.spacing();

        // 实时大图预览（直接投影到当前选中区域的真实轮廓与孔洞上）
        float previewSize = Math.max(160f, ImGui.getContentRegionAvailX());
        float previewH = Math.min(200f, previewSize * 0.78f);
        ImVec2 p0 = ImGui.getCursorScreenPos();
        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(p0.x, p0.y, p0.x + previewSize, p0.y + previewH, 0xFF14181E, 4f);
        PatternPreviewBuckets detailBuckets = resolveDetailBuckets(selected, pluginDataDir);
        drawFittedBuckets(draw, detailBuckets, p0.x + 6f, p0.y + 6f, p0.x + previewSize - 6f, p0.y + previewH - 6f);
        draw.addRect(p0.x, p0.y, p0.x + previewSize, p0.y + previewH, COLOR_CARD_BORDER, 4f);
        ImGui.dummy(previewSize, previewH);

        ImGui.spacing();

        // 规格摘要
        if (selected.getSource() == PatternSource.PROCEDURAL) {
            ProceduralPatternConfig cfg = selected.getProceduralConfig();
            ImGui.text(PlotI18n.tr("plugin.pattern.preset_browser.spec_tile", cfg.getTileSize()));
            if (Math.abs(cfg.getAngleDegrees()) > 1e-3) {
                ImGui.text(PlotI18n.tr("plugin.pattern.preset_browser.spec_angle", cfg.getAngleDegrees()));
            }
            ImGui.spacing();
            renderMaterialSwatches(cfg.getMaterials());
        } else {
            ImGui.textUnformatted(PlotI18n.tr("plugin.pattern.source.image"));
        }

        PatternBorderConfig border = selected.getBorderConfig();
        if (border.isEnabled()) {
            ImGui.spacing();
            renderSingleSwatchLine(
                PlotI18n.tr("plugin.pattern.preset_browser.spec_border", border.getBorderWidth()),
                border.getPrimaryBorderMaterial());
        }

        String desc = selected.getDisplayDescription();
        if (desc != null && !desc.isBlank()) {
            ImGui.spacing();
            PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, desc);
        }

        // 用户预设管理操作
        if (!selected.isBuiltIn()) {
            ImGui.spacing();
            ImGui.separator();
            ImGui.spacing();
            renderUserPresetActions(selected);
        }
    }

    private void renderUserPresetActions(PatternPreset selected) {
        if (selected.getId().equals(renamingPresetId)) {
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
            boolean enter = ImGui.inputText(
                "##pp_rename_input",
                renameBuf,
                ImGuiInputTextFlags.EnterReturnsTrue);
            if (enter || ImGui.smallButton(PlotI18n.tr("plugin.pattern.preset_browser.confirm_rename"))) {
                String newName = ImStringUtf8.read(renameBuf).trim();
                if (!newName.isEmpty()) {
                    PatternPreset updated = selected.copy();
                    updated.setName(newName);
                    ctx.actions().updatePreset(updated);
                }
                renamingPresetId = null;
            }
            ImGui.sameLine(0f, 6f);
            if (ImGui.smallButton(PlotI18n.tr("plugin.pattern.preset_cancel"))) {
                renamingPresetId = null;
            }
            return;
        }

        float maxX = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        float padX = ImGui.getStyle().getFramePaddingX() * 2f;
        if (ImGui.smallButton(PlotI18n.tr("plugin.pattern.preset_browser.rename"))) {
            renamingPresetId = selected.getId();
            renameBuf.set(selected.getName() != null ? selected.getName() : "");
        }
        String dupLabel = PlotI18n.tr("plugin.pattern.preset_browser.duplicate");
        if (ImGui.getItemRectMaxX() + 6f + ImGui.calcTextSize(dupLabel).x + padX < maxX) {
            ImGui.sameLine(0f, 6f);
        }
        if (ImGui.smallButton(dupLabel)) {
            ctx.actions().duplicatePreset(selected, selected.getDisplayName() + PlotI18n.tr("plugin.pattern.preset_browser.copy_suffix"));
        }
        PatternFootprint primary = ctx.selection().primary(ctx.project());
        if (primary != null) {
            String ovrLabel = PlotI18n.tr("plugin.pattern.preset_browser.overwrite");
            if (ImGui.getItemRectMaxX() + 6f + ImGui.calcTextSize(ovrLabel).x + padX < maxX) {
                ImGui.sameLine(0f, 6f);
            }
            if (ImGui.smallButton(ovrLabel)) {
                PatternPreset overwritten = PatternPreset.fromFootprint(primary, selected.getName());
                if (overwritten != null) {
                    overwritten.setId(selected.getId());
                    overwritten.setCreatedAt(selected.getCreatedAt());
                    ctx.actions().updatePreset(overwritten);
                    invalidateCache();
                }
            }
        }
        String delLabel = PlotI18n.tr("plugin.pattern.preset_delete");
        if (ImGui.getItemRectMaxX() + 6f + ImGui.calcTextSize(delLabel).x + padX < maxX) {
            ImGui.sameLine(0f, 6f);
        }
        ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.DELETE);
        if (ImGui.smallButton(delLabel)) {
            pendingDeletePresetId = selected.getId();
            pendingDeletePresetName = selected.getDisplayName();
            openDeleteConfirmNextFrame = true;
        }
        ImGui.popStyleColor();
    }

    private void renderDeleteConfirmModal() {
        String popupId = PlotI18n.tr("plugin.pattern.preset_browser.delete_confirm_title") + "##pp_del_confirm";
        if (openDeleteConfirmNextFrame) {
            openDeleteConfirmNextFrame = false;
            ImGui.openPopup(popupId);
        }
        if (ImGui.beginPopupModal(popupId, ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(PlotI18n.tr(
                "plugin.pattern.preset_browser.delete_confirm_msg",
                pendingDeletePresetName != null ? pendingDeletePresetName : ""));
            ImGui.spacing();
            if (ImGui.button(PlotI18n.tr("plugin.pattern.build_confirm_yes"), 90f, 0f)) {
                if (pendingDeletePresetId != null) {
                    ctx.actions().deletePreset(pendingDeletePresetId);
                    if (pendingDeletePresetId.equals(selectedPresetId)) {
                        selectedPresetId = null;
                    }
                    invalidateCache();
                }
                pendingDeletePresetId = null;
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine(0f, 8f);
            if (ImGui.button(PlotI18n.tr("plugin.pattern.build_confirm_no"), 90f, 0f)) {
                pendingDeletePresetId = null;
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void renderFooter() {
        ImGui.spacing();
        PatternUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.pattern.preset_browser.footer_hint"));
        float doneW = 76f;
        float offsetX = ImGui.getContentRegionAvailX() - doneW;
        if (offsetX > 0f) {
            ImGui.setCursorPosX(ImGui.getCursorPosX() + offsetX);
        }
        if (ImGui.button(PlotI18n.tr("plugin.pattern.preset_browser.done"), doneW, 0f)) {
            open.set(false);
        }
    }

    private PatternPreviewBuckets resolveDetailBuckets(PatternPreset preset, Path pluginDataDir) {
        PatternFootprint primary = ctx.selection().primary(ctx.project());
        int fpHash = primary != null ? PatternPreviewFingerprint.footprintHash(primary) : 0;
        String key = preset.getId() + ":" + PatternPreviewFingerprint.presetHash(preset) + ":" + fpHash;
        if (key.equals(cachedDetailKey) && cachedDetailBuckets != null) {
            return cachedDetailBuckets;
        }
        PatternPreviewBuckets buckets;
        if (primary != null && primary.getOuterPoints().size() >= 3) {
            PatternFootprint temp = new PatternFootprint("__detail__", primary.getOuterPoints());
            temp.setHoles(primary.getHoles());
            temp.setBorderConfig(primary.getBorderConfig());
            preset.applyToFootprint(temp);
            buckets = PatternPresetThumbnailGenerator.renderFootprintPreview(temp, pluginDataDir, DETAIL_PREVIEW_CELLS);
        } else {
            buckets = PatternPresetThumbnailGenerator.generate(preset, pluginDataDir);
        }
        cachedDetailKey = key;
        cachedDetailBuckets = buckets;
        return buckets;
    }

    private static void drawFittedBuckets(
            ImDrawList draw, PatternPreviewBuckets buckets,
            float x0, float y0, float x1, float y1) {
        if (buckets == null || buckets.width() <= 0 || buckets.height() <= 0) {
            return;
        }
        float boxW = x1 - x0;
        float boxH = y1 - y0;
        float aspect = buckets.width() / (float) buckets.height();
        float drawW = boxW;
        float drawH = boxW / aspect;
        if (drawH > boxH) {
            drawH = boxH;
            drawW = boxH * aspect;
        }
        float dx0 = x0 + (boxW - drawW) * 0.5f;
        float dy0 = y0 + (boxH - drawH) * 0.5f;
        PatternPreviewRasterDraw.drawBuckets(draw, buckets, dx0, dy0, dx0 + drawW, dy0 + drawH);
    }

    private static void renderMaterialSwatches(List<String> materials) {
        for (int i = 0; i < materials.size(); i++) {
            String blockId = materials.get(i);
            renderSingleSwatchLine(shortBlockName(blockId), blockId);
        }
    }

    private static void renderSingleSwatchLine(String label, String blockId) {
        int argb = BlockColorRegistry.colorFor(blockId);
        int abgr = argbToAbgr(argb);
        ImVec2 pos = ImGui.getCursorScreenPos();
        float sz = ImGui.getFontSize() - 2f;
        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(pos.x, pos.y + 1f, pos.x + sz, pos.y + 1f + sz, abgr, 2f);
        draw.addRect(pos.x, pos.y + 1f, pos.x + sz, pos.y + 1f + sz, 0x88FFFFFF, 2f);
        ImGui.dummy(sz + 4f, sz);
        ImGui.sameLine(0f, 4f);
        ImGui.text(label);
    }

    static int argbToAbgr(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static String shortBlockName(String blockId) {
        if (blockId == null) {
            return "";
        }
        int colon = blockId.indexOf(':');
        return colon >= 0 ? blockId.substring(colon + 1) : blockId;
    }

    private static String truncateText(String text, float maxWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (ImGui.calcTextSize(text).x <= maxWidth) {
            return text;
        }
        String suffix = "…";
        for (int len = text.length() - 1; len > 0; len--) {
            String candidate = text.substring(0, len) + suffix;
            if (ImGui.calcTextSize(candidate).x <= maxWidth) {
                return candidate;
            }
        }
        return suffix;
    }
}
