package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeCrossSection.Kind;
import com.plot.plugin.bridge.BridgeCrossSection.LightsSide;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;

import java.util.*;

/**
 * 桥梁插件升级版 2D 工程立面图与全桥型横断面渲染器。
 */
final class BridgeSchematicRenderer {
    static final float ELEV_COMPACT_H = 124f;
    static final float ELEV_EXPANDED_H = 196f;
    private static final float PAD_TOP = 16f;
    private static final float PAD_BOT = 20f;
    private static final float PAD_SIDE = 10f;

    private boolean expanded;

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    static float elevationCanvasHeight(boolean expanded) {
        return expanded ? ELEV_EXPANDED_H : ELEV_COMPACT_H;
    }

    /** 归一化拱轴高度 [0, 1]，t ∈ [0, 1]（0/1 为拱脚，0.5 为拱顶）。 */
    static double archCurveNormalized(BridgeArch.Shape shape, double t) {
        double u = Math.clamp(2.0 * t - 1.0, -1.0, 1.0);
        return switch (shape) {
            case PARABOLA -> Math.max(0.0, 1.0 - u * u);
            case CIRCULAR, SEMI_ELLIPSE -> Math.sqrt(Math.max(0.0, 1.0 - u * u));
        };
    }

    private static int roleColor(Section s, Role role, int fallback) {
        String mat = switch (role) {
            case PIER -> s.support() != null ? s.support().pierMaterial() : null;
            case PIER_CAP -> s.support() != null ? s.support().capMaterial() : null;
            case ABUTMENT_BODY -> s.abutment() != null ? s.abutment().material() : null;
            case APPROACH_SURFACE -> s.approach() != null ? s.approach().surfaceMaterial() : null;
            case APPROACH_FILL -> s.approach() != null ? s.approach().fillMaterial() : null;
            case COVER_POST -> s.cover() != null ? s.cover().post() : null;
            case ROOF -> s.cover() != null ? s.cover().roof() : null;
            default -> s.materials().get(role);
        };
        if (mat == null || mat.isBlank()) return fallback;
        return BridgeMaterialRow.swatchAbgr(mat);
    }

