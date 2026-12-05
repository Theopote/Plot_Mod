package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import com.plot.plugin.road.vertical.RoadVerticalMode;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.1-Final (TSF05): 真实道路生成地形查询覆盖验证套件。
 * <p>
 * 使用 {@link RecordingTerrainSampler} 包装同步道路生成路径，记录 12 类真实场景中发生的
 * 每一笔 Level-1 列查询与 Level-2 3D 体素查询，并与 {@link RoadTerrainCapturePlan} 及
 * {@link SnapshotTerrainSampler} 进行 100% 覆盖核验与 0-diff 生成等价性验证。
 */
class Phase2642B1FinalRealQueryCoverageTest {

    @Test
    void tsf05RealQueryCoverageAcrossAllTwelveRoadScenarios() {
        java.util.List<String> failures = new java.util.ArrayList<>();
        // 1. 平坦道路 + 复杂 S 曲线
        verifyScenario("S01_FLAT_STRAIGHT", flatStraightNetwork(), new FlatTerrainSampler(64),
            baseConfig(), IdentityCoordinateService.INSTANCE, failures);
        var sCurve = findSpec(RoadBenchmarkScenarioCatalog.curveScenarios(), "C01");
        verifyScenario("S02_S_CURVE", sCurve.networkSupplier().get(), sCurve.terrain(),
            sCurve.config(), IdentityCoordinateService.INSTANCE, failures);

        // 2. 不同宽度与可变横断面（VCS）
        var vcs = findSpec(RoadBenchmarkScenarioCatalog.curveScenarios(), "C04_SMOOTH");
        verifyScenario("S03_VCS_SMOOTH", vcs.networkSupplier().get(), vcs.terrain(),
            vcs.config(), IdentityCoordinateService.INSTANCE, failures);

        // 3. 手动纵断面（中段高起/下凹控制点）
        verifyScenario("S04_MANUAL_PROFILE", manualProfileRoadNetwork(), new FlatTerrainSampler(64),
            baseConfig(), IdentityCoordinateService.INSTANCE, failures);

        // 4. 大高差道路
        verifyScenario("S05_LARGE_ELEVATION_DIFF", largeElevationDiffNetwork(),
            slopedTerrain(64, 84, 0, 120), baseConfig(), IdentityCoordinateService.INSTANCE, failures);

        // 5. 短隧道 & 长隧道
        var shortTunnel = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M02");
        verifyScenario("S06_SHORT_TUNNEL", shortTunnel.networkSupplier().get(), shortTunnel.terrain(),
            shortTunnel.config(), IdentityCoordinateService.INSTANCE, failures);
        var longTunnel = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M03");
        verifyScenario("S07_LONG_TUNNEL", longTunnel.networkSupplier().get(), longTunnel.terrain(),
            longTunnel.config(), IdentityCoordinateService.INSTANCE, failures);

        // 6. 隧道顶部重力方块（沙子/沙砾覆盖层）
        verifyScenario("S08_TUNNEL_GRAVITY_CROWN", shortTunnel.networkSupplier().get(),
            mountainWithGravityCrownTerrain(64, 88, 12, 48),
            shortTunnel.config(), IdentityCoordinateService.INSTANCE, failures);

        // 7. 桥梁与桥墩
        var valleyBridge = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M01");
        verifyScenario("S09_VALLEY_BRIDGE", valleyBridge.networkSupplier().get(), valleyBridge.terrain(),
            valleyBridge.config(), IdentityCoordinateService.INSTANCE, failures);

        // 8. 平交路口、立体交叉与倒圆角
        var gradeSep = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M04");
        verifyScenario("S10_GRADE_SEP_AND_FILLETS", gradeSep.networkSupplier().get(), gradeSep.terrain(),
            gradeSep.config(), IdentityCoordinateService.INSTANCE, failures);

        // 9. 急转弯边坡
        var uTurn = findSpec(RoadBenchmarkScenarioCatalog.curveScenarios(), "C03");
        RoadSystemConfig slopeCfg = baseConfig();
        slopeCfg.setIncludeSlopeBatter(true);
        slopeCfg.setSlopeBatterMaxRunBlocks(8);
        verifyScenario("S11_SHARP_TURN_SLOPE", uTurn.networkSupplier().get(),
            slopedTerrain(60, 72, -40, 40), slopeCfg, IdentityCoordinateService.INSTANCE, failures);

        // 10. 铁路 + 11. 高密度复杂路灯
        RoadSystemConfig lampCfg = baseConfig();
        lampCfg.setStreetlightSpacing(8);
        verifyScenario("S12_RAILWAY_AND_DENSE_LAMPS", railwayAndLampNetwork(), new FlatTerrainSampler(64),
            lampCfg, IdentityCoordinateService.INSTANCE, failures);

        // 12. 负坐标与非单位缩放（scale = 2.0）
        ICoordinateService scaled = SnapshotCoordinateService.uniformScale(2.0);
        verifyScenario("S13_NEGATIVE_NON_UNIT_SCALE", negativeCoordNetwork(),
            scaledFlatTerrain(scaled, 64), baseConfig(), scaled, failures);

        assertEquals(List.of(), failures, "TSF05 uncovered or mismatched scenarios:\n" + String.join("\n", failures));
    }

