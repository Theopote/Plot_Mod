package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.3.4 (IGC01): 真实 Minecraft 地形查询依赖记录可行性实验。
 * <p>
 * 保持生产 {@code MinecraftTerrainSampler} fail-closed，离线实测：
 * 1. 每种代表场景（普通网格 G02、长隧道 M03、桥隧混合 M04）单次生成触发的地形查询总量与去重格数；
 * 2. 查询记录开销（ms）；
 * 3. 重放校验已记录查询（验证地表/水体/固体/流体/重力方块均未变）的耗时 vs 重新生成耗时。
 */
@Tag("benchmark")
class Phase2634TerrainDependencyFeasibilityTest {

    @Test
    void igc01MeasureTerrainQueryRecordingAndReplayValidationFeasibility() {
        String[] scenarioIds = {"G02", "M03", "M04"};
        System.out.println("=== Phase 2.6.3.4 (IGC01) Real-World Terrain Query Dependency Feasibility ===");
        System.out.println("Scenario | BaseGenMs | RecordGenMs (RecOverheadMs) | TotalQueries | DistinctCols | Distinct3DBlocks | ReplayValidateMs | SpeedupIfValid");

        // Warmup
        RoadNetworkGenerator warmGen = new RoadNetworkGenerator(new RoadGenerator(
            new RoadSystemConfig("warm"), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        warmGen.setIncrementalCacheEnabled(false);
        warmGen.generatePreview(RoadNetworkBenchmarkFactory.chainNetwork(20), new FlatTerrainSampler(64));

        for (String id : scenarioIds) {
            RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
            RoadNetwork net = spec.networkSupplier().get();
            RoadSystemConfig config = spec.config();
            TerrainSampler baseTerrain = spec.terrain();

            RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
                config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            gen.setIncrementalCacheEnabled(false);

            // 1. Baseline generation without query recording
            long t0 = System.nanoTime();
            gen.generatePreview(net, baseTerrain);
            double baseGenMs = (System.nanoTime() - t0) / 1_000_000.0;

            // 2. Generation with full query dependency recorder
            RecordingTerrainSampler recorder = new RecordingTerrainSampler(baseTerrain);
            long t1 = System.nanoTime();
            gen.generatePreview(net, recorder);
            double recGenMs = (System.nanoTime() - t1) / 1_000_000.0;

            // 3. Replay validation of all recorded distinct columns & 3D blocks
            long t2 = System.nanoTime();
            boolean stillValid = recorder.validateAllRecorded(baseTerrain);
            double replayMs = (System.nanoTime() - t2) / 1_000_000.0;
            assertTrue(stillValid, id + " recorded queries must validate on unchanged terrain");

            double speedup = replayMs > 0.0 ? baseGenMs / replayMs : 0.0;
            System.out.printf(Locale.ROOT,
                "%s | %.2f ms | %.2f ms (+%.2f ms) | %d | %d | %d | %.2f ms | %.2fx%n",
                id,
                baseGenMs,
                recGenMs,
                Math.max(0.0, recGenMs - baseGenMs),
                recorder.totalQueries,
                recorder.surfaceByCol.size(),
                recorder.solidByBlock.size(),
                replayMs,
                speedup);
        }
    }

    private static final class RecordingTerrainSampler implements TerrainSampler {
        private final TerrainSampler delegate;
        long totalQueries;
        final Map<Long, Integer> surfaceByCol = new HashMap<>();
        final Map<Long, Integer> waterByCol = new HashMap<>();
        final Map<Long, Byte> solidByBlock = new HashMap<>();

        RecordingTerrainSampler(TerrainSampler delegate) {
            this.delegate = delegate;
        }

        private static long packCol(int x, int z) {
            return (((long) x) << 32) ^ (z & 0xffffffffL);
        }

        @Override
        public int worldBottomY() {
            return delegate.worldBottomY();
        }

        @Override
        public int worldTopExclusiveY() {
            return delegate.worldTopExclusiveY();
        }

        @Override
        public int sampleSurfaceY(Vec2d planPoint) {
            totalQueries++;
            int sy = delegate.sampleSurfaceY(planPoint);
            int x = (int) Math.floor(planPoint.x);
            int z = (int) Math.floor(planPoint.y);
            surfaceByCol.put(packCol(x, z), sy);
            return sy;
        }

        @Override
        public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
            totalQueries++;
            OptionalInt w = delegate.findExposedWaterSurface(planPoint);
            int x = (int) Math.floor(planPoint.x);
            int z = (int) Math.floor(planPoint.y);
            waterByCol.put(packCol(x, z), w.isPresent() ? w.getAsInt() : Integer.MIN_VALUE);
            return w;
        }

        @Override
        public boolean isSolidBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean s = delegate.isSolidBlock(worldX, y, worldZ);
            long k = BlockPos.asLong(worldX, y, worldZ);
            byte prev = solidByBlock.getOrDefault(k, (byte) 0);
            solidByBlock.put(k, (byte) (prev | (s ? 1 : 2)));
            return s;
        }

        @Override
        public boolean isFluidBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean f = delegate.isFluidBlock(worldX, y, worldZ);
            long k = BlockPos.asLong(worldX, y, worldZ);
            byte prev = solidByBlock.getOrDefault(k, (byte) 0);
            solidByBlock.put(k, (byte) (prev | (f ? 4 : 8)));
            return f;
        }

        @Override
        public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean g = delegate.isGravityAffectedBlock(worldX, y, worldZ);
            long k = BlockPos.asLong(worldX, y, worldZ);
            byte prev = solidByBlock.getOrDefault(k, (byte) 0);
            solidByBlock.put(k, (byte) (prev | (g ? 16 : 32)));
            return g;
        }

        boolean validateAllRecorded(TerrainSampler current) {
            for (Map.Entry<Long, Integer> e : surfaceByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                if (current.sampleSurfaceY(new Vec2d(x, z)) != e.getValue()) {
                    return false;
                }
            }
            for (Map.Entry<Long, Integer> e : waterByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                OptionalInt w = current.findExposedWaterSurface(new Vec2d(x, z));
                int expected = e.getValue();
                if ((w.isPresent() ? w.getAsInt() : Integer.MIN_VALUE) != expected) {
                    return false;
                }
            }
            for (Map.Entry<Long, Byte> e : solidByBlock.entrySet()) {
                long k = e.getKey();
                int x = BlockPos.unpackLongX(k);
                int y = BlockPos.unpackLongY(k);
                int z = BlockPos.unpackLongZ(k);
                byte mask = e.getValue();
                if ((mask & 3) != 0 && current.isSolidBlock(x, y, z) != ((mask & 1) != 0)) {
                    return false;
                }
                if ((mask & 12) != 0 && current.isFluidBlock(x, y, z) != ((mask & 4) != 0)) {
                    return false;
                }
                if ((mask & 48) != 0 && current.isGravityAffectedBlock(x, y, z) != ((mask & 16) != 0)) {
                    return false;
                }
            }
            return true;
        }
    }
}
