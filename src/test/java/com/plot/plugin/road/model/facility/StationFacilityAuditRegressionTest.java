package com.plot.plugin.road.model.facility;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.StationFacilityPersistence;
import com.plot.plugin.road.pipeline.facility.StationFacilityJunctionTrim;
import com.plot.plugin.road.station.RoadStationMirroring;
import com.plot.plugin.road.ui.editor.BatchApplyReport;
import com.plot.plugin.road.ui.editor.BatchStationDataMapper;
import com.plot.plugin.road.ui.editor.BatchStationMappingMode;
import com.plot.plugin.road.ui.editor.StationFacilityEditorApplier;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the 4-batch Station Facilities Designer & Engine audit.
 */
class StationFacilityAuditRegressionTest {

    @Test
    void runSanitizesNegativeZeroExtremeHeightAndUnsafeMaterials() {
        StationFacilityRun negZero = new StationFacilityRun(
            -0.0, 20.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.LEFT, "  minecraft:air  ", 1e9);
        StationFacilityRun posZero = new StationFacilityRun(
            0.0, 20.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.LEFT, "minecraft:water", 16.0);

        assertEquals(0.0, negZero.getStartStation());
        assertEquals(0, Double.compare(0.0, negZero.getStartStation()));
        assertNull(negZero.getMaterial());
        assertEquals(StationFacilityRun.MAX_RETAINING_WALL_HEIGHT, negZero.getHeight(), 1e-9);
        assertEquals(posZero, negZero);
        assertEquals(posZero.hashCode(), negZero.hashCode());
    }

    @Test
    void facilitiesEqualityIsOrderIndependent() {
        StationFacilityRun r1 = StationFacilityRun.of(10.0, 30.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT);
        StationFacilityRun r2 = StationFacilityRun.of(40.0, 60.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.RIGHT);

        RoadStationFacilities a = new RoadStationFacilities(List.of(r1, r2));
        RoadStationFacilities b = new RoadStationFacilities(List.of(r2, r1));
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void persistenceHandlesLowercaseEnumsAndInvalidHeights() {
        StationFacilityPersistence.StationFacilitiesData data =
            new StationFacilityPersistence.StationFacilitiesData();
        StationFacilityPersistence.FacilityRunData run = new StationFacilityPersistence.FacilityRunData();
        run.startStation = 5.0;
        run.endStation = 25.0;
        run.kind = " retaining_wall ";
        run.side = "left";
        run.material = "minecraft:lava";
        run.height = -3.0;
        data.runs.add(run);

        RoadStationFacilities loaded = StationFacilityPersistence.fromData(data);
        assertNotNull(loaded);
        assertEquals(1, loaded.runCount());
        StationFacilityRun first = loaded.sortedRuns().getFirst();
        assertEquals(RoadFacilityKind.RETAINING_WALL, first.getKind());
        assertEquals(RoadFacilitySide.LEFT, first.getSide());
        assertNull(first.getMaterial());
        assertNull(first.getHeight());
    }

    @Test
    void mirroringHandlesOutOfRangeRunsNaNAndPreservesClosedEnds() {
        RoadStationFacilities facilities = new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 30.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT),
            StationFacilityRun.of(80.0, 120.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.RIGHT),
            StationFacilityRun.of(120.0, 150.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT)
        ));

        RoadStationFacilities mirrored = RoadStationMirroring.mirrorStationFacilities(facilities, 100.0);
        assertNotNull(mirrored);
        assertEquals(2, mirrored.runCount());
        // [80, 120] clipped to [80, 100] -> mirrored to [0, 20] with side LEFT
        StationFacilityRun first = mirrored.sortedRuns().get(0);
        assertEquals(0.0, first.getStartStation(), 1e-6);
        assertEquals(20.0, first.getEndStation(), 1e-6);
        assertEquals(RoadFacilitySide.LEFT, first.getSide());
        // [0, 30] mirrored to closed [70, 100] (NOT open-ended null)
        StationFacilityRun second = mirrored.sortedRuns().get(1);
        assertEquals(70.0, second.getStartStation(), 1e-6);
        assertNotNull(second.getEndStation());
        assertEquals(100.0, second.getEndStation(), 1e-6);
        assertEquals(RoadFacilitySide.RIGHT, second.getSide());

        assertNull(RoadStationMirroring.mirrorStationFacilities(facilities, Double.NaN));
    }

    @Test
    void batchMapperGuardsNaNZeroLengthOpenEndAndReportsProportionalClamp() {
        RoadStationFacilities src = new RoadStationFacilities(List.of(
            StationFacilityRun.of(100.0, null, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH),
            StationFacilityRun.of(50.0, 120.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.LEFT)
        ));

        var absNaN = BatchStationDataMapper.mapStationFacilities(
            src, 100.0, Double.NaN, BatchStationMappingMode.ABSOLUTE);
        assertTrue(absNaN.rejected());

        var prop = BatchStationDataMapper.mapStationFacilities(
            src, 100.0, 50.0, BatchStationMappingMode.PROPORTIONAL);
        assertFalse(prop.rejected());
        // Open-ended run starting at sourceLength (100 -> 50) is dropped (not zero-length [50, null])
        assertEquals(1, prop.droppedCount());
        // [50, 120] scaled to [25, 60] and clamped to 50 -> clampedCount == 1
        assertEquals(1, prop.clampedCount());
        assertEquals(1, prop.data().runCount());
        assertEquals(50.0, prop.data().sortedRuns().getFirst().getEndStation(), 1e-6);
    }

    @Test
    void junctionTrimRejectsMidpointOnFullyTrimmedShortEdge() {
        StationFacilityJunctionTrim.FacilityEndpointTrim trim =
            new StationFacilityJunctionTrim.FacilityEndpointTrim(5.0, 5.0);
        assertFalse(trim.shouldPlace(5.0, 10.0));
        assertFalse(trim.shouldPlace(0.0, 10.0));
        assertFalse(trim.shouldPlace(10.0, 10.0));
    }

    @Test
    void applierPreviewReportsTargetsWhenClearingAllRuns() {
        RoadNetwork network = new RoadNetwork();
        Road r1 = network.createRoad("r1");
        Road r2 = network.createRoad("r2");

        BatchApplyReport report = StationFacilityEditorApplier.preview(
            network, r1, null, Set.of(r1.getId(), r2.getId()), BatchStationMappingMode.PROPORTIONAL);
        assertEquals(2, report.appliedTargets());
        assertEquals(0, report.skippedTargets());
    }
}
