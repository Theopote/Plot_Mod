package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.crossing.RoadCrossingMaterializer;
import com.plot.plugin.road.crossing.RoadCrossingReconciler;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.3.4 / 2.6.3.5 (IGC01, MCB01–MCB02): 真实 Minecraft 地形查询依赖记录可行性实验。
 * <p>
 * <ul>
 *   <li>MCB01: 完整委托并记录 {@link TerrainSampler} 的全部查询接口（含 {@code isWireObstruction}、
 *       {@code sampleColumnTopY}、{@code isConstructionVolumeObstruction}、{@code isRoadClearableDecoration}、
 *       {@code isChunkLoaded}、{@code sampleLoadedSurfaceY} 与世界高度范围），并先校验包装前后的
 *       {@link GenerationResultDigest} 0 差异；</li>
 *   <li>MCB02: 明确只报告「查询重放校验耗时」而非端到端增量加速比；生产 {@code MinecraftTerrainSampler}
 *       与 {@code PrefetchedGroundTerrainSampler} 继续保持 fail-closed。</li>
 * </ul>
 */
@Tag("benchmark")
class Phase2634TerrainDependencyFeasibilityTest {

    @Test
    void igc01MeasureTerrainQueryRecordingAndReplayValidationFeasibility() {
        String[] scenarioIds = {"G02", "M03", "M04"};
        System.out.println("=== Phase 2.6.3.5 (IGC01/MCB01–02) Complete Terrain Query Dependency Feasibility ===");
        System.out.println("NOTE: ReplayValidateMs measures ONLY recorded-query replay cost, NOT end-to-end incremental generation speedup.");
        System.out.println("Scenario | BaseGenMs | RecordGenMs (RecOverheadMs) | TotalQueries | DistinctCols | Distinct3DBlocks | ReplayValidateMs | WrapperDigestDiffs");

        // Warmup
        RoadNetworkGenerator warmGen = new RoadNetworkGenerator(new RoadGenerator(
            new RoadSystemConfig("warm"), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        warmGen.setIncrementalCacheEnabled(false);
        warmGen.generatePreview(RoadNetworkBenchmarkFactory.chainNetwork(20), new FlatTerrainSampler(64));

        for (String id : scenarioIds) {
            RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
            RoadNetwork rawNet = spec.networkSupplier().get();
            RoadCrossingReconciler.reconcileCrossings(rawNet);
            RoadNetwork net = RoadCrossingMaterializer.materializeForSnapshot(rawNet);
            RoadSystemConfig config = spec.config();
            TerrainSampler baseTerrain = spec.terrain();

            RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
                config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            gen.setIncrementalCacheEnabled(false);

            // 1. Baseline generation without query recording
            long t0 = System.nanoTime();
            RoadNetworkGenerator.PreviewResult basePreview = gen.generatePreview(net, baseTerrain);
            double baseGenMs = (System.nanoTime() - t0) / 1_000_000.0;
            GenerationResultDigest baseDigest = GenerationResultDigest.capture(basePreview);

            // 2. Generation with complete delegating query recorder
            RecordingTerrainSampler recorder = new RecordingTerrainSampler(baseTerrain);
            long t1 = System.nanoTime();
            RoadNetworkGenerator.PreviewResult recPreview = gen.generatePreview(net, recorder);
            double recGenMs = (System.nanoTime() - t1) / 1_000_000.0;
            List<String> wrapperDiffs = baseDigest.diff(GenerationResultDigest.capture(recPreview), 20);
            assertEquals(List.of(), wrapperDiffs,
                id + " MCB01: RecordingTerrainSampler must preserve exact delegate semantics (0 digest diffs)");

            // 3. Replay validation of all recorded queries
            long t2 = System.nanoTime();
            boolean stillValid = recorder.validateAllRecorded(baseTerrain);
            double replayMs = (System.nanoTime() - t2) / 1_000_000.0;
            assertTrue(stillValid, id + " recorded queries must validate on unchanged terrain");

            System.out.printf(Locale.ROOT,
                "%s | %.2f ms | %.2f ms (+%.2f ms) | %d | %d | %d | %.2f ms | %d%n",
                id,
                baseGenMs,
                recGenMs,
                Math.max(0.0, recGenMs - baseGenMs),
                recorder.totalQueries,
                recorder.surfaceByCol.size() + recorder.columnTopByCol.size() + recorder.chunkLoadedByCol.size(),
                recorder.blockFlagsByPos.size(),
                replayMs,
                wrapperDiffs.size());
        }

        verifySubsurfaceFluidDecorationAndChunkLoadInvalidation();
    }

    /** MCB01: 地表标高不变，但地下障碍、流体、可清装饰或区块加载状态变化时，重放校验必须判定失效。 */
    private static void verifySubsurfaceFluidDecorationAndChunkLoadInvalidation() {
        AtomicBoolean undergroundObstruction = new AtomicBoolean(false);
        AtomicBoolean fluidPresent = new AtomicBoolean(false);
        AtomicBoolean clearableDeco = new AtomicBoolean(false);
        AtomicBoolean chunkLoaded = new AtomicBoolean(true);

        TerrainSampler dynamicTerrain = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) {
                return undergroundObstruction.get() || isWireObstruction(x, y, z);
            }
            @Override public boolean isFluidBlock(int x, int y, int z) { return fluidPresent.get(); }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return clearableDeco.get(); }
            @Override public boolean isChunkLoaded(int x, int z) { return chunkLoaded.get(); }
            @Override public boolean isChunkLoaded(Vec2d p) { return chunkLoaded.get(); }
        };

