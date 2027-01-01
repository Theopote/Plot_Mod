package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * 桥梁纵断面交互编辑器：展示桥面顶线、梁底包络带、地表线、桥下净空/冲突高亮、
 * 墩位与墩高、三维净空盒/禁墩区、分段坡度 %、悬停读数与快捷纵坡模板。
 */
final class BridgeProfileEditor {
    private static final String POPUP_ID = "bridge_profile_editor";
    private static final float MIN_PLOT_W = 540f;
    private static final float HEIGHT = 240f;
    private static final int SCALE = BridgeProfile.SCALE;
    private static final double STEEP_GRADE_PCT = 15.0;

    private final ArrayList<Integer> stations = new ArrayList<>(), levels = new ArrayList<>();
    private final ImInt field = new ImInt();
    /** Live chart width — fills the popup content region (template row may be wider). */
    private float plotW = MIN_PLOT_W;
    private int selected, spans;
    private Design design;
    private double length, soffitDepth, low, high;
    private double[] ground;
    private double[] water;
    private List<ProjectedZone> projectedZones = List.of();
    private String error;
    private boolean openRequested;

    record Edit(int start, BridgeProfile profile) {}

    record ProjectedZone(double t0, double t1, Integer y0, Integer y1) {
        boolean isVolume() { return y0 != null && y1 != null; }
    }

    record ClearanceStats(double minClearance, double maxGradePct, boolean hasConflict, boolean hasInvalidGrade) {}

    private String popupTitle() { return tr("edit_profile") + "###" + POPUP_ID; }
    private static String tr(String key) { return PlotI18n.tr("plugin.bridge." + key); }

    void requestOpen() { openRequested = true; }

    void reset() {
        stations.clear();
        levels.clear();
        ground = null;
        water = null;
        projectedZones = List.of();
        error = null;
        openRequested = false;
        windowOpen.set(false);
    }

    static double segmentGradePercent(int y0, int y1, double horizontalDistance) {
        if (!Double.isFinite(horizontalDistance) || horizontalDistance <= 1e-6) return 0.0;
        return (y1 - y0) / horizontalDistance * 100.0;
    }

    static boolean isGradeInvalid(int y0, int y1, double horizontalDistance) {
        return !Double.isFinite(horizontalDistance) || horizontalDistance < 1.0
            || Math.abs(y1 - y0) > horizontalDistance;
    }

    static boolean isGradeSteep(int y0, int y1, double horizontalDistance) {
        return Math.abs(segmentGradePercent(y0, y1, horizontalDistance)) > STEEP_GRADE_PCT;
    }

    static double interpolateGround(double[] ground, double ratio) {
        if (ground == null || ground.length == 0 || !Double.isFinite(ratio)) return Double.NaN;
        double clamped = Math.clamp(ratio, 0.0, 1.0);
        if (ground.length == 1) return ground[0];
        double idx = clamped * (ground.length - 1);
        int i0 = (int) Math.floor(idx);
        int i1 = Math.min(ground.length - 1, i0 + 1);
        double g0 = ground[i0], g1 = ground[i1];
        if (!Double.isFinite(g0) && !Double.isFinite(g1)) return Double.NaN;
        if (!Double.isFinite(g0)) return g1;
        if (!Double.isFinite(g1)) return g0;
        double frac = idx - i0;
        return g0 + (g1 - g0) * frac;
    }

    static List<ProjectedZone> projectZones(Design d) {
        if (d == null || d.alignment() == null || d.spans() == null || d.spans().zones().isEmpty()) {
            return List.of();
        }
        BridgePath path;
        try {
            path = BridgePath.construction(d.alignment(), d.section().width());
        } catch (IllegalArgumentException invalid) {
            return List.of();
        }
        double len = path.length();
        double halfW = Math.max(0.5, d.section().width() * 0.5);
        int samples = Math.clamp((int) Math.ceil(len * 2.0), 32, 160);
        List<ProjectedZone> result = new ArrayList<>();
        for (var zone : d.spans().zones()) {
            double tMin = Double.POSITIVE_INFINITY;
            double tMax = Double.NEGATIVE_INFINITY;
            for (int i = 0; i <= samples; i++) {
                double t = (double) i / samples;
                var frame = path.at(len * t);
                boolean hit = false;
                for (double lat : new double[]{0.0, -halfW, halfW}) {
                    var pt = frame.offset(lat);
                    int bx = (int) Math.floor(pt.x());
                    int bz = (int) Math.floor(pt.z());
                    if (zone.covers(bx, bz)) {
                        hit = true;
                        break;
                    }
                }
                if (hit) {
                    tMin = Math.min(tMin, t);
                    tMax = Math.max(tMax, t);
                }
            }
            if (tMin <= tMax) {
                result.add(new ProjectedZone(tMin, Math.max(tMax, Math.min(1.0, tMin + 0.01)), zone.y0(), zone.y1()));
            }
        }
        return List.copyOf(result);
    }

