package com.plot.plugin.road.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.lamp.RoadLampPresets;
import com.plot.plugin.road.manager.RoadNetworkManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadCrossSectionEngineeringEquality;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Batch7OverlayAndEqualityTest {

    @Test
    void crossSectionEngineeringEqualityComparesDefaultLaneWidthMedianHeightAndCenterLineSolid() {
        RoadCrossSection a = new RoadCrossSection();
        RoadCrossSection b = a.copy();
        assertTrue(RoadCrossSectionEngineeringEquality.equals(a, b));

        b.getCarriageway().setDefaultLaneWidth(4);
        assertFalse(RoadCrossSectionEngineeringEquality.equals(a, b));

        b = a.copy();
        b.getMedian().setHeight(2);
        assertFalse(RoadCrossSectionEngineeringEquality.equals(a, b));

        b = a.copy();
        b.getMarkings().setCenterLineSolid(Boolean.TRUE);
        assertFalse(RoadCrossSectionEngineeringEquality.equals(a, b));
    }

    @Test
    void batchEditStreetlightSpacingUpdatesModernRoadLampPlacement() {
        RoadNetworkManager manager = new RoadNetworkManager(
            new RoadSystemConfig("test"), new RoadProjectStatus());
        RoadNetwork network = manager.getNetwork();
        Road road = network.createRoad("lit-road");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(50, 0));
        var edge = network.createEdge(
            n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(50, 0)), road.getId());
        var style = RoadLampPresets.ALL.getFirst().style();
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(style, RoadLampPlacement.Sides.BOTH, 12, 1, 4, true, true));
        road.setStreetlightSpacing(12);

        manager.setPrimarySelectedEdge(edge.getId());
        var defaults = manager.loadBatchEditDefaults();
        var updated = new RoadNetworkManager.BatchEditDefaults(
            defaults.width(),
            defaults.laneCount(),
            defaults.material(),
            defaults.includeShoulder(),
            defaults.shoulderWidth(),
            defaults.includeSidewalk(),
            defaults.sidewalkWidth(),
            defaults.sidewalkMaterial(),
            defaults.includeBikeLane(),
            defaults.bikeLaneWidth(),
            defaults.includeMedian(),
            defaults.medianWidth(),
            20,
            defaults.laneDividers(),
            defaults.centerLineStyle(),
            defaults.centerLineSolid(),
            defaults.markingMaterial(),
            defaults.includeSlopeBatter(),
            defaults.includeRetainingWall(),
            defaults.fillSlopeRatio(),
            defaults.cutSlopeRatio(),
            defaults.fillSlopeMaterial(),
            defaults.cutSlopeMaterial(),
            defaults.retainingWallMaterial(),
            defaults.maxSlope(),
            defaults.generateBridgePillars(),
            defaults.bridgePierSpacingBlocks(),
            defaults.bridgePierMaterial(),
            defaults.bridgePierStyle(),
            defaults.bridgePierDiameterBlocks(),
            defaults.bridgePierOffsetBlocks(),
            defaults.includeBridgeGuardrail(),
            defaults.bridgeGuardrailMaterial(),
            defaults.bridgeGuardrailHeightBlocks());
        manager.updateBatchEditDraft(updated);
        manager.applyBatchEdit(updated);

        RoadLampPlacement after = manager.getNetwork().getRoad(road.getId())
            .getCrossSection().getStreetFurniture().getRoadLampPlacement();
        assertNotNull(after);
        assertTrue(after.enabled());
        assertEquals(20, after.spacing());
    }

    @Test
    void stripTriangulationHandlesUnequalBoundaryCountsAndLongSpiralsAbove256Vertices() {
        // R2-08: Unequal left/right counts (e.g. after local kink removal on one side)
        var unequalTris = RoadOverlayRenderer.buildBoundaryStripTriangles(20, 17);
        assertEquals(20 + 17 - 2, unequalTris.size());

        // Long spiral (> 256 total vertices, previously silently dropped by MAX_FILL_VERTICES=256)
        var longSpiralTris = RoadOverlayRenderer.buildBoundaryStripTriangles(300, 295);
        assertEquals(300 + 295 - 2, longSpiralTris.size());
    }

    @Test
    void openPolylineOffsetPreservesMacroSelfIntersectingSpiralLoop() {
        // R2-07: Build a multi-turn spiral (> 4 segments between macro self-intersection)
        List<Vec2d> spiral = new ArrayList<>();
        for (int i = 0; i <= 24; i++) {
            double angle = i * Math.PI / 6.0; // 2 full turns
            double radius = 30.0 + i * 0.5;
            spiral.add(new Vec2d(Math.cos(angle) * radius, Math.sin(angle) * radius));
        }
        var corridor = com.plot.plugin.road.geometry.RoadCorridorGeometryBuilder.buildForOverlay(spiral, 4.0, false);
        // Must preserve the entire 2-turn spiral rather than pruning the macro loop.
        assertTrue(corridor.leftBoundary().size() >= 18 && corridor.rightBoundary().size() >= 18,
            "Macro spiral offset should preserve full loop vertices, got left="
                + corridor.leftBoundary().size() + ", right=" + corridor.rightBoundary().size());
    }
}