    void renderElevation(Design d, BridgeRuntime runtime, String geometryIssue,
                         boolean canEditProfile, Runnable onOpenProfile) {
        if (d == null || d.alignment() == null) return;
        Section s = d.section();
        boolean piersOn = s.support() != null;
        boolean abutOn = BridgeAbutments.active(d);
        boolean approachOn = BridgeApproach.active(d);
        double length = BridgePath.constructionLength(d.alignment(), s.width());
        int n = BridgeSpans.count(d);

        if (piersOn) {
            ImGui.textWrapped(String.format(Locale.ROOT, "%s %.2f   %s %d   %s %d   %s %.2f",
                tr("length"), length, tr("manual_spans"), n, tr("pier_count"), n - 1, tr("actual_span"), length / n));
        } else {
            ImGui.textWrapped(String.format(Locale.ROOT, "%s %.2f   %s %d",
                tr("length"), length, tr("manual_spans"), n));
        }
        var approach = s.approach();
        if (approach != null && approach.enabled()) {
            ImGui.textWrapped(String.format(Locale.ROOT, "%s %d", tr("approach_length"), approach.length()));
        }
        if (geometryIssue != null) return;

        double[] sampledGround = runtime.cachedProfileGround(d);
        double[] sampledWater = runtime.cachedProfileWater(d);
        double soffitDepth = s.thickness() + s.girderHeight();
        var clearStats = BridgeProfileEditor.analyzeClearance((int) Math.floor(d.elevation()),
            d.profile(), soffitDepth, length, sampledGround, sampledWater);
        if (d.profile() != null || sampledGround != null) {
            String clearStr = Double.isFinite(clearStats.minClearance())
                ? String.format(Locale.ROOT, "%.2fm", clearStats.minClearance()) : "—";
            int badgeCol = clearStats.hasInvalidGrade() || clearStats.hasConflict() ? PluginUiColors.ERROR
                : clearStats.maxGradePct() > 15.0 ? PluginUiColors.WARNING : PluginUiColors.STATUS_INFO;
            ImGui.textColored(badgeCol, String.format(Locale.ROOT, "%s %.2f%%   ·   %s %s",
                tr("profile_max_grade"), clearStats.maxGradePct(), tr("profile_min_clearance"), clearStr));
        }

        ImGui.textColored(PluginUiColors.HINT_GRAY, tr("theory"));
        if (ImGui.smallButton(tr(expanded ? "elev_compact" : "elev_expand") + "##elev_size")) {
            expanded = !expanded;
        }
        ImGui.sameLine(0, 6);
        if (ImGui.smallButton(tr("profile_sample_terrain") + "##elev_ground")) {
            sampledGround = runtime.sampleProfileGround(d);
            sampledWater = runtime.cachedProfileWater(d);
        }
        if (canEditProfile && onOpenProfile != null) {
            ImGui.sameLine(0, 6);
            if (ImGui.smallButton(tr("edit_profile") + "##elev_profile")) {
                onOpenProfile.run();
            }
        }

        float canvasH = elevationCanvasHeight(expanded);
        float panelW = Math.max(60f, ImGui.getContentRegionAvailX() - 4f);
        float panelX = ImGui.getCursorScreenPosX();
        float panelY = ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##bridge_elev_canvas", panelW, canvasH);
        boolean hovered = ImGui.isItemHovered();

        float innerX = panelX + PAD_SIDE;
        float innerW = Math.max(20f, panelW - PAD_SIDE * 2f);
        float bodyTop = panelY + PAD_TOP;
        float bodyBot = panelY + canvasH - PAD_BOT;
        float bodyH = Math.max(16f, bodyBot - bodyTop);

        var layout = BridgePanel.elevationLayout(d, innerW);
        int deckWalk = (int) Math.floor(d.elevation());
        List<BridgeProfileEditor.ProjectedZone> zones = BridgeProfileEditor.projectZones(d);
        double[] yRange = computeYRange(d, runtime, deckWalk, sampledGround, zones);
        double yMin = yRange[0];
        double yMax = yRange[1];
        float yScale = (float) (bodyH / Math.max(4.0, yMax - yMin));
        var elevY = new BridgePanel.ElevY((int) Math.ceil(yMax), bodyTop, bodyBot, yScale);

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(panelX, panelY, panelX + panelW, panelY + canvasH, true);
        draw.addRectFilled(panelX, panelY, panelX + panelW, panelY + canvasH, PluginUiColors.MAP_BG, 4f);
        draw.addRect(panelX, panelY, panelX + panelW, panelY + canvasH, PluginUiColors.PANEL_BORDER, 4f);

        // Horizontal Y-gridlines
        for (int g = 0; g <= 3; g++) {
            float gy = bodyTop + bodyH * g / 3f;
            draw.addLine(panelX + 2, gy, panelX + panelW - 2, gy, 0x33ffffff, 1f);
            int labelY = (int) Math.round(yMax - (yMax - yMin) * g / 3.0);
            draw.addText(panelX + 4, gy - (g == 3 ? 12 : 0), PluginUiColors.LEGEND_DARK, "Y" + labelY);
        }

        float deck0 = innerX + layout.deck0();
        float deck1 = innerX + layout.deck1();
        float deckTopStart = Math.clamp(elevY.screen(deckWalk), bodyTop, bodyBot - 2);
        float deckPxThick = Math.max(3f, (float) s.thickness() * yScale);
        float girderPxH = s.girderHeight() * yScale;

        int surfaceCol = roleColor(s, Role.DECK_SURFACE, 0xffa3b79b);
        int bodyCol = roleColor(s, Role.DECK_BODY, 0xffb5a290);
        int girderCol = roleColor(s, Role.MAIN_GIRDER, 0xff987653);

        // 0. 3D clearance boxes / no-pier zones & sampled terrain profile
        for (var zone : zones) {
            float zx0 = deck0 + layout.bridgePx() * (float) zone.t0();
            float zx1 = deck0 + layout.bridgePx() * (float) zone.t1();
            if (zone.isVolume()) {
                float zyTop = Math.clamp(elevY.screen(zone.y1() + 1), bodyTop, bodyBot);
                float zyBot = Math.clamp(elevY.screen(zone.y0()), bodyTop, bodyBot);
                draw.addRectFilled(zx0, zyTop, zx1, zyBot, 0x443090ff);
                draw.addRect(zx0, zyTop, zx1, zyBot, 0xcc40a8ff, 0f, 0, 1.2f);
            } else {
                draw.addRectFilled(zx0, bodyTop, zx1, bodyBot, 0x224444ff);
            }
        }
        if (sampledWater != null && sampledGround != null && sampledWater.length == sampledGround.length && sampledWater.length > 1) {
            for (int i = 1; i < sampledWater.length; i++) {
                double w0 = sampledWater[i - 1], w1 = sampledWater[i];
                double g0 = sampledGround[i - 1], g1 = sampledGround[i];
                if (!Double.isFinite(w0) && !Double.isFinite(w1)) continue;
                float wx0 = deck0 + layout.bridgePx() * (i - 1) / (sampledWater.length - 1);
                float wx1 = deck0 + layout.bridgePx() * i / (sampledWater.length - 1);
                double top0 = Double.isFinite(w0) ? w0 : (Double.isFinite(g0) ? g0 : w1);
                double top1 = Double.isFinite(w1) ? w1 : (Double.isFinite(g1) ? g1 : w0);
                double bot0 = Double.isFinite(g0) ? Math.min(g0, top0) : top0;
                double bot1 = Double.isFinite(g1) ? Math.min(g1, top1) : top1;
                float wyTop0 = Math.clamp(elevY.screen((int) Math.round(top0)), bodyTop, bodyBot);
                float wyTop1 = Math.clamp(elevY.screen((int) Math.round(top1)), bodyTop, bodyBot);
                float wyBot0 = Math.clamp(elevY.screen((int) Math.round(bot0)), bodyTop, bodyBot);
                float wyBot1 = Math.clamp(elevY.screen((int) Math.round(bot1)), bodyTop, bodyBot);
                draw.addQuadFilled(wx0, wyTop0, wx1, wyTop1, wx1, wyBot1, wx0, wyBot0, 0x55e8a030);
                if (Double.isFinite(w0) && Double.isFinite(w1)) {
                    draw.addLine(wx0, wyTop0, wx1, wyTop1, 0xffe8a030, 1.8f);
                }
            }
        }
        if (sampledGround != null && sampledGround.length > 1) {
            var ratios = BridgeProfileEditor.clearanceStations(d.profile(), sampledGround.length);
            for (int i = 1; i < ratios.length; i++) {
                double r0 = ratios[i - 1], r1 = ratios[i];
                if (r0 == r1) continue;
                double g0 = BridgeProfileEditor.groundAt(sampledGround, r0);
                double g1 = BridgeProfileEditor.groundAt(sampledGround, r1);
                if (!Double.isFinite(g0) || !Double.isFinite(g1)) continue;
                float gx0 = deck0 + layout.bridgePx() * (float) r0;
                float gx1 = deck0 + layout.bridgePx() * (float) r1;
                float gy0 = Math.clamp(elevY.screen((int) Math.round(g0)), bodyTop, bodyBot);
                float gy1 = Math.clamp(elevY.screen((int) Math.round(g1)), bodyTop, bodyBot);
                double s0 = (d.profile() == null ? d.elevation() : d.profile().continuous(deckWalk, r0)) - soffitDepth;
                double s1 = (d.profile() == null ? d.elevation() : d.profile().continuous(deckWalk, r1)) - soffitDepth;
                if (s0 < g0 || s1 < g1) {
                    float sy0 = Math.clamp(elevY.screen((int) Math.round(s0)), bodyTop, bodyBot);
                    float sy1 = Math.clamp(elevY.screen((int) Math.round(s1)), bodyTop, bodyBot);
                    draw.addQuadFilled(gx0, sy0, gx1, sy1, gx1, gy1, gx0, gy0, 0x443030ff);
                }
                draw.addLine(gx0, gy0, gx1, gy1, 0xff79bd87, 1.8f);
            }
        }

        // 1. Substructure: approaches & abutments & piers
        if (approachOn) {
            drawElevationApproach(draw, innerX, layout, d, runtime, true, elevY);
            drawElevationApproach(draw, innerX, layout, d, runtime, false, elevY);
        }
        if (abutOn) {
            drawElevationAbut(draw, innerX, layout, s, true, elevY, deckWalk);
            drawElevationAbut(draw, innerX, layout, s, false, elevY, d.endWalkY());
        }
        if (piersOn && n > 1 && n <= BridgeSupports.MAX_COLUMNS + 1) {
            int capCol = roleColor(s, Role.PIER_CAP, 0xff74b9e6);
            int pierCol = roleColor(s, Role.PIER, 0xffbaaa97);
            for (int i = 1; i < n; i++) {
                double ratio = BridgeSpans.ratio(d, i, n);
                float cx = deck0 + layout.bridgePx() * (float) ratio;
                float halfCap = Math.max(2.5f, layout.scale() * s.support().capDepth() * 0.5f);
                float dTop = deckYAt(d, deckWalk, ratio, elevY, bodyTop, bodyBot);
                float capTop = Math.min(bodyBot - 3f, dTop + deckPxThick + girderPxH);
                float capBot = Math.min(bodyBot - 1f, capTop + Math.max(3f, s.support().capHeight() * yScale));
                draw.addRectFilled(cx - halfCap, capTop, cx + halfCap, capBot, capCol);
                float halfPier = Math.max(1.5f, layout.scale() * s.support().depth() * 0.5f);
                if (capBot < bodyBot) {
                    draw.addRectFilled(cx - halfPier, capBot, cx + halfPier, bodyBot, pierCol);
                }
            }
        }

        // 2. Superstructure silhouette by bridge family
        drawSuperstructureElevation(draw, d, s, layout, deck0, deck1, deckTopStart, deckPxThick, girderPxH,
            bodyTop, bodyBot, elevY, n);

        // 3. Deck surface & body
        if (d.profile() == null) {
            if (girderPxH > 0.5f) {
                draw.addRectFilled(deck0, deckTopStart + deckPxThick, deck1,
                    Math.min(bodyBot, deckTopStart + deckPxThick + girderPxH), girderCol);
            }
            draw.addRectFilled(deck0, deckTopStart, deck1,
                Math.min(bodyBot, deckTopStart + deckPxThick), bodyCol);
            draw.addLine(deck0, deckTopStart, deck1, deckTopStart, surfaceCol, 2f);
        } else {
            float x = deck0, y = deckTopStart;
            for (var point : d.profile().controls()) {
                float nextX = deck0 + layout.bridgePx() * point.fraction() / BridgeProfile.SCALE;
                float nextY = Math.clamp(elevY.screen(point.y()), bodyTop, bodyBot - 1);
                draw.addLine(x, y, nextX, nextY, bodyCol, Math.max(3f, deckPxThick));
                draw.addLine(x, y - 1, nextX, nextY - 1, surfaceCol, 1.5f);
                x = nextX;
                y = nextY;
            }
            float endY = Math.clamp(elevY.screen(d.endWalkY()), bodyTop, bodyBot - 1);
            draw.addLine(x, y, deck1, endY, bodyCol, Math.max(3f, deckPxThick));
            draw.addLine(x, y - 1, deck1, endY - 1, surfaceCol, 1.5f);
        }

        // 4. Span dimension labels along bottom
        if (n <= 12 && layout.bridgePx() > 40f) {
            for (int i = 0; i < n; i++) {
                double r0 = i == 0 ? 0.0 : BridgeSpans.ratio(d, i, n);
                double r1 = i == n - 1 ? 1.0 : BridgeSpans.ratio(d, i + 1, n);
                float sx0 = deck0 + layout.bridgePx() * (float) r0;
                float sx1 = deck0 + layout.bridgePx() * (float) r1;
                if (sx1 - sx0 >= 30f) {
                    String dim = String.format(Locale.ROOT, "%.2fm", length * (r1 - r0));
                    float tw = ImGui.calcTextSize(dim).x;
                    draw.addText((sx0 + sx1 - tw) * 0.5f, bodyBot + 3f, PluginUiColors.LEGEND, dim);
                }
            }
        }

        // 5. Hover crosshair & readout
        String hoverText = null;
        if (hovered) {
            float mx = Math.clamp(ImGui.getMousePosX(), deck0, deck1);
            draw.addLine(mx, bodyTop, mx, bodyBot, 0x99ffffff, 1f);
            double ratio = layout.bridgePx() > 1e-3f ? Math.clamp((mx - deck0) / layout.bridgePx(), 0.0, 1.0) : 0.0;
            double sMeters = length * ratio;
            double deckYVal = d.profile() == null ? d.elevation() : d.profile().continuous(deckWalk, ratio);
            double soffitYVal = deckYVal - soffitDepth;
            double groundYVal = BridgeProfileEditor.groundAt(sampledGround, ratio);
            double waterYVal = BridgeProfileEditor.groundAt(sampledWater, ratio);
            float dotY = deckYAt(d, deckWalk, ratio, elevY, bodyTop, bodyBot);
            draw.addCircleFilled(mx, dotY, 3.5f, PluginUiColors.ACCENT_BLUE);
            String waterPart = Double.isFinite(waterYVal)
                ? String.format(Locale.ROOT, "  ·  %s Y %.2f", tr("profile_water"), waterYVal) : "";
            hoverText = Double.isFinite(groundYVal)
                ? String.format(Locale.ROOT, "s = %.2fm  ·  %s Y %.2f  ·  %s Y %.2f%s  ·  %s %.2fm",
                    sMeters, tr("profile_deck"), deckYVal, tr("profile_soffit"), soffitYVal, waterPart,
                    tr("profile_clearance"), soffitYVal - groundYVal)
                : String.format(Locale.ROOT, "s = %.2fm  ·  %s Y %.2f  ·  %s Y %.2f%s",
                    sMeters, tr("profile_deck"), deckYVal, tr("profile_soffit"), soffitYVal, waterPart);
        }

        draw.popClipRect();
        if (hoverText != null) {
            ImGui.textColored(PluginUiColors.STATUS_INFO, hoverText);
        }
    }

