package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.marking.RailDesignIndex;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.profile.NetworkNodeElevationResolver;
import com.plot.plugin.road.pipeline.profile.NetworkNodeElevationResult;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.2.5 最终验收回归测试（PHB01–PHB04 与 PGC01 补强）。
 */
class Phase2625FinalAcceptanceTest {

    // =========================================================================
    // PHB01: Railway Index Lifecycle & True Immutability
    // =========================================================================

    @Test
    void phb01RailDesignIndexInvalidatesOnAllSameSizeAndInnerMutationsAndDoesNotRebuildOnReads() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos p0 = new BlockPos(0, 65, 0);
        BlockPos p1 = new BlockPos(1, 65, 0);
        BlockPos p2 = new BlockPos(2, 65, 0);
        BlockPos pMid = new BlockPos(10, 65, 0);
        BlockPos pLast = new BlockPos(20, 65, 0);
        result.addExpectedRailRun(List.of(p0, p1), "edge-0");
        result.addExpectedRailRun(List.of(pMid), "edge-1");
        result.addExpectedRailRun(List.of(pLast), "edge-2");
        BlockPos jPos = new BlockPos(30, 65, 0);
        result.recordAuthorizedJunctionRail(jPos, Set.of("edge-0"));

        // 7) Repeated reads must NOT rebuild index
        RailDesignIndex idx1 = result.railDesignIndex();
        int buildsAfterFirst = result.railDesignIndexBuildCount();
        assertEquals(1, buildsAfterFirst);
        RailDesignIndex idx2 = result.railDesignIndex();
        assertEquals(buildsAfterFirst, result.railDesignIndexBuildCount(),
            "Repeated reads without mutation must reuse cached RailDesignIndex");
        assertTrue(idx1 == idx2);

        // True immutability of returned lists
        assertThrows(UnsupportedOperationException.class,
            () -> idx1.exactEntriesAt(p0).add(new RailDesignIndex.Entry(p2, 0, "x", false)));
        assertThrows(UnsupportedOperationException.class,
            () -> idx1.columnEntriesAt(p0.getX(), p0.getZ()).add(new RailDesignIndex.Entry(p2, 0, "x", false)));

