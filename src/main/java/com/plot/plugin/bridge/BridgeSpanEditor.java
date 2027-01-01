package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeSpans.Mark;
import com.plot.plugin.bridge.BridgeSpans.Zone;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import java.util.*;
import java.util.function.Supplier;

/** Local draft; dragging never probes the world or commits a revision. */
final class BridgeSpanEditor {
    private static final String POPUP_ID = "bridge_spans";
    private String popupTitle() { return tr("span_edit") + "###" + POPUP_ID; }
    private static final float WIDTH = 440;
    private final ImInt main = new ImInt(50), count = new ImInt(3);
    private final ImInt x0 = new ImInt(), x1 = new ImInt(), z0 = new ImInt(), z1 = new ImInt();
    private final ImInt y0 = new ImInt(), y1 = new ImInt();
    private final ImBoolean volume = new ImBoolean();
    private Design base;
    private BridgeSpans draft;
    private int selected;
    private double length;
    private String error;
    private boolean custom;

    record Edit(BridgeSpans spans) {}

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }

    void reset() {
        base = null;
        draft = null;
        error = null;
        windowOpen.set(false);
    }

    private void open(Design d) {
        reset();
        if (d == null || d.alignment() == null) throw new IllegalArgumentException("path_required");
        length = BridgePath.constructionLength(d.alignment(), d.section().width());
        custom = BridgeSpans.custom(d);
        var zones = d.spans() == null ? List.<Zone>of() : d.spans().zones();
        draft = custom ? d.spans() : BridgeSpans.equal(BridgeSpans.count(d), zones);
        count.set(draft.marks().size() - 1);
        selected = count.get() > 1 ? 1 : 0;
        x0.set((int) Math.floor(d.alignment().x1()));
        x1.set(x0.get());
        z0.set((int) Math.floor(d.alignment().z1()));
        z1.set(z0.get());
        y0.set((int) d.elevation() - 6);
        y1.set((int) d.elevation() - 3);
        volume.set(false);
        base = d;
    }

    private void change(Mark mark) {
        var marks = new ArrayList<>(draft.marks());
        marks.set(selected, mark);
        draft = new BridgeSpans(marks, draft.zones());
        custom = true;
        error = null;
    }

    private void graph() {
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##span_axis", WIDTH, 66);
        float mx = ImGui.getMousePosX() - x;
        int at = Math.round(Math.clamp(mx / WIDTH, 0f, 1f) * BridgeSpans.SCALE);
        var marks = draft.marks();
        if (ImGui.isItemClicked(0)) {
            selected = 0;
            for (int i = 1; i < marks.size(); i++)
                if (Math.abs(marks.get(i).fraction() - at) < Math.abs(marks.get(selected).fraction() - at)) selected = i;
        }
        var current = marks.get(selected);
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)
                && selected > 0 && selected < marks.size() - 1 && !current.locked()
                && at > marks.get(selected - 1).fraction() && at < marks.get(selected + 1).fraction()) {
            change(new Mark(current.id(), at, false));
            marks = draft.marks();
        }
        var draw = ImGui.getWindowDrawList();
        draw.pushClipRect(x, y, x + WIDTH, y + 66, true);
        draw.addRectFilled(x, y, x + WIDTH, y + 66, 0xff302821);
        draw.addLine(x, y + 26, x + WIDTH, y + 26, 0xffedd77b, 3);
        for (int i = 0; i < marks.size(); i++) {
            var m = marks.get(i);
            float u = x + WIDTH * m.fraction() / BridgeSpans.SCALE;
            int color = selected == i ? 0xff74b9ff : m.locked() ? 0xff979797 : 0xffdae3ea;
            draw.addLine(u, y + 26, u, y + 52, color, 4);
            if (marks.size() <= 16 || selected == i) draw.addText(u, y + 4, color, "P" + i);
        }
        draw.popClipRect();
        var m = marks.get(selected);
        ImGui.textUnformatted(String.format(Locale.ROOT, "P%d    s = %.2f / %.2f", selected,
            length * m.fraction() / BridgeSpans.SCALE, length));
        if (selected > 0 && selected < marks.size() - 1 && ImGui.button(tr(m.locked() ? "span_unlock" : "span_lock")))
            change(new Mark(m.id(), m.fraction(), !m.locked()));
    }

    private void zones() {
        ImGui.checkbox(tr("span_volume"), volume);
        float pairW = Math.max(90f, (WIDTH - 56f) * 0.5f);
        ImGui.setNextItemWidth(pairW);
        ImGui.inputInt("X1##zone", x0);
        ImGui.sameLine();
        ImGui.setNextItemWidth(pairW);
        ImGui.inputInt("Z1##zone", z0);
        ImGui.setNextItemWidth(pairW);
        ImGui.inputInt("X2##zone", x1);
        ImGui.sameLine();
        ImGui.setNextItemWidth(pairW);
        ImGui.inputInt("Z2##zone", z1);
        if (volume.get()) {
            ImGui.setNextItemWidth(pairW);
            ImGui.inputInt("Y1##zone", y0);
            ImGui.sameLine();
            ImGui.setNextItemWidth(pairW);
            ImGui.inputInt("Y2##zone", y1);
        }
        if (ImGui.button(tr("span_add_zone"))) {
            var zones = new ArrayList<>(draft.zones());
            zones.add(new Zone(Math.min(x0.get(), x1.get()), Math.min(z0.get(), z1.get()),
                Math.max(x0.get(), x1.get()), Math.max(z0.get(), z1.get()),
                volume.get() ? Math.min(y0.get(), y1.get()) : null, volume.get() ? Math.max(y0.get(), y1.get()) : null));
            draft = new BridgeSpans(draft.marks(), zones);
            error = null;
        }
        for (int i = 0; i < draft.zones().size(); i++) {
            var zone = draft.zones().get(i);
            if (ImGui.button("×##zone" + i)) {
                var next = new ArrayList<>(draft.zones());
                next.remove(i);
                draft = new BridgeSpans(draft.marks(), next);
                break;
            }
            ImGui.sameLine();
            ImGui.textUnformatted("X " + zone.x0() + "…" + zone.x1() + "  Z " + zone.z0() + "…" + zone.z1()
                + (zone.y0() == null ? "" : "  Y " + zone.y0() + "…" + zone.y1()));
        }
    }

    Edit render(Supplier<Design> current) {
        renderButton(current);
        return renderPopup();
    }

    void renderButton(Supplier<Design> current) {
        if (ImGui.button(tr("span_edit"))) {
            try {
                open(current.get());
                windowOpen.set(true);
            } catch (IllegalArgumentException e) { error = BridgeRuntime.diagnostic(e); }
        }
        if (!windowOpen.get() && base == null && error != null) {
            BridgeUi.wrapColored(PluginUiColors.WARNING, tr(error));
        }
    }

    Edit renderPopup() {
        if (!windowOpen.get()) {
            return null;
        }
        String modalTitle = popupTitle();
        BridgePopupWindows.centerAppearing();
        if (!ImGui.begin(modalTitle, windowOpen, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return null;
        }
        try {
            if (base == null) { windowOpen.set(false); return null; }
            graph();
            if (base.section().support() != null) {
                ImGui.inputInt(tr("manual_spans") + "##span_count", count);
                if (ImGui.button(tr("span_equal"))) {
                    var marks = draft.marks();
                    if (marks.subList(1, marks.size() - 1).stream().anyMatch(Mark::locked))
                        throw new IllegalArgumentException("span_locked");
                    draft = BridgeSpans.equal(count.get(), draft.zones());
                    selected = Math.min(selected, draft.marks().size() - 1);
                    custom = true;
                }
                ImGui.inputInt(tr("span_fraction"), main);
                if (ImGui.button(tr("span_main_apply"))) {
                    if (main.get() <= 0 || main.get() >= 100) throw new IllegalArgumentException("span_main");
                    draft = draft.mainSpan(main.get() * 10000);
                    custom = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("span_restore"))) {
                    draft = BridgeSpans.equal(base.section().spans(base.alignment()), draft.zones());
                    selected = 0;
                    custom = false;
                }
            }
            zones();
            if (base.section().support() != null && ImGui.button(tr("span_avoid"))) {
                draft = draft.avoid(base);
                custom = true;
                error = null;
            }
            if (error != null) BridgeUi.wrapColored(PluginUiColors.ERROR, tr(error));
            if (ImGui.button(tr("apply"))) {
                var next = custom ? draft : draft.zones().isEmpty() ? null : new BridgeSpans(List.of(), draft.zones());
                BridgePlanner.prepare(base.edit(base.name(), base.alignment(), base.elevation(),
                    base.section(), base.profile(), next));
                windowOpen.set(false);
                return new Edit(next);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) windowOpen.set(false);
        } catch (IllegalArgumentException e) {
            error = BridgeRuntime.diagnostic(e);
        } finally { ImGui.end(); }
        return null;
    }

    private final imgui.type.ImBoolean windowOpen = new imgui.type.ImBoolean(false);
}