    private static float deckYAt(Design d, int deckWalk, double ratio, BridgePanel.ElevY elevY,
                                 float bodyTop, float bodyBot) {
        int yVal = d.profile() == null ? deckWalk : (int) Math.round(d.profile().continuous(deckWalk, ratio));
        return Math.clamp(elevY.screen(yVal), bodyTop, bodyBot - 2);
    }

    private static double[] computeYRange(Design d, BridgeRuntime runtime, int deckWalk,
                                          double[] sampledGround, List<BridgeProfileEditor.ProjectedZone> zones) {
        Section s = d.section();
        double yMin = Math.min(deckWalk, d.endWalkY()) - s.thickness() - s.girderHeight();
        double yMax = Math.max(deckWalk, d.endWalkY()) + 2;
        if (d.profile() != null) {
            for (var p : d.profile().controls()) {
                yMin = Math.min(yMin, p.y() - s.thickness() - s.girderHeight());
                yMax = Math.max(yMax, p.y() + 2);
            }
        }
        if (s.arch() != null) {
            if (s.arch().web() == BridgeArch.Web.HANGERS) yMax = Math.max(yMax, deckWalk + s.arch().rise() + s.arch().thickness() + 2);
            else yMin = Math.min(yMin, deckWalk - s.arch().rise() - s.arch().thickness() - 2);
        }
        if (s.truss() != null) {
            if (s.truss().placement() == BridgeTruss.Placement.THROUGH) yMax = Math.max(yMax, deckWalk + s.truss().height() + 2);
            else yMin = Math.min(yMin, deckWalk - s.truss().height() - 2);
        }
        if (s.stay() != null) {
            yMax = Math.max(yMax, deckWalk + s.stay().height() + 2);
        }
        if (s.frame() != null) {
            yMin = Math.min(yMin, deckWalk - s.frame().maximum() - s.frame().legHeight() - 2);
        }
        if (s.trestle() != null) {
            yMin = Math.min(yMin, deckWalk - s.trestle().height() - s.trestle().beamDepth() - 2);
        }
        if (s.cover() != null) {
            yMax = Math.max(yMax, deckWalk + s.cover().height() + (s.cover().gabled() ? s.cover().rise() : 0) + 2);
        }
        if (s.support() != null || BridgeAbutments.active(d)) {
            yMin = Math.min(yMin, deckWalk - BridgePanel.REF_ABUT_HEIGHT);
        }
        var analysis = runtime.approachAnalysis();
        boolean live = analysis != null && analysis.ok() && runtime.approachAnalysisCurrent(d);
        if (live) {
            for (var end : List.of(analysis.start(), analysis.end())) {
                if (end == null || end.cells().isEmpty()) continue;
                yMin = Math.min(yMin, end.targetWalkY() - 2);
                yMax = Math.max(yMax, end.targetWalkY() + 2);
                for (var diff : end.diffs()) {
                    if (diff.hasGround()) {
                        yMin = Math.min(yMin, diff.groundBlockY() + 1);
                        yMax = Math.max(yMax, diff.groundBlockY() + 1);
                    }
                }
            }
        }
        if (sampledGround != null) {
            for (double g : sampledGround) {
                if (Double.isFinite(g)) {
                    yMin = Math.min(yMin, g - 2);
                    yMax = Math.max(yMax, g + 2);
                }
            }
        }
        if (zones != null) {
            for (var z : zones) {
                if (z.isVolume()) {
                    yMin = Math.min(yMin, z.y0() - 1);
                    yMax = Math.max(yMax, z.y1() + 2);
                }
            }
        }
        return new double[]{yMin, yMax};
    }

