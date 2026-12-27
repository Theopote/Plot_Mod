package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.Supplier;

/** Private graph draft. Only opening the popup samples terrain. Apply returns parameters to the panel. */
final class BridgeProfileEditor {
    private static final String POPUP_ID = "bridge_profile_editor";
    private String popupTitle() { return tr("edit_profile") + "###" + POPUP_ID; }
    private static final float WIDTH = 440, HEIGHT = 200;
    private static final int SCALE = BridgeProfile.SCALE;
    private final ArrayList<Integer> stations = new ArrayList<>(), levels = new ArrayList<>();
    private final ImInt field = new ImInt();
    private int selected, spans;
    private Design design;
    private double length, low, high;
    private double[] ground;
    private String error;

    record Edit(int start, BridgeProfile profile) {}

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }

    void reset() {
        stations.clear();
        levels.clear();
        ground = null;
        error = null;
    }

    private void select(int index) {
        selected = index;
        field.set(levels.get(index));
    }

    private void open(Design d, BridgeRuntime runtime) {
        reset();
        if (d == null || d.alignment() == null) throw new IllegalArgumentException("path_required");
        if (d.elevation() != Math.rint(d.elevation()) || Math.abs(d.elevation()) > 30_000_000)
            throw new IllegalArgumentException("integer");
        var path = BridgePath.construction(d.alignment(), d.section().width());
        length = path.length();
        design = d;
        spans = BridgeSpans.count(d);
        ground = runtime.profileGround(path);
        stations.add(0);
        levels.add((int) d.elevation());
        if (d.profile() != null) for (var point : d.profile().controls()) {
            stations.add(point.fraction());
            levels.add(point.y());
        }
        stations.add(SCALE);
        levels.add(d.profile() == null ? (int) d.elevation() : d.profile().endY());
        select(levels.size() - 1);
        fit();
    }

    private void fit() {
        var stats = levels.stream().mapToInt(Integer::intValue).summaryStatistics();
        low = stats.getMin();
        high = stats.getMax();
        for (double y : ground) if (Double.isFinite(y)) {
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        low -= 5;
        high += 5;
    }

    private float x(int i) { return WIDTH * stations.get(i) / SCALE; }
    private float y(double v) { return (float) Math.clamp(HEIGHT * (high - v) / (high - low), 0, HEIGHT); }

    private void chart() {
        float ox = ImGui.getCursorScreenPosX(), oy = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##profile_plot", WIDTH, HEIGHT);
        float mx = ImGui.getMousePosX() - ox, my = ImGui.getMousePosY() - oy;
        if (ImGui.isItemClicked(0)) {
            int best = 0;
            for (int i = 1; i < stations.size(); i++)
                if (Math.abs(mx - x(i)) < Math.abs(mx - x(best))) best = i;
            select(best);
        }
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
            float clampedX = Math.clamp(mx, 0f, WIDTH);
            float clampedY = Math.clamp(my, 0f, HEIGHT);
            if (selected > 0 && selected < stations.size() - 1) {
                int next = Math.round(clampedX / WIDTH * SCALE);
                if (next > stations.get(selected - 1) && next < stations.get(selected + 1)) stations.set(selected, next);
            }
            levels.set(selected, (int) Math.round(high - clampedY / HEIGHT * (high - low)));
            select(selected);
        }
        var draw = ImGui.getWindowDrawList();
        draw.pushClipRect(ox, oy, ox + WIDTH, oy + HEIGHT, true);
        draw.addRectFilled(ox, oy, ox + WIDTH, oy + HEIGHT, 0xff302821);
        for (int i = 0; i <= 4; i++) {
            float v = oy + HEIGHT * i / 4;
            draw.addLine(ox, v, ox + WIDTH, v, 0xff50483d);
            draw.addText(ox + 3, v - (i == 4 ? 16 : 0), 0xffbdb1a2, Long.toString(Math.round(high - (high - low) * i / 4)));
        }
        if (spans <= 128) for (int i = 1; i < spans; i++) {
            float u = ox + WIDTH * (float) BridgeSpans.ratio(design, i, spans);
            draw.addLine(u, oy, u, oy + HEIGHT, 0xff756043);
        }
        for (int i = 1; i < ground.length; i++) {
            if (!Double.isFinite(ground[i - 1]) || !Double.isFinite(ground[i])) continue;
            draw.addLine(ox + WIDTH * (i - 1) / (ground.length - 1), oy + y(ground[i - 1]),
                ox + WIDTH * i / (ground.length - 1), oy + y(ground[i]), 0xff79bd87, 2f);
        }
        for (int i = 0; i < stations.size(); i++) {
            if (i > 0) draw.addLine(ox + x(i - 1), oy + y(levels.get(i - 1)),
                ox + x(i), oy + y(levels.get(i)), 0xffedd77b, 2f);
            draw.addCircleFilled(ox + x(i), oy + y(levels.get(i)), 5f, i == selected ? 0xff74b9ff : 0xffdae3ea);
        }
        draw.popClipRect();
        ImGui.textUnformatted(String.format(Locale.ROOT, "s = %.2f / %.2f", length * stations.get(selected) / SCALE, length));
    }

    private Edit result() {
        var controls = new ArrayList<BridgeProfile.Control>();
        for (int i = 1; i < levels.size() - 1; i++)
            controls.add(new BridgeProfile.Control(stations.get(i), levels.get(i)));
        var p = new BridgeProfile(levels.getLast(), controls);
        p.validate(levels.getFirst(), length);
        return new Edit(levels.getFirst(), controls.isEmpty() && levels.getFirst().equals(levels.getLast()) ? null : p);
    }

    Edit render(Supplier<Design> current, BridgeRuntime runtime) {
        String modalTitle = popupTitle();
        if (ImGui.button(tr("edit_profile"))) {
            try {
                open(current.get(), runtime);
                ImGui.openPopup(modalTitle);
            } catch (IllegalArgumentException e) { error = BridgeRuntime.diagnostic(e); }
        }
        if (!ImGui.beginPopupModal(modalTitle, ImGuiWindowFlags.AlwaysAutoResize)) {
            if (error != null && stations.isEmpty()) ImGui.textColored(PluginUiColors.WARNING, tr(error));
            return null;
        }
        try {
            if (stations.isEmpty()) { ImGui.closeCurrentPopup(); return null; }
            ImGui.textUnformatted(tr("profile_hint"));
            chart();
            if (ImGui.inputInt("Y##profile", field, 1, 5)) levels.set(selected, field.get());
            if (ImGui.button(tr("path_insert")) && stations.size() < BridgeProfile.MAX_CONTROLS + 2) {
                int i = Math.min(selected + 1, stations.size() - 1);
                int mid = (stations.get(i - 1) + stations.get(i)) / 2;
                if (mid > stations.get(i - 1)) {
                    stations.add(i, mid);
                    levels.add(i, (int) Math.round((levels.get(i - 1).doubleValue() + levels.get(i)) / 2));
                    select(i);
                }
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_remove")) && selected > 0 && selected < levels.size() - 1) {
                stations.remove(selected);
                levels.remove(selected);
                select(selected);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_fit"))) fit();
            if (ImGui.button(tr("profile_flat"))) {
                ImGui.closeCurrentPopup();
                return new Edit(levels.getFirst(), null);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("apply"))) {
                var edit = result();
                ImGui.closeCurrentPopup();
                return edit;
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) ImGui.closeCurrentPopup();
            if (error != null) ImGui.textColored(PluginUiColors.ERROR, tr(error));
        } catch (IllegalArgumentException e) {
            error = BridgeRuntime.diagnostic(e);
        } finally { ImGui.endPopup(); }
        return null;
    }
}