    /** Include both curves' vertices so a narrow crest or sag cannot fall between samples. */
    static double[] clearanceStations(BridgeProfile profile, int count) {
        int n = Math.max(2, count);
        double[] stations = new double[n + (profile == null ? 0 : profile.controls().size())];
        for (int i = 0; i < n; i++) stations[i] = (double) i / (n - 1);
        if (stations.length > n) {
            for (var point : profile.controls()) stations[n++] = (double) point.fraction() / SCALE;
            java.util.Arrays.sort(stations);
        }
        return stations;
    }

    static double groundAt(double[] ground, double ratio) {
        if (ground == null || ground.length == 0 || !Double.isFinite(ratio)) return Double.NaN;
        double index = Math.clamp(ratio, 0.0, 1.0) * (ground.length - 1);
        int nearest = (int) Math.round(index);
        if (Math.abs(index - nearest) < 1e-9) return ground[nearest];
        if (!Double.isFinite(ground[(int) Math.floor(index)]) || !Double.isFinite(ground[(int) Math.ceil(index)]))
            return Double.NaN;
        return interpolateGround(ground, ratio);
    }

    static double obstacleAt(double[] ground, double[] water, double ratio) {
        double g = groundAt(ground, ratio);
        double w = groundAt(water, ratio);
        if (Double.isFinite(g) && Double.isFinite(w)) return Math.max(g, w);
        return Double.isFinite(g) ? g : w;
    }

    static ClearanceStats analyzeClearance(int startY, BridgeProfile profile, double soffitDepth,
                                           double length, double[] ground) {
        return analyzeClearance(startY, profile, soffitDepth, length, ground, null);
    }

    static ClearanceStats analyzeClearance(int startY, BridgeProfile profile, double soffitDepth,
                                           double length, double[] ground, double[] water) {
        double minClear = Double.POSITIVE_INFINITY;
        boolean hasConflict = false;
        int sampleCount = ground != null && ground.length > 0 ? ground.length
            : (water != null && water.length > 0 ? water.length : 0);
        if (sampleCount > 0) {
            for (double r : clearanceStations(profile, sampleCount)) {
                double obs = obstacleAt(ground, water, r);
                if (!Double.isFinite(obs)) continue;
                double deckY = profile == null ? startY : profile.continuous(startY, r);
                minClear = Math.min(minClear, deckY - soffitDepth - obs);
            }
            hasConflict = minClear < 0;
        }
        double maxGrade = 0.0;
        boolean invalidGrade = false;
        if (profile != null && length > 0) {
            int prevFrac = 0, prevY = startY;
            for (int i = 0; i <= profile.controls().size(); i++) {
                int nextFrac = i == profile.controls().size() ? SCALE : profile.controls().get(i).fraction();
                int nextY = i == profile.controls().size() ? profile.endY() : profile.controls().get(i).y();
                double dist = length * (nextFrac - prevFrac) / SCALE;
                maxGrade = Math.max(maxGrade, Math.abs(segmentGradePercent(prevY, nextY, dist)));
                if (isGradeInvalid(prevY, nextY, dist)) invalidGrade = true;
                prevFrac = nextFrac;
                prevY = nextY;
            }
        }
        return new ClearanceStats(minClear, maxGrade, hasConflict, invalidGrade);
    }

    static int[] fitTerrainEnds(double[] ground, int fallbackStart, int fallbackEnd) {
        return fitTerrainEnds(ground, null, fallbackStart, fallbackEnd);
    }