        RecordingTerrainSampler rec = new RecordingTerrainSampler(dynamicTerrain);
        // Probe each query kind directly (same surface Y = 64 throughout)
        rec.sampleLoadedSurfaceY(new Vec2d(5, 5));
        rec.sampleColumnTopY(new Vec2d(5, 5));
        rec.isConstructionVolumeObstruction(5, 65, 5);
        rec.isFluidBlock(5, 65, 5);
        rec.isRoadClearableDecoration(5, 65, 5);
        rec.isChunkLoaded(5, 5);
        assertTrue(rec.validateAllRecorded(dynamicTerrain));

        undergroundObstruction.set(true);
        assertFalse(rec.validateAllRecorded(dynamicTerrain), "Underground/volume obstruction change must invalidate");
        undergroundObstruction.set(false);

        fluidPresent.set(true);
        assertFalse(rec.validateAllRecorded(dynamicTerrain), "Fluid state change must invalidate");
        fluidPresent.set(false);

        clearableDeco.set(true);
        assertFalse(rec.validateAllRecorded(dynamicTerrain), "Clearable decoration state change must invalidate");
        clearableDeco.set(false);

        chunkLoaded.set(false);
        assertFalse(rec.validateAllRecorded(dynamicTerrain), "Chunk loaded state change must invalidate");
        chunkLoaded.set(true);
        assertTrue(rec.validateAllRecorded(dynamicTerrain));
    }

    /** MCB01: 完整委托并记录 TerrainSampler 的全部查询接口。 */
    private static final class RecordingTerrainSampler implements TerrainSampler {
        // Bit flags per 3D BlockPos (2 bits per boolean query: present-true vs present-false)
        private static final int SOLID_T = 1, SOLID_F = 1 << 1;
        private static final int WIRE_T = 1 << 2, WIRE_F = 1 << 3;
        private static final int FLUID_T = 1 << 4, FLUID_F = 1 << 5;
        private static final int GRAV_T = 1 << 6, GRAV_F = 1 << 7;
        private static final int VOL_OBS_T = 1 << 8, VOL_OBS_F = 1 << 9;
        private static final int DECO_T = 1 << 10, DECO_F = 1 << 11;

        private final TerrainSampler delegate;
        private final int recordedBottomY;
        private final int recordedTopY;
        long totalQueries;
        final Map<Long, Integer> surfaceByCol = new HashMap<>();
        final Map<Long, Integer> loadedSurfaceByCol = new HashMap<>();
        final Map<Long, Integer> columnTopByCol = new HashMap<>();
        final Map<Long, Integer> waterByCol = new HashMap<>();
        final Map<Long, Boolean> chunkLoadedByCol = new HashMap<>();
        final Map<Long, Integer> blockFlagsByPos = new HashMap<>();

        RecordingTerrainSampler(TerrainSampler delegate) {
            this.delegate = delegate;
            this.recordedBottomY = delegate.worldBottomY();
            this.recordedTopY = delegate.worldTopExclusiveY();
        }

        private static long packCol(int x, int z) {
            return (((long) x) << 32) ^ (z & 0xffffffffL);
        }

        private void recordFlag(int x, int y, int z, boolean value, int bitTrue, int bitFalse) {
            long k = BlockPos.asLong(x, y, z);
            int prev = blockFlagsByPos.getOrDefault(k, 0);
            blockFlagsByPos.put(k, prev | (value ? bitTrue : bitFalse));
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
            if (planPoint != null) {
                surfaceByCol.put(packCol((int) Math.floor(planPoint.x), (int) Math.floor(planPoint.y)), sy);
            }
            return sy;
        }

        @Override
        public int sampleColumnTopY(Vec2d planPoint) {
            totalQueries++;
            int top = delegate.sampleColumnTopY(planPoint);
            if (planPoint != null) {
                columnTopByCol.put(packCol((int) Math.floor(planPoint.x), (int) Math.floor(planPoint.y)), top);
            }
            return top;
        }

        @Override
        public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
            totalQueries++;
            OptionalInt w = delegate.findExposedWaterSurface(planPoint);
            if (planPoint != null) {
                waterByCol.put(
                    packCol((int) Math.floor(planPoint.x), (int) Math.floor(planPoint.y)),
                    w.isPresent() ? w.getAsInt() : Integer.MIN_VALUE);
            }
            return w;
        }

        @Override
        public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
            totalQueries++;
            OptionalInt loaded = delegate.sampleLoadedSurfaceY(planPoint);
            if (planPoint != null) {
                loadedSurfaceByCol.put(
                    packCol((int) Math.floor(planPoint.x), (int) Math.floor(planPoint.y)),
                    loaded.isPresent() ? loaded.getAsInt() : Integer.MIN_VALUE);
            }
            return loaded;
        }

        @Override
        public boolean isChunkLoaded(int worldX, int worldZ) {
            totalQueries++;
            boolean loaded = delegate.isChunkLoaded(worldX, worldZ);
            chunkLoadedByCol.put(packCol(worldX, worldZ), loaded);
            return loaded;
        }

        @Override
        public boolean isChunkLoaded(Vec2d planPoint) {
            totalQueries++;
            boolean loaded = delegate.isChunkLoaded(planPoint);
            if (planPoint != null) {
                chunkLoadedByCol.put(packCol((int) Math.floor(planPoint.x), (int) Math.floor(planPoint.y)), loaded);
            }
            return loaded;
        }

        @Override
        public boolean isSolidBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isSolidBlock(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, SOLID_T, SOLID_F);
            return v;
        }

        @Override
        public boolean isWireObstruction(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isWireObstruction(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, WIRE_T, WIRE_F);
            return v;
        }

        @Override
        public boolean isFluidBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isFluidBlock(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, FLUID_T, FLUID_F);
            return v;
        }

        @Override
        public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isGravityAffectedBlock(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, GRAV_T, GRAV_F);
            return v;
        }

        @Override
        public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isConstructionVolumeObstruction(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, VOL_OBS_T, VOL_OBS_F);
            return v;
        }

        @Override
        public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
            totalQueries++;
            boolean v = delegate.isRoadClearableDecoration(worldX, y, worldZ);
            recordFlag(worldX, y, worldZ, v, DECO_T, DECO_F);
            return v;
        }

        boolean validateAllRecorded(TerrainSampler current) {
            if (current.worldBottomY() != recordedBottomY || current.worldTopExclusiveY() != recordedTopY) {
                return false;
            }
            for (var e : surfaceByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                if (current.sampleSurfaceY(new Vec2d(x, z)) != e.getValue()) return false;
            }
            for (var e : loadedSurfaceByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                OptionalInt w = current.sampleLoadedSurfaceY(new Vec2d(x, z));
                if ((w.isPresent() ? w.getAsInt() : Integer.MIN_VALUE) != e.getValue()) return false;
            }
            for (var e : columnTopByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                if (current.sampleColumnTopY(new Vec2d(x, z)) != e.getValue()) return false;
            }
            for (var e : waterByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                OptionalInt w = current.findExposedWaterSurface(new Vec2d(x, z));
                if ((w.isPresent() ? w.getAsInt() : Integer.MIN_VALUE) != e.getValue()) return false;
            }
            for (var e : chunkLoadedByCol.entrySet()) {
                int x = (int) (e.getKey() >> 32);
                int z = (int) (long) e.getKey();
                if (current.isChunkLoaded(x, z) != e.getValue()) return false;
            }
            for (var e : blockFlagsByPos.entrySet()) {
                long k = e.getKey();
                int x = BlockPos.unpackLongX(k);
                int y = BlockPos.unpackLongY(k);
                int z = BlockPos.unpackLongZ(k);
                int mask = e.getValue();
                if ((mask & (SOLID_T | SOLID_F)) != 0 && current.isSolidBlock(x, y, z) != ((mask & SOLID_T) != 0)) return false;
                if ((mask & (WIRE_T | WIRE_F)) != 0 && current.isWireObstruction(x, y, z) != ((mask & WIRE_T) != 0)) return false;
                if ((mask & (FLUID_T | FLUID_F)) != 0 && current.isFluidBlock(x, y, z) != ((mask & FLUID_T) != 0)) return false;
                if ((mask & (GRAV_T | GRAV_F)) != 0 && current.isGravityAffectedBlock(x, y, z) != ((mask & GRAV_T) != 0)) return false;
                if ((mask & (VOL_OBS_T | VOL_OBS_F)) != 0 && current.isConstructionVolumeObstruction(x, y, z) != ((mask & VOL_OBS_T) != 0)) return false;
                if ((mask & (DECO_T | DECO_F)) != 0 && current.isRoadClearableDecoration(x, y, z) != ((mask & DECO_T) != 0)) return false;
            }
            return true;
        }
    }
}
