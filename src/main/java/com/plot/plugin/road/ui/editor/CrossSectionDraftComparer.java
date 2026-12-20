package com.plot.plugin.road.ui.editor;

import com.plot.plugin.road.model.section.CrossSectionDraft;

import java.util.Objects;

/** 比较两条道路的横断面草稿是否等价。 */
public final class CrossSectionDraftComparer {

    private CrossSectionDraftComparer() {
    }

    public static boolean equals(CrossSectionDraft left, CrossSectionDraft right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        return left.width() == right.width()
            && left.laneCount() == right.laneCount()
            && Objects.equals(left.laneWidths(), right.laneWidths())
            && materialsEqual(left.material(), right.material())
            && left.includeShoulder() == right.includeShoulder()
            && left.shoulderWidth() == right.shoulderWidth()
            && Objects.equals(left.shoulderMaterial(), right.shoulderMaterial())
            && left.includeSidewalk() == right.includeSidewalk()
            && left.sidewalkWidth() == right.sidewalkWidth()
            && Objects.equals(left.sidewalkMaterial(), right.sidewalkMaterial())
            && left.includeBikeLane() == right.includeBikeLane()
            && left.bikeLaneWidth() == right.bikeLaneWidth()
            && Objects.equals(left.bikeLaneMaterial(), right.bikeLaneMaterial())
            && left.includeMedian() == right.includeMedian()
            && left.medianWidth() == right.medianWidth()
            && left.medianHeight() == right.medianHeight()
            && Objects.equals(left.medianMaterial(), right.medianMaterial())
            && left.defaultLaneWidth() == right.defaultLaneWidth()
            && left.streetlightSpacing() == right.streetlightSpacing()
            && Objects.equals(left.roadLampPlacement(), right.roadLampPlacement())
            && left.laneDividers() == right.laneDividers()
            && left.centerLineStyle() == right.centerLineStyle()
            && left.centerLineSolid() == right.centerLineSolid()
            && Objects.equals(left.markingMaterial(), right.markingMaterial())
            && left.roadsideEdgeMode() == right.roadsideEdgeMode()
            && Float.compare(left.fillSlopeRatio(), right.fillSlopeRatio()) == 0
            && Float.compare(left.cutSlopeRatio(), right.cutSlopeRatio()) == 0
            && Objects.equals(left.fillSlopeMaterial(), right.fillSlopeMaterial())
            && Objects.equals(left.cutSlopeMaterial(), right.cutSlopeMaterial())
            && Objects.equals(left.retainingWallMaterial(), right.retainingWallMaterial())
            && Float.compare(left.maxSlope(), right.maxSlope()) == 0;
    }

    private static boolean materialsEqual(com.plot.core.material.MaterialMix a, com.plot.core.material.MaterialMix b) {
        if (a == b) return true;
        return a != null && b != null && Objects.equals(a.getPrimaryMaterial(), b.getPrimaryMaterial())
            && Objects.equals(a.getAccentMaterial(), b.getAccentMaterial())
            && Float.compare(a.getAccentRatio(), b.getAccentRatio()) == 0;
    }
}
