package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.RoadSectionView;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadSectionSnapshot;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRoadGenerationTest {
    @Test void flatRoadPlanMatchesInteriorDeckInBothDirections() {
        for (int lanes : new int[]{1, 2}) for (boolean alongX : new boolean[]{true, false})
        for (int sign : new int[]{1, -1}) {
            var config = new RoadSystemConfig("road_system");
            config.setLaneCount(lanes);
            config.setDefaultLaneWidth(lanes == 1 ? 5 : 4);
            config.setCenterLineStyle(CenterLineStyle.NONE);
            config.setLaneDividers(false);
            config.setIncludeSidewalk(false);
            config.setIncludeBikeLane(false);
            config.setIncludeShoulder(false);
            config.setIncludeMedian(false);
            config.setSelectedMaterial("minecraft:stone");
            var network = new RoadNetwork();
            var road = network.createRoadForAdopt(config);
            var a = new Vec2d(0, 0);
            var b = alongX ? new Vec2d(sign * 64, 0) : new Vec2d(0, sign * 64);
            var start = network.createNode(a);
            var end = network.createNode(b);
            var edge = network.createEdge(start.getId(), end.getId(), List.of(a, b), road.getId());
            var generator = new RoadGenerator(config, SnapshotCoordinateService.uniformScale(1),
                BlockProjectionHandler.getInstance());
            var outcome = generator.generateEdgeOutcome(network, edge, start, end, new FlatTerrainSampler(64), null);
            assertTrue(outcome.isSuccess());
            var result = outcome.geometry();
            var section = road.getCrossSection().copy().resolve(config);
            var view = new RoadSectionView("p", "a.plot", "w", "dim", "proj", road.getId(), edge.getId(),
                1, 0, 0, b.x, b.y, result.buildProfile.elevationAtWorldStation(0),
                section.carriagewayWidth, 0, 64, RoadSectionSnapshot.bands(section, "test"), List.of());
            var snapshot = new RoadSectionSnapshot(view, 1, result);
            assertEquals(lanes == 1 ? 5 : 8, section.carriagewayWidth);
            var design = BridgeRoadImport.create("interior", snapshot.current(1, 1).slice(16, 48));
            var plan = BeamSectionTest.plan(design);
            var detach = RoadSectionView.register(new RoadSectionView.Reader() {
                public RoadSectionView get() { return snapshot.current(1, 1); }
                public RoadSectionView.Cell inspect(RoadSectionView.Position p) { return snapshot.inspect(p); }
                public Map<RoadSectionView.Position, RoadSectionView.Cell> columns(Set<RoadSectionView.Column> c) {
                    return snapshot.columns(c);
                }
            });
            try {
                var report = BridgeRoadImport.compare(design, plan);
                assertEquals(0, report.unmatchedSurfaces(), report::toString);
                assertEquals(0, report.differentSurfaceMaterials(), report::toString);
                assertEquals(0, report.changedRoadTargets(), report::toString);
                assertEquals(0, report.changedRoadLayers(), report::toString);
                assertTrue(report.overlappingWrites() >= 32 * section.carriagewayWidth);
                var seams = BridgeRoadSeams.inspect(BridgeProject.empty().add(design), design, plan);
                assertEquals(2 * section.carriagewayWidth, seams.seamColumns());
                assertEquals(0, seams.missing());
                assertEquals(0, seams.steps());
                assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
            } finally {
                detach.run();
            }
            // Removing even one expected interior position must disable inferred centering.
            var hole = result.expectedRoadSurfaces.keySet().stream()
                .filter(p -> (alongX ? p.getX() : p.getZ()) == sign * 25).findFirst().orElseThrow();
            result.expectedRoadSurfaces.remove(hole);
            var incomplete = new RoadSectionSnapshot(view, 1, result);
            assertNull(incomplete.current(1, 1).bands().rasterCenter());
        }
    }
}
