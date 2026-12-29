package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.Point;
import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** Screen-space drag edits only the private coordinate buffers; no world reads while dragging. */
final class BridgePathEditor {
    private static final String POPUP_ID = "bridge_path_editor";
    private String popupTitle() { return tr("edit_path") + "###" + POPUP_ID; }
    private final ArrayList<Point> points = new ArrayList<>();
    private final ImString x = new ImString(64), z = new ImString(64), radius = new ImString(64);
    private int selected;
    private boolean reversed;
    private String error;
    private double minX, minZ, scale;
    private static final float W = 400, H = 205;

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }
    record Edit(Alignment alignment, boolean reversed) {}

    void reset() {
        points.clear();
        error = null;
        windowOpen.set(false);
    }

    void begin(Alignment a) {
        reset();
        points.add(new Point(a.x1(), a.z1()));
        if (a.shape() != null) points.addAll(a.shape().via());
        points.add(new Point(a.x2(), a.z2()));
        radius.set(a.shape() == null ? "0.00" : String.format(Locale.ROOT, "%.2f", a.shape().radius()));
        reversed = false;
        error = null;
        select(0);
        fit();
    }

    private void fit() {
        var xs = points.stream().mapToDouble(Point::x).summaryStatistics();
        var zs = points.stream().mapToDouble(Point::z).summaryStatistics();
        scale = Math.min((W - 28) / Math.max(1, xs.getMax() - xs.getMin()),
            (H - 28) / Math.max(1, zs.getMax() - zs.getMin()));
        minX = (xs.getMax() + xs.getMin() - W / scale) / 2;
        minZ = (zs.getMax() + zs.getMin() - H / scale) / 2;
    }

    private void select(int index) {
        selected = index;
        x.set(String.format(Locale.ROOT, "%.2f", points.get(index).x()));
        z.set(String.format(Locale.ROOT, "%.2f", points.get(index).z()));
    }

    private void readFields() {
        points.set(selected, new Point(Double.parseDouble(x.get().strip()), Double.parseDouble(z.get().strip())));
    }

    private float px(Point p) { return (float) ((p.x() - minX) * scale); }
    private float pz(Point p) { return (float) ((p.z() - minZ) * scale); }

    private void plot() {
        float x0 = ImGui.getCursorScreenPosX(), z0 = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##path_graph", W, H);
        float mx = ImGui.getMousePosX() - x0, mz = ImGui.getMousePosY() - z0;
        if (ImGui.isItemClicked(0)) {
            double best = Double.POSITIVE_INFINITY;
            int nearest = 0;
            for (int i = 0; i < points.size(); i++) {
                double dist = Math.hypot(mx - px(points.get(i)), mz - pz(points.get(i)));
                if (dist < best) { best = dist; nearest = i; }
            }
            select(nearest);
        }
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
            float clampedX = Math.clamp(mx, 0f, W);
            float clampedZ = Math.clamp(mz, 0f, H);
            points.set(selected, new Point(minX + clampedX / scale, minZ + clampedZ / scale));
            select(selected);
            error = null;
        }
        var draw = ImGui.getWindowDrawList();
        draw.pushClipRect(x0, z0, x0 + W, z0 + H, true);
        draw.addRectFilled(x0, z0, x0 + W, z0 + H, 0xff302821);
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            if (i > 0) {
                var last = points.get(i - 1);
                draw.addLine(x0 + px(last), z0 + pz(last), x0 + px(p), z0 + pz(p), 0xffb6a47e, 2f);
            }
            draw.addCircleFilled(x0 + px(p), z0 + pz(p), 5f, i == selected ? 0xff74b9ff : 0xffdae3ea);
        }
        draw.popClipRect();
    }

    Edit render(Supplier<Alignment> current, Supplier<Alignment> pick) {
        String modalTitle = popupTitle();
        if (ImGui.button(tr("edit_path"))) {
            try {
                var a = current.get();
                if (a == null) throw new IllegalArgumentException("PATH_REQUIRED");
                begin(a);
                windowOpen.set(true);
            } catch (IllegalArgumentException bad) {
                error = "PATH_REQUIRED";
            }
        }
        if (!windowOpen.get()) {
            if ("PATH_REQUIRED".equals(error)) ImGui.textColored(PluginUiColors.WARNING, tr(error));
            return null;
        }
        if (!ImGui.begin(modalTitle, windowOpen, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return null;
        }
        try {
            if (points.isEmpty()) { windowOpen.set(false); return null; }
            plot();
            ImGui.textUnformatted(tr("path_node") + " " + (selected + 1) + "/" + points.size());
            if (ImGui.inputText("X", x) | ImGui.inputText("Z", z)) {
                try {
                    readFields();
                    if ("number_error".equals(error)) error = null;
                } catch (NumberFormatException incomplete) {
                    error = "number_error";
                }
            }
            if (ImGui.button(tr("path_insert")) && points.size() < BridgePath.MAX_INTERIOR + 2) {
                int i = Math.min(selected + 1, points.size() - 1);
                Point a = points.get(i - 1), b = points.get(i);
                points.add(i, new Point((a.x() + b.x()) / 2, (a.z() + b.z()) / 2));
                select(i);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_remove")) && points.size() > 2) {
                points.remove(selected);
                select(Math.min(selected, points.size() - 1));
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_reverse"))) {
                Collections.reverse(points);
                reversed = !reversed;
                select(points.size() - 1 - selected);
            }
            if (ImGui.button(tr("path_pick_start"))) {
                var a = pick.get();
                points.set(selected, new Point(a.x1(), a.z1()));
                select(selected);
                fit();
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_fit"))) fit();
            if (points.size() > 2) ImGui.inputText(tr("path_radius"), radius);
            if (error != null) ImGui.textColored(PluginUiColors.ERROR, tr(error));
            if (ImGui.button(tr("apply"))) {
                readFields();
                Point a = points.getFirst(), b = points.getLast();
                var shape = points.size() == 2 ? null : new BridgePath.Shape(
                    List.copyOf(points.subList(1, points.size() - 1)), Double.parseDouble(radius.get().strip()));
                var alignment = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(), shape);
                windowOpen.set(false);
                return new Edit(alignment, reversed);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) windowOpen.set(false);
        } catch (NumberFormatException incomplete) {
            error = "number_error";
        } catch (IllegalArgumentException invalid) {
            error = BridgeRuntime.diagnostic(invalid);
        } finally {
            ImGui.end();
        }
        return null;
    }

    private final imgui.type.ImBoolean windowOpen = new imgui.type.ImBoolean(false);
}