    /**
     * TSF12: 严格按未来生产阶段顺序验证：
     * L1 规划 -> L1 捕获 -> COLUMN_READY（仅 L1 快照，无 L2）-> preparePreviewSession（零 3D 体素查询！）
     * -> 取求解节点标高 -> L2 规划 -> L2 捕获 -> GENERATION_READY -> 完整生成（0-diff）+ 正向结构产出断言。
     */
    @Test
    void tsf12StrictProductionStageOrderL1OnlyPrepareAndPositiveStructureAssertions() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        // 1. 短隧道（验证隧道实际产出）
        var shortTunnel = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M02");
        var tunnelRes = runStrictProductionOrderAndVerify("TSF12_TUNNEL",
            shortTunnel.networkSupplier().get(), shortTunnel.terrain(), shortTunnel.config(), coords, projFp);
        assertTrue(tunnelRes.networkResult().getEdgeResults().values().stream()
            .anyMatch(er -> !er.expectedTunnelLining.isEmpty() && !er.tunnelBlocks.isEmpty()),
            "TSF12: Tunnel scenario must positively produce tunnel lining structures");

        // 2. 山谷桥梁（验证桥梁实际产出）
        var valleyBridge = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M01");
        var bridgeRes = runStrictProductionOrderAndVerify("TSF12_BRIDGE",
            valleyBridge.networkSupplier().get(), valleyBridge.terrain(), valleyBridge.config(), coords, projFp);
        assertTrue(bridgeRes.networkResult().getEdgeResults().values().stream()
            .anyMatch(er -> !er.bridgeBlocks.isEmpty()),
            "TSF12: Bridge scenario must positively produce bridge structures");

        // 3. 真实高密度路灯（F01）与真实铁路（F02），验证路灯候选与铁轨均实际产出
        var lampSpec = findSpec(RoadBenchmarkScenarioCatalog.facilityScenarios(), "F01");
        var lampRes = runStrictProductionOrderAndVerify("TSF12_LAMPS",
            lampSpec.networkSupplier().get(), lampSpec.terrain(), lampSpec.config(), coords, projFp);
        assertTrue(lampRes.networkResult().getEdgeResults().values().stream()
            .anyMatch(er -> !er.roadLampCandidates.isEmpty()),
            "TSF12: Streetlight scenario F01 must positively produce road lamp candidates");

