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

    // T 字：MK03–06 停止线/斑马线/箭头按行车道与 leftNormal 收敛后表面与标线下调。
    public static final RoadGoldenMetrics R03 = new RoadGoldenMetrics(
        307, 0, 0, 12, 0, 0, 37, 0, 0, 295, 0, 0, List.of());

    // 十字：同上。
    public static final RoadGoldenMetrics R04 = new RoadGoldenMetrics(
        399, 0, 0, 14, 0, 0, 39, 0, 0, 385, 0, 0, List.of());

    // 五岔：同上；placement ±5 见 RoadGoldenTolerance。
    public static final RoadGoldenMetrics R05 = new RoadGoldenMetrics(
        503, 0, 0, 31, 0, 0, 85, 0, 0, 471, 0, 0, List.of());

    // EDITED slope kept as-authored (W04: no pre-generation grade smooth). Steep 64→72
    // over 30 m spans as bridge/fill rather than a smoothed embankment-only profile.
    public static final RoadGoldenMetrics R06 = new RoadGoldenMetrics(
        248, 88, 0, 0, 128, 0, 0, 0, 88, 376, 1, 0, List.of());

    // FIT_TERRAIN after Phase 2.4.5.1 V04/V05 terrain-trend sign/blend fixes.
    public static final RoadGoldenMetrics R07 = new RoadGoldenMetrics(
        188, 28, 40, 0, 0, 42, 0, 40, 28, 228, 0, 0, List.of());

    // Bridge/tunnel：行车道宽改为车道驱动打包后，桥面/支撑块数随派生半宽收敛。
    public static final RoadGoldenMetrics R08 = new RoadGoldenMetrics(
        217, 0, 7470, 0, 92, 1604, 0, 7470, 0, 1913, 1, 2, List.of());

    public static final RoadGoldenMetrics R09 = new RoadGoldenMetrics(
        406, 0, 4892, 0, 0, 2252, 0, 4892, 0, 2658, 0, 1, List.of());

    public static final RoadGoldenMetrics R10 = new RoadGoldenMetrics(
        217, 0, 0, 0, 248, 0, 0, 0, 0, 465, 1, 0, List.of());

    // 立交：固定世界端点容差后桥面体素数略减（不再随长线段 5% 外扩进口投影）。
    public static final RoadGoldenMetrics R11 = new RoadGoldenMetrics(
        420, 0, 0, 0, 227, 0, 0, 0, 0, 692, 1, 0, List.of());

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