    private static void drawSuperstructureElevation(ImDrawList draw, Design d, Section s,
                                                    BridgePanel.ElevationLayout layout,
                                                    float deck0, float deck1, float deckTop,
                                                    float deckThickPx, float girderPxH,
                                                    float bodyTop, float bodyBot,
                                                    BridgePanel.ElevY elevY, int n) {
        float yScale = elevY.yScale();
        float spanW = deck1 - deck0;

        if (s.arch() != null) {
            var arch = s.arch();
            int ringCol = roleColor(s, Role.ARCH_RING, 0xff987653);
            int linkCol = roleColor(s, Role.ARCH_LINK, 0xffbaaa97);
            boolean through = arch.web() == BridgeArch.Web.HANGERS;
            float risePx = arch.rise() * yScale;
            float thickPx = Math.max(2f, arch.thickness() * yScale);
            int segs = 28;
            float prevX = 0, prevY = 0;
            for (int i = 0; i <= segs; i++) {
                double t = (double) i / segs;
                double h = archCurveNormalized(arch.shape(), t);
                float ax = deck0 + spanW * (float) t;
                float ay = through
                    ? deckTop - risePx * (float) h
                    : deckTop + deckThickPx + risePx * (float) (1.0 - h);
                ay = Math.clamp(ay, bodyTop, bodyBot);
                if (i > 0) {
                    if (!through && arch.web() == BridgeArch.Web.SOLID) {
                        draw.addQuadFilled(prevX, deckTop + deckThickPx, ax, deckTop + deckThickPx,
                            ax, ay, prevX, prevY, (linkCol & 0x00ffffff) | 0x88000000);
                    }
                    draw.addLine(prevX, prevY, ax, ay, ringCol, thickPx);
                }
                if (arch.web() != BridgeArch.Web.SOLID && i > 0 && i < segs && i % 3 == 0) {
                    draw.addLine(ax, deckTop + (through ? 0 : deckThickPx), ax, ay, linkCol, 1.5f);
                }
                prevX = ax;
                prevY = ay;
            }
        }

        if (s.truss() != null) {
            var truss = s.truss();
            int chordCol = roleColor(s, Role.TRUSS_CHORD, 0xff987653);
            int webCol = roleColor(s, Role.TRUSS_WEB, 0xffc0b4a2);
            float hPx = Math.max(6f, truss.height() * yScale);
            boolean through = truss.placement() == BridgeTruss.Placement.THROUGH;
            float topY = through ? Math.max(bodyTop, deckTop - hPx) : deckTop + deckThickPx;
            float botY = through ? deckTop : Math.min(bodyBot, deckTop + deckThickPx + hPx);
            for (int sp = 0; sp < n; sp++) {
                double r0 = sp == 0 ? 0.0 : BridgeSpans.ratio(d, sp, n);
                double r1 = sp == n - 1 ? 1.0 : BridgeSpans.ratio(d, sp + 1, n);
                float sx0 = deck0 + spanW * (float) r0;
                float sx1 = deck0 + spanW * (float) r1;
                draw.addLine(sx0, topY, sx1, topY, chordCol, 2.5f);
                draw.addLine(sx0, botY, sx1, botY, chordCol, 2.5f);
                int panels = Math.max(2, Math.min(16, truss.panels()));
                float step = (sx1 - sx0) / panels;
                for (int p = 0; p < panels; p++) {
                    float px0 = sx0 + step * p;
                    float px1 = sx0 + step * (p + 1);
                    draw.addLine(px0, topY, px0, botY, webCol, 1f);
                    boolean upRight = switch (truss.pattern()) {
                        case WARREN -> (p % 2 == 0);
                        case PRATT -> (p >= panels / 2);
                        case HOWE -> (p < panels / 2);
                    };
                    if (upRight) draw.addLine(px0, botY, px1, topY, webCol, 1.5f);
                    else draw.addLine(px0, topY, px1, botY, webCol, 1.5f);
                }
                draw.addLine(sx1, topY, sx1, botY, webCol, 1f);
            }
        }

        if (s.frame() != null) {
            var frame = s.frame();
            int legCol = roleColor(s, Role.FRAME_LEG, 0xff987653);
            float minH = Math.max(2f, frame.minimum() * yScale);
            float maxH = Math.max(minH, frame.maximum() * yScale);
            float legH = Math.min(bodyBot - (deckTop + deckThickPx), frame.legHeight() * yScale);
            draw.addRectFilled(deck0, deckTop + deckThickPx, deck1,
                Math.min(bodyBot, deckTop + deckThickPx + minH), legCol);
            for (int i = 1; i < n; i++) {
                float cx = deck0 + spanW * (float) BridgeSpans.ratio(d, i, n);
                float trPx = Math.min(spanW * 0.25f, frame.transition() * layout.scale());
                draw.addTriangleFilled(cx - trPx, deckTop + deckThickPx + minH,
                    cx, deckTop + deckThickPx + maxH, cx, deckTop + deckThickPx + minH, legCol);
                draw.addTriangleFilled(cx + trPx, deckTop + deckThickPx + minH,
                    cx, deckTop + deckThickPx + maxH, cx, deckTop + deckThickPx + minH, legCol);
                float spreadPx = frame.kind() == BridgeFrame.Kind.STRAIGHT ? 0f : frame.spread() * layout.scale() * 0.5f;
                float footY = Math.min(bodyBot, deckTop + deckThickPx + legH);
                if (frame.kind() == BridgeFrame.Kind.V) {
                    draw.addLine(cx - spreadPx, deckTop + deckThickPx, cx, footY, legCol, 3f);
                    draw.addLine(cx + spreadPx, deckTop + deckThickPx, cx, footY, legCol, 3f);
                } else {
                    draw.addLine(cx - spreadPx, deckTop + deckThickPx, cx - spreadPx, footY, legCol, 3f);
                    if (spreadPx > 1f) draw.addLine(cx + spreadPx, deckTop + deckThickPx, cx + spreadPx, footY, legCol, 3f);
                }
            }
        }

        if (s.stay() != null) {
            var stay = s.stay();
            int towerCol = roleColor(s, Role.TOWER, 0xffd0c4b2);
            float tH = Math.max(10f, stay.height() * yScale);
            float towerTop = Math.max(bodyTop + 2f, deckTop - tH);
            if (stay.suspension() != null) {
                var susp = stay.suspension();
                int cableCol = roleColor(s, Role.MAIN_CABLE, 0xffd59e74);
                int hangerCol = roleColor(s, Role.HANGER, 0xffb0b8c0);
                int anchorCol = roleColor(s, Role.ANCHORAGE, 0xff888078);
                float t1 = deck0 + spanW * (n >= 3 ? (float) BridgeSpans.ratio(d, 1, n) : 0.25f);
                float t2 = deck0 + spanW * (n >= 3 ? (float) BridgeSpans.ratio(d, n - 1, n) : 0.75f);
                draw.addRectFilled(t1 - 2.5f, towerTop, t1 + 2.5f, bodyBot, towerCol);
                draw.addRectFilled(t2 - 2.5f, towerTop, t2 + 2.5f, bodyBot, towerCol);
                float sagPx = Math.min(deckTop - towerTop - 2f, Math.max(4f, susp.sag() * yScale));
                int segs = 20;
                float prevX = t1, prevY = towerTop;
                for (int i = 1; i <= segs; i++) {
                    double u = (double) i / segs;
                    float cx = t1 + (t2 - t1) * (float) u;
                    float cy = towerTop + sagPx * (float) (4.0 * u * (1.0 - u));
                    draw.addLine(prevX, prevY, cx, cy, cableCol, 2f);
                    if (i < segs && i % 2 == 0) draw.addLine(cx, cy, cx, deckTop, hangerCol, 1f);
                    prevX = cx;
                    prevY = cy;
                }
                draw.addLine(deck0, deckTop, t1, towerTop, cableCol, 2f);
                draw.addLine(t2, towerTop, deck1, deckTop, cableCol, 2f);
                float anchW = Math.max(4f, susp.anchorDepth() * layout.scale());
                float anchH = Math.max(4f, susp.anchorHeight() * yScale);
                draw.addRectFilled(deck0, deckTop - anchH, deck0 + anchW, deckTop, anchorCol);
                draw.addRectFilled(deck1 - anchW, deckTop - anchH, deck1, deckTop, anchorCol);
            } else {
                int stayCol = roleColor(s, Role.STAY, 0xffb8c4d0);
                int count = Math.max(1, Math.min(12, stay.count()));
                int towerCount = Math.max(1, n - 1);
                for (int i = 1; i <= towerCount; i++) {
                    float tx = n > 1 ? deck0 + spanW * (float) BridgeSpans.ratio(d, i, n) : (deck0 + deck1) * 0.5f;
                    draw.addRectFilled(tx - 2.5f, towerTop, tx + 2.5f, bodyBot, towerCol);
                    float leftSpan = tx - (i == 1 ? deck0 : deck0 + spanW * (float) BridgeSpans.ratio(d, i - 1, n));
                    float rightSpan = (i == towerCount ? deck1 : deck0 + spanW * (float) BridgeSpans.ratio(d, i + 1, n)) - tx;
                    for (int k = 1; k <= count; k++) {
                        float frac = (float) k / (count + 1);
                        float anchorY = switch (stay.pattern()) {
                            case FAN -> towerTop + 2f;
                            case SEMI -> towerTop + (deckTop - towerTop) * 0.35f * (1f - frac);
                            case HARP -> towerTop + (deckTop - towerTop) * 0.7f * (1f - frac);
                        };
                        draw.addLine(tx, anchorY, tx - leftSpan * 0.45f * frac, deckTop, stayCol, 1f);
                        draw.addLine(tx, anchorY, tx + rightSpan * 0.45f * frac, deckTop, stayCol, 1f);
                    }
                }
            }
        }

        if (s.trestle() != null) {
            var trs = s.trestle();
            int postCol = roleColor(s, Role.BENT_POST, 0xff8a6a4a);
            int braceCol = roleColor(s, Role.BRACE, 0xffa08060);
            int bents = Math.max(2, Math.min(16, n));
            for (int i = 1; i < bents; i++) {
                float bx = deck0 + spanW * (float) i / bents;
                draw.addLine(bx, deckTop + deckThickPx, bx, bodyBot, postCol, 2f);
                if (trs.brace() != BridgeTrestle.Brace.NONE && i < bents - 1) {
                    float nextBx = deck0 + spanW * (float) (i + 1) / bents;
                    draw.addLine(bx, deckTop + deckThickPx + 2f, nextBx, bodyBot - 2f, braceCol, 1f);
                    if (trs.brace() == BridgeTrestle.Brace.CROSS) {
                        draw.addLine(nextBx, deckTop + deckThickPx + 2f, bx, bodyBot - 2f, braceCol, 1f);
                    }
                }
            }
        }

        if (s.cover() != null) {
            var cov = s.cover();
            int roofCol = roleColor(s, Role.ROOF, 0xff705038);
            int postCol = roleColor(s, Role.COVER_POST, 0xff9a7a5a);
            float eaveY = Math.max(bodyTop + 2f, deckTop - cov.height() * yScale);
            float ridgeY = cov.gabled() ? Math.max(bodyTop, eaveY - cov.rise() * yScale) : eaveY;
            draw.addRectFilled(deck0, ridgeY, deck1, eaveY + 2f, (roofCol & 0x00ffffff) | 0xcc000000);
            int posts = Math.max(2, Math.min(18, (int) Math.round(spanW / Math.max(12f, cov.spacing() * layout.scale()))));
            for (int i = 0; i <= posts; i++) {
                float px = deck0 + spanW * i / posts;
                draw.addLine(px, eaveY, px, deckTop, postCol, 1.5f);
            }
        }
    }

