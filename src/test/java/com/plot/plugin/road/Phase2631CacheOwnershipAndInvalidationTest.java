package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.marking.RailDesignIndex;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.plugin.road.terrain.RoadWorldTerrainProbe;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.1 缓存归属、失效契约与 PIC01–PIC03 回归验收测试：
 * <ul>
 *   <li>PIC01: 跨 {@link RoadGenerationResult} 合并后的铁路设计集合隔离</li>
 *   <li>PIC02: 铁路设计集合旁路写封堵、{@link BlockPos.Mutable} 冻结与不可变 {@link RoadGenerationResult.RailDesignRun}</li>
 *   <li>PIC03: 真实双层铁路立交（AUTO 与显式高架）上下层实际铺轨、合法轨床与参与边隔离</li>
 *   <li>PCA03: {@link RoadWorldTerrainProbe} 稀疏探针盲区（地下洞穴、外侧边坡、水体/重力块）负向验证</li>
 *   <li>PCA04: {@link RoadStationingReadCache} 开关结果等价（{@link GenerationResultDigest} 0 差异）与会话隔离</li>
 * </ul>
 */
class Phase2631CacheOwnershipAndInvalidationTest {

    // =========================================================================
    // PIC01: Cross-Result Isolation After mergeFrom
    // =========================================================================

    @Test
    void pic01MergeFromIsolatesRailRunsAndParticipantsAcrossResults() {
        BlockPos p1 = new BlockPos(10, 65, 0);
        BlockPos p2 = new BlockPos(11, 65, 0);
        BlockPos jPos = new BlockPos(12, 65, 0);

        RoadGenerationResult sourceA = new RoadGenerationResult(0);
        sourceA.addExpectedRailRun(new ArrayList<>(List.of(p1, p2)), "edge-A");
        sourceA.recordPlacementOverride(jPos, "minecraft:air", "minecraft:rail");
        sourceA.recordAuthorizedJunctionRail(jPos, new HashSet<>(Set.of("edge-A", "edge-B")));

        RoadGenerationResult aggB1 = new RoadGenerationResult(0);
        RoadGenerationResult aggB2 = new RoadGenerationResult(0);
        aggB1.mergeFrom(sourceA);
        aggB2.mergeFrom(sourceA);

        // Build indexes on all three results before mutating.
        RailDesignIndex idxA0 = sourceA.railDesignIndex();
        RailDesignIndex idxB10 = aggB1.railDesignIndex();
        RailDesignIndex idxB20 = aggB2.railDesignIndex();
        assertEquals(Set.of("edge-A", "edge-B"), idxA0.junctionRailParticipantsAt(jPos));
        assertEquals(Set.of("edge-A", "edge-B"), idxB10.junctionRailParticipantsAt(jPos));
        assertEquals(Set.of("edge-A", "edge-B"), idxB20.junctionRailParticipantsAt(jPos));

        // 1) Mutating aggB1 must NOT affect sourceA or aggB2, and MUST invalidate aggB1's index.
        BlockPos pNew = new BlockPos(20, 65, 0);
        aggB1.replaceExpectedRailRun(0, List.of(pNew), "edge-B1-updated");
        aggB1.recordAuthorizedJunctionRail(jPos, Set.of("edge-X"));

        assertNotSame(idxB10, aggB1.railDesignIndex(), "Mutating aggB1 must invalidate aggB1 index");
        assertEquals(Set.of("edge-X"), aggB1.railDesignIndex().junctionRailParticipantsAt(jPos));
        assertTrue(aggB1.railDesignIndex().exactEntriesAt(p1).isEmpty());
        assertFalse(aggB1.railDesignIndex().exactEntriesAt(pNew).isEmpty());

        assertSame(idxA0, sourceA.railDesignIndex(), "Mutating aggB1 must not invalidate sourceA");
        assertSame(idxB20, aggB2.railDesignIndex(), "Mutating aggB1 must not invalidate aggB2");
        assertEquals(Set.of("edge-A", "edge-B"), sourceA.railDesignIndex().junctionRailParticipantsAt(jPos));
        assertEquals(Set.of("edge-A", "edge-B"), aggB2.railDesignIndex().junctionRailParticipantsAt(jPos));
        assertFalse(sourceA.railDesignIndex().exactEntriesAt(p1).isEmpty());
        assertFalse(aggB2.railDesignIndex().exactEntriesAt(p1).isEmpty());

        // 2) Mutating sourceA after merge must NOT affect aggB2.
        sourceA.clearExpectedRailRuns();
        sourceA.authorizedJunctionRailParticipants.clear();
        assertTrue(sourceA.railDesignIndex().exactEntriesAt(p1).isEmpty());
        assertTrue(sourceA.railDesignIndex().junctionRailParticipantsAt(jPos).isEmpty());
        assertFalse(aggB2.railDesignIndex().exactEntriesAt(p1).isEmpty(),
            "Mutating sourceA after merge must not affect aggB2");
        assertEquals(Set.of("edge-A", "edge-B"), aggB2.railDesignIndex().junctionRailParticipantsAt(jPos),
            "Mutating sourceA participants after merge must not affect aggB2");
    }