    static int[] fitTerrainEnds(double[] ground, double[] water, int fallbackStart, int fallbackEnd) {
        int s = fallbackStart;
        int e = fallbackEnd;
        int n = ground != null && ground.length > 0 ? ground.length : (water != null ? water.length : 0);
        if (n > 0) {
            for (int i = 0; i < n; i++) {
                double g = ground != null && i < ground.length ? ground[i] : Double.NaN;
                double w = water != null && i < water.length ? water[i] : Double.NaN;
                double v = Double.isFinite(g) && Double.isFinite(w) ? Math.max(g, w)
                    : (Double.isFinite(g) ? g : w);
                if (Double.isFinite(v)) { s = (int) Math.round(v); break; }
            }
            for (int i = n - 1; i >= 0; i--) {
                double g = ground != null && i < ground.length ? ground[i] : Double.NaN;
                double w = water != null && i < water.length ? water[i] : Double.NaN;
                double v = Double.isFinite(g) && Double.isFinite(w) ? Math.max(g, w)
                    : (Double.isFinite(g) ? g : w);
                if (Double.isFinite(v)) { e = (int) Math.round(v); break; }
            }
        }
        return new int[]{s, e};
    }

    static BridgeProfile buildCrownCurve(int startY, int endY, double length) {
        return buildArchCurve(startY, endY, length, 1);
    }

    static BridgeProfile buildSagCurve(int startY, int endY, double length) {
        return buildArchCurve(startY, endY, length, -1);
    }

    private static BridgeProfile buildArchCurve(int startY, int endY, double length, int sign) {
        if (!Double.isFinite(length) || length < 4.0) return new BridgeProfile(endY, List.of());
        // Smooth parabolic vertical curve: y(t) = lerp(startY, endY, t) + sign * 4 * amp * t * (1 - t).
        // Max extra slope at ends is 4 * amp / length; keep total slope comfortably below 1.0 (100%).
        double baseSlope = Math.abs(endY - startY) / length;
        double maxAmp = Math.max(0.0, (0.75 - baseSlope) * length / 4.0);
        double amp = Math.clamp(length * 0.07, 1.0, Math.min(12.0, maxAmp));
        if (amp < 1.0) return new BridgeProfile(endY, List.of());
        int segments = Math.clamp((int) Math.round(length / 6.0), 4, 10);
        if (segments % 2 != 0) segments++;
        while (segments > 2 && length / segments < 1.5) segments -= 2;
        var controls = new ArrayList<BridgeProfile.Control>();
        int prevY = startY;
        int prevFrac = 0;
        for (int i = 1; i < segments; i++) {
            double t = (double) i / segments;
            int frac = (int) Math.round(t * SCALE);
            double linear = startY + (endY - startY) * t;
            int y = (int) Math.round(linear + sign * 4.0 * amp * t * (1.0 - t));
            double segDist = length * (frac - prevFrac) / SCALE;
            int maxStep = Math.max(0, (int) Math.floor(segDist));
            y = Math.clamp(y, prevY - maxStep, prevY + maxStep);
            controls.add(new BridgeProfile.Control(frac, y));
            prevY = y;
            prevFrac = frac;
        }
        return new BridgeProfile(endY, controls);
    }

    static BridgeProfile buildWaveCurve(int startY, int endY, double length) {
        if (!Double.isFinite(length) || length < 8.0) return new BridgeProfile(endY, List.of());
        // Smooth S-wave vertical curve: y(t) = lerp(startY, endY, t) + amp * sin(2 * pi * t).
        double baseSlope = Math.abs(endY - startY) / length;
        double maxAmp = Math.max(0.0, (0.75 - baseSlope) * length / (2.0 * Math.PI));
        double amp = Math.clamp(length * 0.05, 1.0, Math.min(8.0, maxAmp));
        if (amp < 1.0) return new BridgeProfile(endY, List.of());
        int segments = Math.clamp((int) Math.round(length / 5.0), 6, 12);
        while (segments > 4 && length / segments < 1.5) segments--;
        var controls = new ArrayList<BridgeProfile.Control>();
        int prevY = startY;
        int prevFrac = 0;
        for (int i = 1; i < segments; i++) {
            double t = (double) i / segments;
            int frac = (int) Math.round(t * SCALE);
            double linear = startY + (endY - startY) * t;
            int y = (int) Math.round(linear + amp * Math.sin(2.0 * Math.PI * t));
            double segDist = length * (frac - prevFrac) / SCALE;
            int maxStep = Math.max(0, (int) Math.floor(segDist));
            y = Math.clamp(y, prevY - maxStep, prevY + maxStep);
            controls.add(new BridgeProfile.Control(frac, y));
            prevY = y;
            prevFrac = frac;
        }
        return new BridgeProfile(endY, controls);
    }