    private static void drawElevationAbut(ImDrawList draw, float innerX,
                                          BridgePanel.ElevationLayout layout, Section s,
                                          boolean start, BridgePanel.ElevY elevY, int walk) {
        AbutmentSpec abut = s.abutment();
        boolean show = start
            ? abut.placement() == AbutmentPlacement.START || abut.placement() == AbutmentPlacement.BOTH
            : abut.placement() == AbutmentPlacement.END || abut.placement() == AbutmentPlacement.BOTH;
        if (!show) return;
        int col = roleColor(s, Role.ABUTMENT_BODY, 0xff987653);
        float bodyW = (start ? layout.bodyStart() : layout.bodyEnd()) * layout.scale();
        float body0 = start ? innerX + layout.deck0() : innerX + layout.deck1() - bodyW;
        float body1 = start ? innerX + layout.deck0() + bodyW : innerX + layout.deck1();
        float bodyTop = Math.clamp(elevY.screen(walk), elevY.bodyTop(), elevY.bodyBot() - 1);
        float bodyBot = elevY.bodyBot();
        draw.addRectFilled(body0, bodyTop, body1, bodyBot, col);
        float extW = (start ? layout.eStart() : layout.eEnd()) * layout.scale();
        if (abut.type() == AbutmentType.STEPPED && abut.step() != null && abut.step().count() > 0 && extW > 0) {
            StepSpec step = abut.step();
            float runPx = extW / step.count();
            for (int i = 1; i <= step.count(); i++) {
                float top = Math.min(bodyBot - 1, bodyTop + i * step.rise() * elevY.yScale());
                float s0 = start ? innerX + layout.deck0() - i * runPx : innerX + layout.deck1() + (i - 1) * runPx;
                float s1 = start ? innerX + layout.deck0() - (i - 1) * runPx : innerX + layout.deck1() + i * runPx;
                draw.addRectFilled(s0, top, s1, bodyBot, col);
            }
        } else if (abut.type() == AbutmentType.WING_WALL && abut.wing() != null && extW > 0) {
            int wingCol = (col & 0x00ffffff) | 0xbb000000;
            if (start) draw.addRectFilled(innerX + layout.deck0() - extW, bodyTop, innerX + layout.deck0(), bodyBot, wingCol);
            else draw.addRectFilled(innerX + layout.deck1(), bodyTop, innerX + layout.deck1() + extW, bodyBot, wingCol);
        }
    }

