package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.Point;
import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/** Screen-space drag edits only the private coordinate buffers; no world reads while dragging. */
final class BridgePathEditor {
    private static final String POPUP = "##bridge_path_editor";
    private final ArrayList<Point> points = new ArrayList<>();
    private final ImString x = new ImString(64), z = new ImString(64), radius = new ImString(64);
    private int selected;
    private boolean reversed;
    private String error;
    private double minX, minZ, scale;
    private static final float W = 400, H = 205;

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }
    record Edit(Alignment alignment, boolean reversed) {}

    void reset() { points.clear(); }

    void begin(Alignment a) {
        reset();
        points.add(new Point(a.x1(), a.z1()));
        if (a.shape() != null) points.addAll(a.shape().via());
        points.add(new Point(a.x2(), a.z2()));
        radius.set(a.shape() == null ? "0" : Double.toString(a.shape().radius()));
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
        x.set(Double.toString(points.get(index).x()));
        z.set(Double.toString(points.get(index).z()));
    }

    private void readFields() {
        points.set(selected, new Point(Double.parseDouble(x.get()), Double.parseDouble(z.get())));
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
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0) && mx >= 0 && mx <= W && mz >= 0 && mz <= H) {
            points.set(selected, new Point(minX + mx / scale, minZ + mz / scale));
            select(selected);
        }
        var draw = ImGui.getWindowDrawList();
        draw.addRectFilled(x0, z0, x0 + W, z0 + H, 0xff302821);
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            if (i > 0) {
                var last = points.get(i - 1);
                draw.addLine(x0 + px(last), z0 + pz(last), x0 + px(p), z0 + pz(p), 0xffb6a47e, 2f);
            }
            draw.addCircleFilled(x0 + px(p), z0 + pz(p), 5f, i == selected ? 0xff74b9ff : 0xffdae3ea);
        }
    }

    Edit render(Supplier<Alignment> current, Supplier<Alignment> pick) {
        if (ImGui.button(tr("edit_path"))) {
            try {
                var a = current.get();
                if (a == null) throw new IllegalArgumentException("PATH_REQUIRED");
                begin(a);
                ImGui.openPopup(POPUP);
            } catch (IllegalArgumentException bad) {
                error = "PATH_REQUIRED";
            }
        }
        if (!ImGui.beginPopup(POPUP)) {
            if ("PATH_REQUIRED".equals(error)) ImGui.textUnformatted(tr(error));
            return null;
        }
        try {
            if (points.isEmpty()) { ImGui.closeCurrentPopup(); return null; }
            plot();
            ImGui.textUnformatted(tr("path_node") + " " + (selected + 1) + "/" + points.size());
            if (ImGui.inputText("X", x) | ImGui.inputText("Z", z)) readFields();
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
            if (error != null) ImGui.textWrapped(tr(error));
            if (ImGui.button(tr("apply"))) {
                readFields();
                Point a = points.getFirst(), b = points.getLast();
                var shape = points.size() == 2 ? null : new BridgePath.Shape(
                    List.copyOf(points.subList(1, points.size() - 1)), Double.parseDouble(radius.get()));
                var alignment = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(), shape);
                ImGui.closeCurrentPopup();
                return new Edit(alignment, reversed);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("discard"))) ImGui.closeCurrentPopup();
        } catch (NumberFormatException incomplete) {
            error = "number_error";
        } catch (IllegalArgumentException invalid) {
            error = BridgeRuntime.diagnostic(invalid);
        } finally {
            ImGui.endPopup();
        }
        return null;
    }
}
