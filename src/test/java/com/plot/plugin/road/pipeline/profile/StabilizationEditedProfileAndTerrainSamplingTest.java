package com.plot.plugin.road.pipeline.profile;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.crossing.RoadCrossing;
import com.plot.plugin.road.crossing.RoadCrossingMaterializer;
import com.plot.plugin.road.crossing.RoadCrossingReconciler;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileData;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileSampler;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.ProfileSource;
import com.plot.plugin.road.vertical.ResolvedProfileAuthority;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StabilizationEditedProfileAndTerrainSamplingTest {

    @Test
    void crossingSplitOnCurvedRoadPreservesEditedProfileAuthority() {
        RoadNetwork network = new RoadNetwork();
        Road curvedRoad = network.createRoad("curved_edited");
        List<Vec2d> curve = new ArrayList<>();
        for (int i = 0; i <= 20; i++) {
            double t = i / 20.0;
            curve.add(new Vec2d(t * 100.0, 12.0 * Math.sin(t * Math.PI)));
        }
        RoadNode a0 = network.createNode(curve.getFirst());
        RoadNode a1 = network.createNode(curve.getLast());
        network.createEdge(a0.getId(), a1.getId(), curve, curvedRoad.getId());

        Road crossRoad = network.createRoad("cross_auto");
        RoadNode b0 = network.createNode(new Vec2d(50.0, -30.0));
        RoadNode b1 = network.createNode(new Vec2d(50.0, 40.0));
        network.createEdge(b0.getId(), b1.getId(), List.of(new Vec2d(50.0, -30.0), new Vec2d(50.0, 40.0)), crossRoad.getId());

        RoadCrossingReconciler.reconcileCrossings(network);
        assertTrue(!network.getCrossings().isEmpty(), "reconciler should register curved crossing");
        // 模拟交叉点在 NODE_TOLERANCE 内轻微偏移（产生 > 1e-5 长度变化）
        RoadCrossing original = network.getCrossings().values().iterator().next();
        RoadCrossing nudged = new RoadCrossing(
            original.id(),
            original.roadAId(),
            original.stationA(),
            original.roadBId(),
            original.stationB(),
            original.position().add(new Vec2d(0.08, 0.08)),
            original.type(),
            original.elevatedRoadId(),
            original.crossingClearance(),
            original.sharedElevation(),
            original.cornerRadius());
        network.registerCrossing(nudged);

        double totalLength = RoadStationing.canonicalLength(network, curvedRoad);
        RoadVerticalAlignment edited = new RoadVerticalAlignment();
        edited.addPvi(new PointOfVerticalIntersection(0.0, 70.0, 0.0));
        edited.addPvi(new PointOfVerticalIntersection(totalLength * 0.5, 86.0, 20.0));
        edited.addPvi(new PointOfVerticalIntersection(totalLength, 74.0, 0.0));
        curvedRoad.setVerticalAlignment(edited);
        assertTrue(ResolvedProfileAuthority.markEditedProfileConfirmed(network, curvedRoad));
        assertTrue(ResolvedProfileAuthority.usesEditedProfileForGeneration(network, curvedRoad));

        RoadNetwork materialized = RoadCrossingMaterializer.materializeOwnedWorkingCopyWithReport(
            network.deepCopy()).network();
        Road materializedCurved = materialized.getRoad(curvedRoad.getId());
        assertNotNull(materializedCurved);

        VerticalProfileGenerationPolicy.applyGenerationProfileAuthority(materialized);
        assertEquals(ProfileSource.EDITED, materializedCurved.getEffectiveProfileSource(),
            "crossing split on curved road must not demote EDITED to AUTO");
        assertTrue(ResolvedProfileAuthority.usesEditedProfileForGeneration(materialized, materializedCurved),
            "materialized curved road must remain valid EDITED authority");
    }

    @Test
    void terrainProfileSamplerAveragesCrossSectionInsteadOfCenterlineSpike() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("r_hill");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(20, 0));
        network.createEdge(start.getId(), end.getId(), List.of(new Vec2d(0, 0), new Vec2d(20, 0)), road.getId());

        RoadSystemConfig config = new RoadSystemConfig("terrain-cross-section");
        config.setRoadWidth(10); // halfWidth = 5 -> 5 cross-section samples (-5, -3, 0, +3, +5)

        // 中心线 z=0 处存在孤立 1 格尖峰 Y=90，其余横断面均为 Y=74
        TerrainSampler spikyTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return Math.abs(planPoint.y) < 0.5 ? 90 : 74;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= sampleSurfaceY(new Vec2d(worldX, worldZ));
            }
        };

        RoadTerrainProfileData data = RoadTerrainProfileSampler.sample(
            network,
            road,
            spikyTerrain,
            config,
            "minecraft:overworld",
            IdentityCoordinateService.INSTANCE);
        assertNotNull(data);
        assertTrue(data.hasRenderableTerrain());

        // 5 点横断面平均：(74 + 74 + 90 + 74 + 74) / 5 = 77.2 -> 77，而非中心线尖峰 90
        double midGround = data.terrainY().get(data.terrainY().size() / 2);
        assertTrue(midGround <= 79.0 && midGround >= 75.0,
            "cross-section ground should damp isolated centerline spike (expected ~77, got " + midGround + ")");
    }

    @Test
    void fractionalStationJunctionNodeElevationMatchesExactVerticalAlignmentQuantization() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("sloped_edited");
        RoadNode n0 = network.createNode(new Vec2d(0.0, 0.0));
        RoadNode nMid = network.createNode(new Vec2d(4.8, 0.0));
        RoadNode n1 = network.createNode(new Vec2d(20.0, 0.0));
        var edge0 = network.createEdge(n0.getId(), nMid.getId(), List.of(new Vec2d(0.0, 0.0), new Vec2d(4.8, 0.0)), road.getId());
        var edge1 = network.createEdge(nMid.getId(), n1.getId(), List.of(new Vec2d(4.8, 0.0), new Vec2d(20.0, 0.0)), road.getId());

        // 10% 坡度，起算 70.05：在 floor(4.8)=4.0 处为 70.45 (->70)，在精确桩号 4.8 处为 70.53 (->71)
        RoadVerticalAlignment edited = new RoadVerticalAlignment();
        edited.addPvi(new PointOfVerticalIntersection(0.0, 70.05, 0.0));
        edited.addPvi(new PointOfVerticalIntersection(20.0, 72.05, 0.0));
        road.setVerticalAlignment(edited);
        assertTrue(ResolvedProfileAuthority.markEditedProfileConfirmed(network, road));

        int expectedAtMid = com.plot.core.geometry.VoxelElevationDiscretizer.quantizeContinuous(
            com.plot.plugin.road.vertical.VerticalAlignmentGeometry.elevationAt(road.getVerticalAlignment(), 4.8)
                .orElseThrow());
        assertEquals(71, expectedAtMid);
        assertEquals(expectedAtMid,
            VerticalAlignmentEndpointHeight.atNode(network, edge0, nMid).orElseThrow(),
            "edge0 end node height must match exact chainage quantization (not floored VoxelVerticalProfile)");
        assertEquals(expectedAtMid,
            VerticalAlignmentEndpointHeight.atNode(network, edge1, nMid).orElseThrow(),
            "edge1 start node height must match exact chainage quantization");
    }
}
