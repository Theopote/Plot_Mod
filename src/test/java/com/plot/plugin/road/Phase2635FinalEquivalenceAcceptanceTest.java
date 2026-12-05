package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.api.world.ICoordinateService;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.tunnel.TunnelLightMount;
import com.plot.plugin.road.tunnel.TunnelLightingMode;
import com.plot.plugin.road.tunnel.TunnelShape;
import com.plot.plugin.road.tunnel.TunnelStyle;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.5 增量与全量生成最终等价性验收测试（MCB04–MCB05, IEA01–IEA05）：
 * <ul>
 *   <li>MCB04: 超过 64 个采样点的长曲线 + 大圆角 + 非单位坐标投影，验证无静默截断</li>
 *   <li>MCB05: 会话中途 clear() 拦截过期旧会话写回缓存</li>
 *   <li>IEA02: 七种隧道洞型（含重力方块、嵌入式/突出式灯具）与全套 C/M/F/G02 复杂混合场景 0 差异</li>
 *   <li>IEA03: 固定随机种子 50 轮连续编辑序列，每步增量 vs 禁用缓存完整冷生成 0 差异且验证真实缓存命中</li>
 *   <li>IEA04: 禁用/默认/极小预算/超重拒绝/强制淘汰/清空重填/地形世代与世界会话变化全矩阵 0 差异</li>
 *   <li>IEA05: 真实/未验证地形采样器 fail-closed 不命中缓存但完整生成与验收门禁完全正常</li>
 * </ul>
 */
class Phase2635FinalEquivalenceAcceptanceTest {

    private static final String[] MATERIALS = {
        "minecraft:stone",
        "minecraft:deepslate_bricks",
        "minecraft:smooth_stone",
        "minecraft:polished_andesite",
        "minecraft:cobblestone"
    };

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    // =========================================================================
    // MCB04: >64 centerline points + large corner radius + non-unit coordinate projection
    // =========================================================================

    @Test
    void mcb04Over64PointsWithLargeCornerRadiusAndNonUnitProjectionNeverTruncates() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setPathSampleDistance(0.35);
        TerrainSampler flat = new FlatTerrainSampler(64);
        // Non-unit 2.0x coordinate projection
        ICoordinateService scaledCoords = com.plot.api.world.SnapshotCoordinateService.uniformScale(2.0);

        RoadNetwork net = new RoadNetwork();
        Road hRoad = net.createRoad("h-road");
        Road vRoad = net.createRoad("v-road");
        RoadNode center = net.createNode(new Vec2d(0, 0));
        center.setCornerRadius(12.0);
        RoadNode w = net.createNode(new Vec2d(-25, 0));
        RoadNode e = net.createNode(new Vec2d(25, 0));
        RoadNode s = net.createNode(new Vec2d(0, -25));
        RoadNode n = net.createNode(new Vec2d(0, 35));

        net.createEdge(w.getId(), center.getId(), List.of(w.getPosition(), center.getPosition()), hRoad.getId());
        net.createEdge(center.getId(), e.getId(), List.of(center.getPosition(), e.getPosition()), hRoad.getId());
        net.createEdge(s.getId(), center.getId(), List.of(s.getPosition(), center.getPosition()), vRoad.getId());

        // 100 points spaced at 0.35 canvas units -> first 64 points only reach 22.05 < coverDist (~26.5)!
        List<Vec2d> northPts = new ArrayList<>();
        for (int i = 0; i <= 100; i++) {
            northPts.add(new Vec2d(0.0, i * 0.35));
        }
        RoadEdge northEdge = net.createEdge(center.getId(), n.getId(), northPts, vRoad.getId());

        RoadNetworkGenerator incGen = new RoadNetworkGenerator(new RoadGenerator(
            config, scaledCoords, BlockProjectionHandler.getInstance()));
        incGen.generatePreview(net, flat);

        // Modify point #70 (strictly beyond 64-point mark!)
        List<Vec2d> editedPts = new ArrayList<>(northPts);
        editedPts.set(70, new Vec2d(4.0, 70 * 0.35));
        northEdge.setCenterlinePoints(editedPts);

        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult after = incGen.generatePreview(net, flat);
        assertEquals(4L, incGen.incrementalCache().stats().edgeMisses(),
            "MCB04: Modification beyond 64th point when 64 pts don't cover influence distance must invalidate all incident edges");