    private static void drawElevationApproach(ImDrawList draw, float innerX,
                                              BridgePanel.ElevationLayout layout, Design d,
                                              BridgeRuntime runtime, boolean start, BridgePanel.ElevY elevY) {
        float apLen = start ? layout.approachStart() : layout.approachEnd();
        if (apLen <= 0) return;
        float apW = apLen * layout.scale();
        float bodyTop = elevY.bodyTop(), bodyBot = elevY.bodyBot();
        float deckEdge = start ? innerX + layout.deck0() : innerX + layout.deck1();
        float outer0 = start ? deckEdge - apW : deckEdge;
        float outer1 = start ? deckEdge : deckEdge + apW;

        var analysis = runtime.approachAnalysis();
        boolean live = analysis != null && analysis.ok() && runtime.approachAnalysisCurrent(d);
        var ap = d.section().approach();
        boolean manual = ap != null && ap.targetMode() == ApproachTargetMode.MANUAL;
        int deckWalk = start ? (int) Math.floor(d.elevation()) : d.endWalkY();
        int targetWalk = deckWalk;
        Map<Integer, List<Integer>> groundByStation = Map.of();
        if (live) {
            var end = start ? analysis.start() : analysis.end();
            if (end == null || end.cells().isEmpty()) return;
            targetWalk = end.targetWalkY();
            var map = new HashMap<Integer, List<Integer>>();
            for (var diff : end.diffs()) {
                if (!diff.hasGround()) continue;
                int st = BridgeApproachAnalysis.stationIndex(diff.cell(), d, start, ap.length());
                map.computeIfAbsent(st, k -> new ArrayList<>()).add(diff.groundBlockY() + 1);
            }
            groundByStation = map;
        } else if (manual && ap.targetElevation() != null) {
            targetWalk = (int) Math.round(ap.targetElevation());
        } else {
            draw.addRectFilled(outer0, bodyTop + (bodyBot - bodyTop) * 0.45f, outer1, bodyBot, 0x88555550);
            return;
        }
        int n = Math.max(1, Math.round(apLen));
        int[] walks = BridgeApproachAnalysis.stationWalkYs(deckWalk, targetWalk, n);
        Map<Integer, BridgeApproachExcavation.Verdict> excavByStation = live
            ? BridgePanel.excavationVerdictByStation(analysis, start, d, ap.length()) : Map.of();
        for (int i = 0; i < n; i++) {
            float t0 = (float) i / n, t1 = (float) (i + 1) / n;
            float x0 = start ? outer1 - apW * t1 : outer0 + apW * t0;
            float x1 = start ? outer1 - apW * t0 : outer0 + apW * t1;
            int walk = walks[Math.min(i, walks.length - 1)];
            float top = Math.clamp(elevY.screen(walk), bodyTop, bodyBot - 1);
            if (live) {
                var ys = groundByStation.get(i);
                int gWalk = walk;
                if (ys != null && !ys.isEmpty()) {
                    var sorted = new ArrayList<>(ys);
                    Collections.sort(sorted);
                    gWalk = sorted.get(sorted.size() / 2);
                }
                float gTop = Math.clamp(elevY.screen(gWalk), bodyTop, bodyBot - 1);
                if (gTop > top) {
                    draw.addRectFilled(x0, top, x1, gTop, 0xffff8c3a); // ABGR fill blue (#3A8CFF)
                } else if (gTop < top) {
                    int cutColor = BridgePanel.elevCutColor(excavByStation.get(i), 0xff3e5a6b);
                    draw.addRectFilled(x0, gTop, x1, top, cutColor);
                }
            }
            draw.addRectFilled(x0, top, x1, Math.min(bodyBot, top + 3), live ? 0xff8a8a70 : 0xff707060);
        }
    }

