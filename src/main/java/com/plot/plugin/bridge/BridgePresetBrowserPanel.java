package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.util.*;
import java.util.function.Consumer;

/**
 * 独立弹出式桥梁预设浏览器：左侧分类筛选 + 搜索 + 缩略图卡片网格，右侧交互式 3D 轨道体素预览与规格详情。
 * <p>
 * 右侧 3D 预览严格绑定已选中的预设（不随鼠标划过闪烁）。
 */
final class BridgePresetBrowserPanel {
    private static final List<List<String>> FAMILIES = List.of(
        BridgeProject.BEAM_PRESETS,
        BridgeProject.ARCH_PRESETS,
        BridgeProject.FRAME_PRESETS,
        BridgeProject.TRUSS_PRESETS,
        BridgeProject.STAY_PRESETS,
        BridgeProject.SUSPENSION_PRESETS,
        BridgeProject.TRESTLE_PRESETS,
        BridgeProject.COVER_PRESETS
    );

    private static final List<String> FAMILY_KEYS = List.of(
        "beam_preset", "arch_preset", "frame_preset", "truss_preset",
        "STAYED", "SUSPENSION", "TRESTLE", "cover"
    );

    private final ImBoolean open = new ImBoolean(false);
    private final ImBoolean autoClose = new ImBoolean(false);
    private final ImString search = new ImString(64);
    private final BridgeOrbitPreviewRenderer orbit = new BridgeOrbitPreviewRenderer();
    private int categoryFilter = -1; // -1 = 全部
    private String selectedPresetId = BridgeProject.SLAB;

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    boolean isOpen() { return open.get(); }

    void openFor(Section current) {
        open.set(true);
        selectedPresetId = matchPresetId(current);
        orbit.resetView();
    }

    void close() { open.set(false); }

    String selectedPresetId() { return selectedPresetId; }

    static String matchPresetId(Section section) {
        if (section == null) return BridgeProject.SLAB;
        for (var entry : BridgeProject.PRESETS.entrySet()) {
            if (entry.getValue().equals(section)) return entry.getKey();
        }
        if (section.cover() != null) return BridgeProject.COVER_PRESETS.getFirst();
        for (var entry : BridgeProject.PRESETS.entrySet()) {
            if (entry.getValue().structure() == section.structure()) return entry.getKey();
        }
        return BridgeProject.SLAB;
    }

    static List<String> filterPresets(int category, String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (int f = 0; f < FAMILIES.size(); f++) {
            if (category >= 0 && category != f) continue;
            for (String id : FAMILIES.get(f)) {
                if (q.isEmpty()) {
                    out.add(id);
                } else {
                    String title = tr(id).toLowerCase(Locale.ROOT);
                    String catName = tr(FAMILY_KEYS.get(f)).toLowerCase(Locale.ROOT);
                    if (title.contains(q) || catName.contains(q) || id.toLowerCase(Locale.ROOT).contains(q)) {
                        out.add(id);
                    }
                }
            }
        }
        return out;
    }