        RoadNetworkGenerator coldGen = new RoadNetworkGenerator(new RoadGenerator(
            config, scaledCoords, BlockProjectionHandler.getInstance()));
        coldGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult expected = coldGen.generatePreview(net, flat);
        assertEquals(List.of(),
            GenerationResultDigest.capture(after).diff(GenerationResultDigest.capture(expected), 20));
    }

    // =========================================================================
    // MCB05: Mid-session clear() prevents stale in-flight session write-back
    // =========================================================================

    @Test
    void mcb05MidSessionClearPreventsStaleSessionFromWritingBackToCache() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadNetwork net = buildRichMixedGrid();
        RoadNetworkGenerator gen = newGenerator(config);

        RoadNetworkPreviewSession session = gen.beginPreviewSession(net, flat);
        gen.preparePreviewSession(session);
        // Simulate project close / world disconnect clearing cache while session is in-flight!
        gen.clearIncrementalCache();
        while (session.hasMoreEdges()) {
            gen.tickPreviewSessionEdges(session, Integer.MAX_VALUE);
        }
        while (session.hasMoreJunctions()) {
            gen.tickPreviewSessionJunctions(session, Integer.MAX_VALUE);
        }
        assertEquals(0, gen.incrementalCache().stats().cachedEdgeCount(),
            "MCB05: Old session must NOT write edges back after mid-session clear()");
        assertEquals(0, gen.incrementalCache().stats().cachedJunctionCount(),
            "MCB05: Old session must NOT write junctions back after mid-session clear()");
    }

    // =========================================================================
    // IEA02: All 7 tunnel shapes (with gravity blocks & lights) + C/M/F/G02 catalog
    // =========================================================================

    @Test
    void iea02AllSevenTunnelShapesWithGravityBlocksAndLightsMatchColdZeroDiff() {
        TerrainSampler mountainWithGravity = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return (p.x >= 10.0 && p.x <= 46.0) ? 82 : 64; }
            @Override public boolean isSolidBlock(int x, int y, int z) {
                return y <= ((x >= 10 && x <= 46) ? 82 : 64);
            }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) {
                return x >= 22 && x <= 32 && y >= 70 && y <= 82;
            }
            @Override public String incrementalCacheTerrainIdentity() { return "iea02-mountain-gravity-82"; }
        };

        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("tunnel-7shapes");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(56, 0));
        n0.setManualElevation(64.0, ManualElevationOrigin.USER);
        n1.setManualElevation(64.0, ManualElevationOrigin.USER);
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());

        RoadNetworkGenerator incGen = newGenerator(config);
        TunnelLightMount[] mounts = {TunnelLightMount.EMBEDDED, TunnelLightMount.PROTRUDING};
        int idx = 0;
        for (TunnelShape shape : TunnelShape.values()) {
            TunnelStyle ts = new TunnelStyle();
            ts.setShape(shape);
            ts.setLightingMode(TunnelLightingMode.WALL_BANDS);
            ts.setLightMount(mounts[idx % mounts.length]);
            ts.setLightSpacing(8);
            road.setTunnelStyle(ts);

            RoadNetworkGenerator.PreviewResult coldOn = incGen.generatePreview(net, mountainWithGravity);
            assertTrue(coldOn.aggregate().tunnelCount > 0,
                "IEC03: Tunnel shape " + shape + " must actually produce a tunnel");
            assertFalse(coldOn.aggregate().expectedTunnelLining.isEmpty(),
                "IEC03: Tunnel shape " + shape + " must emit tunnel lining");
            long lightBlocks = coldOn.aggregate().placementRecords.values().stream()
                .filter(r -> r != null && r.newBlockId != null
                    && (r.newBlockId.contains("lantern") || r.newBlockId.contains("glowstone")
                        || r.newBlockId.contains("lamp") || r.newBlockId.contains("light")))
                .count();
            assertTrue(lightBlocks > 0 || !coldOn.aggregate().embeddedTunnelLightDesigns.isEmpty(),
                "IEC03: Tunnel shape " + shape + " must emit tunnel lighting");
            incGen.incrementalCache().resetStats();
            RoadNetworkGenerator.PreviewResult repeat = incGen.generatePreview(net, mountainWithGravity);
            assertEquals(1L, incGen.incrementalCache().stats().edgeHits(),
                "Tunnel shape " + shape + " must hit cache on repeat");
            assertMatchesCold(coldOn, config, net, mountainWithGravity, "iea02-tunnel-cold-" + shape);
            assertMatchesCold(repeat, config, net, mountainWithGravity, "iea02-tunnel-repeat-" + shape);
            idx++;
        }
    }

    @Test
    void iea02ComplexMixedCatalogScenariosMatchColdZeroDiff() {
        List<RoadBenchmarkScenarioCatalog.ScenarioSpec> specs = RoadBenchmarkScenarioCatalog.allExtendedScenarios(false);
        assertFalse(specs.isEmpty(), "Catalog must contain extended mixed scenarios");
        long totalRepeatEdgeHits = 0L;
        int totalBridges = 0;
        int totalTunnels = 0;
        long totalRailBlocks = 0L;
        for (RoadBenchmarkScenarioCatalog.ScenarioSpec spec : specs) {
            String id = spec.id();
            RoadSystemConfig config = spec.config();
            TerrainSampler stableTerrain = wrapWithStableIdentity(spec.terrain(), "catalog:" + id);
            RoadNetworkGenerator incGen = newGenerator(config);
            // 先物化一次以固定随机分裂边 UUID（例如 M04 的立交交叉），避免同图多次运行仅因随机 UUID 产生假差异
            RoadNetwork net = incGen.beginPreviewSession(spec.networkSupplier().get(), stableTerrain).generationNetwork();

            RoadNetworkGenerator.PreviewResult coldOn = incGen.generatePreview(net, stableTerrain);
            totalBridges += coldOn.aggregate().bridgeCount;
            totalTunnels += coldOn.aggregate().tunnelCount;
            totalRailBlocks += coldOn.aggregate().placementRecords.values().stream()
                .filter(r -> r != null && r.newBlockId != null && r.newBlockId.contains("rail"))
                .count();
            incGen.incrementalCache().resetStats();
            RoadNetworkGenerator.PreviewResult repeat = incGen.generatePreview(net, stableTerrain);
            assertTrue(incGen.incrementalCache().stats().edgeHits() > 0L,
                "Repeat run on catalog scenario " + id + " must hit edge cache");
            totalRepeatEdgeHits += incGen.incrementalCache().stats().edgeHits();
            assertMatchesCold(coldOn, config, net, stableTerrain, "iea02-catalog-cold-" + id);
            assertMatchesCold(repeat, config, net, stableTerrain, "iea02-catalog-repeat-" + id);
        }
        assertTrue(totalRepeatEdgeHits > 150L,
            "Extended catalog repeat runs must achieve real edge hits across scenarios (got " + totalRepeatEdgeHits + ")");
        assertTrue(totalBridges > 0 && totalTunnels > 0 && totalRailBlocks > 0L,
            "IEC03: Extended catalog must positively cover bridges=" + totalBridges
                + ", tunnels=" + totalTunnels + ", rails=" + totalRailBlocks);
    }

    // =========================================================================
    // IEA03: 50-round deterministic seeded continuous edit sequence (0 diffs every step!)
    // =========================================================================

    @Test
    void iea03FiftyRoundSeededContinuousEditSequenceMatchesColdZeroDiffEveryStep() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        TerrainSampler hillyTerrain = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64 + (int) Math.round(5.0 * Math.sin(p.x * 0.06)); }
            @Override public boolean isSolidBlock(int x, int y, int z) {
                return y <= 64 + (int) Math.round(5.0 * Math.sin(x * 0.06));
            }
            @Override public String incrementalCacheTerrainIdentity() { return "iea03-hilly-50rounds"; }
        };

        RoadNetwork net = buildRichMixedGrid();
        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(net, hillyTerrain); // warm initial cache

        Random rng = new Random(20261204L);
        long totalEdgeHits = 0L;
        long totalJunctionHits = 0L;
        String tempRoadId = null;

        for (int step = 0; step < 50; step++) {
            List<Road> roads = new ArrayList<>(net.getRoads().values());
            List<RoadNode> junctions = net.getNodes().values().stream()
                .filter(n -> n.getDegree() >= 3)
                .toList();
            int op = step % 9;
            switch (op) {
                case 0 -> { // Material change
                    Road r = roads.get(rng.nextInt(roads.size()));
                    r.getCrossSection().getCarriageway().setMaterial(
                        MaterialMix.single(MATERIALS[rng.nextInt(MATERIALS.length)]));
                }
                case 1 -> { // Width / lane count change
                    Road r = roads.get(rng.nextInt(roads.size()));
                    int lanes = 1 + rng.nextInt(2);
                    r.getCrossSection().getCarriageway().setLaneCount(lanes);
                    r.getCrossSection().getCarriageway().syncLaneCount(lanes);
                }
                case 2 -> { // Junction corner radius & marking switch
                    RoadNode j = junctions.get(rng.nextInt(junctions.size()));
                    j.setCornerRadius((double) (rng.nextInt(5) * 2));
                    j.setCrosswalks(rng.nextBoolean() ? JunctionMarkingSetting.ON : JunctionMarkingSetting.OFF);
                }
                case 3 -> { // Manual elevation change
                    RoadNode j = junctions.get(rng.nextInt(junctions.size()));
                    j.setManualElevation(64.0 + rng.nextInt(8), ManualElevationOrigin.USER);
                }
                case 4 -> { // Streetlight spacing toggle
                    Road r = roads.get(rng.nextInt(roads.size()));
                    r.getCrossSection().getStreetFurniture().setStreetlightSpacing(rng.nextBoolean() ? 16 : 0);
                }
                case 5 -> { // Median toggle
                    Road r = roads.get(rng.nextInt(roads.size()));
                    r.getCrossSection().getMedian().setEnabled(rng.nextBoolean());
                }
                case 6 -> { // Add or remove temporary road
                    if (tempRoadId == null) {
                        Road extra = net.createRoad("temp-road-" + step);
                        RoadNode a = net.createNode(new Vec2d(130, 0));
                        RoadNode b = net.createNode(new Vec2d(165, 0));
                        net.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), extra.getId());
                        tempRoadId = extra.getId();
                    } else {
                        Road extra = net.getRoad(tempRoadId);
                        if (extra != null) {
                            for (String eid : new ArrayList<>(extra.getSegmentIds())) {
                                RoadEdge e = net.getEdge(eid);
                                net.removeEdge(eid);
                                if (e != null) {
                                    net.removeNode(e.getStartNodeId());
                                    net.removeNode(e.getEndNodeId());
                                }
                            }
                            net.removeRoad(tempRoadId);
                        }
                        tempRoadId = null;
                    }
                }
                case 7 -> { // Repeat identical input (guaranteed 100% cache hit step)
                }
                case 8 -> { // Terrain epoch bump (active stale-epoch purge)
                    if (step % 18 == 8) {
                        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
                    }
                }
            }

            incGen.incrementalCache().resetStats();
            RoadNetworkGenerator.PreviewResult incPreview = incGen.generatePreview(net, hillyTerrain);
            var st = incGen.incrementalCache().stats();
            totalEdgeHits += st.edgeHits();
            totalJunctionHits += st.junctionHits();

            assertMatchesCold(incPreview, config, net, hillyTerrain, "iea03-step-" + step + "-op-" + op);
        }

        assertTrue(totalEdgeHits > 100L, "IEA03: 50-round sequence must achieve real edge cache hits (was " + totalEdgeHits + ")");
        assertTrue(totalJunctionHits > 20L, "IEA03: 50-round sequence must achieve real junction cache hits (was " + totalJunctionHits + ")");
    }

    // =========================================================================
    // IEA04 & IEA05: Capacity/Invalidation Matrix & Real-World Fail-Closed Gate
    // =========================================================================

    @Test
    void iea04AndIea05CapacityMatrixAndUnverifiedTerrainFailClosedMatchColdZeroDiff() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadNetwork net = buildRichMixedGrid();

        RoadNetworkGenerator offGen = newGenerator(config);
        offGen.setIncrementalCacheEnabled(false);
        GenerationResultDigest refDigest = GenerationResultDigest.capture(offGen.generatePreview(net, flat));

        // 1. Default budget
        RoadNetworkGenerator defGen = newGenerator(config);
        defGen.generatePreview(net, flat);
        assertEquals(List.of(), GenerationResultDigest.capture(defGen.generatePreview(net, flat)).diff(refDigest, 20));

        // 2. Tiny budget (forced frequent eviction)
        RoadNetworkGenerator tinyGen = newGenerator(config);
        tinyGen.replaceIncrementalCacheForTest(new RoadIncrementalGenerationCache(2, 1, 800L, 500L, 1_000L, 600L));
        assertEquals(List.of(), GenerationResultDigest.capture(tinyGen.generatePreview(net, flat)).diff(refDigest, 20));
        assertTrue(tinyGen.incrementalCache().stats().evictionCount() > 0 || tinyGen.incrementalCache().stats().oversizeRejectionCount() > 0);

        // 3. Oversize rejection budget (maxSingleEntryWeight = 1 -> every entry rejected before copy!)
        RoadNetworkGenerator oversizeGen = newGenerator(config);
        oversizeGen.replaceIncrementalCacheForTest(new RoadIncrementalGenerationCache(100, 100, 100_000L, 100_000L, 200_000L, 1L));
        assertEquals(List.of(), GenerationResultDigest.capture(oversizeGen.generatePreview(net, flat)).diff(refDigest, 20));
        assertTrue(oversizeGen.incrementalCache().stats().oversizeRejectionCount() > 0);
        assertEquals(0L, oversizeGen.incrementalCache().stats().cacheWriteCopyNanos());

        // 4. Clear + refill + terrain epoch bump + world session reset
        defGen.clearIncrementalCache();
        assertEquals(List.of(), GenerationResultDigest.capture(defGen.generatePreview(net, flat)).diff(refDigest, 20));
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        assertEquals(List.of(), GenerationResultDigest.capture(defGen.generatePreview(net, flat)).diff(refDigest, 20));
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        assertEquals(List.of(), GenerationResultDigest.capture(defGen.generatePreview(net, flat)).diff(refDigest, 20));

        // 5. IEA05: Unverified live-like TerrainSampler (incrementalCacheTerrainIdentity() == null) -> fail-closed & 0 diffs
        TerrainSampler unverifiedLive = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
        };
        RoadNetworkGenerator liveGen = newGenerator(config);
        RoadNetworkGenerator.PreviewResult liveRes = liveGen.generatePreview(net, unverifiedLive);
        assertEquals(0, liveGen.incrementalCache().stats().cachedEdgeCount());
        assertEquals(0L, liveGen.incrementalCache().stats().edgeHits());
        assertEquals(List.of(), GenerationResultDigest.capture(liveRes).diff(refDigest, 20));
    }

    private static TerrainSampler wrapWithStableIdentity(TerrainSampler delegate, String id) {
        if (delegate.incrementalCacheTerrainIdentity() != null) {
            return delegate;
        }
        return new TerrainSampler() {
            @Override public int worldBottomY() { return delegate.worldBottomY(); }
            @Override public int worldTopExclusiveY() { return delegate.worldTopExclusiveY(); }
            @Override public int sampleSurfaceY(Vec2d p) { return delegate.sampleSurfaceY(p); }
            @Override public int sampleColumnTopY(Vec2d p) { return delegate.sampleColumnTopY(p); }
            @Override public OptionalInt findExposedWaterSurface(Vec2d p) { return delegate.findExposedWaterSurface(p); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return delegate.isSolidBlock(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return delegate.isWireObstruction(x, y, z); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return delegate.isFluidBlock(x, y, z); }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return delegate.isGravityAffectedBlock(x, y, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return delegate.isConstructionVolumeObstruction(x, y, z); }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return delegate.isRoadClearableDecoration(x, y, z); }
            @Override public boolean isChunkLoaded(int x, int z) { return delegate.isChunkLoaded(x, z); }
            @Override public boolean isChunkLoaded(Vec2d p) { return delegate.isChunkLoaded(p); }
            @Override public OptionalInt sampleLoadedSurfaceY(Vec2d p) { return delegate.sampleLoadedSurfaceY(p); }
            @Override public String incrementalCacheTerrainIdentity() { return id; }
        };
    }

    private static void assertMatchesCold(
            RoadNetworkGenerator.PreviewResult incPreview,
            RoadSystemConfig config,
            RoadNetwork net,
            TerrainSampler terrain,
            String label) {
        RoadNetworkGenerator coldGen = newGenerator(config);
        coldGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult coldPreview = coldGen.generatePreview(net, terrain);
        List<String> diffs = GenerationResultDigest.capture(incPreview)
            .diff(GenerationResultDigest.capture(coldPreview), 20);
        assertEquals(List.of(), diffs, "Incremental vs cold mismatch in [" + label + "]: " + diffs);
    }

    private static RoadNetworkGenerator newGenerator(RoadSystemConfig config) {
        return new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
    }

    private static RoadNetwork buildRichMixedGrid() {
        RoadNetwork net = new RoadNetwork();
        RoadNode[][] grid = new RoadNode[3][3];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                grid[r][c] = net.createNode(new Vec2d(c * 36.0, r * 36.0));
            }
        }
        for (int r = 0; r < 3; r++) {
            Road hRoad = net.createRoad("h-road-" + r);
            for (int c = 0; c < 2; c++) {
                net.createEdge(
                    grid[r][c].getId(),
                    grid[r][c + 1].getId(),
                    List.of(grid[r][c].getPosition(), grid[r][c + 1].getPosition()),
                    hRoad.getId());
            }
        }
        for (int c = 0; c < 3; c++) {
            Road vRoad = net.createRoad("v-road-" + c);
            for (int r = 0; r < 2; r++) {
                net.createEdge(
                    grid[r][c].getId(),
                    grid[r + 1][c].getId(),
                    List.of(grid[r][c].getPosition(), grid[r + 1][c].getPosition()),
                    vRoad.getId());
            }
        }
        return net;
    }
}