        var railSpec = findSpec(RoadBenchmarkScenarioCatalog.facilityScenarios(), "F02");
        var railRes = runStrictProductionOrderAndVerify("TSF12_RAIL",
            railSpec.networkSupplier().get(), railSpec.terrain(), railSpec.config(), coords, projFp);
        assertTrue(railRes.networkResult().getEdgeResults().values().stream()
            .anyMatch(er -> er.placementRecords.values().stream()
                .anyMatch(r -> r.newBlockId != null && r.newBlockId.contains("rail"))),
            "TSF12: Railway scenario F02 must positively produce rail placements");
    }

    private static RoadNetworkGenerator.PreviewResult runStrictProductionOrderAndVerify(
            String idTag,
            RoadNetwork network,
            TerrainSampler rawTerrain,
            RoadSystemConfig config,
            ICoordinateService frozenCoords,
            String projFp) {
        TerrainSampler snapped = blockSnapped(rawTerrain, frozenCoords);
        RoadNetworkGenerator seedGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        seedGen.setIncrementalCacheEnabled(false);
        RoadNetwork materialized = seedGen.beginPreviewSession(network.snapshot(), snapped).generationNetwork();

        // 同步对照基线
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        RoadNetworkGenerator.PreviewResult syncResult = syncGen.generatePreview(materialized.snapshot(), snapped);

        // 阶段 1: L1 规划 + L1 捕获 + COLUMN_READY 门禁（无 L2！）
        var budgetSession = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        var prodCtx = new com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext(
            "tsf12-" + idTag, "minecraft:overworld", 1L, projFp);
        var snapId = RoadTerrainSnapshotIdentity.of("tsf12-" + idTag, "minecraft:overworld", 1L, frozenCoords, true, true);

        var l1Plan = RoadTerrainCapturePlan.planColumnsWithBudget(
            materialized, frozenCoords, config, budgetSession, RoadPreviewCancellationToken.none());
        assertTrue(l1Plan.isCaptureFinished());
        var l1Out = RoadColumnTerrainSnapshot.captureFrom(
            snapped, frozenCoords, l1Plan.snapshot().columnKeys(), snapId, budgetSession, RoadPreviewCancellationToken.none());
        var colEval = com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness
            .evaluateAndCreateColumnSampler(l1Out, frozenCoords, budgetSession, RoadPreviewCancellationToken.none(), prodCtx);
        assertTrue(colEval.isColumnReady(), idTag + " L1 must reach COLUMN_READY: " + colEval.detail());
        SnapshotTerrainSampler l1OnlySampler = colEval.validatedSampler();

        // 阶段 2: 仅使用 L1-only Sampler 执行 preparePreviewSession（若有隐藏 3D 查询会立刻抛 VOLUME_SNAPSHOT_MISSING！）
        RoadNetworkGenerator prepGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        RoadNetworkPreviewSession prepSession = prepGen.beginPreviewSession(materialized.snapshot(), l1OnlySampler);
        prepGen.preparePreviewSession(prepSession);
        Map<String, Integer> solvedElevations = prepSession.networkResult().getNodeElevations();

        // 阶段 3: 基于 L1 求解标高执行 L2 规划 + L2 捕获 + GENERATION_READY 门禁
        var l2Plan = RoadTerrainCapturePlan.planVolumesWithBudget(
            materialized, solvedElevations, frozenCoords, config, l1Out.snapshot(),
            budgetSession, RoadPreviewCancellationToken.none());
        assertTrue(l2Plan.isCaptureFinished());
        var l2Out = RoadVolumeTerrainSnapshot.captureFrom(
            snapped, l2Plan.snapshot().columnRanges(), snapId, budgetSession, RoadPreviewCancellationToken.none());
        var genEval = com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness
            .evaluateAndCreateGenerationSampler(l1Out, l2Out, frozenCoords, budgetSession, RoadPreviewCancellationToken.none(), prodCtx);
        assertTrue(genEval.isGenerationReady(), idTag + " L1+L2 must reach GENERATION_READY: " + genEval.detail());

        // 阶段 4: 使用严格完整两级快照生成，验证 0-diff
        RoadNetworkGenerator snapGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        RoadNetworkGenerator.PreviewResult snapResult =
            snapGen.generatePreview(materialized.snapshot(), genEval.validatedSampler());
        assertEquals(List.of(),
            GenerationResultDigest.capture(snapResult).diff(GenerationResultDigest.capture(syncResult), 20),
            idTag + " strict production-order L1->Prepare->L2 generation must match sync with 0 diffs");
        return snapResult;
    }

    private static void verifyScenario(
            String scenarioId,
            RoadNetwork network,
            TerrainSampler rawTerrain,
            RoadSystemConfig config,
            ICoordinateService frozenCoords,
            List<String> failures) {
        // 对合成解析地形按 Minecraft 方块列语义落格（与 MinecraftTerrainSampler 一致）
        TerrainSampler blockSnappedTerrain = blockSnapped(rawTerrain, frozenCoords);

        // 先统一物化交叉口一次以固定 M04 随机分裂边 UUID，避免同图两次生成产生假差异
        RoadNetworkGenerator seedGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        seedGen.setIncrementalCacheEnabled(false);
        RoadNetwork materialized = seedGen.beginPreviewSession(network.snapshot(), blockSnappedTerrain).generationNetwork();

        // 1. 在同步生成路径记录真实地形查询
        RecordingTerrainSampler recorder = new RecordingTerrainSampler(blockSnappedTerrain, frozenCoords);
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        RoadNetworkGenerator.PreviewResult syncResult =
            syncGen.generatePreview(materialized.snapshot(), recorder);

        // 2. 按 RoadTerrainCapturePlan 规划并捕获两级快照
        RoadTerrainMemoryBudget.RequestBudgetSession session = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "tsf05-" + scenarioId, "minecraft:overworld", 1L, frozenCoords, true, true);

        var colPlanOut = RoadTerrainCapturePlan.planColumnsWithBudget(
            materialized, frozenCoords, config, session, RoadPreviewCancellationToken.none());
        assertTrue(colPlanOut.isCaptureFinished(), scenarioId + " L1 plan failed: " + colPlanOut.reason());

        var colSnapOut = RoadColumnTerrainSnapshot.captureFrom(
            blockSnappedTerrain, frozenCoords, colPlanOut.snapshot().columnKeys(), id,
            session, RoadPreviewCancellationToken.none());
        assertTrue(colSnapOut.isCoverageComplete(), scenarioId + " L1 capture incomplete");

        var volPlanOut = RoadTerrainCapturePlan.planVolumesWithBudget(
            materialized, syncResult.networkResult().getNodeElevations(), frozenCoords, config, colSnapOut.snapshot(),
            session, RoadPreviewCancellationToken.none());
        assertTrue(volPlanOut.isCaptureFinished(), scenarioId + " L2 plan failed: " + volPlanOut.reason());

        var volSnapOut = RoadVolumeTerrainSnapshot.captureFrom(
            blockSnappedTerrain, volPlanOut.snapshot().columnRanges(), id,
            session, RoadPreviewCancellationToken.none());
        assertTrue(volSnapOut.isCoverageComplete(), scenarioId + " L2 capture incomplete");

        RecordingTerrainSampler.CoverageReport report =
            recorder.evaluateCoverage(colSnapOut.snapshot(), volSnapOut.snapshot());
        System.out.println(report.summary(scenarioId));
        if (!report.isFullyCovered()) {
            failures.add(report.summary(scenarioId));
            return;
        }

        // 3. 使用严格 fail-closed SnapshotTerrainSampler 重跑生成，验证零异常且 0-diff 等价
        SnapshotTerrainSampler snapSampler = SnapshotTerrainSampler.of(
            frozenCoords, colSnapOut.snapshot(), volSnapOut.snapshot());
        RoadNetworkGenerator snapGen = new RoadNetworkGenerator(
            new RoadGenerator(config, frozenCoords, BlockProjectionHandler.getInstance()));
        RoadNetworkGenerator.PreviewResult snapResult =
            snapGen.generatePreview(materialized.snapshot(), snapSampler);

        List<String> diffs = GenerationResultDigest.capture(snapResult)
            .diff(GenerationResultDigest.capture(syncResult), 20);
        if (!diffs.isEmpty()) {
            failures.add(scenarioId + " diffs=" + diffs);
        }
    }

    private static RoadBenchmarkScenarioCatalog.ScenarioSpec findSpec(
            List<RoadBenchmarkScenarioCatalog.ScenarioSpec> list, String id) {
        return list.stream().filter(s -> id.equals(s.id())).findFirst()
            .orElseThrow(() -> new IllegalStateException("Missing benchmark scenario: " + id));
    }

    private static RoadSystemConfig baseConfig() {
        RoadSystemConfig cfg = new RoadSystemConfig("tsf05");
        cfg.setLaneCount(2);
        cfg.setDefaultLaneWidth(3);
        cfg.setIncludeSidewalk(true);
        cfg.setIncludeShoulder(true);
        cfg.setIncludeSlopeBatter(true);
        cfg.setSlopeBatterMaxRunBlocks(6);
        return cfg;
    }

    private static RoadNetwork flatStraightNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("flat");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(50, 0));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        return net;
    }

    private static RoadNetwork manualProfileRoadNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("manual-profile");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(80, 0));
        n0.setManualElevation(64.0, ManualElevationOrigin.USER);
        n1.setManualElevation(64.0, ManualElevationOrigin.USER);
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        // 中段手动 PVI 控制点明显高于两端节点插值（+12 格）
        r.setVerticalMode(RoadVerticalMode.MANUAL_PROFILE);
        r.setVerticalAlignment(new RoadVerticalAlignment(List.of(
            new PointOfVerticalIntersection(0.0, 64.0, 0.0),
            new PointOfVerticalIntersection(40.0, 76.0, 8.0),
            new PointOfVerticalIntersection(80.0, 64.0, 0.0))));
        return net;
    }

    private static RoadNetwork largeElevationDiffNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("steep");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(120, 0));
        n0.setManualElevation(64.0, ManualElevationOrigin.USER);
        n1.setManualElevation(84.0, ManualElevationOrigin.USER);
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        return net;
    }

    private static RoadNetwork railwayAndLampNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("rail-lamp");
        r.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(60, 0));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        return net;
    }

    private static RoadNetwork negativeCoordNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("neg-scaled");
        RoadNode n0 = net.createNode(new Vec2d(-40, -20));
        RoadNode n1 = net.createNode(new Vec2d(-10, -20));
        RoadNode n2 = net.createNode(new Vec2d(-10, 5));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), r.getId());
        return net;
    }

    private static TerrainSampler slopedTerrain(int y0, int y1, int x0, int x1) {
        return new TerrainSampler() {
            private int groundAt(double x) {
                double t = Math.max(0.0, Math.min(1.0, (x - x0) / Math.max(1.0, x1 - x0)));
                return (int) Math.round(y0 + (y1 - y0) * t);
            }

            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return groundAt(planPoint.x);
            }

            @Override
            public int sampleColumnTopY(Vec2d planPoint) {
                return groundAt(planPoint.x) + 3;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= groundAt(worldX);
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                return y <= groundAt(worldX);
            }
        };
    }

    private static TerrainSampler mountainWithGravityCrownTerrain(int baseY, int peakY, int xStart, int xEnd) {
        return new TerrainSampler() {
            private int groundAt(double x) {
                if (x < xStart || x > xEnd) return baseY;
                double mid = (xStart + xEnd) * 0.5;
                double half = Math.max(1.0, (xEnd - xStart) * 0.5);
                double u = 1.0 - Math.min(1.0, Math.abs(x - mid) / half);
                return (int) Math.round(baseY + (peakY - baseY) * u);
            }

            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return groundAt(planPoint.x);
            }

            @Override
            public int sampleColumnTopY(Vec2d planPoint) {
                return groundAt(planPoint.x) + 2;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= groundAt(worldX);
            }

            @Override
            public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
                int g = groundAt(worldX);
                return g > baseY + 6 && y >= g - 3 && y <= g;
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                return y <= groundAt(worldX);
            }
        };
    }

    private static TerrainSampler blockSnapped(TerrainSampler delegate, ICoordinateService coords) {
        return new TerrainSampler() {
            private Vec2d snap(Vec2d p) {
                if (p == null) return null;
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(p, coords);
                return new Vec2d(bp.getX(), bp.getZ());
            }

            @Override public int worldBottomY() { return delegate.worldBottomY(); }
            @Override public int worldTopExclusiveY() { return delegate.worldTopExclusiveY(); }
            @Override public int sampleSurfaceY(Vec2d p) { return delegate.sampleSurfaceY(snap(p)); }
            @Override public OptionalInt sampleLoadedSurfaceY(Vec2d p) { return delegate.sampleLoadedSurfaceY(snap(p)); }
            @Override public OptionalInt findExposedWaterSurface(Vec2d p) { return delegate.findExposedWaterSurface(snap(p)); }
            @Override public int sampleColumnTopY(Vec2d p) { return delegate.sampleColumnTopY(snap(p)); }
            @Override public boolean isChunkLoaded(int x, int z) { return delegate.isChunkLoaded(x, z); }
            @Override public boolean isChunkLoaded(Vec2d p) { return delegate.isChunkLoaded(snap(p)); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return delegate.isSolidBlock(x, y, z); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return delegate.isFluidBlock(x, y, z); }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return delegate.isGravityAffectedBlock(x, y, z); }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return delegate.isRoadClearableDecoration(x, y, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return delegate.isConstructionVolumeObstruction(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return delegate.isWireObstruction(x, y, z); }
        };
    }

    private static TerrainSampler scaledFlatTerrain(ICoordinateService coords, int groundY) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coords);
                return groundY + (Math.floorMod(bp.getX(), 5) == 0 ? 1 : 0);
            }

            @Override
            public int sampleColumnTopY(Vec2d planPoint) {
                return sampleSurfaceY(planPoint);
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                int g = groundY + (Math.floorMod(worldX, 5) == 0 ? 1 : 0);
                return y <= g;
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                return isSolidBlock(worldX, y, worldZ);
            }
        };
    }
}
