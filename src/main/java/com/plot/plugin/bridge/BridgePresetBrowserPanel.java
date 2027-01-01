package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.util.*;
import java.util.function.Consumer;

/**
 * 独立弹出式桥梁预设浏览器：左侧分类筛选 + 搜索 + 缩略图卡片网格，右侧交互式 3D 轨道体素预览与规格详情。
 * <p>
 * 卡片仅切换预览选中项；底部「应用」才写入当前桥梁，「取消」关闭且不改动。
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
    private final ImString search = new ImString(64);
    private final BridgeOrbitPreviewRenderer orbit = new BridgeOrbitPreviewRenderer();
    private final BridgeCustomPresets customPresets = new BridgeCustomPresets();
    private static final int CUSTOM_CATEGORY = FAMILY_KEYS.size();
    private int categoryFilter = -1; // -1 = 全部
    private String selectedPresetId = BridgeProject.SLAB;
    private String pendingDeleteCustomId;
    private String customActionError;

    BridgeCustomPresets customPresets() { return customPresets; }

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
        ImGui.setNextWindowSize(Math.min(920f, dispW * 0.82f), Math.min(600f, dispH * 0.82f), ImGuiCond.Appearing);
        BridgePopupWindows.centerAppearing();
        if (!ImGui.begin(tr("preset_browser_title") + "###bridge_preset_browser", open, ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return;
        }
        try {
            ImGui.setNextItemWidth(280f);
            ImGui.inputTextWithHint("##preset_search", tr("preset_search_hint"), search);

            if (customPresets.isLoadCorrupt()) {
                BridgeUi.wrapColored(PluginUiColors.ERROR, tr("custom_presets_corrupt"));
                if (ImGui.button(tr("custom_presets_quarantine"), ImGui.getContentRegionAvailX(), 0)) {
                    try {
                        customPresets.discardCorruptFile();
                        customActionError = null;
                    } catch (Exception ex) {
                        customActionError = tr("save_error");
                    }
                }
            }
            if (customActionError != null) {
                BridgeUi.wrapColored(PluginUiColors.ERROR, customActionError);
            }

            // 分类胶囊
            renderCategoryPill(-1, tr("preset_all"));
            for (int i = 0; i < FAMILY_KEYS.size(); i++) {
                ImGui.sameLine(0, 4);
                renderCategoryPill(i, tr(FAMILY_KEYS.get(i)));
            }
            ImGui.sameLine(0, 4);
            renderCategoryPill(CUSTOM_CATEGORY, tr("preset_custom"));
            ImGui.separator();

            float availW = ImGui.getContentRegionAvailX();
            float availH = Math.max(200f, ImGui.getContentRegionAvailY() - 40f);
            float rightW = Math.clamp(availW * 0.38f, 260f, 360f);
            float leftW = Math.max(200f, availW - rightW - 10f);

            // 左侧卡片网格
            if (ImGui.beginChild("##bridge_preset_grid", leftW, availH, true)) {
                List<String> filtered = categoryFilter == CUSTOM_CATEGORY
                    ? new ArrayList<>() : new ArrayList<>(filterPresets(categoryFilter, search.get()));
                if (categoryFilter == -1 || categoryFilter == CUSTOM_CATEGORY) {
                    String q = search.get() == null ? "" : search.get().strip().toLowerCase(Locale.ROOT);
                    for (var entry : customPresets.all()) {
                        if (q.isEmpty() || entry.name().toLowerCase(Locale.ROOT).contains(q)) {
                            filtered.add(entry.id());
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    BridgeUi.wrapColored(PluginUiColors.HINT_GRAY, tr("preset_no_match"));
                } else {
                    float gridW = ImGui.getContentRegionAvailX();
                    int cols = Math.clamp((int) (gridW / 138f), 2, 4);
                    float cardW = Math.max(96f, (gridW - (cols - 1) * 8f) / cols);
                    for (int i = 0; i < filtered.size(); i++) {
                        String id = filtered.get(i);
                        if (i % cols != 0) ImGui.sameLine(0, 8);
                        boolean isSelected = id.equals(selectedPresetId);
                        var customEntry = id.startsWith(BridgeCustomPresets.ID_PREFIX) ? customPresets.find(id) : null;
                        String title = customEntry != null ? customEntry.name() : tr(id);
                        boolean clicked = BridgeOrbitPreviewRenderer.highlighted(isSelected,
                            () -> BridgePresetViews.card(id, title, cardW));
                        if (clicked) {
                            selectedPresetId = id;
                        }
                    }
                }
            }
            ImGui.endChild();

            ImGui.sameLine(0, 10);

            // 右侧 3D 轨道预览 + 规格说明（严格展示已选中的 selectedPresetId）
            if (ImGui.beginChild("##bridge_preset_detail", rightW, availH, true)) {
                var customDetail = selectedPresetId != null && selectedPresetId.startsWith(BridgeCustomPresets.ID_PREFIX)
                    ? customPresets.find(selectedPresetId) : null;
                Section detail = customDetail != null ? customDetail.section() : BridgeProject.PRESETS.get(selectedPresetId);
                if (detail != null) {
                    ImGui.textUnformatted(customDetail != null ? customDetail.name() : tr(selectedPresetId));
                    ImGui.textColored(PluginUiColors.HINT_GRAY, tr(detail.structure().name()));
                    float previewW = Math.max(120f, ImGui.getContentRegionAvailX());
                    float previewH = Math.clamp(availH * 0.48f, 150f, 240f);
                    orbit.render("preset_browser_3d", detail, previewW, previewH);
                    ImGui.separator();
                    ImGui.textUnformatted(tr("width") + ": " + String.format(Locale.ROOT, "%.2f", detail.width()) + "   "
                        + tr("thickness") + ": " + String.format(Locale.ROOT, "%.2f", detail.thickness()));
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
                    if (customDetail != null) {
                        ImGui.spacing();
                        String deleteId = customDetail.id();
                        if (!deleteId.equals(pendingDeleteCustomId)) {
                            if (ImGui.button(tr("preset_delete_custom"), ImGui.getContentRegionAvailX(), 0)) {
                                pendingDeleteCustomId = deleteId;
                            }
                        } else {
                            BridgeUi.wrapColored(PluginUiColors.WARNING, tr("preset_delete_confirm"));
                            float half = Math.max(1f, (ImGui.getContentRegionAvailX()
                                - ImGui.getStyle().getItemSpacingX()) / 2f);
                            if (ImGui.button(tr("remove") + "##preset_delete_ok", half, 0)) {
                                try {
                                    if (!customPresets.delete(deleteId)) {
                                        customActionError = tr("preset_delete_missing");
                                    } else {
                                        selectedPresetId = BridgeProject.SLAB;
                                        customActionError = null;
                                    }
                                } catch (Exception ex) {
                                    customActionError = "custom_presets_corrupt".equals(ex.getMessage())
                                        ? tr("custom_presets_corrupt") : tr("save_error");
                                }
                                pendingDeleteCustomId = null;
                            }
                            ImGui.sameLine();
                            if (ImGui.button(tr("cancel") + "##preset_delete_cancel", half, 0)) {
                                pendingDeleteCustomId = null;
                            }
                        }
                    }
                }
            }
            ImGui.endChild();

            // 底部提示 + 取消 / 应用（提示单独换行，避免与按钮抢宽度）
            BridgeUi.wrapColored(PluginUiColors.HINT_GRAY, tr("preset_footer_hint"));
            float btnW = 80f;
            float gap = ImGui.getStyle().getItemSpacingX();
            float footerBtns = btnW * 2f + gap;
            float right = ImGui.getWindowWidth() - footerBtns - 16f;
            if (right > ImGui.getCursorPosX() + 12f) {
                ImGui.sameLine(right);
            }
            if (ImGui.button(tr("cancel") + "##preset_browser_cancel", btnW, 0)) {
                open.set(false);
            }
            ImGui.sameLine(0, gap);
            if (ImGui.button(tr("preset_apply") + "##preset_browser_apply", btnW, 0)) {
                Section chosen = resolveSelectedSection();
                if (chosen != null && onApplyPreset != null) {
                    onApplyPreset.accept(chosen);
                }
                open.set(false);
            }
        } finally {
            ImGui.end();
        }
    }

    private Section resolveSelectedSection() {
        if (selectedPresetId == null) return null;
        if (selectedPresetId.startsWith(BridgeCustomPresets.ID_PREFIX)) {
            var custom = customPresets.find(selectedPresetId);
            return custom != null ? custom.section() : null;
        }
        return BridgeProject.PRESETS.get(selectedPresetId);
    }

    private void renderCategoryPill(int cat, String label) {
        boolean active = categoryFilter == cat;
        if (BridgeOrbitPreviewRenderer.highlighted(active, () -> ImGui.smallButton(label + "##cat_" + cat))) {
            categoryFilter = cat;
        }
    }
}
