package com.plot.plugin.road.golden;

import java.util.List;
import java.util.Map;

/**
 * Regression Golden 的 Snapshot expected（A 类）。
 * <p>
 * 刷新：{@link RoadGoldenSnapshotGeneratorTest}。
 */
public final class RoadGoldenExpectations {
    private RoadGoldenExpectations() {
    }

    public static final RoadGoldenMetrics R01 = new RoadGoldenMetrics(
        155, 0, 0, 0, 0, 0, 0, 0, 0, 155, 0, 0, List.of());

    // Sub-block sweep fills two previously missed curved pavement cells.
    public static final RoadGoldenMetrics R02 = new RoadGoldenMetrics(
        215, 0, 0, 0, 0, 0, 0, 0, 0, 215, 0, 0, List.of());

    // T 字：MKA 桩号/铺装归属/世界坐标修复后，标线仅依附成功路面与进口走廊。
    public static final RoadGoldenMetrics R03 = new RoadGoldenMetrics(
        310, 0, 0, 15, 0, 0, 40, 0, 0, 295, 0, 0, List.of());

    // 十字：同上。
    public static final RoadGoldenMetrics R04 = new RoadGoldenMetrics(
        405, 0, 0, 20, 0, 0, 45, 0, 0, 385, 0, 0, List.of());

    // 五岔：同上；placement ±5 见 RoadGoldenTolerance。
    public static final RoadGoldenMetrics R05 = new RoadGoldenMetrics(
        495, 0, 0, 23, 0, 0, 77, 0, 0, 471, 0, 0, List.of());

    // EDITED slope kept as-authored (W04: no pre-generation grade smooth). Steep 64→72
    // over 30 m spans as bridge/fill rather than a smoothed embankment-only profile.
    // GMA01：承重层改消费 surfaceMask 后，桥面板仅落在实际铺装列下。
    public static final RoadGoldenMetrics R06 = new RoadGoldenMetrics(
        248, 88, 0, 0, 103, 0, 0, 0, 88, 351, 1, 0, List.of());

    // FIT_TERRAIN after Phase 2.4.5.1 V04/V05 terrain-trend sign/blend fixes.
    public static final RoadGoldenMetrics R07 = new RoadGoldenMetrics(
        188, 28, 40, 0, 0, 42, 0, 40, 28, 228, 0, 0, List.of());

    // GMA01：桥面承重层消费 surfaceMask（合法铺装列下方），不再独立横断面扫掠。
    // R08/R09: the mask adds portal thickness once. Open columns no longer count as closed cavity cuts.
    public static final RoadGoldenMetrics R08 = new RoadGoldenMetrics(
        217, 0, 6948, 0, 113, 1256, 0, 6948, 0, 1586, 1, 2, List.of());

    public static final RoadGoldenMetrics R09 = new RoadGoldenMetrics(
        406, 0, 4682, 0, 0, 2112, 0, 4682, 0, 2518, 0, 1, List.of());

    // GMA01：跨水桥承重层同步改为 surfaceMask 权威。
    public static final RoadGoldenMetrics R10 = new RoadGoldenMetrics(
        217, 0, 0, 0, 283, 0, 0, 0, 0, 500, 1, 0, List.of());

    // GS boundary anchors raise the elevated deck; bearing slabs + clearance (228/748, 2 bridges).
    public static final RoadGoldenMetrics R11 = new RoadGoldenMetrics(
        420, 0, 0, 0, 228, 0, 0, 0, 0, 748, 2, 0, List.of());

    public static final RoadGoldenMetrics R12 = new RoadGoldenMetrics(
        370, 0, 0, 0, 0, 0, 0, 0, 0, 334, 0, 0, List.of());

    private static final Map<String, RoadGoldenMetrics> BY_ID = Map.ofEntries(
        Map.entry("R01", R01),
        Map.entry("R02", R02),
        Map.entry("R03", R03),
        Map.entry("R04", R04),
        Map.entry("R05", R05),
        Map.entry("R06", R06),
        Map.entry("R07", R07),
        Map.entry("R08", R08),
        Map.entry("R09", R09),
        Map.entry("R10", R10),
        Map.entry("R11", R11),
        Map.entry("R12", R12));

    public static RoadGoldenMetrics forCase(String caseId) {
        RoadGoldenMetrics metrics = BY_ID.get(caseId);
        if (metrics == null) {
            throw new IllegalArgumentException("Unknown golden case: " + caseId);
        }
        return metrics;
    }
}
