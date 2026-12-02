package com.plot.plugin.road.model.section;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadParameterLimits;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResolvedCrossSectionMedianTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {2, 3, 4})
    void smoothTransitionsPlaceCenterMarkingsInResolvedMedianColumns(int lanes) {
        var from = new RoadCrossSection();
        var to = new RoadCrossSection();
        for (var section : java.util.List.of(from, to)) {
            var style = section == from ? CenterLineStyle.SINGLE_DASHED : CenterLineStyle.DOUBLE_SOLID;
            var carriageway = section.getCarriageway();
            carriageway.setLaneCount(lanes);
            for (int lane = 0; lane < lanes; lane++) {
                carriageway.setLaneWidthAt(lane, 2 + lane + (section == from ? 0 : 3));
            }
            section.getMedian().setEnabled(true);
            section.getMarkings().setCenterLineStyle(style);
            section.getMarkings().setLaneDividers(true);
            carriageway.syncDerivedWidth(style, true, 0);
        }
        var first = ResolvedCrossSection.resolve(from, bareDefaults());
        var last = ResolvedCrossSection.resolve(to, bareDefaults());
        for (int step = 1; step < 10; step++) {
            var resolved = ResolvedCrossSection.lerpContinuous(first, last, step / 10.0);
            var center = com.plot.plugin.road.RoadMarkingPasses.fromCrossSection(resolved).stream()
                .filter(com.plot.plugin.road.RoadMarkingPasses.Pass::center)
                .map(pass -> (int) Math.floor(pass.offset())).toList();
            assertTrue(resolved.includeMedian);
            assertEquals(java.util.stream.IntStream.rangeClosed(resolved.medianMinLateral,
                resolved.medianMaxLateral).boxed().toList(), center);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1,4", "4,1", "2,3", "3,2"})
    void smoothTopologySwitchKeepsAllLanesAndMarkingsInsideTheRoad(int from, int to) {
        var a = narrowSection(from, CenterLineStyle.SINGLE_DASHED);
        var b = narrowSection(to, CenterLineStyle.DOUBLE_SOLID);
        assertTrue(a == ResolvedCrossSection.lerpContinuous(a, b, 0));
        assertTrue(b == ResolvedCrossSection.lerpContinuous(a, b, 1));
        for (double t : new double[]{0.01, 0.49, 0.5, 0.51, 0.99}) {
            var section = ResolvedCrossSection.lerpContinuous(a, b, t);
            assertEquals(t < 0.5 ? from : to, section.laneWidths.size());
            assertEquals(section.carriagewayWidth, CarriagewayWidthRules.derivedCarriagewayWidth(
                section.laneWidths, section.centerLineStyle, section.laneDividers, 0));
            assertTrue(section.laneWidths.stream().allMatch(width ->
                width >= RoadParameterLimits.MIN_LANE_WIDTH_BLOCKS && width <= RoadParameterLimits.MAX_LANE_WIDTH_BLOCKS));
        }
    }

    private static ResolvedCrossSection narrowSection(int lanes, CenterLineStyle style) {
        var section = new RoadCrossSection();
        var carriageway = section.getCarriageway();
        carriageway.setLaneCount(lanes);
        for (int lane = 0; lane < lanes; lane++) {
            carriageway.setLaneWidthAt(lane, 1);
        }
        section.getMarkings().setLaneDividers(true);
        section.getMarkings().setCenterLineStyle(style);
        carriageway.syncDerivedWidth(style, true, 0);
        return ResolvedCrossSection.resolve(section, bareDefaults());
    }

    @Test
    void highwayLikeWidthKeepsMedianOutOfLaneWidths() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(11);
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().syncLaneCount(2);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(1);
        section.getMedian().setHeight(2);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);
        section.getMarkings().setLaneDividers(true);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);

        // 旧档 11 含分隔带 1：反推行驶宽 4+4，派生 W=双黄2+行驶8=10；隔离带叠在路表
        // 双黄中央标线 → 隔离带宽度派生为 2
        assertEquals(10, resolved.carriagewayWidth);
        assertEquals(10, resolved.laneOnlyWidth);
        assertEquals(8, resolved.laneWidths.stream().mapToInt(Integer::intValue).sum());
        assertEquals(2, resolved.laneWidths.size());
        assertEquals(2, resolved.medianWidth);
        assertEquals(2, resolved.medianHeight);
        assertTrue(resolved.laneDividerOffsets.stream().anyMatch(o -> Math.abs(o) < 2.0));
        assertTrue(resolved.occupiesMedianColumn(0));
        assertTrue(resolved.occupiesMedianColumn(1));
        assertEquals(10, resolved.totalHardSurfaceWidthBlocks());
    }

    @Test
    void avenueWithSidewalkReportsTotalHardWidth() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setDefaultLaneWidth(4);
        section.getMarkings().setLaneDividers(true);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(1);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.SINGLE_DASHED, true, 0);
        section.getShoulder().setEnabled(false);
        section.getBikeLane().setEnabled(false);
        section.getSidewalk().setEnabled(true);
        section.getSidewalk().setWidth(2);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);

        // 单黄占中心缝：W=4+4+1=9；两侧人行道 2+2 → 总硬宽 13；隔离带 1 格落在标线上
        assertEquals(9, resolved.carriagewayWidth);
        assertEquals(2, resolved.outerBandBlockCount());
        assertEquals(13, resolved.totalHardSurfaceWidthBlocks());
        assertEquals(1, resolved.medianWidth);
        assertEquals(RoadParameterLimits.DEFAULT_MEDIAN_HEIGHT_BLOCKS, resolved.medianHeight);
        assertTrue(resolved.occupiesMedianColumn(0));
    }

    @Test
    void medianDisabledWithLaneDividersOnly() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setDefaultLaneWidth(3);
        section.getMarkings().setLaneDividers(true);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(2);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.NONE, true, 0);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);
        assertFalse(resolved.includeMedian);
        assertEquals(0, resolved.medianWidth);
    }

    @Test
    void fourLaneDoubleSolidMedianCoversOnlyCenterColumns() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(4);
        section.getCarriageway().setDefaultLaneWidth(3);
        section.getMarkings().setLaneDividers(true);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(4);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.DOUBLE_SOLID, true, 0);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);
        assertEquals(2, resolved.medianWidth);
        assertEquals(0, resolved.medianMinLateral);
        assertEquals(1, resolved.medianMaxLateral);
        assertTrue(resolved.occupiesMedianColumn(0));
        assertTrue(resolved.occupiesMedianColumn(1));
        // 侧向白线列不在隔离带范围内
        assertFalse(resolved.occupiesMedianColumn(-5));
        assertFalse(resolved.occupiesMedianColumn(4));
    }

    @Test
    void medianDisabledWithoutCenterLineOrDividers() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setDefaultLaneWidth(3);
        section.getMarkings().setLaneDividers(false);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(2);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.NONE, false, 0);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);
        assertFalse(resolved.includeMedian);
        assertEquals(0, resolved.medianWidth);
    }

    @Test
    void medianHeightClampsToOneThroughThree() {
        RoadSystemConfig defaults = bareDefaults();
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setDefaultLaneWidth(3);
        section.getMarkings().setLaneDividers(false);
        section.getMarkings().setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.SINGLE_DASHED, false, 0);
        section.getMedian().setEnabled(true);
        section.getMedian().setWidth(1);
        section.getMedian().setHeight(9);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);

        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(section, defaults);
        assertEquals(RoadParameterLimits.MAX_MEDIAN_HEIGHT_BLOCKS, resolved.medianHeight);
    }

    private static RoadSystemConfig bareDefaults() {
        RoadSystemConfig defaults = new RoadSystemConfig("median-test");
        defaults.setIncludeShoulder(false);
        defaults.setIncludeSidewalk(false);
        return defaults;
    }
}