        // 1) Same-size run coordinate replacement (inner list is immutable; replace via replaceExpectedRailRun)
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.get(0).set(1, p2));
        result.replaceExpectedRailRun(0, List.of(p0, p2), "edge-0");
        RailDesignIndex afterCoordReplace = result.railDesignIndex();
        assertTrue(afterCoordReplace.exactEntriesAt(p1).isEmpty(), "Old coordinate must be evicted");
        assertFalse(afterCoordReplace.exactEntriesAt(p2).isEmpty(), "Replaced coordinate must be indexed");

        // 2) Same-size edge ID replacement (derived view is read-only; replace via replaceExpectedRailRun)
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRunEdgeIds.set(0, "edge-0-renamed"));
        result.replaceExpectedRailRun(0, List.of(p0, p2), "edge-0-renamed");
        RailDesignIndex afterEdgeReplace = result.railDesignIndex();
        assertEquals("edge-0-renamed", afterEdgeReplace.exactEntriesAt(p0).getFirst().edgeId());

        // 3) Same-size junction rail replacement (remove + add -> size stays 1)
        BlockPos jPos2 = new BlockPos(31, 65, 0);
        result.authorizedJunctionRails.remove(jPos);
        result.authorizedJunctionRails.add(jPos2);
        RailDesignIndex afterJunctionReplace = result.railDesignIndex();
        assertFalse(afterJunctionReplace.isAuthorizedJunctionRail(jPos));
        assertTrue(afterJunctionReplace.isAuthorizedJunctionRail(jPos2));

        // 4) Participant set is immutable; updating via recordAuthorizedJunctionRail invalidates index
        result.recordAuthorizedJunctionRail(jPos2, Set.of("edge-A"));
        assertEquals(Set.of("edge-A"), result.railDesignIndex().junctionRailParticipantsAt(jPos2));
        assertThrows(UnsupportedOperationException.class,
            () -> result.authorizedJunctionRailParticipants.get(jPos2).add("edge-B"));
        result.recordAuthorizedJunctionRail(jPos2, Set.of("edge-A", "edge-B"));
        assertEquals(Set.of("edge-A", "edge-B"), result.railDesignIndex().junctionRailParticipantsAt(jPos2),
            "Updating participants via recordAuthorizedJunctionRail must invalidate RailDesignIndex");

        // 5) Middle run change
        BlockPos pMidNew = new BlockPos(11, 65, 0);
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.set(1, List.of(pMidNew)));
        result.replaceExpectedRailRun(1, List.of(pMidNew), "edge-1");
        RailDesignIndex afterMiddleChange = result.railDesignIndex();
        assertTrue(afterMiddleChange.exactEntriesAt(pMid).isEmpty());
        assertFalse(afterMiddleChange.exactEntriesAt(pMidNew).isEmpty());

        // 6) mergeFrom refreshes index
        RoadGenerationResult incoming = new RoadGenerationResult(0);
        BlockPos pMerged = new BlockPos(50, 65, 0);
        incoming.addExpectedRailRun(List.of(pMerged), "edge-merged");
        result.mergeFrom(incoming);
        assertFalse(result.railDesignIndex().exactEntriesAt(pMerged).isEmpty(),
            "mergeFrom must invalidate and refresh RailDesignIndex");
    }

    // =========================================================================
    // PHB02: Winning Railway Authorization Binding
    // =========================================================================

    @Test
    void phb02WinningPlacementBindsJunctionRailParticipantsWithoutInheritingLoser() {
        BlockPos pos = new BlockPos(15, 65, 0);

        // Source A: lower priority (DECORATIVE) junction rail with participants {A, B}
        RoadGenerationResult resA = new RoadGenerationResult(0);
        resA.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:rail", RoadSolidLayer.MARKING, RoadSolidMaterialPriority.DECORATIVE);
        resA.recordAuthorizedJunctionRail(pos, Set.of("edge-A", "edge-B"));

        // Source B: higher priority (STRUCTURAL) junction rail with participants {C, D}
        RoadGenerationResult resB = new RoadGenerationResult(0);
        resB.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:powered_rail", RoadSolidLayer.MARKING, RoadSolidMaterialPriority.STRUCTURAL);
        resB.recordAuthorizedJunctionRail(pos, Set.of("edge-C", "edge-D"));

        // Order 1: A then B -> A wins (first-claim on same MARKING layer), participants MUST be {A, B} only (never {A, B, C, D})
        RoadGenerationResult aggAB = new RoadGenerationResult(0);
        aggAB.mergeFrom(resA);
        aggAB.mergeFrom(resB);
        assertEquals(Set.of("edge-A", "edge-B"), aggAB.railDesignIndex().junctionRailParticipantsAt(pos),
            "Winning rail A must NOT inherit losing rail B's participants");
        aggAB.edgeId = "edge-C";
        aggAB.recordExpectedTunnelCavity(pos);
        assertFalse(TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(aggAB, pos),
            "Losing rail B's participants must not authorize tunnel cavity after A wins");

        // Order 2: B then A -> B wins (first-claim on same MARKING layer), participants MUST be {C, D} only
        RoadGenerationResult aggBA = new RoadGenerationResult(0);
        aggBA.mergeFrom(resB);
        aggBA.mergeFrom(resA);
        assertEquals(Set.of("edge-C", "edge-D"), aggBA.railDesignIndex().junctionRailParticipantsAt(pos),
            "Swapped merge order must keep only winning rail B's participants without unioning loser A");
        aggBA.edgeId = "edge-A";
        aggBA.recordExpectedTunnelCavity(pos);
        assertFalse(TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(aggBA, pos),
            "Losing rail A's participants must not authorize tunnel cavity after B wins");

        // Same-result layer-priority replacement: higher-priority rail replaces lower-priority rail & revokes old participants
        RoadGenerationResult layered = new RoadGenerationResult(0);
        assertTrue(layered.recordPlacementByLayerPriority(
            pos, "minecraft:air", "minecraft:rail", RoadSolidLayer.MARKING, RoadSolidMaterialPriority.STRUCTURAL));
        layered.recordAuthorizedJunctionRail(pos, Set.of("edge-A", "edge-B"));
        assertTrue(layered.recordPlacementByLayerPriority(
            pos, "minecraft:rail", "minecraft:powered_rail", RoadSolidLayer.MARKING, RoadSolidMaterialPriority.DECORATIVE));
        layered.recordAuthorizedJunctionRail(pos, Set.of("edge-C", "edge-D"));
        assertEquals(Set.of("edge-C", "edge-D"), layered.railDesignIndex().junctionRailParticipantsAt(pos));

        // Non-rail overwrite clears authorization; subsequent re-placed rail gets only its own participants
        aggAB.recordPlacementOverride(pos, "minecraft:rail", "minecraft:stone");
        aggAB.placementLayers.put(pos, RoadSolidLayer.ROAD);
        assertFalse(aggAB.railDesignIndex().isAuthorizedJunctionRail(pos),
            "Non-rail overwrite must revoke junction rail authorization");
        aggAB.recordPlacementOverride(pos, "minecraft:stone", "minecraft:rail");
        aggAB.placementLayers.put(pos, RoadSolidLayer.MARKING);
        aggAB.recordAuthorizedJunctionRail(pos, Set.of("edge-E"));
        assertEquals(Set.of("edge-E"), aggAB.railDesignIndex().junctionRailParticipantsAt(pos),
            "Re-placed rail must carry only its own fresh participants");
    }

    @Test
    void phb02AutoGradeSeparatedCrossingExcludesUpperRoadFromLowerJunctionParticipants() {
        RoadNetwork network = new RoadNetwork();
        Road lowerRoad = network.createRoad("lower-rail");
        lowerRoad.setWidth(7);
        lowerRoad.setCenterLineStyle(CenterLineStyle.RAIL);
        Road upperRoad = network.createRoad("upper-rail");
        upperRoad.setWidth(7);
        upperRoad.setCenterLineStyle(CenterLineStyle.RAIL);

        RoadNode w = network.createNode(new Vec2d(-45, 0));
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode e = network.createNode(new Vec2d(45, 0));
        RoadNode n = network.createNode(new Vec2d(0, -45));
        RoadNode s = network.createNode(new Vec2d(0, 45));
        // AUTO grade separation (elevatedRoadId == null!)
        c.setGradeSeparated(true);
        c.setElevatedRoadId(null);

        RoadEdge ew1 = network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), lowerRoad.getId());
        RoadEdge ew2 = network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), lowerRoad.getId());
        RoadEdge ns1 = network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), upperRoad.getId());
        RoadEdge ns2 = network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), upperRoad.getId());

        // Make NS terrain naturally higher at outer endpoints so AUTO picks NS as elevated
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return Math.abs(p.y) > 15 ? 74 : 64;
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= sampleSurfaceY(new Vec2d(wx, wz));
            }
        };

        RoadGenerator gen = new RoadGenerator(
            RoadBenchmarkHarness.benchmarkConfig(),
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        var preview = netGen.generatePreview(network, terrain);
        var agg = preview.aggregate();

        // No junction plaza participant set at the lower level may include BOTH lower and upper road edges.
        for (var entry : agg.junctionPlazaParticipantEdges.entrySet()) {
            Set<String> parts = entry.getValue();
            boolean hasEW = parts.contains(ew1.getId()) || parts.contains(ew2.getId());
            boolean hasNS = parts.contains(ns1.getId()) || parts.contains(ns2.getId());
            assertFalse(hasEW && hasNS,
                "AUTO grade-separated junction must not mix upper and lower road edges in participants at "
                    + entry.getKey() + ": " + parts);
        }
    }

    // =========================================================================
    // PHB03: Spatially Adjacent Independent Railway Junctions Fallback Guard
    // =========================================================================

    @Test
    void phb03AdjacentIndependentRailwayJunctionsDoNotCrossConnectViaPhysicalFallback() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        // Railway 1 (z = 0): authorized junction rail at (10, 65, 0) between run1a (x=8..9) and run1b (x=11..12)
        // Railway 2 (z = 1): completely independent railway run2 (x=8..12) 1 block south!
        List<BlockPos> run1a = List.of(new BlockPos(8, 65, 0), new BlockPos(9, 65, 0));
        List<BlockPos> run1b = List.of(new BlockPos(11, 65, 0), new BlockPos(12, 65, 0));
        BlockPos junction1Rail = new BlockPos(10, 65, 0);
        List<BlockPos> run2 = List.of(
            new BlockPos(8, 65, 1), new BlockPos(9, 65, 1), new BlockPos(10, 65, 1),
            new BlockPos(11, 65, 1), new BlockPos(12, 65, 1));

        for (BlockPos p : List.of(
                new BlockPos(8, 65, 0), new BlockPos(9, 65, 0), junction1Rail,
                new BlockPos(11, 65, 0), new BlockPos(12, 65, 0))) {
            placeRailWithBed(result, p, "j1-edge-a");
        }
        for (BlockPos p : run2) {
            placeRailWithBed(result, p, "j2-independent");
        }
        result.addExpectedRailRun(run1a, "j1-edge-a");
        result.addExpectedRailRun(run1b, "j1-edge-b");
        result.addExpectedRailRun(run2, "j2-independent");
        result.recordAuthorizedJunctionRail(junction1Rail, Set.of("j1-edge-a", "j1-edge-b"));

        RoadRailPlacementPass.apply(result, true);
        var report = RoadRailConnectivityValidator.validate(result);

        String j1Shape = result.placementRecords.get(junction1Rail).newBlockId;
        assertTrue(j1Shape.contains("east_west"),
            "Junction 1 rail at (10,65,0) must stay east_west and NOT bend south into independent railway 2, got: " + j1Shape);
        assertFalse(j1Shape.contains("south"),
            "Junction 1 rail must not connect south to independent railway 2, got: " + j1Shape);
        assertEquals(0, report.shapeDiscontinuities(),
            "Scoped physical fallback must not report false shape discontinuity with adjacent independent railway");
        assertEquals(0, report.expectedRunBreaks(),
            "Both independent railways must remain intact");
    }

    private static void placeRailWithBed(RoadGenerationResult result, BlockPos railPos, String roadId) {
        BlockPos bed = railPos.down();
        result.recordExpectedRoadSurface(new ExpectedRoadSurface(bed, "minecraft:stone", RoadSolidLayer.ROAD, roadId));
        result.placementRecords.put(bed, new BlockRecord(bed, "minecraft:air", "minecraft:stone"));
        result.placementLayers.put(bed, RoadSolidLayer.ROAD);
        result.placementRecords.put(railPos, new BlockRecord(railPos, "minecraft:air", "minecraft:rail"));
        result.placementLayers.put(railPos, RoadSolidLayer.MARKING);
    }

    // =========================================================================
    // PHB04: Digest Detects Authorization & Multi-Bridge-Deck Changes at Same Block Count
    // =========================================================================

    @Test
    void phb04DigestDetectsPermittedSurfaceOwnerAndMultiBridgeDeckChangesWithIdenticalBlockCount() {
        BlockPos pos = new BlockPos(5, 64, 5);
        RoadGenerationResult a = new RoadGenerationResult(0);
        RoadGenerationResult b = new RoadGenerationResult(0);
        for (RoadGenerationResult r : List.of(a, b)) {
            r.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:white_concrete"));
            r.placementLayers.put(pos, RoadSolidLayer.MARKING);
        }

        // Case 1: Only permittedSurfaceOwners differs (same placement count & block IDs)
        a.recordSurfaceOverlayAuthorization(new SurfaceOverlayAuthorization(
            pos, RoadSolidLayer.MARKING, "minecraft:white_concrete", "edge-1",
            RoadSolidLayer.ROAD, "edge-1", Set.of("edge-1")));
        b.recordSurfaceOverlayAuthorization(new SurfaceOverlayAuthorization(
            pos, RoadSolidLayer.MARKING, "minecraft:white_concrete", "edge-1",
            RoadSolidLayer.ROAD, "edge-1", Set.of("edge-1", "edge-2")));

        GenerationResultDigest da = GenerationResultDigest.capture(a);
        GenerationResultDigest db = GenerationResultDigest.capture(b);
        assertEquals(da.placementCount(), db.placementCount());
        assertNotEquals(da.sha256(), db.sha256(),
            "Digest must detect SurfaceOverlayAuthorization.permittedSurfaceOwners change");
        assertTrue(da.diff(db, 10).stream().anyMatch(s -> s.contains("surfaceOverlay")),
            "Diff must pinpoint surfaceOverlay change: " + da.diff(db, 10));

        // Case 2: Multiple bridge deck declarations at the SAME BlockPos
        RoadGenerationResult c = new RoadGenerationResult(0);
        RoadGenerationResult d = new RoadGenerationResult(0);
        c.expectedBridgeDeckSurfaces.add(new ExpectedRoadSurface(pos, "minecraft:stone", RoadSolidLayer.ROAD, "bridge-A"));
        d.expectedBridgeDeckSurfaces.add(new ExpectedRoadSurface(pos, "minecraft:stone", RoadSolidLayer.ROAD, "bridge-A"));
        d.expectedBridgeDeckSurfaces.add(new ExpectedRoadSurface(pos, "minecraft:stone", RoadSolidLayer.ROAD, "bridge-B"));
        GenerationResultDigest dc = GenerationResultDigest.capture(c);
        GenerationResultDigest dd = GenerationResultDigest.capture(d);
        assertNotEquals(dc.sha256(), dd.sha256(),
            "Digest must retain multiple expectedBridgeDeckSurfaces declarations at the same BlockPos");
        assertTrue(dc.diff(dd, 10).stream().anyMatch(s -> s.contains("expectedBridgeDeck")));
    }

    // =========================================================================
    // PGC01 Final Reinforcement: Fast-Path Hit Counter + Full EDITED Vertical Profile
    // =========================================================================

    @Test
    void pgc01FastPathHitCountAndEditedVerticalProfileMatchReferenceTwoPass() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        RoadGenerator gen = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        NetworkNodeElevationResolver resolver = gen.nodeElevationResolver();

        // 1) Multi-edge flat chain must record > 0 Pass 2 fast-path hits and match reference exactly
        RoadNetwork chain = new RoadNetwork();
        Road chainRoad = chain.createRoad("fast-hit-chain");
        RoadNode prev = chain.createNode(new Vec2d(0, 0));
        for (int i = 1; i <= 6; i++) {
            RoadNode next = chain.createNode(new Vec2d(i * 25.0, 0));
            chain.createEdge(prev.getId(), next.getId(), List.of(prev.getPosition(), next.getPosition()), chainRoad.getId());
            prev = next;
        }
        TerrainSampler flat = new FlatTerrainSampler(64);
        NetworkNodeElevationResult fastChain = resolver.resolveDetailed(chain, flat, null);
        int hits = resolver.lastPass2FastPathHits();
        NetworkNodeElevationResult refChain = resolver.resolveDetailedReferenceTwoPass(chain, flat, null);
        assertTrue(hits > 0, "Flat chain must hit Pass 2 fast path (hits=" + hits + ")");
        assertEquals(refChain.heights(), fastChain.heights());
        assertEquals(refChain.conflictNodeIds(), fastChain.conflictNodeIds());
        assertEquals(refChain.conflictSamples(), fastChain.conflictSamples());

        // 2) Full EDITED vertical alignment + undulating terrain
        RoadNetwork editedNet = new RoadNetwork();
        Road editedRoad = editedNet.createRoad("edited-va-road");
        RoadNode n0 = editedNet.createNode(new Vec2d(0, 0));
        RoadNode n1 = editedNet.createNode(new Vec2d(40, 0));
        RoadNode n2 = editedNet.createNode(new Vec2d(80, 0));
        editedNet.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), editedRoad.getId());
        editedNet.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), editedRoad.getId());
        List<PointOfVerticalIntersection> pvis = new ArrayList<>();
        pvis.add(new PointOfVerticalIntersection(0.0, 68.0));
        pvis.add(new PointOfVerticalIntersection(40.0, 71.0));
        pvis.add(new PointOfVerticalIntersection(80.0, 69.0));
        editedRoad.setVerticalAlignment(new RoadVerticalAlignment(pvis));
        editedRoad.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.EDITED);
        editedRoad.setVerticalMode(com.plot.plugin.road.vertical.RoadVerticalMode.MANUAL_PROFILE);
        editedRoad.setEditedGeometrySignature(
            com.plot.plugin.road.vertical.EditedProfileGeometry.signature(editedNet, editedRoad));

        TerrainSampler undulating = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64 + (int) Math.round(Math.sin(p.x * 0.09) * 5.0);
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= sampleSurfaceY(new Vec2d(wx, wz));
            }
        };
        NetworkNodeElevationResult fastEdited = resolver.resolveDetailed(editedNet, undulating, null);
        NetworkNodeElevationResult refEdited = resolver.resolveDetailedReferenceTwoPass(editedNet, undulating, null);
        assertEquals(refEdited.heights(), fastEdited.heights(), "EDITED VA heights must match reference");
        assertEquals(refEdited.conflictNodeIds(), fastEdited.conflictNodeIds());
        assertEquals(refEdited.conflictSamples(), fastEdited.conflictSamples());
        assertEquals(68, fastEdited.heights().get(n0.getId()));
        assertEquals(71, fastEdited.heights().get(n1.getId()));
        assertEquals(69, fastEdited.heights().get(n2.getId()));
    }
}
