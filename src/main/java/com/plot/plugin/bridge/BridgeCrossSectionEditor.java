package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeCrossSection.*;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImBoolean;
import imgui.type.ImString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The popup edits a private copy. Only its Apply button updates the panel draft. */
final class BridgeCrossSectionEditor {
    private static final String POPUP = "##bridge_cross_section";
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
        value = cross;
        rows.clear();
        error = null;
        selected = 0;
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
        left.set(value != null && value.leftRailing() != null);
        right.set(value != null && value.rightRailing() != null);
        leftState.set(left.get() ? value.leftRailing() : "minecraft:stone_bricks");
        rightState.set(right.get() ? value.rightRailing() : "minecraft:stone_bricks");
        if (value != null) {
            for (Band b : value.bands()) rows.add(new Row(b.kind(), b.width(), b.material()));
        } else {
            double width;
            try { width = Double.parseDouble(deckWidth.get()); }
            catch (NumberFormatException bad) { width = 0; }
            int initial = width >= 1 && width <= BridgeProject.MAX_WIDTH && width == Math.rint(width)
                ? (int) width : 0;
            rows.add(new Row(Kind.TRAVEL, initial, surface));
        }
    }

    boolean render(ImString deckWidth, String surface) {
        if (ImGui.button(tr("cross_editor"))) {
            begin(deckWidth, surface);
            ImGui.openPopup(POPUP);
        }
        if (value != null) {
            ImGui.sameLine();
            ImGui.textUnformatted(tr("cross_" + value.use()) + " / " + value.bands().size());
        }
        if (!ImGui.beginPopup(POPUP)) return false;
        try {
            if (rows.isEmpty()) { ImGui.closeCurrentPopup(); return false; }
            ImGui.textUnformatted(tr("cross_editor"));
            if (ImGui.beginCombo(tr("cross_use"), tr("cross_" + use))) {
                for (Use u : Use.values())
                    if (ImGui.selectable(tr("cross_" + u), use == u)) use = u;
                ImGui.endCombo();
            }
            drawBands();
            if (ImGui.beginCombo(tr("cross_selected"), label(selected))) {
                for (int i = 0; i < rows.size(); i++)
                    if (ImGui.selectable(label(i), selected == i)) selected = i;
                ImGui.endCombo();
            }
            Row row = rows.get(selected);
            ImGui.pushID("band_" + selected);
            if (ImGui.beginCombo(tr("cross_kind"), tr("cross_" + row.kind))) {
                for (Kind kind : Kind.values())
                    if (ImGui.selectable(tr("cross_" + kind), row.kind == kind)) row.kind = kind;
                ImGui.endCombo();
            }
            ImGui.inputInt(tr("cross_width"), row.width, 1, 5);
            ImGui.inputText(tr("DECK_SURFACE"), row.material);
            ImGui.popID();
            if (ImGui.button(tr("cross_add")) && rows.size() < 32)
                rows.add(++selected, new Row(Kind.WALK, 1, surface));
            ImGui.sameLine();
            if (ImGui.button(tr("cross_remove")) && rows.size() > 1) {
                rows.remove(selected);
                selected = Math.min(selected, rows.size() - 1);
            }
            ImGui.sameLine();
            if (ImGui.button("<##before") && selected > 0) {
                Collections.swap(rows, selected, selected - 1);
                selected--;
            }
            ImGui.sameLine();
            if (ImGui.button(">##after") && selected + 1 < rows.size()) {
                Collections.swap(rows, selected, selected + 1);
                selected++;
            }
            if (ImGui.button(tr("cross_mirror")) && rows.size() <= 16) {
                for (int i = rows.size() - 1; i >= 0; i--) {
                    Row src = rows.get(i);
                    rows.add(new Row(src.kind, src.width.get(), src.material.get()));
                }
            }
            ImGui.sameLine();
            if (ImGui.button(tr("cross_reset"))) {
                value = null;
                ImGui.closeCurrentPopup();
                return true;
            }
            ImGui.checkbox(tr("cross_left"), left);
            if (left.get()) ImGui.inputText(tr("RAILING") + "##left", leftState);
            ImGui.checkbox(tr("cross_right"), right);
            if (right.get()) ImGui.inputText(tr("RAILING") + "##right", rightState);
            ImGui.checkbox(tr("LIGHT"), illuminated);
            if (illuminated.get()) {
                ImGui.sliderInt(tr("light_spacing"), spacing.getData(), 3, 64);
                if (ImGui.beginCombo(tr("light_side"), tr("light_" + side))) {
                    for (var candidate : LightsSide.values())
                        if (ImGui.selectable(tr("light_" + candidate), side == candidate)) side = candidate;
                    ImGui.endCombo();
                }
            }
            if (left.get() || right.get()) ImGui.textWrapped(tr("cross_edge_hint"));
            if (error != null) ImGui.textWrapped(tr("invalid_" + error));
            if (ImGui.button(tr("apply"))) {
                try {
                    value = new BridgeCrossSection(use, rows.stream().map(Row::band).toList(),
                        left.get() ? leftState.get().strip() : null, right.get() ? rightState.get().strip() : null,
                        illuminated.get() ? new Lights(side, spacing.get()) : null);
                    deckWidth.set(Integer.toString(value.width()));
                    ImGui.closeCurrentPopup();
                    return true;
                } catch (IllegalArgumentException invalid) {
                    error = invalid.getMessage();
                }
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) ImGui.closeCurrentPopup();
            return false;
        } finally {
            ImGui.endPopup();
        }
    }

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
    }
}