    void render(Consumer<Section> onApplyPreset) {
        if (!open.get()) return;
        float dispW = ImGui.getIO().getDisplaySizeX();
        float dispH = ImGui.getIO().getDisplaySizeY();
        ImGui.setNextWindowSize(Math.min(920f, dispW * 0.82f), Math.min(600f, dispH * 0.82f), ImGuiCond.FirstUseEver);
        ImGui.setNextWindowPos(dispW * 0.5f, dispH * 0.5f, ImGuiCond.FirstUseEver, 0.5f, 0.5f);
        if (!ImGui.begin(tr("preset_browser_title") + "###bridge_preset_browser", open, ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return;
        }
        try {
            // 顶部搜索与自动关闭
            ImGui.setNextItemWidth(220f);
            ImGui.inputTextWithHint("##preset_search", tr("preset_search_hint"), search);
            ImGui.sameLine(0, 12);
            ImGui.checkbox(tr("preset_auto_close"), autoClose);

            // 分类胶囊
            renderCategoryPill(-1, tr("preset_all"));
            for (int i = 0; i < FAMILY_KEYS.size(); i++) {
                ImGui.sameLine(0, 4);
                renderCategoryPill(i, tr(FAMILY_KEYS.get(i)));
            }
            ImGui.separator();

            float availW = ImGui.getContentRegionAvailX();
            float availH = Math.max(200f, ImGui.getContentRegionAvailY() - 34f);
            float rightW = Math.clamp(availW * 0.38f, 260f, 360f);
            float leftW = Math.max(200f, availW - rightW - 10f);

            // 左侧卡片网格
            if (ImGui.beginChild("##bridge_preset_grid", leftW, availH, true)) {
                List<String> filtered = filterPresets(categoryFilter, search.get());
                if (filtered.isEmpty()) {
                    ImGui.textColored(PluginUiColors.HINT_GRAY, tr("preset_no_match"));
                } else {
                    float gridW = ImGui.getContentRegionAvailX();
                    int cols = Math.clamp((int) (gridW / 138f), 2, 4);
                    float cardW = Math.max(96f, (gridW - (cols - 1) * 8f) / cols);
                    for (int i = 0; i < filtered.size(); i++) {
                        String id = filtered.get(i);
                        if (i % cols != 0) ImGui.sameLine(0, 8);
                        boolean isSelected = id.equals(selectedPresetId);
                        if (isSelected) {
                            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
                        }
                        boolean clicked = BridgePresetViews.card(id, tr(id), cardW);
                        if (isSelected) {
                            ImGui.popStyleColor();
                        }
                        if (clicked) {
                            selectedPresetId = id;
                            Section preset = BridgeProject.PRESETS.get(id);
                            if (preset != null && onApplyPreset != null) {
                                onApplyPreset.accept(preset);
                            }
                            if (autoClose.get()) {
                                open.set(false);
                            }
                        }
                    }
                }
            }
            ImGui.endChild();

            ImGui.sameLine(0, 10);

            // 右侧 3D 轨道预览 + 规格说明（严格展示已选中的 selectedPresetId）
            if (ImGui.beginChild("##bridge_preset_detail", rightW, availH, true)) {
                Section detail = BridgeProject.PRESETS.get(selectedPresetId);
                if (detail != null) {
                    ImGui.textUnformatted(tr(selectedPresetId));
                    ImGui.textColored(PluginUiColors.HINT_GRAY, tr(detail.structure().name()));
                    float previewW = Math.max(120f, ImGui.getContentRegionAvailX());
                    float previewH = Math.clamp(availH * 0.48f, 150f, 240f);
                    orbit.render("preset_browser_3d", detail, previewW, previewH);
                    ImGui.separator();
                    ImGui.textUnformatted(tr("width") + ": " + (int) detail.width() + "   "
                        + tr("thickness") + ": " + (int) detail.thickness());
                    if (detail.girderHeight() > 0) {
                        ImGui.textUnformatted(tr("girder_height") + ": " + detail.girderHeight());
                    }
                    if (detail.arch() != null) {
                        ImGui.textUnformatted(tr("arch_rise") + ": " + detail.arch().rise()
                            + " · " + tr(detail.arch().shape().name()));
                    }
                    if (detail.truss() != null) {
                        ImGui.textUnformatted(tr("truss_height") + ": " + detail.truss().height()
                            + " · " + tr(detail.truss().pattern().name()));
                    }
                    if (detail.stay() != null) {
                        ImGui.textUnformatted(tr("tower_height") + ": " + detail.stay().height());
                    }
                    if (detail.cover() != null) {
                        ImGui.textUnformatted(tr("cover") + " · " + tr("cover_height") + ": " + detail.cover().height());
                    }
                    if (detail.support() != null) {
                        ImGui.textColored(PluginUiColors.STATUS_INFO,
                            tr("supports") + ": " + tr(detail.support().type().name()));
                    }
                    ImGui.spacing();
                    if (ImGui.button(tr("preset_apply_now"), ImGui.getContentRegionAvailX(), 0)) {
                        if (onApplyPreset != null) onApplyPreset.accept(detail);
                        if (autoClose.get()) open.set(false);
                    }
                }
            }
            ImGui.endChild();

            // 底部提示与完成按钮
            ImGui.textColored(PluginUiColors.HINT_GRAY, tr("preset_footer_hint"));
            ImGui.sameLine(Math.max(200f, ImGui.getWindowWidth() - 88f));
            if (ImGui.button(tr("preset_done"), 72f, 0)) {
                open.set(false);
            }
        } finally {
            ImGui.end();
        }
    }

    private void renderCategoryPill(int cat, String label) {
        boolean active = categoryFilter == cat;
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        }
        if (ImGui.smallButton(label + "##cat_" + cat)) {
            categoryFilter = cat;
        }
        if (active) {
            ImGui.popStyleColor();
        }
    }
}