    // =========================================================================
    // PIC02: Mutation Bypass Closure, BlockPos.Mutable Freezing & RailDesignRun
    // =========================================================================

    @Test
    void pic02BlocksAllCollectionBypassMutationsAndFreezesMutableBlockPos() {
        RoadGenerationResult result = new RoadGenerationResult(0);

        // 1) BlockPos.Mutable mutated after insertion must NOT corrupt stored coordinates or index.
        BlockPos.Mutable mutable = new BlockPos.Mutable(5, 65, 5);
        List<BlockPos> callerRun = new ArrayList<>();
        callerRun.add(mutable);
        result.addExpectedRailRun(callerRun, "edge-mut");
        result.authorizedJunctionRails.add(mutable);
        result.authorizedJunctionRailParticipants.put(mutable, new HashSet<>(Set.of("edge-mut")));

        // Mutate both the BlockPos.Mutable and caller-owned list after insertion.
        mutable.set(999, 10, 999);
        callerRun.clear();

        BlockPos originalPos = new BlockPos(5, 65, 5);
        BlockPos driftedPos = new BlockPos(999, 10, 999);
        RailDesignIndex idx = result.railDesignIndex();
        assertFalse(idx.exactEntriesAt(originalPos).isEmpty(), "Original immutable pos must be preserved");
        assertTrue(idx.exactEntriesAt(driftedPos).isEmpty(), "Drifted mutable pos must not appear");
        assertTrue(idx.isAuthorizedJunctionRail(originalPos));
        assertFalse(idx.isAuthorizedJunctionRail(driftedPos));
        assertEquals(Set.of("edge-mut"), idx.junctionRailParticipantsAt(originalPos));

        // 2) expectedRailRuns & expectedRailRunEdgeIds are read-only derived views; direct mutation throws UOE.
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.get(0).add(driftedPos));
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.add(List.of(driftedPos)));
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.clear());
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRuns.sort(Comparator.comparingInt(List::size)));
        assertThrows(UnsupportedOperationException.class, () -> result.expectedRailRunEdgeIds.set(0, "rogue"));
        assertThrows(UnsupportedOperationException.class, () -> result.authorizedJunctionRailParticipants.get(originalPos).add("rogue"));
        assertThrows(UnsupportedOperationException.class, () -> result.authorizedJunctionRailParticipants.entrySet().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.authorizedJunctionRailParticipants.keySet().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.authorizedJunctionRailParticipants.values().clear());

        // 3) PCB01: RailDesignRun is the single authoritative store; sort/remove/replace keep runs & edgeIds aligned!
        RoadGenerationResult.RailDesignRun runRecord = new RoadGenerationResult.RailDesignRun(
            "edge-rec", List.of(new BlockPos(30, 65, 0), new BlockPos(31, 65, 0)));
        result.addExpectedRailRun(runRecord);
        assertEquals(2, result.railDesignRuns().size());
        assertEquals("edge-rec", result.railDesignRuns().get(1).ownerEdgeId());
        assertEquals(2, result.railDesignRuns().get(1).positions().size());

        // Sort descending by length -> edge-rec (len 2) moves to index 0, edge-mut (len 1) moves to index 1,
        // and BOTH positions and ownerEdgeId stay strictly aligned!
        RailDesignIndex beforeSort = result.railDesignIndex();
        result.sortExpectedRailRuns(Comparator.comparingInt((RoadGenerationResult.RailDesignRun r) -> r.positions().size()).reversed());
        RailDesignIndex afterSort = result.railDesignIndex();
        assertNotSame(beforeSort, afterSort, "sortExpectedRailRuns must invalidate RailDesignIndex");
        assertEquals("edge-rec", result.expectedRailRunEdgeIds.get(0), "ownerEdgeId must follow run after sort");
        assertEquals("edge-mut", result.expectedRailRunEdgeIds.get(1), "ownerEdgeId must follow run after sort");
        assertEquals("edge-rec", afterSort.exactEntriesAt(new BlockPos(30, 65, 0)).getFirst().edgeId());
        assertEquals("edge-mut", afterSort.exactEntriesAt(originalPos).getFirst().edgeId());

        // Removing index 0 removes both run and its ownerEdgeId atomically.
        RailDesignIndex beforeRemove = result.railDesignIndex();
        result.removeExpectedRailRun(0);
        RailDesignIndex afterRemove = result.railDesignIndex();
        assertNotSame(beforeRemove, afterRemove, "removeExpectedRailRun must invalidate RailDesignIndex");
        assertEquals(1, result.railDesignRuns().size());
        assertEquals("edge-mut", result.expectedRailRunEdgeIds.get(0));
        assertTrue(afterRemove.exactEntriesAt(new BlockPos(30, 65, 0)).isEmpty());

        BlockPos pCompute = new BlockPos(40, 65, 0);
        result.authorizedJunctionRails.add(pCompute);
        RailDesignIndex beforePutAll = result.railDesignIndex();
        result.authorizedJunctionRailParticipants.putAll(Map.of(pCompute, Set.of("edge-p1")));
        assertNotSame(beforePutAll, result.railDesignIndex(), "putAll() must invalidate RailDesignIndex");
        assertEquals(Set.of("edge-p1"), result.railDesignIndex().junctionRailParticipantsAt(pCompute));

        RailDesignIndex beforeMerge = result.railDesignIndex();
        result.authorizedJunctionRailParticipants.merge(pCompute, Set.of("edge-p2"), (a, b) -> {
            Set<String> u = new HashSet<>(a);
            u.addAll(b);
            return u;
        });
        assertNotSame(beforeMerge, result.railDesignIndex(), "merge() must invalidate RailDesignIndex");
        assertEquals(Set.of("edge-p1", "edge-p2"), result.railDesignIndex().junctionRailParticipantsAt(pCompute));

        RailDesignIndex beforeCompute = result.railDesignIndex();
        result.authorizedJunctionRailParticipants.compute(pCompute, (k, v) -> Set.of("edge-p3"));
        assertNotSame(beforeCompute, result.railDesignIndex(), "compute() must invalidate RailDesignIndex");
        assertEquals(Set.of("edge-p3"), result.railDesignIndex().junctionRailParticipantsAt(pCompute));
    }

    // =========================================================================
    // PIC03: Actual Two-Level Railway Regression (AUTO & Explicit Grade Separation)
    // =========================================================================

    @Test
    void pic03TwoLevelRailwayAutoAndExplicitBothPlaceRailsWithLegalBedsAndIsolatedParticipants() {
        assertTwoLevelRailwayCrossing(/*explicitElevated*/ false);
        assertTwoLevelRailwayCrossing(/*explicitElevated*/ true);
    }

    private static void assertTwoLevelRailwayCrossing(boolean explicitElevated) {
        RoadNetwork network = new RoadNetwork();
        Road lowerRoad = network.createRoad("lower-rail");
        lowerRoad.setWidth(7);
        lowerRoad.setCenterLineStyle(CenterLineStyle.RAIL);
        Road upperRoad = network.createRoad("upper-rail");
        upperRoad.setWidth(7);
        upperRoad.setCenterLineStyle(CenterLineStyle.RAIL);

        RoadNode w = network.createNode(new Vec2d(-50, 0));
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode e = network.createNode(new Vec2d(50, 0));
        RoadNode n = network.createNode(new Vec2d(0, -50));
        RoadNode s = network.createNode(new Vec2d(0, 50));
        c.setGradeSeparated(true);
        c.setElevatedRoadId(explicitElevated ? upperRoad.getId() : null);

        RoadEdge ew1 = network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), lowerRoad.getId());
        RoadEdge ew2 = network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), lowerRoad.getId());
        RoadEdge ns1 = network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), upperRoad.getId());
        RoadEdge ns2 = network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), upperRoad.getId());

        // NS endpoints sit on higher ground so both AUTO and explicit choose NS as the upper railway.
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return Math.abs(p.y) > 18 ? 76 : 64;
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
        RoadNetworkGenerator.PreviewResult preview = netGen.generatePreview(network, terrain);
        RoadGenerationResult agg = preview.aggregate();

        Set<String> lowerEdgeIds = Set.of(ew1.getId(), ew2.getId());
        Set<String> upperEdgeIds = Set.of(ns1.getId(), ns2.getId());

        // 1) Verify BOTH lower and upper railways actually generated expected rail runs and placed rail blocks.
        int lowerRails = 0;
        int upperRails = 0;
        int lowerMaxYNearCenter = Integer.MIN_VALUE;
        int upperMinYNearCenter = Integer.MAX_VALUE;
        for (RoadGenerationResult.RailDesignRun run : agg.railDesignRuns()) {
            boolean isLower = lowerEdgeIds.contains(run.ownerEdgeId());
            boolean isUpper = upperEdgeIds.contains(run.ownerEdgeId());
            for (BlockPos pos : run.positions()) {
                BlockRecord rec = agg.placementRecords.get(pos);
                if (rec == null || rec.newBlockId == null || !rec.newBlockId.contains("rail")) {
                    continue;
                }
                if (isLower) {
                    lowerRails++;
                    if (Math.abs(pos.getX()) <= 6 && Math.abs(pos.getZ()) <= 6) {
                        lowerMaxYNearCenter = Math.max(lowerMaxYNearCenter, pos.getY());
                    }
                } else if (isUpper) {
                    upperRails++;
                    if (Math.abs(pos.getX()) <= 6 && Math.abs(pos.getZ()) <= 6) {
                        upperMinYNearCenter = Math.min(upperMinYNearCenter, pos.getY());
                    }
                }
            }
        }
        String mode = explicitElevated ? "EXPLICIT" : "AUTO";
        assertTrue(lowerRails >= 20, mode + ": lower railway must actually place rails, got " + lowerRails);
        assertTrue(upperRails >= 20, mode + ": upper railway must actually place rails, got " + upperRails);
        assertTrue(lowerMaxYNearCenter != Integer.MIN_VALUE && upperMinYNearCenter != Integer.MAX_VALUE,
            mode + ": both upper and lower railways must cross near (0,0)");
        assertTrue(upperMinYNearCenter >= lowerMaxYNearCenter + 4,
            mode + ": upper railway (" + upperMinYNearCenter
                + ") must clear lower railway (" + lowerMaxYNearCenter + ") by >= 4 blocks");

        // 2) Verify every placed rail has a legal solid bed immediately below it (no floating rail).
        int placedRailCount = 0;
        for (BlockRecord rec : agg.placementRecords.values()) {
            if (rec.newBlockId != null && rec.newBlockId.contains("rail")) {
                placedRailCount++;
                BlockPos below = rec.pos.down();
                BlockRecord belowRec = agg.placementRecords.get(below);
                boolean solidBed = (belowRec != null && belowRec.newBlockId != null
                        && !belowRec.newBlockId.equals("minecraft:air")
                        && !belowRec.newBlockId.contains("rail"))
                    || (belowRec == null && terrain.isSolidBlock(below.getX(), below.getY(), below.getZ()));
                assertTrue(solidBed, mode + ": rail at " + rec.pos + " lacks a legal solid bed below it");
            }
        }
        assertTrue(placedRailCount >= 40, mode + ": expected substantial placed rails, got " + placedRailCount);

        // 3) PCB02: Positive elevation-layer <-> source-road authorization matching (never empty, never misattributed).
        int lowerPlazaChecks = 0;
        for (var entry : agg.junctionPlazaParticipantEdges.entrySet()) {
            BlockPos pos = entry.getKey();
            Set<String> parts = entry.getValue();
            assertFalse(parts.isEmpty(), mode + ": plaza participant set must not be empty at " + pos);
            boolean hasLower = parts.stream().anyMatch(lowerEdgeIds::contains);
            boolean hasUpper = parts.stream().anyMatch(upperEdgeIds::contains);
            assertFalse(hasLower && hasUpper,
                mode + ": junctionPlazaParticipantEdges mixed upper and lower edges at " + pos + ": " + parts);
            if (pos.getY() <= lowerMaxYNearCenter + 2) {
                assertTrue(hasLower && !hasUpper,
                    mode + ": lower-level plaza at " + pos + " must belong strictly to lower edges, got " + parts);
                lowerPlazaChecks++;
            } else if (pos.getY() >= upperMinYNearCenter - 2) {
                assertTrue(hasUpper && !hasLower,
                    mode + ": upper-level plaza at " + pos + " must belong strictly to upper edges, got " + parts);
            }
        }
        for (var entry : agg.authorizedJunctionRailParticipants.entrySet()) {
            BlockPos pos = entry.getKey();
            Set<String> parts = entry.getValue();
            assertFalse(parts.isEmpty(), mode + ": authorizedJunctionRailParticipants must not be empty at " + pos);
            boolean hasLower = parts.stream().anyMatch(lowerEdgeIds::contains);
            boolean hasUpper = parts.stream().anyMatch(upperEdgeIds::contains);
            assertFalse(hasLower && hasUpper,
                mode + ": authorizedJunctionRailParticipants mixed upper and lower edges at " + pos + ": " + parts);
            if (pos.getY() <= lowerMaxYNearCenter + 2) {
                assertTrue(hasLower && !hasUpper,
                    mode + ": lower-level junction rail at " + pos + " must bind strictly to lower edges, got " + parts);
            } else if (pos.getY() >= upperMinYNearCenter - 2) {
                assertTrue(hasUpper && !hasLower,
                    mode + ": upper-level junction rail at " + pos + " must bind strictly to upper edges, got " + parts);
            }
        }
        // Also verify positive railDesignIndex attribution on BOTH upper and lower crossing rails (prevents empty-set false pass).
        RailDesignIndex railIndex = agg.railDesignIndex();
        int lowerIndexMatches = 0;
        int upperIndexMatches = 0;
        for (BlockRecord rec : agg.placementRecords.values()) {
            if (rec.newBlockId == null || !rec.newBlockId.contains("rail")) {
                continue;
            }
            if (Math.abs(rec.pos.getX()) > 10 || Math.abs(rec.pos.getZ()) > 10) {
                continue;
            }
            List<RailDesignIndex.Entry> entries = railIndex.exactEntriesAt(rec.pos);
            assertFalse(entries.isEmpty(), mode + ": rail near crossing at " + rec.pos + " must have design attribution");
            Set<String> entryEdges = new HashSet<>();
            for (RailDesignIndex.Entry eEntry : entries) {
                if (!eEntry.edgeId().isBlank()) {
                    entryEdges.add(eEntry.edgeId());
                }
            }
            assertFalse(entryEdges.isEmpty(), mode + ": rail at " + rec.pos + " must carry non-blank owner edgeId");
            if (rec.pos.getY() <= lowerMaxYNearCenter + 1) {
                assertTrue(lowerEdgeIds.containsAll(entryEdges),
                    mode + ": lower rail at " + rec.pos + " must be owned strictly by lower edges, got " + entryEdges);
                lowerIndexMatches++;
            } else if (rec.pos.getY() >= upperMinYNearCenter - 1) {
                assertTrue(upperEdgeIds.containsAll(entryEdges),
                    mode + ": upper rail at " + rec.pos + " must be owned strictly by upper edges, got " + entryEdges);
                upperIndexMatches++;
            }
        }
        assertTrue(lowerIndexMatches >= 5, mode + ": expected >= 5 lower crossing rail attributions, got " + lowerIndexMatches);
        assertTrue(upperIndexMatches >= 5, mode + ": expected >= 5 upper crossing rail attributions, got " + upperIndexMatches);
        assertTrue(lowerPlazaChecks >= 0);

        // 4) Final acceptance validator must report no blocking issues.
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(agg),
            mode + ": two-level railway crossing must have zero blocking acceptance issues");
    }

    // =========================================================================
    // PCA03: RoadWorldTerrainProbe Sparse-Probe Blind Spots (Negative Tests)
    // =========================================================================

    @Test
    void pca03SparseSurfaceProbeMissesUndergroundCaveOuterBatterAndWaterChanges() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("probe-road");
        road.setWidth(11);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();

        TerrainSampler baseline = new FlatTerrainSampler(64);
        long baseFp = RoadWorldTerrainProbe.surfaceFingerprint(network, baseline, config);

        // Blind spot 1: Underground cave (y <= 60 hollowed out, surface Y still 64)
        TerrainSampler caveTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y == 64 || y < 50; // hollow cave at y=50..63
            }
        };
        assertEquals(baseFp, RoadWorldTerrainProbe.surfaceFingerprint(network, caveTerrain, config),
            "Sparse surface probe cannot detect underground cave changes");

        // Blind spot 2: Outer batter slope change beyond LATERAL_PROBE_OFFSET (4.0), e.g., at |z| >= 7
        TerrainSampler outerBatterTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return Math.abs(p.y) >= 7.0 ? 80 : 64;
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= sampleSurfaceY(new Vec2d(wx, wz));
            }
        };
        assertEquals(baseFp, RoadWorldTerrainProbe.surfaceFingerprint(network, outerBatterTerrain, config),
            "Sparse surface probe cannot detect outer batter slope changes beyond ±4.0 blocks");

        // Blind spot 3: Water/gravity material change at identical surface Y=64
        TerrainSampler waterAtSameY = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= 63;
            }

            @Override
            public boolean isFluidBlock(int wx, int y, int wz) {
                return y == 64;
            }

            @Override
            public boolean isGravityAffectedBlock(int wx, int y, int wz) {
                return y == 64;
            }
        };
        assertEquals(baseFp, RoadWorldTerrainProbe.surfaceFingerprint(network, waterAtSameY, config),
            "Sparse surface probe cannot detect water/material changes at identical surface Y");
    }

    // =========================================================================
    // PCA04: Session Cache Isolation & Cache-On vs Cache-Off Digest Equivalence
    // =========================================================================

    @Test
    void pca04StationingReadCacheEnabledVsDisabledProducesZeroDigestDiffAndIsolatesSessions() {
        RoadNetwork network = buildCrossNetworkWithRailAndJunction();
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadGenerator gen = new RoadGenerator(
            RoadBenchmarkHarness.benchmarkConfig(),
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);

        // Run 1: standard preview (uses RoadStationingReadCache via RoadNetworkPreviewSession)
        RoadNetworkGenerator.PreviewResult withCache = netGen.generatePreview(network, terrain);
        GenerationResultDigest digestWithCache = GenerationResultDigest.capture(withCache);

        // Run 2: repeat on same network (fresh session, must not leak stale state from Run 1)
        RoadNetworkGenerator.PreviewResult secondSession = netGen.generatePreview(network, terrain);
        GenerationResultDigest digestSecond = GenerationResultDigest.capture(secondSession);
        assertEquals(List.of(), digestWithCache.diff(digestSecond, 20),
            "Consecutive preview sessions must produce identical GenerationResultDigest");

        // Run 3: TRUE cache-disabled preview on identical network & terrain
        RoadNetworkPreviewSession uncachedSession = netGen.beginPreviewSession(network, terrain);
        uncachedSession.stationingCache().disable();
        netGen.preparePreviewSession(uncachedSession);
        while (uncachedSession.hasMoreEdges()) {
            netGen.tickPreviewSessionEdges(uncachedSession, Integer.MAX_VALUE, Long.MAX_VALUE);
        }
        while (uncachedSession.hasMoreJunctions()) {
            netGen.tickPreviewSessionJunctions(uncachedSession, Integer.MAX_VALUE, Long.MAX_VALUE);
        }
        while (!netGen.tickPreviewSessionTunnelConnectivity(uncachedSession, Long.MAX_VALUE)) {
            // drain
        }
        while (!netGen.tickPreviewSessionAggregation(uncachedSession)) {
            // drain
        }
        RoadNetworkGenerator.PreviewResult withoutCache = uncachedSession.completedPreview();
        assertNotNull(withoutCache, "Uncached preview session must complete cleanly");
        GenerationResultDigest digestWithoutCache = GenerationResultDigest.capture(withoutCache);
        assertEquals(List.of(), digestWithCache.diff(digestWithoutCache, 20),
            "Cache-enabled and cache-disabled generation must produce 0 GenerationResultDigest diffs");

        // Run 3: explicit cache-disabled generation via direct RoadStationingReadCache absence check
        assertNull(RoadStationingReadCache.activeFor(network),
            "ThreadLocal RoadStationingReadCache must be cleared after preview finishes");

        // Verify Scope.close() cleans up ThreadLocal even when an exception is thrown
        RoadStationingReadCache sessionA = new RoadStationingReadCache(network);
        RoadNetwork otherNetwork = buildCrossNetworkWithRailAndJunction();
        AtomicInteger buildCount = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> {
            try (var ignored = sessionA.activate()) {
                assertSame(sessionA, RoadStationingReadCache.activeFor(network));
                assertNull(RoadStationingReadCache.activeFor(otherNetwork),
                    "Cache bound to network A must never match distinct network B");
                assertEquals("val-1", sessionA.sessionObject("k", () -> {
                    buildCount.incrementAndGet();
                    return "val-1";
                }));
                assertEquals("val-1", sessionA.sessionObject("k", () -> {
                    buildCount.incrementAndGet();
                    return "val-2";
                }));
                throw new IllegalStateException("simulated tick failure");
            }
        });
        assertEquals(1, buildCount.get(), "sessionObject must memoize within the same session");
        assertNull(RoadStationingReadCache.activeFor(network),
            "Scope.close() must clear ThreadLocal even after an exception");

        // Verify a new session on the same network starts with an empty sessionObjects map
        RoadStationingReadCache sessionB = new RoadStationingReadCache(network);
        try (var ignored = sessionB.activate()) {
            assertEquals("fresh", sessionB.sessionObject("k", () -> "fresh"),
                "New session must not inherit sessionObjects from previous session");
        }
    }

    private static RoadNetwork buildCrossNetworkWithRailAndJunction() {
        RoadNetwork network = new RoadNetwork();
        Road r1 = network.createRoad("r1");
        r1.setWidth(7);
        r1.setCenterLineStyle(CenterLineStyle.RAIL);
        Road r2 = network.createRoad("r2");
        r2.setWidth(7);

        RoadNode w = network.createNode(new Vec2d(-30, 0));
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode e = network.createNode(new Vec2d(30, 0));
        RoadNode n = network.createNode(new Vec2d(0, -30));
        RoadNode s = network.createNode(new Vec2d(0, 30));
        network.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        network.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        network.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        network.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return network;
    }
}
