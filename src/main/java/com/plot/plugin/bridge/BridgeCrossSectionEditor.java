package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeCrossSection.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import imgui.type.ImBoolean;
import imgui.type.ImString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The popup edits a private copy. Only its Apply button updates the panel draft. */
final class BridgeCrossSectionEditor {
    private static final String POPUP_ID = "bridge_cross_section";
    private long editToken;
    private String popupTitle() { return tr("cross_editor") + "###" + POPUP_ID; }
    private final List<Row> rows = new ArrayList<>();
    private Use use;
    private final ImBoolean illuminated = new ImBoolean();
    private final ImInt spacing = new ImInt(8);
    private LightsSide side = LightsSide.BOTH;
    private int selected;
    private String error;
    private BridgeCrossSection value;
    private final ImBoolean left = new ImBoolean(), right = new ImBoolean();
    private final ImString leftState = new ImString(512), rightState = new ImString(512);
    private final ImString lampState = new ImString(512);

    private static final class Row {
        Kind kind;
        final ImInt width;
        final ImString material;
        Row(Kind kind, int width, String state) {
            this.kind = kind;
            this.width = new ImInt(width);
            material = new ImString(Math.max(512, state.length() + 1));
            material.set(state);
        }
        Band band() { return new Band(kind, width.get(), material.get().strip()); }
    }

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }

    void load(BridgeCrossSection cross) {
        editToken++;
        value = cross;
        rows.clear();
        error = null;
        selected = 0;
        windowOpen.set(false);
    }

    BridgeCrossSection value() { return value; }

    private void begin(ImString deckWidth, String surface) {
        rows.clear();
        selected = 0;
        error = null;
        use = value == null ? Use.GENERAL : value.use();
        illuminated.set(value != null && value.lights() != null);
        spacing.set(illuminated.get() ? value.lights().spacing() : 8);
        side = illuminated.get() ? value.lights().side() : LightsSide.BOTH;
        lampState.set(illuminated.get() ? value.lights().resolvedMaterial() : Lights.DEFAULT_MATERIAL);
        left.set(value != null && value.leftRailing() != null);
        right.set(value != null && value.rightRailing() != null);
        leftState.set(left.get() ? value.leftRailing() : "minecraft:stone_bricks");
        rightState.set(right.get() ? value.rightRailing() : "minecraft:stone_bricks");
        if (value != null) {
            for (Band b : value.bands()) rows.add(new Row(b.kind(), b.width(), b.material()));
        } else {
            double width;
            try { width = Double.parseDouble(deckWidth.get().strip()); }
            catch (NumberFormatException bad) { width = 5; }
            int initial = Double.isFinite(width) && width >= 1 && width <= BridgeProject.MAX_WIDTH
                ? Math.clamp((int) Math.round(width), 1, BridgeProject.MAX_WIDTH) : 5;
            rows.add(new Row(Kind.TRAVEL, initial, surface));
        }
    }

    boolean render(ImString deckWidth, String surface) {
        renderButton(deckWidth, surface);
        return renderPopup(deckWidth, surface);
    }

    void renderButton(ImString deckWidth, String surface) {
        if (ImGui.button(tr("cross_editor"))) {
            editToken++;
            begin(deckWidth, surface);
            windowOpen.set(true);
        }
        if (value != null) {
            ImGui.sameLine();
            ImGui.textUnformatted(tr("cross_" + value.use()) + " / " + value.bands().size());
        }
    }

    boolean renderPopup(ImString deckWidth, String surface) {
        if (!windowOpen.get()) return false;
        String modalTitle = popupTitle();
        BridgePopupWindows.centerAppearing();
        if (!ImGui.begin(modalTitle, windowOpen, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return false;
        }
        try {
            if (rows.isEmpty()) { windowOpen.set(false); return false; }
            ImGui.textUnformatted(tr("cross_editor"));
            if (BridgeUi.labeledBeginCombo(tr("cross_use"), "br_cross_use", tr("cross_" + use))) {
                for (Use u : Use.values())
                    if (ImGui.selectable(tr("cross_" + u), use == u)) use = u;
                ImGui.endCombo();
            }
            drawBands();
            if (BridgeUi.labeledBeginCombo(tr("cross_selected"), "br_cross_sel", label(selected))) {
                for (int i = 0; i < rows.size(); i++)
                    if (ImGui.selectable(label(i), selected == i)) selected = i;
                ImGui.endCombo();
            }
            Row row = rows.get(selected);
            ImGui.pushID("band_" + selected);
            if (BridgeUi.labeledBeginCombo(tr("cross_kind"), "br_cross_kind", tr("cross_" + row.kind))) {
                for (Kind kind : Kind.values())
                    if (ImGui.selectable(tr("cross_" + kind), row.kind == kind)) row.kind = kind;
                ImGui.endCombo();
            }
            if (ImGui.inputInt(tr("cross_width"), row.width, 1, 5)) {
                row.width.set(Math.clamp(row.width.get(), 1, BridgeProject.MAX_WIDTH));
            }
            long tok = editToken;
            BridgeMaterialRow.render("band_mat_" + selected, tr("DECK_SURFACE"), row.material,
                () -> tok != editToken, null);
            ImGui.popID();
            ImGui.beginDisabled(rows.size() >= 32);
            if (ImGui.button(tr("cross_add")))
                rows.add(++selected, new Row(Kind.WALK, 1, surface));
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(rows.size() <= 1);
            if (ImGui.button(tr("cross_remove"))) {
                rows.remove(selected);
                selected = Math.min(selected, rows.size() - 1);
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(selected <= 0);
            if (ImGui.button("<##before")) {
                Collections.swap(rows, selected, selected - 1);
                selected--;
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(selected + 1 >= rows.size());
            if (ImGui.button(">##after")) {
                Collections.swap(rows, selected, selected + 1);
                selected++;
            }
            ImGui.endDisabled();
            ImGui.beginDisabled(rows.size() > 16);
            if (ImGui.button(tr("cross_mirror"))) {
                for (int i = rows.size() - 1; i >= 0; i--) {
                    Row src = rows.get(i);
                    rows.add(new Row(src.kind, src.width.get(), src.material.get()));
                }
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(tr("cross_reset"))) {
                value = null;
                windowOpen.set(false);
                return true;
            }
            ImGui.checkbox(tr("cross_left"), left);
            if (left.get()) {
                long tokL = editToken;
                BridgeMaterialRow.render("rail_left", tr("RAILING") + " (" + tr("light_LEFT") + ")", leftState,
                    () -> tokL != editToken, null);
            }
            ImGui.checkbox(tr("cross_right"), right);
            if (right.get()) {
                long tokR = editToken;
                BridgeMaterialRow.render("rail_right", tr("RAILING") + " (" + tr("light_RIGHT") + ")", rightState,
                    () -> tokR != editToken, null);
            }
            ImGui.checkbox(tr("LIGHT"), illuminated);
            if (illuminated.get()) {
                ImGui.sliderInt(tr("light_spacing"), spacing.getData(), 3, 64);
                if (BridgeUi.labeledBeginCombo(tr("light_side"), "br_light_side", tr("light_" + side))) {
                    for (var candidate : LightsSide.values())
                        if (ImGui.selectable(tr("light_" + candidate), side == candidate)) side = candidate;
                    ImGui.endCombo();
                }
                long tokLamp = editToken;
                BridgeMaterialRow.render("lamp_mat", tr("lamp_material"), lampState,
                    () -> tokLamp != editToken, null);
            }
            if (left.get() || right.get()) BridgeUi.wrap(tr("cross_edge_hint"));
            if (error != null) BridgeUi.wrapColored(PluginUiColors.ERROR, tr(error));
            if (ImGui.button(tr("apply"))) {
                try {
                    String lampRaw = lampState.get().strip();
                    String lampMat = lampRaw.isEmpty() || lampRaw.equals(Lights.DEFAULT_MATERIAL) ? null : lampRaw;
                    value = new BridgeCrossSection(use, rows.stream().map(Row::band).toList(),
                        left.get() ? leftState.get().strip() : null, right.get() ? rightState.get().strip() : null,
                        illuminated.get() ? new Lights(side, spacing.get(), lampMat) : null);
                    deckWidth.set(Integer.toString(value.width()));
                    windowOpen.set(false);
                    return true;
                } catch (IllegalArgumentException invalid) {
                    error = BridgeRuntime.validationDiagnostic(invalid);
                }
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) windowOpen.set(false);
            return false;
        } finally {
            ImGui.end();
        }
    }

    private final imgui.type.ImBoolean windowOpen = new imgui.type.ImBoolean(false);

    private String label(int i) {
        var row = rows.get(i);
        return (i + 1) + "  " + tr("cross_" + row.kind) + "  × " + row.width.get();
    }

    private void drawBands() {
        long total = rows.stream().mapToLong(r -> Math.max(0, r.width.get())).sum();
        ImGui.textUnformatted(tr("width") + " " + total);
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        float width = 340f;
        ImGui.invisibleButton("##cross_strip", width, 32);
        boolean click = ImGui.isItemClicked(0);
        var draw = ImGui.getWindowDrawList();
        draw.pushClipRect(x, y, x + width, y + 32, true);
        long sum = 0;
        for (int i = 0; i < rows.size() && total > 0; i++) {
            var row = rows.get(i);
            float left = x + width * sum / total;
            sum += Math.max(0, row.width.get());
            float right = x + width * sum / total;
            if (click && ImGui.getMousePosX() >= left && ImGui.getMousePosX() < right) selected = i;
            int color = switch (row.kind) {
                case TRAVEL -> 0xff95705a;
                case WALK -> 0xff89b6de;
                case MEDIAN -> 0xff85a060;
                case EDGE -> 0xff7c7773;
            };
            draw.addRectFilled(left, y, right, y + 26, color);
            if (selected == i) draw.addRectFilled(left, y + 28, right, y + 32, 0xffeeeeee);
        }
        draw.popClipRect();
    }
}
