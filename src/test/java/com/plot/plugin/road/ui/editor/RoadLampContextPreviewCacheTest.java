package com.plot.plugin.road.ui.editor;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.RoadCrossSection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class RoadLampContextPreviewCacheTest {

    @Test
    void lf02ContextCacheKeyChangesWithCrossSectionDisplayParams() {
        RoadSystemConfig config = new RoadSystemConfig("lf02");
        RoadCrossSection base = new RoadCrossSection();
        base.getCarriageway().setWidth(6);
        ResolvedCrossSection a = ResolvedCrossSection.resolve(base, config);

        RoadCrossSection wider = base.copy();
        wider.getCarriageway().setWidth(14);
        ResolvedCrossSection b = ResolvedCrossSection.resolve(wider, config);
        assertNotEquals(
            RoadLampDesignerWindow.contextSectionCacheKey(a),
            RoadLampDesignerWindow.contextSectionCacheKey(b),
            "carriageway width must invalidate situational preview cache");

        RoadCrossSection withMedian = base.copy();
        withMedian.getCarriageway().setLaneCount(2);
        withMedian.getCarriageway().setDefaultLaneWidth(3);
        withMedian.getMarkings().setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        withMedian.getCarriageway().syncDerivedWidth(CenterLineStyle.DOUBLE_SOLID, false, 0);
        withMedian.getMedian().setEnabled(true);
        withMedian.getMedian().setHeight(3);
        ResolvedCrossSection c = ResolvedCrossSection.resolve(withMedian, config);
        assertNotEquals(
            RoadLampDesignerWindow.contextSectionCacheKey(a),
            RoadLampDesignerWindow.contextSectionCacheKey(c),
            "median enable/height must invalidate situational preview cache");

        assertEquals(
            RoadLampDesignerWindow.contextSectionCacheKey(a),
            RoadLampDesignerWindow.contextSectionCacheKey(ResolvedCrossSection.resolve(base.copy(), config)),
            "identical section params must keep the same cache key");
    }

    @Test
    void lfa04ContextCacheKeyChangesWithOuterBandMaterials() {
        RoadSystemConfig config = new RoadSystemConfig("lfa04");
        config.setIncludeShoulder(true);
        config.setShoulderWidth(1);
        config.setIncludeSidewalk(true);
        config.setSidewalkWidth(2);
        RoadCrossSection base = new RoadCrossSection();
        base.getCarriageway().setWidth(6);
        base.getShoulder().setEnabled(true);
        base.getShoulder().setWidth(1);
        base.getSidewalk().setEnabled(true);
        base.getSidewalk().setWidth(2);
        ResolvedCrossSection a = ResolvedCrossSection.resolve(base, config);

        RoadCrossSection shoulderMat = base.copy();
        shoulderMat.getShoulder().setMaterial("minecraft:cobblestone");
        ResolvedCrossSection b = ResolvedCrossSection.resolve(shoulderMat, config);
        assertNotEquals(
            RoadLampDesignerWindow.contextSectionCacheKey(a),
            RoadLampDesignerWindow.contextSectionCacheKey(b),
            "shoulder material must invalidate situational preview cache");

        RoadCrossSection sidewalkMat = base.copy();
        sidewalkMat.getSidewalk().setMaterial("minecraft:bricks");
        ResolvedCrossSection c = ResolvedCrossSection.resolve(sidewalkMat, config);
        assertNotEquals(
            RoadLampDesignerWindow.contextSectionCacheKey(a),
            RoadLampDesignerWindow.contextSectionCacheKey(c),
            "sidewalk material must invalidate situational preview cache");
    }
}
