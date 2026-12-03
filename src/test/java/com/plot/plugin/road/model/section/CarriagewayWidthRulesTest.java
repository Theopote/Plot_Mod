package com.plot.plugin.road.model.section;

import com.plot.plugin.road.RoadParameterLimits;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CarriagewayWidthRulesTest {

    @Test
    void twoLanesThreeWideWithSingleCenterIsSeven() {
        assertEquals(
            7,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                2, 3, CenterLineStyle.SINGLE_DASHED, true, 0));
        assertEquals(1, CarriagewayWidthRules.dividerBlocks(2, CenterLineStyle.SINGLE_DASHED, true));
    }

    @Test
    void twoLanesWithDoubleSolidCenterUsesTwoBlocks() {
        assertEquals(2, CarriagewayWidthRules.dividerBlocks(2, CenterLineStyle.DOUBLE_SOLID, true));
        assertEquals(
            8,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                2, 3, CenterLineStyle.DOUBLE_SOLID, true, 0));
    }

    @Test
    void fourLanesWithWhiteSeamsAndDoubleCenter() {
        // 4 车道：中心双黄 2 + 两侧同向缝各 1 → 4 格分隔；4×3+4=16
        assertEquals(4, CarriagewayWidthRules.dividerBlocks(4, CenterLineStyle.DOUBLE_SOLID, true));
        assertEquals(
            16,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                4, 3, CenterLineStyle.DOUBLE_SOLID, true, 0));
    }

    @Test
    void fourLanesMaxTravelWidthFitsWithinCarriagewayCap() {
        // 4×6 + 同向缝 3（无中央标线）= 27
        assertEquals(3, CarriagewayWidthRules.dividerBlocks(4, CenterLineStyle.NONE, true));
        assertEquals(
            27,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                4, 6, CenterLineStyle.NONE, true, 0));
        assertEquals(28, RoadParameterLimits.MAX_CARRIAGEWAY_WIDTH);
        assertEquals(28, CarriagewayWidthRules.derivedCarriagewayWidth(
            4, 6, CenterLineStyle.DOUBLE_SOLID, true, 0));
    }

    @Test
    void fourWideLanesKeepAllMarkingColumnsInResolvedSection() {
        var section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(4);
        for (int lane = 0; lane < 4; lane++) {
            section.getCarriageway().setLaneWidthAt(lane, 6);
        }
        section.getMarkings().setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        section.getMarkings().setLaneDividers(true);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.DOUBLE_SOLID, true, 0);
        var resolved = ResolvedCrossSection.resolve(section,
            new com.plot.plugin.config.RoadSystemConfig("28-block-section"));
        assertEquals(28, resolved.carriagewayWidth);
        assertEquals(java.util.List.of(6, 6, 6, 6), resolved.laneWidths);
        assertEquals(4, com.plot.plugin.road.RoadMarkingPasses.fromCrossSection(resolved).size());
    }

    @Test
    void laneDividersWithoutCenterCountAllSeams() {
        assertEquals(3, CarriagewayWidthRules.dividerBlocks(4, CenterLineStyle.NONE, true));
        assertEquals(0, CarriagewayWidthRules.dividerBlocks(4, CenterLineStyle.NONE, false));
    }

    @Test
    void medianDoesNotAddToDerivedWidth() {
        assertEquals(
            7,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                2, 3, CenterLineStyle.SINGLE_DASHED, true, 2));
    }

    @Test
    void singleLaneHasNoDividerBlocks() {
        assertEquals(0, CarriagewayWidthRules.dividerBlocks(1, CenterLineStyle.SINGLE_DASHED, true));
        assertEquals(0, CarriagewayWidthRules.dividerBlocks(1, CenterLineStyle.DOUBLE_SOLID, false));
        assertEquals(
            1,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                1, 1, CenterLineStyle.SINGLE_DASHED, true, 0));
        assertEquals(
            2,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                1, 2, CenterLineStyle.DOUBLE_SOLID, true, 0));
        assertEquals(
            3,
            CarriagewayWidthRules.derivedCarriagewayWidth(
                1, 3, CenterLineStyle.SINGLE_DASHED, true, 0));
    }

    @Test
    void inferUniformLaneWidthPrefersThreeForLegacySevenWideTwoLane() {
        assertEquals(
            3,
            CarriagewayWidthRules.inferUniformLaneWidth(
                7, 2, CenterLineStyle.SINGLE_DASHED, true, 0));
    }

    @Test
    void clampLaneTravelWidthHonorsAbsoluteBounds() {
        assertEquals(1, RoadParameterLimits.clampLaneTravelWidth(0));
        assertEquals(6, RoadParameterLimits.clampLaneTravelWidth(9));
        assertEquals(3, RoadParameterLimits.clampLaneTravelWidth(3));
        assertEquals(List.of(3, 3), CarriagewayWidthRules.uniformLaneWidths(2, 3));
    }
}
