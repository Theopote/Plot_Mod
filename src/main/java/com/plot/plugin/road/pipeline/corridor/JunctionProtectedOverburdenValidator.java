package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.JunctionBlocks;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidPrimitive;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 硬验收：受保护洞腔列的天然覆土不得被非授权空气打穿；
 * 实际路面标高须与权威高程场一致；合法衬砌不得丢失。
 */
public final class JunctionProtectedOverburdenValidator {
    private JunctionProtectedOverburdenValidator() {
    }

    public record Metrics(
            int protectedOverburdenAirCount,
            int unexpectedSurfaceElevationCount,
            int missingAuthorizedLiningCount,
            int clearanceDesignConflictCount) {
    }

    /**
     * 合并后修复：封闭洞顶以上的非法空气落点一律撤销，保留天然覆土。
     * 走廊/边坡清障常把空气写进路口保护列覆土层，若不剔除会既打穿地表又误拦建造。
     *
     * @return 撤销的空气格数
     */
    public static int stripUnauthorizedOverburdenAir(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate) {
        return stripUnauthorizedOverburdenAir(blocks, aggregate, null);
    }

    public static int stripUnauthorizedOverburdenAir(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            ClearancePermissions sharedPermissions) {
        if (blocks == null || aggregate == null || aggregate.placementRecords == null) {
            return 0;
        }
        JunctionConstructionContext context = blocks.constructionContext();
        if (context == null) {
            return 0;
        }
        int stripped = 0;
        ClearancePermissions permissions = sharedPermissions != null
            ? sharedPermissions
            : ClearancePermissions.build(aggregate);
        for (ColumnKey column : context.protectedCavityColumns()) {
            if (column == null) {
                continue;
            }
            JunctionConstructionContext.ColumnRule rule = context.rule(column);
            if (rule == null
                    || rule.role() != JunctionConstructionContext.ColumnRole.ENCLOSED_TUNNEL) {
                continue;
            }
            Integer roofY = rule.cavityRoofY();
            if (roofY == null) {
                continue;
            }
            int surfaceY = rule.naturalSurfaceY();
            for (int y = roofY + 1; y <= surfaceY; y++) {
                BlockPos pos = new BlockPos(column.worldX(), y, column.worldZ());
                BlockRecord record = aggregate.placementRecords.get(pos);
                if (record == null || !"minecraft:air".equals(record.newBlockId)) {
                    continue;
                }
                // FVB04/FVD05: classify with protected overburden bounds.
                if (permissions.classify(pos, roofY, surfaceY) != ClearancePermission.ILLEGAL) {
                    continue;
                }
                aggregate.clearPlacement(pos);
                stripped++;
            }
        }
        return stripped;
    }

    public static Metrics evaluate(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            TerrainSampler terrain) {
        return evaluate(blocks, aggregate, terrain, null, null);
    }

    public static Metrics evaluate(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            TerrainSampler terrain,
            PlacementRecordColumnIndex sharedColumnIndex) {
        return evaluate(blocks, aggregate, terrain, sharedColumnIndex, null);
    }

    public static Metrics evaluate(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            TerrainSampler terrain,
            PlacementRecordColumnIndex sharedColumnIndex,
            FinalPlacementIndex sharedFinalIndex) {
        return evaluate(blocks, aggregate, terrain, sharedColumnIndex, sharedFinalIndex, null);
    }

