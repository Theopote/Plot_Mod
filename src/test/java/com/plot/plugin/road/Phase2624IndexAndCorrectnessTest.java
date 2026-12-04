package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.JunctionSeamReconciliationPass;
import com.plot.plugin.road.pipeline.corridor.RoadSurfacePlacementPass;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.pipeline.profile.NetworkNodeElevationResolver;
import com.plot.plugin.road.pipeline.profile.NetworkNodeElevationResult;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.2.4 铁路授权索引、路径投影索引与 PGC01–PGC04 正确性回归测试。
 */
class Phase2624IndexAndCorrectnessTest {

    // =========================================================================
    // PHA01 & PHA02: Unified RailDesignIndex & Railway Authorization Guards
    // =========================================================================

    @Test
    void pha02BlankOwnerDoesNotBypassOwnedTunnelCavity() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(10, 65, 0);
        result.edgeId = "tunnel-owner-A";
        result.recordExpectedTunnelCavity(pos);
        // Explicitly register an unattributed rail run (blank edgeId).
        result.addExpectedRailRun(List.of(pos), "");

        assertFalse(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(result, pos),
            "Blank rail ownerId must NEVER automatically supersede an owned tunnel cavity");
    }

    @Test
    void pha02MultiOwnerTunnelCavityNotSilentlyExemptedBySingleOwnerRail() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(12, 65, 0);
        result.edgeId = "tunnel-A";
        result.recordExpectedTunnelCavity(pos);
        result.edgeId = "tunnel-B";
        result.recordExpectedTunnelCavity(pos);

        // Rail belongs only to tunnel-A; tunnel-B is unrelated.
        result.addExpectedRailRun(List.of(pos), "tunnel-A");

        assertFalse(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(result, pos),
            "Multi-owner tunnel cavity must not be exempted when an unrelated owner remains unauthorized");
    }

    @Test
    void pha02StaleJunctionRailAuthorizationRejectedWhenOverwritten() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(20, 65, 0);
        result.edgeId = "edge-A";
        result.recordExpectedTunnelCavity(pos);
        result.recordAuthorizedJunctionRail(pos, Set.of("edge-A"));

        // Winning record is a valid rail -> authorized.
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:rail"));
        result.placementLayers.put(pos, RoadSolidLayer.MARKING);
        assertTrue(TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(result, pos));
        assertTrue(JunctionSeamReconciliationPass.isAuthorizedRailAt(result, pos));

        // Winning record overwritten by non-rail stone -> stale authorization must be rejected.
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:stone"));
        result.placementLayers.put(pos, RoadSolidLayer.ROAD);
        assertFalse(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(result, pos),
            "Stale junction rail authorization must be rejected when winning record is not a rail");
        assertFalse(
            JunctionSeamReconciliationPass.isAuthorizedRailAt(result, pos),
            "Seam pass must reject stale junction rail authorization when winning record is not a rail");
    }

    @Test
    void pha02CrossRoadYShiftBorrowRejectedWhileLegitimateBedRemapAccepted() {
        // 1) Cross-road Y+1 borrow must be rejected.
        RoadGenerationResult cross = new RoadGenerationResult(0);
        BlockPos designRailA = new BlockPos(30, 65, 0);
        BlockPos shiftedPosB = new BlockPos(30, 66, 0);
        cross.recordExpectedRoadSurface(
            new ExpectedRoadSurface(shiftedPosB.down(), "minecraft:stone", RoadSolidLayer.ROAD, "road-B"));
        cross.placementRecords.put(
            shiftedPosB.down(), new BlockRecord(shiftedPosB.down(), "minecraft:air", "minecraft:stone"));
        cross.placementLayers.put(shiftedPosB.down(), RoadSolidLayer.ROAD);
        cross.addExpectedRailRun(List.of(designRailA), "road-A");

        assertFalse(
            JunctionSeamReconciliationPass.isAuthorizedRailAt(cross, shiftedPosB),
            "Road A's rail design must not Y+1-borrow Road B's carriageway bed");
        cross.edgeId = "road-A";
        cross.recordExpectedTunnelCavity(shiftedPosB);
        assertFalse(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(cross, shiftedPosB),
            "Tunnel cavity must not accept cross-road Y+1 rail borrow");

        // 2) Legitimate same-road Y+1 bed remap (design bed absent, actual bed at Y=65 owned by road-A) passes.
        RoadGenerationResult legit = new RoadGenerationResult(0);
        legit.recordExpectedRoadSurface(
            new ExpectedRoadSurface(shiftedPosB.down(), "minecraft:stone", RoadSolidLayer.ROAD, "road-A"));
        legit.placementRecords.put(
            shiftedPosB.down(), new BlockRecord(shiftedPosB.down(), "minecraft:air", "minecraft:stone"));
        legit.placementLayers.put(shiftedPosB.down(), RoadSolidLayer.ROAD);
        legit.addExpectedRailRun(List.of(designRailA), "road-A");
        legit.edgeId = "road-A";
        legit.recordExpectedTunnelCavity(shiftedPosB);

        assertTrue(
            JunctionSeamReconciliationPass.isAuthorizedRailAt(legit, shiftedPosB),
            "Legitimate same-road Y+1 bed remap must be authorized in seam pass");
        assertTrue(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(legit, shiftedPosB),
            "Legitimate same-road Y+1 bed remap must be authorized in tunnel cavity");
    }

    // =========================================================================
    // PHA03: PathProjectionIndex Equivalence with Linear Reference
    // =========================================================================

    @Test
    void pha03IndexedProjectionMatchesLinearReferenceAcrossTopologiesAndEdgeCases() {
        // Edge cases: empty, null, zero-length segments
        List<PathSegment> degenerate = new ArrayList<>();
        degenerate.add(null);
        degenerate.add(new PathSegment(new Vec2d(0, 0), new Vec2d(0, 0)));
        degenerate.add(new PathSegment(new Vec2d(0, 0), new Vec2d(10, 0)));
        degenerate.add(new PathSegment(new Vec2d(10, 0), new Vec2d(10, 0)));
        degenerate.add(new PathSegment(new Vec2d(10, 0), new Vec2d(20, 0)));
        assertProjectionEquivalence("degenerate", degenerate, List.of(0.5, 1.0, 2.5));
        assertProjectionEquivalence("empty", List.of(), List.of(1.0));

        // U-turn (self-approaching parallel legs separated by 4 units)
        List<PathSegment> uTurn = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            uTurn.add(new PathSegment(new Vec2d(i * 2.0, 0.0), new Vec2d((i + 1) * 2.0, 0.0)));
        }
        uTurn.add(new PathSegment(new Vec2d(120.0, 0.0), new Vec2d(120.0, 4.0)));
        for (int i = 60; i > 0; i--) {
            uTurn.add(new PathSegment(new Vec2d(i * 2.0, 4.0), new Vec2d((i - 1) * 2.0, 4.0)));
        }
        assertProjectionEquivalence("u-turn", uTurn, List.of(0.5, 1.0, 2.0));

        // S-curve + reversed storage
        List<PathSegment> sCurve = new ArrayList<>();
        Vec2d prev = new Vec2d(0, 0);
        for (int i = 1; i <= 120; i++) {
            double x = i * 1.5;
            double y = Math.sin(i * 0.12) * 18.0;
            Vec2d next = new Vec2d(x, y);
            sCurve.add(new PathSegment(prev, next));
            prev = next;
        }
        assertProjectionEquivalence("s-curve-forward", sCurve, List.of(0.5, 1.0, 2.5));
        List<PathSegment> sCurveRev = new ArrayList<>(sCurve.size());
        for (int i = sCurve.size() - 1; i >= 0; i--) {
            PathSegment s = sCurve.get(i);
            sCurveRev.add(new PathSegment(s.end, s.start));
        }
        assertProjectionEquivalence("s-curve-reverse", sCurveRev, List.of(1.0, 2.5));

        // Closed LOOP polygon
        List<PathSegment> loop = new ArrayList<>();
        int sides = 48;
        for (int i = 0; i < sides; i++) {
            double a0 = 2.0 * Math.PI * i / sides;
            double a1 = 2.0 * Math.PI * ((i + 1) % sides) / sides;
            loop.add(new PathSegment(
                new Vec2d(Math.cos(a0) * 40.0, Math.sin(a0) * 40.0),
                new Vec2d(Math.cos(a1) * 40.0, Math.sin(a1) * 40.0)));
        }
        assertProjectionEquivalence("loop", loop, List.of(0.5, 1.0, 2.0));
    }

    @Test
    void pha03VariableCrossSectionStepAndSmoothWithLocalRailOffProducesValidEquivalence() {
        for (VariableCrossSectionTransitionMode mode :
                List.of(VariableCrossSectionTransitionMode.STEP, VariableCrossSectionTransitionMode.SMOOTH)) {
            RoadNetwork network = new RoadNetwork();
            Road road = network.createRoad("rail-var-" + mode.name());
            road.setWidth(7);
            road.setCenterLineStyle(CenterLineStyle.RAIL);
            RoadNode n0 = network.createNode(new Vec2d(0, 0));
            RoadNode n1 = network.createNode(new Vec2d(60, 0));
            RoadNode n2 = network.createNode(new Vec2d(60, 20));
            RoadNode n3 = network.createNode(new Vec2d(0, 20));
            network.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
            network.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());
            network.createEdge(n2.getId(), n3.getId(), List.of(n2.getPosition(), n3.getPosition()), road.getId());

            RoadSystemConfig railCfg = RoadBenchmarkHarness.benchmarkConfig();
            railCfg.setRoadWidth(7);
            railCfg.setCenterLineStyle(CenterLineStyle.RAIL);
            RoadCrossSection railSection = RoadCrossSection.fromConfig(railCfg);
            RoadSystemConfig noneCfg = RoadBenchmarkHarness.benchmarkConfig();
            noneCfg.setRoadWidth(7);
            noneCfg.setCenterLineStyle(CenterLineStyle.NONE);
            RoadCrossSection noneSection = RoadCrossSection.fromConfig(noneCfg);
            road.setVariableCrossSections(new RoadVariableCrossSections(
                List.of(
                    new StationCrossSection(0.0, railSection),
                    new StationCrossSection(50.0, noneSection)),
                mode));

            RoadGenerator gen = new RoadGenerator(
                RoadBenchmarkHarness.benchmarkConfig(),
                IdentityCoordinateService.INSTANCE,
                BlockProjectionHandler.getInstance());
            RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
            var preview = netGen.generatePreview(network, new FlatTerrainSampler(64));
            assertTrue(preview.aggregate().railBlockCount > 0, mode + " must place rails on active leg");
            assertEquals(0, preview.aggregate().railExpectedRunBreakCount, mode + " expected runs must stay intact");
        }
    }

    private static void assertProjectionEquivalence(
            String label, List<PathSegment> segments, List<Double> scales) {
        var index = RoadMarkingGenerator.buildProjectionIndex(segments);
        double totalLen = 0.0;
        for (PathSegment s : segments) {
            if (s != null && s.start != null && s.end != null) {
                totalLen += s.end.subtract(s.start).length();
            }
        }
        Random rng = new Random(2624L + label.hashCode());
        for (double scale : scales) {
            double[] hints = {
                Double.NaN,
                -5.0,
                0.0,
                totalLen * 0.25,
                totalLen * 0.5,
                totalLen * 0.75,
                totalLen,
                totalLen + 50.0
            };
            for (double hint : hints) {
                for (int q = 0; q < 15; q++) {
                    Vec2d pt = new Vec2d(rng.nextDouble() * 140.0 - 10.0, rng.nextDouble() * 60.0 - 30.0);
                    double linear = RoadMarkingGenerator.projectOntoSegmentsLocal(pt, segments, hint, scale);
                    double indexed = RoadMarkingGenerator.projectOntoSegmentsLocal(pt, index, hint, scale);
                    if (Double.isNaN(linear)) {
                        assertTrue(Double.isNaN(indexed),
                            label + " scale=" + scale + " hint=" + hint + " expected NaN but got " + indexed);
                    } else {
                        assertEquals(linear, indexed, 1e-12,
                            label + " scale=" + scale + " hint=" + hint + " pt=" + pt);
                    }
                }
            }
        }
    }

    // =========================================================================
    // PGC01: Pass1EdgeMemo Fast-Path vs Original Two-Pass Reference Solve
    // =========================================================================

    @Test
    void pgc01FastPathMatchesOriginalTwoPassAcrossAllTerrainAndTopologyScenarios() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        RoadGenerator gen = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        NetworkNodeElevationResolver resolver = gen.nodeElevationResolver();

        // 1) Flat network
        assertResolverMatchesReference("flat", resolver, buildChainNetwork(5, 30.0), new FlatTerrainSampler(64));

        // 2) Undulating terrain
        TerrainSampler undulating = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64 + (int) Math.round(Math.sin(p.x * 0.08) * 6.0 + Math.cos(p.y * 0.07) * 4.0);
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= sampleSurfaceY(new Vec2d(wx, wz));
            }
        };
        assertResolverMatchesReference("undulating", resolver, buildChainNetwork(6, 25.0), undulating);

        // 3) River / water crossing
        TerrainSampler river = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return (p.x >= 35 && p.x <= 55) ? 58 : 66;
            }

            @Override
            public OptionalInt findExposedWaterSurface(Vec2d p) {
                return (p.x >= 35 && p.x <= 55) ? OptionalInt.of(63) : OptionalInt.empty();
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= sampleSurfaceY(new Vec2d(wx, wz));
            }
        };
        assertResolverMatchesReference("river", resolver, buildChainNetwork(4, 30.0), river);

        // 4) Equal endpoints + undulating middle (STRICT_MANUAL trigger)
        RoadNetwork equalEnds = buildChainNetwork(2, 50.0);
        List<RoadNode> eqNodes = new ArrayList<>(equalEnds.getNodes().values());
        eqNodes.getFirst().setManualElevation(66.0, ManualElevationOrigin.USER);
        eqNodes.getLast().setManualElevation(66.0, ManualElevationOrigin.USER);
        assertResolverMatchesReference("equal-endpoints-undulating", resolver, equalEnds, undulating);

        // 5) AUTO grade separation
        RoadNetwork autoGs = buildCrossNetwork(false);
        assertResolverMatchesReference("auto-grade-sep", resolver, autoGs, undulating);

        // 6) STACK grade separation (verifies isStackGradeSeparated exclusion)
        RoadNetwork stackGs = buildCrossNetwork(true);
        assertResolverMatchesReference("stack-grade-sep", resolver, stackGs, undulating);

        // 7) Short steep infeasible edge
        RoadNetwork steep = new RoadNetwork();
        Road steepRoad = steep.createRoad("steep");
        RoadNode sn0 = steep.createNode(new Vec2d(0, 0));
        RoadNode sn1 = steep.createNode(new Vec2d(10, 0));
        sn0.setManualElevation(64.0, ManualElevationOrigin.USER);
        sn1.setManualElevation(84.0, ManualElevationOrigin.USER);
        steep.createEdge(sn0.getId(), sn1.getId(), List.of(sn0.getPosition(), sn1.getPosition()), steepRoad.getId());
        assertResolverMatchesReference("short-steep", resolver, steep, new FlatTerrainSampler(64));
    }

    private static void assertResolverMatchesReference(
            String label,
            NetworkNodeElevationResolver resolver,
            RoadNetwork network,
            TerrainSampler terrain) {
        NetworkNodeElevationResult fast = resolver.resolveDetailed(network, terrain, null);
        NetworkNodeElevationResult ref = resolver.resolveDetailedReferenceTwoPass(network, terrain, null);
        assertTrue(fast.heights().size() >= 2, label + ": must resolve node heights");
        assertEquals(ref.heights(), fast.heights(), label + ": node heights mismatch");
        assertEquals(ref.conflictNodeIds(), fast.conflictNodeIds(), label + ": hardConflicts mismatch");
        assertEquals(ref.conflictSamples(), fast.conflictSamples(), label + ": hardConflictSamples mismatch");
    }

    private static RoadNetwork buildChainNetwork(int edgeCount, double spacing) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("chain");
        road.setWidth(5);
        RoadNode prev = network.createNode(new Vec2d(0, 0));
        for (int i = 1; i <= edgeCount; i++) {
            RoadNode next = network.createNode(new Vec2d(i * spacing, 0));
            network.createEdge(prev.getId(), next.getId(), List.of(prev.getPosition(), next.getPosition()), road.getId());
            prev = next;
        }
        return network;
    }

    private static RoadNetwork buildCrossNetwork(boolean stack) {
        RoadNetwork network = new RoadNetwork();
        Road r1 = network.createRoad("ew");
        Road r2 = network.createRoad("ns");
        RoadNode w = network.createNode(new Vec2d(-40, 0));
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode e = network.createNode(new Vec2d(40, 0));
        RoadNode n = network.createNode(new Vec2d(0, -40));
        RoadNode s = network.createNode(new Vec2d(0, 40));
        RoadEdge ew1 = network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        RoadEdge ew2 = network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        RoadEdge ns1 = network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        RoadEdge ns2 = network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        if (stack) {
            c.setStackGradeSeparated(true);
            c.addStackLowerEdgeId(ew1.getId());
            c.addStackLowerEdgeId(ew2.getId());
            c.addStackUpperEdgeId(ns1.getId());
            c.addStackUpperEdgeId(ns2.getId());
        } else {
            c.setGradeSeparated(true);
            c.setElevatedRoadId(r2.getId());
        }
        return network;
    }

    // =========================================================================
    // PGC02: Multi-layer Pavement Index & Deck Support Material Order-Independence
    // =========================================================================

    @Test
    void pgc02ClearIntrudingFillDeckSupportMaterialIsOrderIndependentFor2And3Layers() {
        RoadGenerationResult forward = buildStackedDeckFixture(false);
        RoadGenerationResult reversed = buildStackedDeckFixture(true);

        RoadSurfacePlacementPass.clearIntrudingFill(forward);
        RoadSurfacePlacementPass.clearIntrudingFill(reversed);

        GenerationResultDigest d1 = GenerationResultDigest.capture(forward);
        GenerationResultDigest d2 = GenerationResultDigest.capture(reversed);
        assertEquals(
            List.of(),
            d1.diff(d2, 20),
            "2-layer & 3-layer deck support sealing must be invariant to column insertion/traversal order");
    }

    private static RoadGenerationResult buildStackedDeckFixture(boolean reverseOrder) {
        RoadGenerationResult r = new RoadGenerationResult(0);
        // Existing bridge supports at x=0 (stone_bricks) and x=6 (deepslate_bricks) on both Y=71 and Y=79
        putBlock(r, new BlockPos(0, 71, 0), "minecraft:stone_bricks", RoadSolidLayer.BRIDGE);
        putBlock(r, new BlockPos(6, 71, 0), "minecraft:deepslate_bricks", RoadSolidLayer.BRIDGE);
        putBlock(r, new BlockPos(0, 79, 0), "minecraft:prismarine_bricks", RoadSolidLayer.BRIDGE);
        putBlock(r, new BlockPos(6, 79, 0), "minecraft:polished_blackstone_bricks", RoadSolidLayer.BRIDGE);

        List<Integer> xs = new ArrayList<>();
        for (int x = 1; x <= 5; x++) {
            xs.add(x);
        }
        if (reverseOrder) {
            Collections.reverse(xs);
        }
        for (int x : xs) {
            // 3-layer stack: lower road at Y=64, middle deck at Y=72 (missing support at Y=71), upper deck at Y=80 (missing support at Y=79)
            putBlock(r, new BlockPos(x, 64, 0), "minecraft:gray_concrete", RoadSolidLayer.ROAD);
            putBlock(r, new BlockPos(x, 72, 0), "minecraft:gray_concrete", RoadSolidLayer.ROAD);
            putBlock(r, new BlockPos(x, 80, 0), "minecraft:gray_concrete", RoadSolidLayer.ROAD);
            // Intruding subgrade fill in shafts
            putBlock(r, new BlockPos(x, 66, 0), "minecraft:dirt", RoadSolidLayer.SUBGRADE);
            putBlock(r, new BlockPos(x, 75, 0), "minecraft:dirt", RoadSolidLayer.SUBGRADE);
            r.openRoadClearanceTops.put(new BlockPos(x, 64, 0), 70);
        }
        return r;
    }

    private static void putBlock(RoadGenerationResult r, BlockPos pos, String blockId, RoadSolidLayer layer) {
        r.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", blockId));
        r.placementLayers.put(pos, layer);
        r.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.STRUCTURAL);
    }

    // =========================================================================
    // PGC03: Extended GenerationResultDigest & Cross-SHA Canonical File Diff
    // =========================================================================

    @Test
    void pgc03DigestCapturesPreviewMetadataAndSupportsCanonicalFileComparison(@TempDir Path tempDir) throws Exception {
        RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById("G01");
        RoadNetwork fixedNetwork = spec.networkSupplier().get();
        RoadGenerator gen = new RoadGenerator(
            spec.config(), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);

        RoadNetworkGenerator.PreviewResult p1 = netGen.generatePreview(fixedNetwork, spec.terrain());
        RoadNetworkGenerator.PreviewResult p2 = netGen.generatePreview(fixedNetwork, spec.terrain());

        GenerationResultDigest d1 = GenerationResultDigest.capture(p1);
        GenerationResultDigest d2 = GenerationResultDigest.capture(p2);

        assertEquals(d1.sha256(), d2.sha256(), "Preview digest must be deterministic");
        assertEquals(List.of(), d1.diff(d2, 20));
        assertTrue(d1.nodeElevationCount() > 0, "Digest must capture node elevations");
        assertTrue(d1.edgeProfileCount() > 0, "Digest must capture per-edge profiles");

        Path f1 = tempDir.resolve("before.digest.txt");
        Path f2 = tempDir.resolve("after.digest.txt");
        d1.writeToFile(f1);
        d2.writeToFile(f2);
        assertEquals(List.of(), GenerationResultDigest.diffCanonicalFiles(f1, f2, 20));

        // Mutate one openRoadClearanceTops entry and confirm canonical file diff pinpoints it.
        p2.aggregate().openRoadClearanceTops.put(new BlockPos(999, 64, 999), 70);
        GenerationResultDigest mutated = GenerationResultDigest.capture(p2);
        Path fMut = tempDir.resolve("mutated.digest.txt");
        mutated.writeToFile(fMut);
        List<String> diffs = GenerationResultDigest.diffCanonicalFiles(f1, fMut, 10);
        assertFalse(diffs.isEmpty());
        assertTrue(diffs.stream().anyMatch(s -> s.contains("OC|(999,64,999)")));
    }

    // =========================================================================
    // PGC04: Production Junction Marking Order-Swap Regression
    // =========================================================================

    @Test
    void pgc04ProductionJunctionMarkingsAreInvariantToRoadCreationOrder() {
        RoadNetwork orderAB = buildMarkedCrossJunction(false);
        RoadNetwork orderBA = buildMarkedCrossJunction(true);

        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        RoadGenerator gen = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        TerrainSampler terrain = new FlatTerrainSampler(64);

        RoadGenerationResult resAB = netGen.generatePreview(orderAB, terrain).aggregate();
        RoadGenerationResult resBA = netGen.generatePreview(orderBA, terrain).aggregate();

        assertTrue(resAB.placementRecords.size() > 200, "Production junction must generate substantial placements");
        // Both orders must place identical final blocks and layers at every coordinate.
        assertEquals(
            resAB.placementRecords.keySet(),
            resBA.placementRecords.keySet(),
            "Production junction placement coordinates must be invariant to road creation order");
        for (var e : resAB.placementRecords.entrySet()) {
            BlockPos pos = e.getKey();
            assertEquals(
                e.getValue().newBlockId,
                resBA.placementRecords.get(pos).newBlockId,
                "Block material mismatch at " + pos + " when road creation order is swapped");
            assertEquals(
                resAB.placementLayers.get(pos),
                resBA.placementLayers.get(pos),
                "Layer mismatch at " + pos + " when road creation order is swapped");
        }
    }

    private static RoadNetwork buildMarkedCrossJunction(boolean reverseRoads) {
        RoadNetwork network = new RoadNetwork();
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode w = network.createNode(new Vec2d(-30, 0));
        RoadNode e = network.createNode(new Vec2d(30, 0));
        RoadNode n = network.createNode(new Vec2d(0, -30));
        RoadNode s = network.createNode(new Vec2d(0, 30));
        c.setCornerRadius(4.0);

        if (!reverseRoads) {
            Road ew = network.createRoad("EW");
            ew.setWidth(7);
            ew.setSidewalkWidth(2);
            ew.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
            Road ns = network.createRoad("NS");
            ns.setWidth(7);
            ns.setSidewalkWidth(2);
            ns.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
            network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), ew.getId());
            network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), ew.getId());
            network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), ns.getId());
            network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), ns.getId());
        } else {
            Road ns = network.createRoad("NS");
            ns.setWidth(7);
            ns.setSidewalkWidth(2);
            ns.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
            Road ew = network.createRoad("EW");
            ew.setWidth(7);
            ew.setSidewalkWidth(2);
            ew.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
            network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), ns.getId());
            network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), ns.getId());
            network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), ew.getId());
            network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), ew.getId());
        }
        return network;
    }
}