    /**
     * 全功能横断面预览：支持自定义分带、护栏、灯杆、9 大桥型上部结构与中跨/桥头下部结构。
     */
    void renderCrossSection(Design view, Section s, float available, boolean midSpan, boolean bridgeHead) {
        double deckW = s.width();
        double deckDepth = s.thickness() + s.girderHeight();
        double aboveH = upperClearHeight(s);
        double belowExtra = (midSpan && BridgeSupports.active(view))
            ? s.support().capHeight() + 6.0
            : (bridgeHead && BridgeAbutments.active(view)) ? 6.0
            : (s.trestle() != null ? Math.min(10.0, s.trestle().height()) : 0.0);
        double totalWorldH = Math.max(4.0, aboveH + deckDepth + belowExtra);

        float boxW = Math.max(48f, available);
        float boxH = Math.clamp((float) (totalWorldH * 8.5 + 32.0), 86f, 152f);
        float x0 = ImGui.getCursorScreenPosX();
        float y0 = ImGui.getCursorScreenPosY();
        ImGui.dummy(boxW, boxH);

        float scale = (float) Math.min((boxW - 20f) / Math.max(2.0, deckW + 2.0),
            (boxH - 28f) / totalWorldH);
        float deckPxW = (float) deckW * scale;
        float deckLeft = x0 + (boxW - deckPxW) * 0.5f;
        float deckTop = y0 + 10f + (float) aboveH * scale;
        float deckBot = deckTop + (float) deckDepth * scale;

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(x0, y0, x0 + boxW, y0 + boxH, true);
        draw.addRectFilled(x0, y0, x0 + boxW, y0 + boxH, PluginUiColors.MAP_BG, 4f);
        draw.addRect(x0, y0, x0 + boxW, y0 + boxH, PluginUiColors.PANEL_BORDER, 4f);

        // 1. Substructure (piers / abutments / trestle bents)
        if (midSpan && BridgeSupports.active(view)) {
            var spec = s.support();
            int capCol = roleColor(s, Role.PIER_CAP, 0xff74b9e6);
            int pierCol = roleColor(s, Role.PIER, 0xffbaaa97);
            float cx = deckLeft + deckPxW * 0.5f;
            float hw = spec.capWidth() * scale * 0.5f;
            float ch = Math.max(3f, spec.capHeight() * scale);
            draw.addRectFilled(cx - hw, deckBot, cx + hw, deckBot + ch, capCol);
            int cols = spec.type() == Pier.DOUBLE ? 2 : 1;
            float pierBot = Math.min(y0 + boxH - 16f, deckBot + ch + 22f);
            if (spec.type() == Pier.Y) {
                float pw = Math.max(2f, spec.width() * scale * 0.5f);
                float splitY = deckBot + ch + (pierBot - (deckBot + ch)) * 0.45f;
                draw.addRectFilled(cx - pw, splitY, cx + pw, pierBot, pierCol);
                float armW = Math.max(2f, pw * 1.1f);
                draw.addLine(cx, splitY, cx - hw * 0.85f, deckBot + ch, pierCol, armW);
                draw.addLine(cx, splitY, cx + hw * 0.85f, deckBot + ch, pierCol, armW);
            } else {
                for (int j = 0; j < cols; j++) {
                    float pc = cols == 1 ? cx : cx + (j - 0.5f) * spec.spacing() * scale;
                    float pw = Math.max(2f, spec.width() * scale * 0.5f);
                    draw.addRectFilled(pc - pw, deckBot + ch, pc + pw, pierBot, pierCol);
                }
            }
        } else if (bridgeHead && BridgeAbutments.active(view)) {
            var abut = s.abutment();
            int abutCol = roleColor(s, Role.ABUTMENT_BODY, 0xff987653);
            float cx = deckLeft + deckPxW * 0.5f;
            float hw = abut.width() * scale * 0.5f;
            float abutBot = Math.min(y0 + boxH - 16f, deckBot + 22f);
            draw.addRectFilled(cx - hw, deckBot, cx + hw, abutBot, abutCol);
        }

        // 2. Deck & girder bands
        for (var band : BridgePlanner.bands(s, BridgePlanner.cardinal(view.alignment()))) {
            int color = roleColor(s, band.role(), switch (band.role()) {
                case DECK_SURFACE, APPROACH_SURFACE -> 0xffa3b79b;
                case DECK_BODY, APPROACH_FILL -> 0xffb5a290;
                case APPROACH_CUT -> 0xff3e5a6b;
                default -> 0xff987653;
            });
            float left = deckLeft + (float) band.start() * scale;
            float top = deckTop + (float) band.depth() * scale;
            float right = left + (float) band.width() * scale;
            float bottom = top + (float) band.height() * scale;
            draw.addRectFilled(left, top, right, bottom, color);
        }

        // 3. Custom cross-section bands, railings & lights
        if (s.crossSection() != null) {
            var cs = s.crossSection();
            float surfaceH = Math.max(2.5f, scale * 0.9f);
            float cursor = deckLeft;
            for (var band : cs.bands()) {
                float bw = band.width() * scale;
                int bandCol = BridgeMaterialRow.swatchAbgr(band.material());
                draw.addRectFilled(cursor, deckTop, cursor + bw, deckTop + surfaceH, bandCol);
                int accent = switch (band.kind()) {
                    case TRAVEL -> 0x44ffffff;
                    case WALK -> 0x5589b6de;
                    case MEDIAN -> 0x6685a060;
                    case EDGE -> 0x55444444;
                };
                draw.addRect(cursor, deckTop, cursor + bw, deckTop + surfaceH, accent);
                cursor += bw;
            }
            float railH = Math.max(4f, scale * 1.1f);
            float railW = Math.max(2.5f, scale * 0.7f);
            if (cs.leftRailing() != null) {
                draw.addRectFilled(deckLeft, deckTop - railH, deckLeft + railW, deckTop,
                    BridgeMaterialRow.swatchAbgr(cs.leftRailing()));
            }
            if (cs.rightRailing() != null) {
                draw.addRectFilled(deckLeft + deckPxW - railW, deckTop - railH, deckLeft + deckPxW, deckTop,
                    BridgeMaterialRow.swatchAbgr(cs.rightRailing()));
            }
            if (cs.lights() != null) {
                LightsSide side = cs.lights().side();
                float poleH = Math.max(8f, scale * 2.8f);
                if (side == LightsSide.LEFT || side == LightsSide.BOTH || side == LightsSide.ALTERNATE) {
                    drawLamp(draw, deckLeft + railW * 0.5f, deckTop - railH, poleH);
                }
                if (side == LightsSide.RIGHT || side == LightsSide.BOTH || side == LightsSide.ALTERNATE) {
                    drawLamp(draw, deckLeft + deckPxW - railW * 0.5f, deckTop - railH, poleH);
                }
            }
        }

        // 4. Superstructure cross-section silhouette (all 9 families + cover)
        drawSuperstructureCrossSection(draw, s, deckLeft, deckPxW, deckTop, deckBot, scale, y0 + 4f, y0 + boxH - 16f);

        // 5. Total width dimension bar at bottom
        float dimY = y0 + boxH - 12f;
        draw.addLine(deckLeft, dimY, deckLeft + deckPxW, dimY, PluginUiColors.LEGEND_DARK, 1f);
        draw.addLine(deckLeft, dimY - 3f, deckLeft, dimY + 3f, PluginUiColors.LEGEND_DARK, 1f);
        draw.addLine(deckLeft + deckPxW, dimY - 3f, deckLeft + deckPxW, dimY + 3f, PluginUiColors.LEGEND_DARK, 1f);
        String wLabel = String.format(Locale.ROOT, "%.2f", deckW);
        float tw = ImGui.calcTextSize(wLabel).x;
        draw.addText(deckLeft + (deckPxW - tw) * 0.5f, dimY - 6f, PluginUiColors.LEGEND, wLabel);

        draw.popClipRect();
    }

    private static void drawLamp(ImDrawList draw, float lx, float baseY, float poleH) {
        draw.addLine(lx, baseY, lx, baseY - poleH, 0xffaaaaaa, 1.5f);
        draw.addCircleFilled(lx, baseY - poleH, 2.5f, 0xfff0e8b8);
    }

    private static double upperClearHeight(Section s) {
        double h = 1.5;
        if (s.crossSection() != null) {
            if (s.crossSection().leftRailing() != null || s.crossSection().rightRailing() != null) h = Math.max(h, 2.0);
            if (s.crossSection().lights() != null) h = Math.max(h, 4.5);
        }
        if (s.arch() != null && s.arch().web() == BridgeArch.Web.HANGERS) h = Math.max(h, Math.min(10.0, s.arch().rise()));
        if (s.truss() != null && s.truss().placement() == BridgeTruss.Placement.THROUGH) h = Math.max(h, Math.min(9.0, s.truss().height()));
        if (s.stay() != null) h = Math.max(h, Math.min(12.0, s.stay().height() * 0.65));
        if (s.cover() != null) h = Math.max(h, s.cover().height() + (s.cover().gabled() ? s.cover().rise() : 0) + 1.0);
        return h;
    }

