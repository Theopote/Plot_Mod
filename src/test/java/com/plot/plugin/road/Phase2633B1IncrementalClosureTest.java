package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.core.command.BlockRecord;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.lamp.RoadLampPlanner;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RailwayJunctionMode;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.EdgeGenerationResult;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.JunctionConstructionContext;
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadSolidPrimitive;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign;
import com.plot.plugin.road.tunnel.TunnelLightMount;
import com.plot.plugin.road.tunnel.TunnelLightingMode;
import com.plot.plugin.road.tunnel.TunnelStyle;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.3B.1 增量缓存正确性收尾专项测试（IGB01–IGB05）：
 * <ul>
 *   <li>IGB01: 路口标线开关、铁路交汇模式、单边坡度覆盖、立交净空与叠层参数修改均触发失效且 0 差异</li>
 *   <li>IGB02: 相邻曲线接入角度变化、同宽不同横断面组成变化均触发相邻边失效且 0 差异</li>
 *   <li>IGB03: 单边无损复制逐字段等价（无 constructionTypes 重复追加、保留 portalFound/NotFound 计数、防污染）</li>
 *   <li>IGB04: 路口深拷贝隔离（直接修改返回 JunctionBlocks 与内部 RoadSolidModel 不污染缓存；拒绝 fail-closed/丢弃结果）</li>
 *   <li>IGB05: 不可信/可变地下地形、未知空世界会话身份 fail-closed、世界重连失效与生成中途地形变化禁止写脏缓存</li>
 * </ul>
 */
class Phase2633B1IncrementalClosureTest {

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
    // IGB01: Missing edge & node dependency fields invalidate & match cold
    // =========================================================================

    @Test
    void igb01JunctionMarkingSwitchesInvalidateJunctionAndChangeGeneratedBlocks() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setLaneCount(2);
        config.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork net = buildCrossJunctionNetwork();
        RoadNode center = net.getNodes().values().stream().filter(n -> n.getDegree() == 4).findFirst().orElseThrow();
        center.setCrosswalks(JunctionMarkingSetting.ON);
        center.setStopLines(JunctionMarkingSetting.ON);
        center.setContinuedMarkings(JunctionMarkingSetting.ON);
        center.setTurnArrows(JunctionMarkingSetting.ON);

        RoadNetworkGenerator incGen = newGenerator(config);
        RoadNetworkGenerator.PreviewResult before = incGen.generatePreview(net, terrain);

        // Toggle crosswalks, stopLines, continuedMarkings, turnArrows OFF
        center.setCrosswalks(JunctionMarkingSetting.OFF);
        center.setStopLines(JunctionMarkingSetting.OFF);
        center.setContinuedMarkings(JunctionMarkingSetting.OFF);
        center.setTurnArrows(JunctionMarkingSetting.OFF);
        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult after = incGen.generatePreview(net, terrain);

