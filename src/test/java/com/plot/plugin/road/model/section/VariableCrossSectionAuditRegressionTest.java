package com.plot.plugin.road.model.section;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.VariableCrossSectionPersistence;
import com.plot.plugin.road.station.RoadStationMirroring;
import com.plot.plugin.road.ui.editor.BatchApplyReport;
import com.plot.plugin.road.ui.editor.BatchStationDataMapper;
import com.plot.plugin.road.ui.editor.BatchStationMappingMode;
import com.plot.plugin.road.ui.editor.VariableCrossSectionEditorApplier;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the 4-batch Variable Cross-Section Designer & Engine audit.
 */
class VariableCrossSectionAuditRegressionTest {

    private static RoadCrossSection sectionWithLanes(int laneCount, int laneWidth) {
        RoadSystemConfig config = new RoadSystemConfig("test");
        CrossSectionDraft draft = CrossSectionDraft.fromCrossSection(new RoadCrossSection(), config);
        draft.setLaneCount(laneCount);
        draft.setDefaultLaneWidth(laneWidth);
        return draft.toCrossSection();
    }

    @Test
    void resolverGuardsNaNChainageAndNullEntriesInSmoothMode() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadCrossSection base = sectionWithLanes(2, 3);
        RoadCrossSection wide = sectionWithLanes(4, 4);
        List<StationCrossSection> stations = Arrays.asList(
            null,
            StationCrossSection.at(20.0, wide));

        ResolvedCrossSection resolvedNaN = VariableCrossSectionResolver.resolve(
            base, stations, VariableCrossSectionTransitionMode.SMOOTH, Double.NaN, config);

        assertEquals(base.resolve(config).carriagewayWidth, resolvedNaN.carriagewayWidth);
        assertTrue(Float.isFinite(resolvedNaN.fillSlopeRatio));
        assertTrue(Float.isFinite(resolvedNaN.cutSlopeRatio));