    public static Metrics evaluate(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            TerrainSampler terrain,
            PlacementRecordColumnIndex sharedColumnIndex,
            FinalPlacementIndex sharedFinalIndex,
            ClearancePermissions sharedPermissions) {
        if (blocks == null) {
            return new Metrics(0, 0, 0, 0);
        }
        JunctionConstructionContext context = blocks.constructionContext();
        JunctionElevationField field = blocks.elevationField();
        int overburdenAir = 0;
        int elevationMismatch = 0;
        int missingLining = 0;
        int designConflicts = 0;
        ClearancePermissions permissions = sharedPermissions != null
            ? sharedPermissions
            : ClearancePermissions.build(aggregate);

        // 一次索引路口 solids，避免对每个 (column,y) 全表扫描。
        ColumnSolidIndex solidIndex = ColumnSolidIndex.from(blocks);
        PlacementRecordColumnIndex columnIndex = sharedColumnIndex != null
            ? sharedColumnIndex
            : (sharedFinalIndex != null
                ? sharedFinalIndex.placements()
                : PlacementRecordColumnIndex.build(aggregate));

        if (context != null && terrain != null) {
            for (ColumnKey column : context.protectedCavityColumns()) {
                if (column == null) {
                    continue;
                }
                JunctionConstructionContext.ColumnRule rule = context.rule(column);
                // 仅封闭洞腔列要求天然覆土完整；洞口/过渡列允许浅覆或露天，不计穿孔。
                if (rule != null
                        && rule.role() != JunctionConstructionContext.ColumnRole.ENCLOSED_TUNNEL) {
                    continue;
                }
                Integer roofY = rule != null ? rule.cavityRoofY() : null;
                int surfaceY = rule != null
                    ? rule.naturalSurfaceY()
                    : terrain.sampleSurfaceY(new Vec2d(column.worldX() + 0.5, column.worldZ() + 0.5));
                if (roofY == null) {
                    continue;
                }
                // 洞顶衬砌格在 cavityRoofY；覆土穿孔只计衬砌顶以上到自然地表。
                for (int y = roofY + 1; y <= surfaceY; y++) {
                    BlockPos pos = new BlockPos(column.worldX(), y, column.worldZ());
                    boolean air = aggregate != null
                        ? aggregate.placementRecords.containsKey(pos)
                            && "minecraft:air".equals(aggregate.placementRecords.get(pos).newBlockId)
                        : solidIndex.hasAir(column, y);
                    if (air) {
                        ClearancePermission permission = permissions.classify(pos, roofY, surfaceY);
                        if (permission == ClearancePermission.ILLEGAL) {
                            overburdenAir++;
                        } else if (permission == ClearancePermission.DESIGN_CONFLICT) {
                            designConflicts++;
                        }
                    }
                }
            }
        }

        if (field != null && field.targetYByColumn() != null) {
            for (var entry : field.targetYByColumn().entrySet()) {
                ColumnKey column = entry.getKey();
                Integer expectedY = entry.getValue();
                if (column == null || expectedY == null) {
                    continue;
                }
                if (!hasPavementAt(aggregate, solidIndex, column, expectedY)) {
                    if (hasAnyPavementInColumn(aggregate, columnIndex, solidIndex, column)) {
                        elevationMismatch++;
                    }
                }
            }
        }

        // 衬砌缺失只统计本路口范围内的期望格；优先复用共享 FinalPlacementIndex 列桶（FVB09）。
        missingLining = countMissingLiningInJunctionScope(blocks, aggregate, sharedFinalIndex);

        return new Metrics(overburdenAir, elevationMismatch, missingLining, designConflicts);
    }

    /**
     * 范围 = 保护洞腔列 ∪ 校验清单 expectedProtectedBlocks 所在列。
     * <p>
     * 不计 {@link RoadGenerationResult#expectedTunnelCavity}：连通清障把走廊衬砌合法打开为洞腔后，
     * 原 expectedTunnelLining 仍可能残留，不得当成「授权衬砌丢失」拦建造。
     */
    static int countMissingLiningInJunctionScope(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate) {
        return countMissingLiningInJunctionScope(blocks, aggregate, null);
    }

    static int countMissingLiningInJunctionScope(
            JunctionBlocks blocks,
            RoadGenerationResult aggregate,
            FinalPlacementIndex sharedIndex) {
        if (blocks == null || aggregate == null || aggregate.expectedTunnelLining == null
                || aggregate.expectedTunnelLining.isEmpty()) {
            return 0;
        }
        Set<ColumnKey> scopedColumns = new HashSet<>();
        JunctionConstructionContext context = blocks.constructionContext();
        if (context != null) {
            for (ColumnKey column : context.protectedCavityColumns()) {
                if (column != null) {
                    scopedColumns.add(column);
                }
            }
        }
        JunctionValidationManifest manifest = blocks.validationManifest();
        if (manifest != null && manifest.expectedProtectedBlocks() != null) {
            for (BlockPos pos : manifest.expectedProtectedBlocks()) {
                if (pos != null) {
                    scopedColumns.add(new ColumnKey(pos.getX(), pos.getZ()));
                }
            }
        }
        if (scopedColumns.isEmpty()) {
            return 0;
        }
        FinalPlacementIndex index = sharedIndex != null ? sharedIndex : FinalPlacementIndex.build(aggregate);
        int missing = 0;
        for (ColumnKey column : scopedColumns) {
            for (BlockPos pos : index.expectedLiningInColumn(column)) {
                if (TunnelFinalVoxelValidator.isMissingLiningHole(aggregate, pos)) {
                    missing++;
                }
            }
        }
        return missing;
    }