        assertEquals(1L, incGen.incrementalCache().stats().junctionMisses(),
            "Toggling junction marking switches must invalidate the junction cache entry");
        assertFalse(
            GenerationResultDigest.capture(before).diff(GenerationResultDigest.capture(after), 5).isEmpty(),
            "Toggling junction marking switches must actually change generated blocks");
        assertMatchesCold(after, config, net, terrain, "igb01-marking-switches-off");
    }

    @Test
    void igb01RailwayJunctionModeSlopeOverridesAndCrossingClearanceInvalidateAndMatchCold() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler terrain = new FlatTerrainSampler(64);

        // 1. RailwayJunctionMode toggle (DECORATIVE -> PASSABLE)
        RoadNetwork railNet = buildCrossJunctionNetwork();
        for (Road r : railNet.getRoads().values()) {
            r.getCrossSection().getCarriageway().setMaterial(MaterialMix.single("minecraft:rail"));
        }
        RoadNode railCenter = railNet.getNodes().values().stream().filter(n -> n.getDegree() == 4).findFirst().orElseThrow();
        railCenter.setRailwayJunctionMode(RailwayJunctionMode.DECORATIVE);
        RoadNetworkGenerator railGen = newGenerator(config);
        railGen.generatePreview(railNet, terrain);

        railCenter.setRailwayJunctionMode(RailwayJunctionMode.PASSABLE);
        railGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult railAfter = railGen.generatePreview(railNet, terrain);
        assertEquals(1L, railGen.incrementalCache().stats().junctionMisses(),
            "Changing railwayJunctionMode must invalidate junction cache");
        assertMatchesCold(railAfter, config, railNet, terrain, "igb01-railway-junction-mode");

        // 2. RoadEdge.slopeOverrides edit
        RoadNetwork slopeNet = new RoadNetwork();
        Road slopeRoad = slopeNet.createRoad("slope-override-road");
        RoadNode s0 = slopeNet.createNode(new Vec2d(0, 0));
        RoadNode s1 = slopeNet.createNode(new Vec2d(60, 0));
        s0.setManualElevation(64.0, ManualElevationOrigin.USER);
        s1.setManualElevation(74.0, ManualElevationOrigin.USER);
        RoadEdge slopeEdge = slopeNet.createEdge(s0.getId(), s1.getId(), List.of(s0.getPosition(), s1.getPosition()), slopeRoad.getId());
        RoadNetworkGenerator slopeGen = newGenerator(config);
        slopeGen.generatePreview(slopeNet, terrain);

        slopeEdge.setSlopeOverrides(List.of(new RoadEdge.SlopeOverride(10.0, 50.0, 25.0f)));
        slopeGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult slopeAfter = slopeGen.generatePreview(slopeNet, terrain);
        assertEquals(1L, slopeGen.incrementalCache().stats().edgeMisses(),
            "Changing RoadEdge.slopeOverrides must invalidate edge cache");
        assertMatchesCold(slopeAfter, config, slopeNet, terrain, "igb01-slope-overrides");

        // 3. Grade-separated crossingClearance edit
        RoadNetwork gsNet = buildCrossJunctionNetwork();
        RoadNode gsCenter = gsNet.getNodes().values().stream().filter(n -> n.getDegree() == 4).findFirst().orElseThrow();
        gsCenter.setGradeSeparated(true);
        gsCenter.setCrossingClearance(4.0);
        RoadNetworkGenerator gsGen = newGenerator(config);
        RoadNetworkGenerator.PreviewResult gsBefore = gsGen.generatePreview(gsNet, terrain);

        gsCenter.setCrossingClearance(7.0);
        gsGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult gsAfter = gsGen.generatePreview(gsNet, terrain);
        assertTrue(gsGen.incrementalCache().stats().edgeMisses() > 0,
            "Changing crossingClearance must invalidate incident edges");
        assertFalse(
            GenerationResultDigest.capture(gsBefore).diff(GenerationResultDigest.capture(gsAfter), 5).isEmpty(),
            "Changing crossingClearance must change generated overpass elevation/blocks");
        assertMatchesCold(gsAfter, config, gsNet, terrain, "igb01-crossing-clearance");
    }

    // =========================================================================
    // IGB02: Adjacent curve entry angle & same-width cross-section composition
    // =========================================================================

    @Test
    void igb02AdjacentCurvedEntryAngleAndSameWidthDifferentCrossSectionInvalidateAndMatchCold() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork net = buildCrossJunctionNetwork();
        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(net, terrain);

        // 1. Curve one vertical edge near the junction while keeping BOTH endpoints and road width identical!
        RoadNode center = net.getNodes().values().stream().filter(n -> n.getDegree() == 4).findFirst().orElseThrow();
        RoadEdge northEdge = net.getEdges().values().stream()
            .filter(e -> (e.getStartNodeId().equals(center.getId()) || e.getEndNodeId().equals(center.getId()))
                && "v-road".equals(e.getRoadId()))
            .findFirst()
            .orElseThrow();
        Vec2d p0 = net.getNode(northEdge.getStartNodeId()).getPosition();
        Vec2d p1 = net.getNode(northEdge.getEndNodeId()).getPosition();
        Vec2d curvedMid = p0.lerp(p1, 0.5).add(new Vec2d(14.0, 0.0));
        northEdge.setCenterlinePoints(List.of(p0, curvedMid, p1));

        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult afterCurve = incGen.generatePreview(net, terrain);
        // ALL 4 edges incident to center must miss because center's local adjacent geometry changed!
        assertEquals(4L, incGen.incrementalCache().stats().edgeMisses(),
            "Changing adjacent edge entry curve angle must invalidate all edges sharing that junction");
        assertMatchesCold(afterCurve, config, net, terrain, "igb02-adjacent-curve-angle");

        // 2. Same total width (1 lane of 5 blocks vs 1 lane of 3 + sidewalk width 1 on each side -> same total 5 blocks)
        Road hRoad = net.getRoad("h-road");
        hRoad.getCrossSection().getCarriageway().setLaneCount(1);
        hRoad.getCrossSection().getCarriageway().setDefaultLaneWidth(5);
        hRoad.getCrossSection().getSidewalk().setEnabled(false);
        incGen.generatePreview(net, terrain);

        hRoad.getCrossSection().getCarriageway().setDefaultLaneWidth(3);
        hRoad.getCrossSection().getSidewalk().setEnabled(true);
        hRoad.getCrossSection().getSidewalk().setWidth(1);
        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult afterComposition = incGen.generatePreview(net, terrain);
        assertEquals(4L, incGen.incrementalCache().stats().edgeMisses(),
            "Changing neighbor cross-section composition (even at same total width) must invalidate incident edges");
        assertMatchesCold(afterComposition, config, net, terrain, "igb02-same-width-composition");
    }

    // =========================================================================
    // IGB03: Lossless field-by-field RoadGenerationResult copy (no 2x/4x duplication)
    // =========================================================================

    @Test
    void igb03CopyForIncrementalReuseIsLosslessAcrossMultipleCopiesAndCacheRoundTrip() {
        RoadGenerationResult orig = new RoadGenerationResult(42.5);
        orig.edgeId = "edge-igb03";
        BlockPos p1 = new BlockPos(10, 64, 5);
        BlockPos p2 = new BlockPos(11, 65, 5);
        orig.roadBlocks.add(p1);
        orig.sidewalkBlocks.add(p2);
        orig.tunnelBlocks.add(p2);
        orig.placementRecords.put(p1, new BlockRecord(p1, "minecraft:air", "minecraft:stone"));
        orig.placementLayers.put(p1, RoadSolidLayer.ROAD);
        orig.placementMaterialPriorities.put(p1, 5);
        orig.placementClearancePurposes.put(p2, ClearancePurpose.TUNNEL_INTERIOR);
        orig.openRoadClearanceTops.put(p1, 68);
        ExpectedRoadSurface expSurf = new ExpectedRoadSurface(p1, "minecraft:stone", RoadSolidLayer.ROAD, "edge-igb03");
        orig.expectedRoadSurfaces.put(p1, expSurf);
        orig.recordExpectedTunnelCavity(p2);
        orig.expectedTunnelCavityOwners.computeIfAbsent(p2, k -> new java.util.LinkedHashSet<>()).add("edge-igb03");
        orig.recordExpectedTunnelLining(p1);
        orig.expectedTunnelLiningOwners.computeIfAbsent(p1, k -> new java.util.LinkedHashSet<>()).add("edge-igb03");
        orig.embeddedTunnelLightDesigns.put(p1, new EmbeddedTunnelLightDesign("edge-igb03", "minecraft:sea_lantern", "minecraft:stone_bricks"));
        orig.addExpectedRailRun(List.of(p1, p2), "edge-igb03");
        orig.authorizedJunctionRails.add(p1);
        orig.authorizedJunctionRailParticipants.put(p1, Set.of("edge-igb03"));
        orig.roadLampCandidates.add(new RoadLampPlanner.Candidate(expSurf, false, List.of()));
        orig.constructionTypes.add(RoadConstructionType.TUNNEL);
        orig.portalFoundCount = 2;
        orig.portalNotFoundCount = 1;
        orig.tunnelCount = 1;
        orig.bridgeCount = 0;
        orig.cutVolume = 120;
        orig.fillVolume = 45;
        orig.profileDistances.add(0.0);
        orig.profileBuildHeights.add(64);

        RoadGenerationResult copy1 = orig.copyForIncrementalReuse();
        RoadGenerationResult copy2 = copy1.copyForIncrementalReuse();

        RoadIncrementalGenerationCache cache = new RoadIncrementalGenerationCache();
        var key = new RoadIncrementalGenerationCache.EdgeCacheKey("edge-igb03", 12345L);
        cache.putEdge(key, EdgeGenerationResult.success(orig));
        RoadGenerationResult fromCache = Objects.requireNonNull(cache.getEdge(key)).geometry();

        for (RoadGenerationResult c : List.of(copy1, copy2, fromCache)) {
            assertEquals(orig.pathLength, c.pathLength);
            assertEquals(orig.edgeId, c.edgeId);
            assertEquals(orig.constructionTypes, c.constructionTypes,
                "constructionTypes must NOT duplicate (was 2x on put, 4x on get when using mergeFrom)");
            assertEquals(1, c.constructionTypes.size());
            assertEquals(orig.portalFoundCount, c.portalFoundCount, "portalFoundCount must be preserved");
            assertEquals(orig.portalNotFoundCount, c.portalNotFoundCount, "portalNotFoundCount must be preserved");
            assertEquals(orig.placementRecords, c.placementRecords);
            assertEquals(orig.placementLayers, c.placementLayers);
            assertEquals(orig.placementMaterialPriorities, c.placementMaterialPriorities);
            assertEquals(orig.placementClearancePurposes, c.placementClearancePurposes);
            assertEquals(orig.openRoadClearanceTops, c.openRoadClearanceTops);
            assertEquals(orig.expectedRoadSurfaces, c.expectedRoadSurfaces);
            assertEquals(orig.expectedTunnelCavity, c.expectedTunnelCavity);
            assertEquals(orig.expectedTunnelLining, c.expectedTunnelLining);
            assertEquals(orig.expectedTunnelCavityOwners, c.expectedTunnelCavityOwners);
            assertEquals(orig.expectedTunnelLiningOwners, c.expectedTunnelLiningOwners);
            assertEquals(orig.embeddedTunnelLightDesigns, c.embeddedTunnelLightDesigns);
            assertEquals(orig.railDesignRuns(), c.railDesignRuns());
            assertEquals(orig.authorizedJunctionRails, c.authorizedJunctionRails);
            assertEquals(orig.roadLampCandidates, c.roadLampCandidates);
            assertEquals(orig.cutVolume, c.cutVolume);
            assertEquals(orig.fillVolume, c.fillVolume);
            assertEquals(orig.profileDistances, c.profileDistances);
            assertEquals(orig.profileBuildHeights, c.profileBuildHeights);
        }

        // Mutate returned cache hit aggressively -> next hit must remain completely unpolluted!
        fromCache.placementRecords.clear();
        fromCache.constructionTypes.clear();
        fromCache.expectedTunnelCavity.clear();
        fromCache.expectedTunnelCavityOwners.get(p2).add("corrupted-owner");
        fromCache.portalFoundCount = 999;

        RoadGenerationResult secondHit = Objects.requireNonNull(cache.getEdge(key)).geometry();
        assertEquals(orig.placementRecords, secondHit.placementRecords);
        assertEquals(List.of(RoadConstructionType.TUNNEL), secondHit.constructionTypes);
        assertEquals(orig.expectedTunnelCavity, secondHit.expectedTunnelCavity);
        assertEquals(Set.of("edge-igb03"), secondHit.expectedTunnelCavityOwners.get(p2));
        assertEquals(2, secondHit.portalFoundCount);
    }

    // =========================================================================
    // IGB04: Direct JunctionBlocks & RoadSolidModel mutation isolation + fail-closed guard
    // =========================================================================

    @Test
    void igb04JunctionCacheIsolatesDirectMutationsAndRefusesFailClosedOrDroppedSolids() throws Exception {
        RoadIncrementalGenerationCache cache = new RoadIncrementalGenerationCache();
        var key = new RoadIncrementalGenerationCache.JunctionCacheKey("node-1", 999L);

        JunctionBlocks orig = new JunctionBlocks();
        orig.getSolids().add(new RoadSolidPrimitive(new Vec2d(0, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        orig.getElevatedSolids().add(new RoadSolidPrimitive(new Vec2d(1, 0), 70, RoadSolidLayer.ROAD, "minecraft:rail"));
        orig.setElevatedParticipantEdgeIds(Set.of("e-upper-1"));
        orig.setResolvedElevatedRoadId("r-upper");

        cache.putJunction(key, orig);

        // Mutate original AFTER put -> cached copy must remain intact
        orig.getSolids().clear();
        orig.getElevatedSolids().clear();
        orig.setResolvedElevatedRoadId("mutated-after-put");

        JunctionBlocks hit1 = cache.getJunction(key);
        assertNotNull(hit1);
        assertEquals(1, hit1.getSolids().primitives().size());
        assertEquals(1, hit1.getElevatedSolids().primitives().size());
        assertEquals("r-upper", hit1.resolvedElevatedRoadId());
        assertEquals(Set.of("e-upper-1"), hit1.elevatedParticipantEdgeIds());

        // Mutate hit1 directly -> hit2 must still be completely clean!
        hit1.getSolids().clear();
        hit1.getElevatedSolids().clear();
        hit1.setResolvedElevatedRoadId("corrupted-by-session-A");

        JunctionBlocks hit2 = cache.getJunction(key);
        assertNotNull(hit2);
        assertNotSame(hit1, hit2);
        assertEquals(1, hit2.getSolids().primitives().size());
        assertEquals(1, hit2.getElevatedSolids().primitives().size());
        assertEquals("r-upper", hit2.resolvedElevatedRoadId());

        // Fail-closed junction must NOT be cached
        var failKey = new RoadIncrementalGenerationCache.JunctionCacheKey("node-fail", 1000L);
        JunctionBlocks failClosed = new JunctionBlocks();
        JunctionConstructionContext fcCtx = JunctionConstructionContext.openOnly(
            "node-fail", JunctionWorldFootprint.empty(), JunctionElevationField.inactive(64), null);
        java.lang.reflect.Field fcField = JunctionConstructionContext.class.getDeclaredField("failClosed");
        fcField.setAccessible(true);
        fcField.setBoolean(fcCtx, true);
        failClosed.setConstructionContext(fcCtx);
        cache.putJunction(failKey, failClosed);
        assertNull(cache.getJunction(failKey), "Fail-closed junction must never be cached");

        // Dropped-solid junction must NOT be cached
        var dropKey = new RoadIncrementalGenerationCache.JunctionCacheKey("node-drop", 1001L);
        JunctionBlocks dropped = new JunctionBlocks();
        RoadSolidModel tiny = new RoadSolidModel(1);
        tiny.add(new RoadSolidPrimitive(new Vec2d(0, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        tiny.add(new RoadSolidPrimitive(new Vec2d(1, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        assertTrue(tiny.getDroppedDueToLimit() > 0);
        dropped.setElevatedSolids(tiny);
        cache.putJunction(dropKey, dropped);
        assertNull(cache.getJunction(dropKey), "Junction with dropped solids must never be cached");
    }

    // =========================================================================
    // IGB05: Unverified/underground terrain, unknown world identity, mid-gen epoch change, tunnel lamps
    // =========================================================================

    @Test
    void igb05UnverifiedUndergroundTerrainUnknownWorldIdentityAndMidGenEpochChangeFailClosed() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadNetwork net = buildCrossJunctionNetwork();

        // 1. Live/unverified TerrainSampler (default incrementalCacheTerrainIdentity() == null)
        // Simulate underground solid change (pier/slope/tunnel obstacle) without surface change!
        AtomicBoolean undergroundCave = new AtomicBoolean(false);
        TerrainSampler liveMutableTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                if (undergroundCave.get() && y <= 63 && y >= 55 && Math.abs(worldX) < 10) {
                    return false;
                }
                return y <= 64;
            }
        };

        RoadNetworkGenerator liveGen = newGenerator(config);
        liveGen.generatePreview(net, liveMutableTerrain);
        assertEquals(0, liveGen.incrementalCache().stats().cachedEdgeCount(),
            "Unverified/mutable live terrain must fail-closed and NOT populate incremental cache");
        undergroundCave.set(true);
        RoadNetworkGenerator.PreviewResult liveAfter = liveGen.generatePreview(net, liveMutableTerrain);
        assertEquals(0L, liveGen.incrementalCache().stats().edgeHits(),
            "Unverified/mutable live terrain must NEVER serve cached hits");
        assertMatchesCold(liveAfter, config, net, liveMutableTerrain, "igb05-live-underground-terrain");

        // 2. Installed client world access with BLANK/UNKNOWN world session key -> MUST FAIL-CLOSED (no #n bypass!)
        RoadCorridorTerrainPrefetch.installClientWorldAccess(new IClientWorldAccess() {
            @Override public net.minecraft.world.World currentWorld() { return null; }
            @Override public String worldSessionKey() { return ""; }
            @Override public boolean runOnIntegratedServer(java.util.function.Consumer<com.plot.api.world.IIntegratedServerScheduler> task) { return false; }
        });
        RoadNetworkGenerator blankWorldGen = newGenerator(config);
        TerrainSampler flat = new FlatTerrainSampler(64);
        blankWorldGen.generatePreview(net, flat);
        blankWorldGen.generatePreview(net, flat);
        assertEquals(0, blankWorldGen.incrementalCache().stats().cachedEdgeCount(),
            "Blank/unknown world session key must fail-closed even when nonce is non-zero");
        assertEquals(0L, blankWorldGen.incrementalCache().stats().edgeHits());

        // Restore headless unavailable access for remaining tests
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());

        // 3. Mid-generation terrain epoch change MUST prevent stale session from writing to cache!
        RoadNetworkGenerator midGen = newGenerator(config);
        RoadNetworkPreviewSession session = midGen.beginPreviewSession(net, flat);
        midGen.preparePreviewSession(session);
        // Terrain mutates mid-generation before edges finish!
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        assertFalse(session.isTerrainSessionStillValid());
        while (session.hasMoreEdges()) {
            midGen.tickPreviewSessionEdges(session, Integer.MAX_VALUE);
        }
        while (session.hasMoreJunctions()) {
            midGen.tickPreviewSessionJunctions(session, Integer.MAX_VALUE);
        }
        assertEquals(0, midGen.incrementalCache().stats().cachedEdgeCount(),
            "Stale session after mid-generation terrain epoch change must NOT write edges to cache");
        assertEquals(0, midGen.incrementalCache().stats().cachedJunctionCount(),
            "Stale session after mid-generation terrain epoch change must NOT write junctions to cache");
    }

    @Test
    void igb05TunnelCavityLiningAndEmbeddedLampsMatchColdZeroDiff() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TunnelStyle ts = new TunnelStyle();
        ts.setLightingMode(TunnelLightingMode.WALL_BANDS);
        ts.setLightMount(TunnelLightMount.EMBEDDED);
        ts.setLightSpacing(8);
        config.setTunnelStyle(ts);

        // Deterministic mountain terrain with explicit stable identity
        TerrainSampler mountainTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return (p.x >= 12.0 && p.x <= 48.0) ? 84 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                int sy = (x >= 12 && x <= 48) ? 84 : 64;
                return y <= sy;
            }

            @Override
            public String incrementalCacheTerrainIdentity() {
                return "mountain-tunnel-84-64";
            }
        };

        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("tunnel-road");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(60, 0));
        n0.setManualElevation(64.0, ManualElevationOrigin.USER);
        n1.setManualElevation(64.0, ManualElevationOrigin.USER);
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());

        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(net, mountainTerrain); // cold
        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult repeat = incGen.generatePreview(net, mountainTerrain);
        assertEquals(1L, incGen.incrementalCache().stats().edgeHits());
        assertTrue(repeat.aggregate().tunnelCount > 0, "Scenario must actually generate a tunnel");
        assertTrue(repeat.aggregate().expectedTunnelCavity.size() > 0);
        assertTrue(repeat.aggregate().expectedTunnelLining.size() > 0);
        assertMatchesCold(repeat, config, net, mountainTerrain, "igb05-tunnel-cavity-lining-lamps");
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

    private static RoadNetwork buildCrossJunctionNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road hRoad = net.createRoad("h-road");
        Road vRoad = net.createRoad("v-road");
        RoadNode center = net.createNode(new Vec2d(0, 0));
        RoadNode w = net.createNode(new Vec2d(-30, 0));
        RoadNode e = net.createNode(new Vec2d(30, 0));
        RoadNode s = net.createNode(new Vec2d(0, -30));
        RoadNode n = net.createNode(new Vec2d(0, 30));
        net.createEdge(w.getId(), center.getId(), List.of(w.getPosition(), center.getPosition()), hRoad.getId());
        net.createEdge(center.getId(), e.getId(), List.of(center.getPosition(), e.getPosition()), hRoad.getId());
        net.createEdge(s.getId(), center.getId(), List.of(s.getPosition(), center.getPosition()), vRoad.getId());
        net.createEdge(center.getId(), n.getId(), List.of(center.getPosition(), n.getPosition()), vRoad.getId());
        return net;
    }
}