        VariableCrossSectionResolver.Profile profile = new VariableCrossSectionResolver.Profile(
            base, List.of(StationCrossSection.at(20.0, wide)),
            VariableCrossSectionTransitionMode.SMOOTH, config);
        assertEquals(base.resolve(config).carriagewayWidth, profile.resolve(Double.NaN).carriagewayWidth);
        assertEquals(base.resolve(config).carriagewayWidth, profile.carriagewayWidth(Double.NaN));
    }

    @Test
    void smoothTransitionIsMonotonicAndNaNSafe() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        ResolvedCrossSection narrow = sectionWithLanes(2, 2).resolve(config);
        ResolvedCrossSection wide = sectionWithLanes(2, 6).resolve(config);

        int prevWidth = narrow.carriagewayWidth;
        for (int step = 0; step <= 100; step++) {
            double t = step / 100.0;
            ResolvedCrossSection cur = ResolvedCrossSection.lerpContinuous(narrow, wide, t);
            assertTrue(cur.carriagewayWidth >= prevWidth);
            assertTrue(cur.carriagewayWidth - prevWidth <= 1);
            prevWidth = cur.carriagewayWidth;
        }
        assertEquals(wide.carriagewayWidth, prevWidth);
        assertEquals(narrow.carriagewayWidth,
            ResolvedCrossSection.lerpContinuous(narrow, wide, Double.NaN).carriagewayWidth);
    }

    @Test
    void variableCrossSectionsEqualityIsOrderIndependentAndNormalizesNegativeZero() {
        StationCrossSection negZero = StationCrossSection.at(-0.0, sectionWithLanes(2, 3));
        StationCrossSection posZero = StationCrossSection.at(0.0, sectionWithLanes(2, 3));
        assertEquals(posZero, negZero);
        assertEquals(posZero.hashCode(), negZero.hashCode());

        StationCrossSection s10 = StationCrossSection.at(10.0, sectionWithLanes(2, 3));
        StationCrossSection s40 = StationCrossSection.at(40.0, sectionWithLanes(4, 3));
        RoadVariableCrossSections a = new RoadVariableCrossSections(List.of(s10, s40), VariableCrossSectionTransitionMode.SMOOTH);
        RoadVariableCrossSections b = new RoadVariableCrossSections(List.of(s40, s10), VariableCrossSectionTransitionMode.SMOOTH);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void persistenceDeduplicatesAndSortsDuplicateStations() {
        RoadVariableCrossSections raw = new RoadVariableCrossSections(List.of(
            StationCrossSection.at(30.0, sectionWithLanes(4, 3)),
            StationCrossSection.at(10.0, sectionWithLanes(2, 3)),
            StationCrossSection.at(10.0, sectionWithLanes(3, 3))
        ), VariableCrossSectionTransitionMode.SMOOTH);

        var dto = VariableCrossSectionPersistence.toData(raw);
        assertNotNull(dto);
        RoadVariableCrossSections loaded = VariableCrossSectionPersistence.fromData(dto);
        assertNotNull(loaded);
        assertTrue(loaded.isValid());
        assertEquals(2, loaded.stationCount());
        assertEquals(10.0, loaded.sortedStations().get(0).getStation(), 1e-9);
        assertEquals(3, loaded.sortedStations().get(0).getCrossSection()
            .resolve(new RoadSystemConfig("test")).laneCount);
        assertEquals(30.0, loaded.sortedStations().get(1).getStation(), 1e-9);
    }

    @Test
    void mirroringWithOutOfRangeStationsDoesNotCreateDuplicateZeroStations() {
        RoadCrossSection base = sectionWithLanes(2, 3);
        RoadVariableCrossSections smoothOutOfRange = new RoadVariableCrossSections(List.of(
            StationCrossSection.at(20.0, sectionWithLanes(3, 3)),
            StationCrossSection.at(100.0, sectionWithLanes(4, 3)),
            StationCrossSection.at(120.0, sectionWithLanes(5, 3))
        ), VariableCrossSectionTransitionMode.SMOOTH);

        RoadVariableCrossSections mirroredSmooth =
            RoadStationMirroring.mirrorVariableCrossSections(smoothOutOfRange, base, 100.0);
        assertTrue(mirroredSmooth.isValid());

        RoadVariableCrossSections stepOutOfRange = new RoadVariableCrossSections(List.of(
            StationCrossSection.at(20.0, sectionWithLanes(3, 3)),
            StationCrossSection.at(100.0, sectionWithLanes(4, 3)),
            StationCrossSection.at(120.0, sectionWithLanes(5, 3))
        ), VariableCrossSectionTransitionMode.STEP);

        RoadVariableCrossSections mirroredStep =
            RoadStationMirroring.mirrorVariableCrossSections(stepOutOfRange, base, 100.0);
        assertTrue(mirroredStep.isValid());
    }

    @Test
    void stationEventsAndBatchMapperRejectInvalidInputs() {
        assertTrue(CrossSectionStationEvents.between(null, 0, 10, true).isEmpty());
        RoadVariableCrossSections vcs = new RoadVariableCrossSections(List.of(
            StationCrossSection.at(5.0, sectionWithLanes(2, 3))));
        assertTrue(CrossSectionStationEvents.between(vcs, Double.NaN, 10, true).isEmpty());
        assertTrue(CrossSectionStationEvents.between(vcs, 10, 5, true).isEmpty());

        assertFalse(BatchStationDataMapper.canMapProportionally(Double.POSITIVE_INFINITY, 100.0));
        assertFalse(BatchStationDataMapper.canMapProportionally(100.0, Double.NaN));
        assertTrue(Double.isNaN(BatchStationDataMapper.mapStation(
            10.0, Double.POSITIVE_INFINITY, 100.0, BatchStationMappingMode.PROPORTIONAL)));
    }

    @Test
    void emptyVariableCrossSectionsIsNotProtectedAndClearPreviewReportsTargets() {
        RoadNetwork network = new RoadNetwork();
        Road r1 = network.createRoad("r1");
        Road r2 = network.createRoad("r2");
        r1.setVariableCrossSections(new RoadVariableCrossSections());
        assertFalse(network.hasProtectedAlongTrackData(r1));

        BatchApplyReport clearPreview = VariableCrossSectionEditorApplier.preview(
            network, r1, null, Set.of(r1.getId(), r2.getId()), BatchStationMappingMode.PROPORTIONAL);
        assertEquals(2, clearPreview.appliedTargets());
        assertEquals(0, clearPreview.skippedTargets());
    }
}
