package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.Point;
import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Space;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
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
    private double previewWidth = 7.0;
    private static final float W = 460, H = 240;

    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }
    record Edit(Alignment alignment, boolean reversed) {}
    record Template(List<Point> points, double radius) {}

    void reset() {
        points.clear();
        error = null;
        windowOpen.set(false);
    }

    static Template buildCCurve(Point a, Point b, double width) {
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        double len = Math.hypot(dx, dz);
        if (len < 6.0) return new Template(List.of(a, b), 0.0);
        double ux = dx / len, uz = dz / len;
        double nx = -uz, nz = ux;
        double offset = Math.clamp(len * 0.22, Math.max(3.0, width * 0.5), len * 0.40);
        Point mid = new Point(a.x() + dx * 0.5 + nx * offset, a.z() + dz * 0.5 + nz * offset);
        double leg = a.distance(mid);
        double tanHalf = offset / Math.max(1e-6, len * 0.5);
        double maxR = (leg * 0.72) / Math.max(1e-6, tanHalf);
        double minR = width * 0.5 + 1.0;
        double r = maxR >= minR ? Math.round(Math.clamp(maxR * 0.85, minR, maxR) * 10.0) / 10.0 : 0.0;
        return new Template(List.of(a, mid, b), r);
    }

    static Template buildSCurve(Point a, Point b, double width) {
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        double len = Math.hypot(dx, dz);
        if (len < 10.0) return new Template(List.of(a, b), 0.0);
        double ux = dx / len, uz = dz / len;
        double nx = -uz, nz = ux;
        double offset = Math.clamp(len * 0.16, Math.max(3.0, width * 0.45), len * 0.28);
        Point p1 = new Point(a.x() + dx * 0.30 + nx * offset, a.z() + dz * 0.30 + nz * offset);
        Point p2 = new Point(a.x() + dx * 0.70 - nx * offset, a.z() + dz * 0.70 - nz * offset);
        double d0 = a.distance(p1);
        double d1 = p1.distance(p2);
        double a0 = Math.atan2(p1.z() - a.z(), p1.x() - a.x());
        double a1 = Math.atan2(p2.z() - p1.z(), p2.x() - p1.x());
        double turn = Math.abs(Math.atan2(Math.sin(a1 - a0), Math.cos(a1 - a0)));
        double tanHalf = Math.tan(turn * 0.5);
        double maxR = Math.min(d0 * 0.72, d1 * 0.42) / Math.max(1e-6, tanHalf);
        double minR = width * 0.5 + 1.0;
        double r = maxR >= minR ? Math.round(Math.clamp(maxR * 0.85, minR, maxR) * 10.0) / 10.0 : 0.0;
        return new Template(List.of(a, p1, p2, b), r);
    }

    static List<Point> mirrorInterior(List<Point> pts) {
        if (pts == null || pts.size() <= 2) return pts == null ? List.of() : List.copyOf(pts);
        Point a = pts.getFirst(), b = pts.getLast();
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        double lenSq = dx * dx + dz * dz;
        if (lenSq < 1e-8) return List.copyOf(pts);
        var out = new ArrayList<Point>(pts.size());
        out.add(a);
        for (int i = 1; i < pts.size() - 1; i++) {
            Point p = pts.get(i);
            double t = ((p.x() - a.x()) * dx + (p.z() - a.z()) * dz) / lenSq;
            double projX = a.x() + t * dx;
            double projZ = a.z() + t * dz;
            out.add(new Point(2.0 * projX - p.x(), 2.0 * projZ - p.z()));
        }
        out.add(b);
        return List.copyOf(out);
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

    private void applyTemplate(Template tpl) {
        points.clear();
        points.addAll(tpl.points());
        radius.set(String.format(Locale.ROOT, "%.2f", tpl.radius()));
        select(Math.min(1, points.size() - 1));
        error = null;
        fit();
    }

    private void fit() {
        var xs = points.stream().mapToDouble(Point::x).summaryStatistics();
        var zs = points.stream().mapToDouble(Point::z).summaryStatistics();
        double pad = Math.max(4.0, previewWidth * 0.75);
        double spanX = Math.max(4.0, xs.getMax() - xs.getMin() + pad * 2);
        double spanZ = Math.max(4.0, zs.getMax() - zs.getMin() + pad * 2);
        scale = Math.min((W - 28) / spanX, (H - 28) / spanZ);
        minX = (xs.getMax() + xs.getMin() - W / scale) / 2;
        minZ = (zs.getMax() + zs.getMin() - H / scale) / 2;
    }

    private void select(int index) {
        selected = Math.clamp(index, 0, Math.max(0, points.size() - 1));
        if (!points.isEmpty()) {
            x.set(String.format(Locale.ROOT, "%.2f", points.get(selected).x()));
            z.set(String.format(Locale.ROOT, "%.2f", points.get(selected).z()));
        }
    }

    private void readFields() {
        points.set(selected, new Point(Double.parseDouble(x.get().strip()), Double.parseDouble(z.get().strip())));
    }

    private float px(Point p) { return (float) ((p.x() - minX) * scale); }
    private float pz(Point p) { return (float) ((p.z() - minZ) * scale); }

    private BridgePath resolvePreviewPath(String[] issueOut) {
        if (points.size() < 2) return null;
        try {
            double r = points.size() == 2 ? 0.0 : Double.parseDouble(radius.get().strip());
            var shape = points.size() == 2 ? null
                : new BridgePath.Shape(List.copyOf(points.subList(1, points.size() - 1)), r);
            Point a = points.getFirst(), b = points.getLast();
            var align = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(), shape);
            return BridgePath.resolve(align, previewWidth);
        } catch (NumberFormatException bad) {
            issueOut[0] = "number_error";
            return null;
        } catch (IllegalArgumentException invalid) {
            issueOut[0] = BridgeRuntime.diagnostic(invalid);
            return null;
        }
    }

    private static double pointToSegmentDistSq(double px, double pz, Point a, Point b) {
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        double lenSq = dx * dx + dz * dz;
        if (lenSq < 1e-8) return (px - a.x()) * (px - a.x()) + (pz - a.z()) * (pz - a.z());
        double t = Math.clamp(((px - a.x()) * dx + (pz - a.z()) * dz) / lenSq, 0.0, 1.0);
        double cx = a.x() + t * dx, cz = a.z() + t * dz;
        return (px - cx) * (px - cx) + (pz - cz) * (pz - cz);
    }

    private void plot() {
        String[] liveIssue = {null};
        BridgePath resolved = resolvePreviewPath(liveIssue);
        if (resolved != null) {
            BridgeUi.wrapColored(PluginUiColors.STATUS_OK, String.format(Locale.ROOT, "%s %.2fm  ·  %s %d/%d",
                tr("length"), resolved.length(), tr("path_node"), selected + 1, points.size()));
        } else if (liveIssue[0] != null) {
            BridgeUi.wrapColored(PluginUiColors.WARNING, tr(liveIssue[0]));
        }

        float x0 = ImGui.getCursorScreenPosX(), z0 = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##path_graph", W, H);
        boolean hovered = ImGui.isItemHovered();
        float mx = ImGui.getMousePosX() - x0, mz = ImGui.getMousePosY() - z0;

        // 双击画布在最近线段处插入控制点
        if (hovered && ImGui.isMouseDoubleClicked(0) && points.size() < BridgePath.MAX_INTERIOR + 2) {
            double wx = minX + Math.clamp(mx, 0f, W) / scale;
            double wz = minZ + Math.clamp(mz, 0f, H) / scale;
            int insertIdx = 1;
            double bestDist = Double.POSITIVE_INFINITY;
            for (int i = 1; i < points.size(); i++) {
                double d2 = pointToSegmentDistSq(wx, wz, points.get(i - 1), points.get(i));
                if (d2 < bestDist) { bestDist = d2; insertIdx = i; }
            }
            points.add(insertIdx, new Point(wx, wz));
            select(insertIdx);
            error = null;
        } else if (ImGui.isItemClicked(0)) {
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
        if (!ImGui.getIO().getWantTextInput() && selected > 0 && selected < points.size() - 1
                && (ImGui.isKeyPressed(ImGuiKey.Delete, false) || ImGui.isKeyPressed(ImGuiKey.Backspace, false))) {
            points.remove(selected);
            select(Math.min(selected, points.size() - 1));
            error = null;
        }

        var draw = ImGui.getWindowDrawList();
        draw.pushClipRect(x0, z0, x0 + W, z0 + H, true);
        draw.addRectFilled(x0, z0, x0 + W, z0 + H, PluginUiColors.MAP_BG, 4f);
        draw.addRect(x0, z0, x0 + W, z0 + H, PluginUiColors.PANEL_BORDER, 4f);

        // 真实桥面宽度带 + 倒圆角曲线预览
        if (resolved != null) {
            var frames = resolved.frames();
            double halfW = previewWidth * 0.5;
            for (int i = 1; i < frames.size(); i++) {
                var f0 = frames.get(i - 1);
                var f1 = frames.get(i);
                Point l0 = f0.offset(halfW), r0 = f0.offset(-halfW);
                Point l1 = f1.offset(halfW), r1 = f1.offset(-halfW);
                draw.addQuadFilled(
                    x0 + px(l0), z0 + pz(l0),
                    x0 + px(l1), z0 + pz(l1),
                    x0 + px(r1), z0 + pz(r1),
                    x0 + px(r0), z0 + pz(r0),
                    0x44edd77b);
                draw.addLine(x0 + px(l0), z0 + pz(l0), x0 + px(l1), z0 + pz(l1), 0xaaedd77b, 1.2f);
                draw.addLine(x0 + px(r0), z0 + pz(r0), x0 + px(r1), z0 + pz(r1), 0xaaedd77b, 1.2f);
                draw.addLine(x0 + px(f0.point()), z0 + pz(f0.point()),
                    x0 + px(f1.point()), z0 + pz(f1.point()), 0xffedd77b, 2.2f);
            }
        }

        // 控制折线（辅助骨架线）与控制点
        int polyCol = resolved != null ? 0x66b6a47e : 0xff5566ff;
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            if (i > 0) {
                var last = points.get(i - 1);
                draw.addLine(x0 + px(last), z0 + pz(last), x0 + px(p), z0 + pz(p), polyCol, 1.5f);
            }
        }
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            float cx = x0 + px(p), cz = z0 + pz(p);
            int ptCol = i == selected ? PluginUiColors.ACCENT_BLUE
                : (i == 0 ? 0xff88f3ff : i == points.size() - 1 ? 0xffb9d594 : 0xffdae3ea);
            draw.addCircleFilled(cx, cz, i == selected ? 6f : 4.8f, ptCol);
            String tag = i == 0 ? "S" : i == points.size() - 1 ? "E" : Integer.toString(i);
            draw.addText(cx + 6f, cz - 7f, 0xffffffff, tag);
        }
        draw.popClipRect();
    }

    Edit render(Supplier<Alignment> current, Supplier<Alignment> pick) {
        return render(current, () -> 7.0, pick);
    }

    Edit render(Supplier<Alignment> current, Supplier<Double> widthSupplier, Supplier<Alignment> pick) {
        renderButton(current, widthSupplier);
        return renderPopup(widthSupplier, pick);
    }

    void renderButton(Supplier<Alignment> current, Supplier<Double> widthSupplier) {
        if (ImGui.button(tr("edit_path"))) {
            try {
                var a = current.get();
                if (a == null) throw new IllegalArgumentException("PATH_REQUIRED");
                double w = widthSupplier == null ? 7.0 : widthSupplier.get();
                previewWidth = Double.isFinite(w) && w >= 1.0 ? w : 7.0;
                begin(a);
                windowOpen.set(true);
            } catch (IllegalArgumentException bad) {
                error = "PATH_REQUIRED";
            }
        }
        if (!windowOpen.get() && "PATH_REQUIRED".equals(error)) {
            BridgeUi.wrapColored(PluginUiColors.WARNING, tr(error));
        }
    }

    Edit renderPopup(Supplier<Double> widthSupplier, Supplier<Alignment> pick) {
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
            if (points.isEmpty()) { windowOpen.set(false); return null; }
            double w = widthSupplier == null ? previewWidth : widthSupplier.get();
            if (Double.isFinite(w) && w >= 1.0) previewWidth = w;
            BridgeUi.wrapColored(PluginUiColors.HINT_GRAY, tr("path_editor_hint"));
            plot();

            // 快捷平面线型模板
            BridgeUi.inlineColored(PluginUiColors.HINT_GRAY, tr("path_templates"));
            ImGui.sameLine();
            if (ImGui.smallButton(tr("path_tpl_straight"))) {
                applyTemplate(new Template(List.of(points.getFirst(), points.getLast()), 0.0));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("path_tpl_c"))) {
                applyTemplate(buildCCurve(points.getFirst(), points.getLast(), previewWidth));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("path_tpl_s"))) {
                applyTemplate(buildSCurve(points.getFirst(), points.getLast(), previewWidth));
            }
            if (points.size() > 2) {
                ImGui.sameLine();
                if (ImGui.smallButton(tr("path_tpl_flip"))) {
                    var mirrored = mirrorInterior(points);
                    points.clear();
                    points.addAll(mirrored);
                    select(selected);
                    fit();
                    error = null;
                }
            }

            float halfW = 140f;
            ImGui.setNextItemWidth(halfW);
            boolean coordEdited = ImGui.inputText("X##path_x", x);
            ImGui.sameLine();
            ImGui.setNextItemWidth(halfW);
            coordEdited |= ImGui.inputText("Z##path_z", z);
            if (coordEdited) {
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
            ImGui.beginDisabled(points.size() <= 2);
            if (ImGui.button(tr("path_remove")) && points.size() > 2) {
                points.remove(selected);
                select(Math.min(selected, points.size() - 1));
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(tr("path_reverse"))) {
                Collections.reverse(points);
                reversed = !reversed;
                select(points.size() - 1 - selected);
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_pick_start"))) {
                var a = pick.get();
                points.set(selected, new Point(a.x1(), a.z1()));
                select(selected);
                fit();
            }
            ImGui.sameLine();
            if (ImGui.button(tr("path_fit"))) fit();
            if (points.size() > 2) {
                ImGui.setNextItemWidth(160f);
                ImGui.inputText(tr("path_radius") + "##path_r", radius);
                ImGui.sameLine();
                BridgeUi.inlineColored(PluginUiColors.HINT_GRAY,
                    String.format(Locale.ROOT, "(>= %.2f)", previewWidth * 0.5 + 0.6));
            }
            if (error != null) BridgeUi.wrapColored(PluginUiColors.ERROR, tr(error));
            if (ImGui.button(tr("apply"))) {
                readFields();
                Point a = points.getFirst(), b = points.getLast();
                var shape = points.size() == 2 ? null : new BridgePath.Shape(
                    List.copyOf(points.subList(1, points.size() - 1)), Double.parseDouble(radius.get().strip()));
                var alignment = new Alignment(Space.WORLD_XZ, a.x(), a.z(), b.x(), b.z(), shape);
                BridgePath.construction(alignment, previewWidth);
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