    private static void drawSuperstructureCrossSection(ImDrawList draw, Section s,
                                                       float deckLeft, float deckPxW,
                                                       float deckTop, float deckBot,
                                                       float scale, float minY, float maxY) {
        float cx = deckLeft + deckPxW * 0.5f;
        float deckRight = deckLeft + deckPxW;

        if (s.arch() != null) {
            var arch = s.arch();
            int ringCol = roleColor(s, Role.ARCH_RING, 0xff987653);
            float rw = Math.max(2.5f, arch.ribWidth() * scale);
            float rh = Math.max(4f, Math.min(18f, arch.thickness() * scale * 1.4f));
            boolean above = arch.web() == BridgeArch.Web.HANGERS;
            float ay0 = above ? Math.max(minY, deckTop - Math.min(30f, arch.rise() * scale * 0.6f)) : deckBot + 2f;
            float ay1 = Math.min(maxY, ay0 + rh);
            if (arch.paired()) {
                draw.addRectFilled(deckLeft, ay0, deckLeft + rw, ay1, ringCol);
                draw.addRectFilled(deckRight - rw, ay0, deckRight, ay1, ringCol);
                if (above) {
                    draw.addLine(deckLeft + rw * 0.5f, ay1, deckLeft + rw * 0.5f, deckTop, 0xffb0b8c0, 1.2f);
                    draw.addLine(deckRight - rw * 0.5f, ay1, deckRight - rw * 0.5f, deckTop, 0xffb0b8c0, 1.2f);
                }
            } else {
                draw.addRectFilled(cx - rw * 0.5f, ay0, cx + rw * 0.5f, ay1, ringCol);
            }
        }

        if (s.truss() != null) {
            var truss = s.truss();
            int chordCol = roleColor(s, Role.TRUSS_CHORD, 0xff987653);
            int crossCol = roleColor(s, Role.TRUSS_CROSS, 0xffb8a898);
            float cw = Math.max(2.5f, truss.chordWidth() * scale);
            float th = Math.max(8f, Math.min(36f, truss.height() * scale));
            if (truss.placement() == BridgeTruss.Placement.THROUGH) {
                float ty = Math.max(minY, deckTop - th);
                draw.addRectFilled(deckLeft, ty, deckLeft + cw, deckTop, chordCol);
                draw.addRectFilled(deckRight - cw, ty, deckRight, deckTop, chordCol);
                if (truss.overhead()) {
                    draw.addLine(deckLeft, ty + 1.5f, deckRight, ty + 1.5f, crossCol, 2f);
                }
            } else {
                float by = Math.min(maxY, deckBot + th);
                draw.addRectFilled(deckLeft, deckBot, deckLeft + cw, by, chordCol);
                draw.addRectFilled(deckRight - cw, deckBot, deckRight, by, chordCol);
                draw.addLine(deckLeft, by - 1.5f, deckRight, by - 1.5f, crossCol, 2f);
            }
        }

        if (s.stay() != null) {
            var stay = s.stay();
            int towerCol = roleColor(s, Role.TOWER, 0xffd0c4b2);
            float th = Math.max(14f, Math.min(deckTop - minY, stay.height() * scale * 0.65f));
            float topY = Math.max(minY, deckTop - th);
            float legW = Math.max(2.5f, scale * 0.9f);
            if (stay.tower() == BridgeStay.Tower.SINGLE && stay.suspension() == null) {
                draw.addRectFilled(cx - legW * 0.6f, topY, cx + legW * 0.6f, deckTop, towerCol);
            } else if (stay.tower() == BridgeStay.Tower.A && stay.suspension() == null) {
                draw.addLine(deckLeft + legW * 0.5f, deckTop, cx, topY, towerCol, legW);
                draw.addLine(deckRight - legW * 0.5f, deckTop, cx, topY, towerCol, legW);
                float midY = (topY + deckTop) * 0.5f;
                draw.addLine(deckLeft + deckPxW * 0.25f, midY, deckRight - deckPxW * 0.25f, midY, towerCol, 2f);
            } else if (stay.tower() == BridgeStay.Tower.DIAMOND && stay.suspension() == null) {
                float waistY = deckTop - (deckTop - topY) * 0.45f;
                float outL = deckLeft - legW * 0.6f, outR = deckRight + legW * 0.6f;
                draw.addLine(deckLeft + legW * 0.5f, deckTop, outL, waistY, towerCol, legW);
                draw.addLine(deckRight - legW * 0.5f, deckTop, outR, waistY, towerCol, legW);
                draw.addLine(outL, waistY, cx, topY, towerCol, legW);
                draw.addLine(outR, waistY, cx, topY, towerCol, legW);
                draw.addLine(outL, waistY, outR, waistY, towerCol, 2f);
            } else if (stay.tower() == BridgeStay.Tower.INVERTED_Y && stay.suspension() == null) {
                float mergeY = deckTop - (deckTop - topY) * 0.62f;
                draw.addLine(deckLeft + legW * 0.5f, deckTop, cx, mergeY, towerCol, legW);
                draw.addLine(deckRight - legW * 0.5f, deckTop, cx, mergeY, towerCol, legW);
                draw.addRectFilled(cx - legW * 0.55f, topY, cx + legW * 0.55f, mergeY, towerCol);
                float midY = (mergeY + deckTop) * 0.5f;
                draw.addLine(deckLeft + deckPxW * 0.25f, midY, deckRight - deckPxW * 0.25f, midY, towerCol, 1.8f);
            } else {
                draw.addRectFilled(deckLeft, topY, deckLeft + legW, deckTop, towerCol);
                draw.addRectFilled(deckRight - legW, topY, deckRight, deckTop, towerCol);
                draw.addLine(deckLeft, topY + 3f, deckRight, topY + 3f, towerCol, 2f);
                draw.addLine(deckLeft, (topY + deckTop) * 0.55f, deckRight, (topY + deckTop) * 0.55f, towerCol, 1.5f);
            }
        }

        if (s.trestle() != null) {
            var trs = s.trestle();
            int postCol = roleColor(s, Role.BENT_POST, 0xff8a6a4a);
            int braceCol = roleColor(s, Role.BRACE, 0xffa08060);
            float bh = Math.min(maxY - deckBot, Math.max(10f, trs.height() * scale));
            float lx = deckLeft + deckPxW * 0.2f;
            float rx = deckRight - deckPxW * 0.2f;
            draw.addLine(lx, deckBot, lx, deckBot + bh, postCol, 2.5f);
            draw.addLine(rx, deckBot, rx, deckBot + bh, postCol, 2.5f);
            if (trs.brace() != BridgeTrestle.Brace.NONE) {
                draw.addLine(lx, deckBot + 2f, rx, deckBot + bh - 2f, braceCol, 1.5f);
                if (trs.brace() == BridgeTrestle.Brace.CROSS) {
                    draw.addLine(rx, deckBot + 2f, lx, deckBot + bh - 2f, braceCol, 1.5f);
                }
            }
        }

        if (s.cover() != null) {
            var cov = s.cover();
            int postCol = roleColor(s, Role.COVER_POST, 0xff9a7a5a);
            int roofCol = roleColor(s, Role.ROOF, 0xff705038);
            float eaveY = Math.max(minY + 4f, deckTop - cov.height() * scale);
            float ridgeY = cov.gabled() ? Math.max(minY, eaveY - cov.rise() * scale) : eaveY;
            draw.addLine(deckLeft + 1.5f, deckTop, deckLeft + 1.5f, eaveY, postCol, cov.walls() ? 3f : 1.5f);
            draw.addLine(deckRight - 1.5f, deckTop, deckRight - 1.5f, eaveY, postCol, cov.walls() ? 3f : 1.5f);
            if (cov.gabled()) {
                draw.addLine(deckLeft - 2f, eaveY, cx, ridgeY, roofCol, 2.5f);
                draw.addLine(cx, ridgeY, deckRight + 2f, eaveY, roofCol, 2.5f);
            } else {
                draw.addLine(deckLeft - 2f, eaveY, deckRight + 2f, eaveY, roofCol, 2.5f);
            }
        }
    }
}