    enum ClearancePermission { LEGAL, ILLEGAL, DESIGN_CONFLICT }

    /**
     * One three-dimensional permission model shared by stripping and final acceptance.
     * Built once per VALIDATE strip phase and rebuilt once before acceptance (FVD06).
     */
    public static final class ClearancePermissions {
        private static final java.util.concurrent.atomic.AtomicInteger BUILD_COUNT =
            new java.util.concurrent.atomic.AtomicInteger();

        private final RoadGenerationResult aggregate;
        private final Map<ColumnKey, java.util.List<Map.Entry<BlockPos, Integer>>> headrooms = new HashMap<>();
        private final long buildNanos;

        private ClearancePermissions(
                RoadGenerationResult aggregate,
                Map<ColumnKey, java.util.List<Map.Entry<BlockPos, Integer>>> headrooms,
                long buildNanos) {
            this.aggregate = aggregate;
            this.headrooms.putAll(headrooms);
            this.buildNanos = buildNanos;
        }

        public static ClearancePermissions build(RoadGenerationResult aggregate) {
            long started = System.nanoTime();
            Map<ColumnKey, java.util.List<Map.Entry<BlockPos, Integer>>> headrooms = new HashMap<>();
            if (aggregate != null) {
                for (var entry : aggregate.openRoadClearanceTops.entrySet()) {
                    ExpectedRoadSurface design = aggregate.expectedRoadSurfaces.get(entry.getKey());
                    if (design != null && design.isStructuralSurface()) {
                        BlockPos pos = entry.getKey();
                        headrooms.computeIfAbsent(new ColumnKey(pos.getX(), pos.getZ()),
                            ignored -> new java.util.ArrayList<>()).add(entry);
                    }
                }
            }
            long elapsed = System.nanoTime() - started;
            BUILD_COUNT.incrementAndGet();
            return new ClearancePermissions(aggregate, headrooms, elapsed);
        }

        /** Test/metrics: how many times {@link #build} has been invoked in this JVM. */
        public static int buildCount() {
            return BUILD_COUNT.get();
        }

        static void resetBuildCountForTests() {
            BUILD_COUNT.set(0);
        }

        public long buildNanos() {
            return buildNanos;
        }

        ClearancePermission classify(BlockPos pos) {
            return classify(pos, null, Integer.MIN_VALUE);
        }

        /**
         * @param protectedRoofY enclosed tunnel roof (exclusive lower bound of overburden), or null
         * @param naturalSurfaceY natural surface inclusive upper bound when roof is present
         */
        ClearancePermission classify(BlockPos pos, Integer protectedRoofY, int naturalSurfaceY) {
            if (aggregate == null || pos == null) {
                return ClearancePermission.ILLEGAL;
            }
            boolean inProtectedOverburden = protectedRoofY != null
                && pos.getY() > protectedRoofY
                && pos.getY() <= naturalSurfaceY;
            boolean upperHeadroom = false;
            for (var room : headrooms.getOrDefault(new ColumnKey(pos.getX(), pos.getZ()), java.util.List.of())) {
                if (pos.getY() > room.getKey().getY() && pos.getY() <= room.getValue()) {
                    upperHeadroom = true;
                    break;
                }
            }
            boolean cavityDesign = aggregate.expectedTunnelCavity.contains(pos)
                || aggregate.expectedTunnelCavity.contains(pos.toImmutable());
            ExpectedRoadSurface pavement = aggregate.expectedRoadSurfaces.get(pos);
            if (pavement == null) {
                pavement = aggregate.expectedRoadSurfaces.get(pos.toImmutable());
            }
            boolean structuralConflict = aggregate.expectedTunnelLining.contains(pos)
                || aggregate.expectedTunnelLining.contains(pos.toImmutable())
                || (pavement != null && pavement.isStructuralSurface());

            if (inProtectedOverburden) {
                // FVD05: legal upper-road excavation vs illegal roof punch vs true conflict.
                if (upperHeadroom) {
                    return structuralConflict
                        ? ClearancePermission.DESIGN_CONFLICT
                        : ClearancePermission.LEGAL;
                }
                // Global cavity membership alone must not authorize deleting required overburden.
                if (cavityDesign) {
                    return ClearancePermission.DESIGN_CONFLICT;
                }
                return ClearancePermission.ILLEGAL;
            }

            if (!upperHeadroom && !cavityDesign) {
                return ClearancePermission.ILLEGAL;
            }
            return structuralConflict
                ? ClearancePermission.DESIGN_CONFLICT
                : ClearancePermission.LEGAL;
        }
    }