    private void loadCurveTemplate(int startY, BridgeProfile tpl) {
        stations.clear();
        levels.clear();
        stations.add(0);
        levels.add(startY);
        for (var c : tpl.controls()) {
            stations.add(c.fraction());
            levels.add(c.y());
        }
        stations.add(SCALE);
        levels.add(tpl.endY());
        select(stations.size() / 2);
        fit();
        error = null;
    }

    private void select(int index) {
        selected = Math.clamp(index, 0, Math.max(0, levels.size() - 1));
        if (!levels.isEmpty()) field.set(levels.get(selected));
    }

    private void open(Design d, BridgeRuntime runtime) {
        reset();
        if (d == null || d.alignment() == null) throw new IllegalArgumentException("path_required");
        if (d.elevation() != Math.rint(d.elevation()) || Math.abs(d.elevation()) > 30_000_000)
            throw new IllegalArgumentException("integer");
        var path = BridgePath.construction(d.alignment(), d.section().width());
        length = path.length();
        soffitDepth = d.section().thickness() + d.section().girderHeight();
        design = d;
        spans = BridgeSpans.count(d);
        ground = runtime.sampleProfileGround(d);
        water = runtime.cachedProfileWater(d);
        projectedZones = projectZones(d);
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
        low = stats.getMin() - soffitDepth;
        high = stats.getMax();
        if (ground != null) {
            for (double y : ground) if (Double.isFinite(y)) {
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        if (water != null) {
            for (double y : water) if (Double.isFinite(y)) {
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        for (var z : projectedZones) {
            if (z.isVolume()) {
                low = Math.min(low, z.y0());
                high = Math.max(high, z.y1());
            }
        }
        low -= 4;
        high += 4;
        if (high - low < 8) {
            double mid = (low + high) * 0.5;
            low = mid - 4;
            high = mid + 4;
        }
    }

    private float xAtFraction(int frac) { return plotW * frac / SCALE; }
    private float x(int i) { return xAtFraction(stations.get(i)); }
    private float y(double v) { return (float) Math.clamp(HEIGHT * (high - v) / (high - low), 0, HEIGHT); }

    private double deckAtRatio(double ratio) {
        double pos = Math.clamp(ratio, 0.0, 1.0) * SCALE;
        for (int i = 1; i < stations.size(); i++) {
            int s0 = stations.get(i - 1), s1 = stations.get(i);
            if (pos <= s1 || i == stations.size() - 1) {
                double span = Math.max(1.0, s1 - s0);
                return levels.get(i - 1) + (levels.get(i) - levels.get(i - 1)) * ((pos - s0) / span);
            }
        }
        return levels.isEmpty() ? 0.0 : levels.getFirst();
    }

    private BridgeProfile draftProfileOrNull() {
        if (levels.size() < 2) return null;
        try {
            var controls = new ArrayList<BridgeProfile.Control>();
            for (int i = 1; i < levels.size() - 1; i++)
                controls.add(new BridgeProfile.Control(stations.get(i), levels.get(i)));
            return new BridgeProfile(levels.getLast(), controls);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void chart() {
        // 顶部纵断面指标摘要条
        var stats = analyzeClearance(levels.getFirst(), draftProfileOrNull(), soffitDepth, length, ground, water);
        String clearStr = Double.isFinite(stats.minClearance())
            ? String.format(Locale.ROOT, "%.2fm", stats.minClearance()) : "—";
        int badgeColor = stats.hasInvalidGrade() || stats.hasConflict() ? PluginUiColors.ERROR
            : stats.maxGradePct() > STEEP_GRADE_PCT ? PluginUiColors.WARNING : PluginUiColors.STATUS_OK;
        BridgeUi.wrapColored(badgeColor, String.format(Locale.ROOT, "%s %.2f%%   ·   %s %s%s",
            tr("profile_max_grade"), stats.maxGradePct(),
            tr("profile_min_clearance"), clearStr,
            stats.hasConflict() ? "  (" + tr("profile_soffit_conflict") + ")" : ""));

        plotW = Math.max(MIN_PLOT_W, ImGui.getContentRegionAvailX());
        float ox = ImGui.getCursorScreenPosX(), oy = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##profile_plot", plotW, HEIGHT);
        boolean hovered = ImGui.isItemHovered();
        float mx = ImGui.getMousePosX() - ox, my = ImGui.getMousePosY() - oy;

        // 双击图面插入控制点
        if (hovered && ImGui.isMouseDoubleClicked(0) && stations.size() < BridgeProfile.MAX_CONTROLS + 2) {
            int frac = Math.clamp(Math.round(mx / plotW * SCALE), 1, SCALE - 1);
            int targetY = (int) Math.round(high - Math.clamp(my, 0f, HEIGHT) / HEIGHT * (high - low));
            int insertIdx = 1;
            while (insertIdx < stations.size() - 1 && stations.get(insertIdx) < frac) insertIdx++;
            if (frac > stations.get(insertIdx - 1) && frac < stations.get(insertIdx)) {
                stations.add(insertIdx, frac);
                levels.add(insertIdx, targetY);
                select(insertIdx);
                error = null;
            }
        } else if (ImGui.isItemClicked(0)) {
            int best = 0;
            for (int i = 1; i < stations.size(); i++)
                if (Math.abs(mx - x(i)) < Math.abs(mx - x(best))) best = i;
            select(best);
        }
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
            float clampedX = Math.clamp(mx, 0f, plotW);
            float clampedY = Math.clamp(my, 0f, HEIGHT);
            if (selected > 0 && selected < stations.size() - 1) {
                int next = Math.round(clampedX / plotW * SCALE);
                if (next > stations.get(selected - 1) && next < stations.get(selected + 1)) stations.set(selected, next);
            }
            levels.set(selected, (int) Math.round(high - clampedY / HEIGHT * (high - low)));
            select(selected);
            error = null;
        }
        // Delete / Backspace 删除选中中间控制点
        if (!ImGui.getIO().getWantTextInput() && selected > 0 && selected < levels.size() - 1
                && (ImGui.isKeyPressed(ImGuiKey.Delete, false) || ImGui.isKeyPressed(ImGuiKey.Backspace, false))) {
            stations.remove(selected);
            levels.remove(selected);
            select(Math.min(selected, levels.size() - 1));
            error = null;
        }

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(ox, oy, ox + plotW, oy + HEIGHT, true);
        draw.addRectFilled(ox, oy, ox + plotW, oy + HEIGHT, PluginUiColors.MAP_BG, 4f);
        draw.addRect(ox, oy, ox + plotW, oy + HEIGHT, PluginUiColors.PANEL_BORDER, 4f);

        // 水平高程网格线
        for (int i = 0; i <= 4; i++) {
            float v = oy + HEIGHT * i / 4f;
            draw.addLine(ox, v, ox + plotW, v, 0x33ffffff, 1f);
            draw.addText(ox + 4, v - (i == 4 ? 14 : 0), PluginUiColors.LEGEND_DARK,
                "Y" + Math.round(high - (high - low) * i / 4.0));
        }

        // 三维净空盒 / 禁墩区叠加
        for (var zone : projectedZones) {
            float zx0 = ox + plotW * (float) zone.t0();
            float zx1 = ox + plotW * (float) zone.t1();
            if (zone.isVolume()) {
                float zyTop = oy + y(zone.y1() + 1);
                float zyBot = oy + y(zone.y0());
                draw.addRectFilled(zx0, zyTop, zx1, zyBot, 0x443090ff);
                draw.addRect(zx0, zyTop, zx1, zyBot, 0xcc40a8ff, 0f, 0, 1.5f);
                if (zx1 - zx0 >= 32f) {
                    draw.addText(zx0 + 3f, zyTop + 2f, 0xff80c8ff,
                        tr("profile_clearance_box") + " " + zone.y0() + "–" + zone.y1());
                }
            } else {
                draw.addRectFilled(zx0, oy, zx1, oy + HEIGHT, 0x224444ff);
                if (zx1 - zx0 >= 24f) {
                    draw.addText(zx0 + 2f, oy + HEIGHT - 15f, 0xbb8888ff, tr("profile_no_pier"));
                }
            }
        }

        // 桥下净空与梁底冲突着色（同时考虑河床地表与水面高度）
        if (ground != null && ground.length > 1) {
            var ratios = clearanceStations(draftProfileOrNull(), ground.length);
            for (int i = 1; i < ratios.length; i++) {
                double r0 = ratios[i - 1], r1 = ratios[i];
                if (r0 == r1) continue;
                double obs0 = obstacleAt(ground, water, r0), obs1 = obstacleAt(ground, water, r1);
                if (!Double.isFinite(obs0) || !Double.isFinite(obs1)) continue;
                float x0 = ox + plotW * (float) r0;
                float x1 = ox + plotW * (float) r1;
                double s0 = deckAtRatio(r0) - soffitDepth;
                double s1 = deckAtRatio(r1) - soffitDepth;
                boolean conflict = s0 < obs0 || s1 < obs1;
                int fillCol = conflict ? 0x553030ff : 0x2666cc88; // ABGR: red conflict / soft green clearance
                draw.addQuadFilled(x0, oy + y(s0), x1, oy + y(s1), x1, oy + y(obs1), x0, oy + y(obs0), fillCol);
            }
        }

        // 墩位竖线与墩高标注
        if (spans <= 64) {
            for (int i = 1; i < spans; i++) {
                double ratio = BridgeSpans.ratio(design, i, spans);
                float u = ox + plotW * (float) ratio;
                double soffit = deckAtRatio(ratio) - soffitDepth;
                double gY = groundAt(ground, ratio);
                float topY = oy + y(soffit);
                float botY = Double.isFinite(gY) ? oy + y(gY) : oy + HEIGHT;
                draw.addLine(u, topY, u, botY, 0xaa9c8260, 2f);
                if (spans <= 12) {
                    String pLabel = Double.isFinite(gY)
                        ? String.format(Locale.ROOT, "P%d:%.2fm", i, Math.max(0.0, soffit - gY))
                        : "P" + i;
                    draw.addText(u + 2f, Math.min(oy + HEIGHT - 15f, topY + 4f), 0xffccb898, pLabel);
                }
            }
        }

        // 水体填充与水面线（类似道路纵断面，在河床与水面之间绘制半透明蓝色水层）
        if (water != null && ground != null && water.length == ground.length) {
            for (int i = 1; i < water.length; i++) {
                double w0 = water[i - 1], w1 = water[i];
                double g0 = ground[i - 1], g1 = ground[i];
                if (!Double.isFinite(w0) && !Double.isFinite(w1)) continue;
                float x0 = ox + plotW * (i - 1) / (water.length - 1);
                float x1 = ox + plotW * i / (water.length - 1);
                double top0 = Double.isFinite(w0) ? w0 : (Double.isFinite(g0) ? g0 : w1);
                double top1 = Double.isFinite(w1) ? w1 : (Double.isFinite(g1) ? g1 : w0);
                double bot0 = Double.isFinite(g0) ? Math.min(g0, top0) : top0;
                double bot1 = Double.isFinite(g1) ? Math.min(g1, top1) : top1;
                draw.addQuadFilled(x0, oy + y(top0), x1, oy + y(top1), x1, oy + y(bot1), x0, oy + y(bot0), 0x55e8a030);
                if (Double.isFinite(w0) && Double.isFinite(w1)) {
                    draw.addLine(x0, oy + y(w0), x1, oy + y(w1), 0xffe8a030, 1.8f);
                }
            }
        }

        // 地表曲线
        if (ground != null) {
            for (int i = 1; i < ground.length; i++) {
                if (!Double.isFinite(ground[i - 1]) || !Double.isFinite(ground[i])) continue;
                draw.addLine(ox + plotW * (i - 1) / (ground.length - 1), oy + y(ground[i - 1]),
                    ox + plotW * i / (ground.length - 1), oy + y(ground[i]), 0xff79bd87, 2f);
            }
        }

        // 桥面顶线 + 梁底包络带 + 逐段坡度 %
        for (int i = 1; i < stations.size(); i++) {
            float sx0 = ox + x(i - 1), sx1 = ox + x(i);
            float ty0 = oy + y(levels.get(i - 1)), ty1 = oy + y(levels.get(i));
            float by0 = oy + y(levels.get(i - 1) - soffitDepth), by1 = oy + y(levels.get(i) - soffitDepth);
            double segDist = length * (stations.get(i) - stations.get(i - 1)) / SCALE;
            double gradePct = segmentGradePercent(levels.get(i - 1), levels.get(i), segDist);
            boolean bad = isGradeInvalid(levels.get(i - 1), levels.get(i), segDist);
            boolean steep = isGradeSteep(levels.get(i - 1), levels.get(i), segDist);

            // 梁体结构带
            draw.addQuadFilled(sx0, ty0, sx1, ty1, sx1, by1, sx0, by0, 0x55a89882);
            draw.addLine(sx0, by0, sx1, by1, 0xaa988874, 1.2f);
            int topColor = bad ? PluginUiColors.ERROR : steep ? PluginUiColors.WARNING : 0xffedd77b;
            draw.addLine(sx0, ty0, sx1, ty1, topColor, 2.5f);

            // 分段坡度标注
            if (sx1 - sx0 >= 38f) {
                String gText = String.format(Locale.ROOT, "%+.2f%%", gradePct);
                float tw = ImGui.calcTextSize(gText).x;
                float midX = (sx0 + sx1 - tw) * 0.5f;
                float midY = Math.max(oy + 2f, (ty0 + ty1) * 0.5f - 15f);
                draw.addText(midX, midY, topColor, gText);
            }
        }

        // 控制点圆点
        for (int i = 0; i < stations.size(); i++) {
            draw.addCircleFilled(ox + x(i), oy + y(levels.get(i)), i == selected ? 6f : 4.5f,
                i == selected ? PluginUiColors.ACCENT_BLUE : 0xffdae3ea);
        }

        // 悬停十字线与实时读数
        String hoverReadout = null;
        if (hovered && mx >= 0 && mx <= plotW && my >= 0 && my <= HEIGHT) {
            float cx = ox + mx;
            draw.addLine(cx, oy, cx, oy + HEIGHT, 0x77ffffff, 1f);
            double ratio = Math.clamp(mx / plotW, 0.0, 1.0);
            double deckY = deckAtRatio(ratio);
            double soffitY = deckY - soffitDepth;
            double gY = groundAt(ground, ratio);
            double wY = groundAt(water, ratio);
            draw.addCircleFilled(cx, oy + y(deckY), 3.5f, 0xffffffff);
            String waterPart = Double.isFinite(wY)
                ? String.format(Locale.ROOT, "  ·  %s Y %.2f", tr("profile_water"), wY) : "";
            hoverReadout = Double.isFinite(gY)
                ? String.format(Locale.ROOT, "s = %.2fm  ·  %s Y %.2f  ·  %s Y %.2f  ·  %s Y %.2f%s  ·  %s %.2fm",
                    length * ratio, tr("profile_deck"), deckY, tr("profile_soffit"), soffitY,
                    tr("approach_ground"), gY, waterPart, tr("profile_clearance"), soffitY - gY)
                : String.format(Locale.ROOT, "s = %.2fm  ·  %s Y %.2f  ·  %s Y %.2f%s",
                    length * ratio, tr("profile_deck"), deckY, tr("profile_soffit"), soffitY, waterPart);
        }
        draw.popClipRect();

        if (hoverReadout != null) {
            BridgeUi.wrapColored(PluginUiColors.STATUS_INFO, hoverReadout);
        } else {
            ImGui.textUnformatted(String.format(Locale.ROOT, "s = %.2f / %.2f   ·   %s Y %d (%s Y %.2f)",
                length * stations.get(selected) / SCALE, length,
                tr("profile_deck"), levels.get(selected), tr("profile_soffit"), levels.get(selected) - soffitDepth));
        }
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
        if (ImGui.button(tr("edit_profile"))) {
            requestOpen();
        }
        return renderPopup(current, runtime);
    }

    Edit renderPopup(Supplier<Design> current, BridgeRuntime runtime) {
        String modalTitle = popupTitle();
        if (openRequested) {
            openRequested = false;
            try {
                open(current.get(), runtime);
                windowOpen.set(true);
            } catch (IllegalArgumentException e) { error = BridgeRuntime.diagnostic(e); }
        }
        if (!windowOpen.get()) {
            if (error != null && stations.isEmpty()) BridgeUi.wrapColored(PluginUiColors.WARNING, tr(error));
            return null;
        }
        BridgePopupWindows.centerAppearing();
        if (!ImGui.begin(modalTitle, windowOpen, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoCollapse)) {
            ImGui.end();
            return null;
        }
        try {
            if (stations.isEmpty()) { windowOpen.set(false); return null; }
            Design live = current.get();
            if (live != null && design != null && !design.id().equals(live.id())) {
                windowOpen.set(false);
                return null;
            }
            if (live == null || live.alignment() == null) {
                if (design == null) {
                    windowOpen.set(false);
                    return null;
                }
                // Keep the last valid design and unsaved stations while the main panel draft is invalid.
            } else if (design != live) {
                try {
                    var livePath = BridgePath.construction(live.alignment(), live.section().width());
                    length = livePath.length();
                    soffitDepth = live.section().thickness() + live.section().girderHeight();
                    spans = BridgeSpans.count(live);
                    projectedZones = projectZones(live);
                    design = live;
                } catch (IllegalArgumentException ignored) {
                    // Keep last valid geometry while user is mid-typing invalid coordinates.
                }
            }
            ground = runtime.cachedProfileGround(design);
            water = runtime.cachedProfileWater(design);
            BridgeUi.wrapColored(PluginUiColors.HINT_GRAY, tr("profile_hint_v2"));
            chart();

            ImGui.setNextItemWidth(130f);
            if (ImGui.inputInt("Y##profile", field, 1, 5)) levels.set(selected, field.get());
            ImGui.sameLine();
            ImGui.beginDisabled(stations.size() >= BridgeProfile.MAX_CONTROLS + 2);
            if (ImGui.button(tr("path_insert"))) {
                int i = Math.min(selected + 1, stations.size() - 1);
                int mid = (stations.get(i - 1) + stations.get(i)) / 2;
                if (mid > stations.get(i - 1)) {
                    stations.add(i, mid);
                    levels.add(i, (int) Math.round((levels.get(i - 1).doubleValue() + levels.get(i)) / 2));
                    select(i);
                }
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(selected <= 0 || selected >= levels.size() - 1);
            if (ImGui.button(tr("path_remove"))) {
                stations.remove(selected);
                levels.remove(selected);
                select(selected);
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(tr("path_fit"))) fit();

            // 快捷纵坡模板行
            BridgeUi.inlineColored(PluginUiColors.HINT_GRAY, tr("profile_templates"));
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_straight"))) {
                int sY = levels.getFirst(), eY = levels.getLast();
                stations.clear(); levels.clear();
                stations.add(0); levels.add(sY);
                stations.add(SCALE); levels.add(eY);
                select(1);
                error = null;
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_fit_ground"))) {
                int[] ends = fitTerrainEnds(ground, water, levels.getFirst(), levels.getLast());
                stations.clear(); levels.clear();
                stations.add(0); levels.add(ends[0]);
                stations.add(SCALE); levels.add(ends[1]);
                select(1);
                fit();
                error = null;
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_crown"))) {
                loadCurveTemplate(levels.getFirst(), buildCrownCurve(levels.getFirst(), levels.getLast(), length));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_sag"))) {
                loadCurveTemplate(levels.getFirst(), buildSagCurve(levels.getFirst(), levels.getLast(), length));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_wave"))) {
                loadCurveTemplate(levels.getFirst(), buildWaveCurve(levels.getFirst(), levels.getLast(), length));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("profile_flat"))) {
                windowOpen.set(false);
                return new Edit(levels.getFirst(), null);
            }

            if (error != null) BridgeUi.wrapColored(PluginUiColors.ERROR, tr(error));
            if (ImGui.button(tr("apply"))) {
                var edit = result();
                windowOpen.set(false);
                return edit;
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