    private static long columnKey(int x, int z) {
        return (((long) x) << 32) ^ (z & 0xffffffffL);
    }

    private static boolean hasPavementAt(
            RoadGenerationResult aggregate,
            ColumnSolidIndex solidIndex,
            ColumnKey column,
            int y) {
        BlockPos pos = new BlockPos(column.worldX(), y, column.worldZ());
        if (aggregate != null && aggregate.placementRecords != null) {
            BlockRecord record = aggregate.placementRecords.get(pos);
            if (record != null && !"minecraft:air".equals(record.newBlockId)) {
                var layer = aggregate.placementLayers.get(pos);
                if (layer == null || JunctionSeamReconciliationPass.isStackedPavementLayer(layer)) {
                    return true;
                }
            }
            // 最终合并结果可用时只信 placementRecords，禁止回退生成阶段 solids 掩盖终态缺口。
            return false;
        }
        return solidIndex != null && solidIndex.hasPavement(column, y);
    }

    private static boolean hasAnyPavementInColumn(
            RoadGenerationResult aggregate,
            PlacementRecordColumnIndex columnIndex,
            ColumnSolidIndex solidIndex,
            ColumnKey column) {
        if (aggregate != null && aggregate.placementRecords != null) {
            if (columnIndex != null) {
                for (BlockPos pos : columnIndex.positionsInColumn(column.worldX(), column.worldZ())) {
                    RoadSolidLayer layer = columnIndex.layerAt(pos, aggregate);
                    if (!JunctionSeamReconciliationPass.isStackedPavementLayer(layer)) {
                        continue;
                    }
                    BlockRecord record = columnIndex.recordAt(pos);
                    if (record != null && !"minecraft:air".equals(record.newBlockId)) {
                        return true;
                    }
                }
            }
            return false;
        }
        return solidIndex != null && solidIndex.hasAnyPavement(column);
    }

    /** 路口 solids 按世界列索引，供硬验收 O(列×高度) 查询。 */
    private record ColumnSolidIndex(
            Map<Long, Set<Integer>> airYs,
            Map<Long, Set<Integer>> pavementYs) {

        static ColumnSolidIndex from(JunctionBlocks blocks) {
            Map<Long, Set<Integer>> air = new HashMap<>();
            Map<Long, Set<Integer>> pavement = new HashMap<>();
            if (blocks == null || blocks.getSolids() == null) {
                return new ColumnSolidIndex(air, pavement);
            }
            for (RoadSolidPrimitive p : blocks.getSolids().primitives()) {
                if (p == null || p.planPoint() == null) {
                    continue;
                }
                int wx = (int) Math.floor(p.planPoint().x);
                int wz = (int) Math.floor(p.planPoint().y);
                long key = columnKey(wx, wz);
                if ("minecraft:air".equals(p.materialId())) {
                    air.computeIfAbsent(key, ignored -> new HashSet<>()).add(p.elevation());
                    continue;
                }
                RoadSolidLayer layer = p.layer();
                if (layer == null || JunctionSeamReconciliationPass.isStackedPavementLayer(layer)) {
                    pavement.computeIfAbsent(key, ignored -> new HashSet<>()).add(p.elevation());
                }
            }
            return new ColumnSolidIndex(air, pavement);
        }

        boolean hasAir(ColumnKey column, int y) {
            Set<Integer> ys = airYs.get(columnKey(column.worldX(), column.worldZ()));
            return ys != null && ys.contains(y);
        }

        boolean hasPavement(ColumnKey column, int y) {
            Set<Integer> ys = pavementYs.get(columnKey(column.worldX(), column.worldZ()));
            return ys != null && ys.contains(y);
        }

        boolean hasAnyPavement(ColumnKey column) {
            Set<Integer> ys = pavementYs.get(columnKey(column.worldX(), column.worldZ()));
            return ys != null && !ys.isEmpty();
        }

        private static long columnKey(int x, int z) {
            return JunctionProtectedOverburdenValidator.columnKey(x, z);
        }
    }
}
