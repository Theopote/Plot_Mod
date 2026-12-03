package com.plot.plugin.road.solid;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 道路实体图元集合（几何层输出，供 rasterizer 或未来 mesh exporter 消费）。
 */
public final class RoadSolidModel {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadSolidModel");
    static final int DEFAULT_MAX_DEDUP_KEYS = 100_000;

    /**
     * 去重表达到上限时的分块回调：调用方应先把当前图元落地，再 {@link #clear()}。
     * 未设置时超限图元会被丢弃。
     */
    @FunctionalInterface
    public interface OverflowHandler {
        void onCapacityReached(RoadSolidModel model);
    }

    private final int maxDedupKeys;
    private final List<RoadSolidPrimitive> primitives = new ArrayList<>();
    private final Set<String> dedupKeys = new LinkedHashSet<>();
    private final Map<String, Integer> keyToIndex = new HashMap<>();
    /**
     * 隧道设计期望（跨 overflow {@link #clear()} 保留）：与最终胜出图元无关。
     */
    private final Set<BlockPos> expectedTunnelCavity = new LinkedHashSet<>();
    private final Set<BlockPos> expectedTunnelLining = new LinkedHashSet<>();
    /**
     * TFA01/TFA03: design basis for EMBEDDED tunnel lights replacing an inner-face lining cell,
     * mapped to the original structural lining material for safe restoration if support is lost.
     */
    private final Map<BlockPos, String> embeddedTunnelLightFallbackLining = new java.util.LinkedHashMap<>();
    private OverflowHandler overflowHandler;
    private ICoordinateService coordinateService;
    private int droppedDueToLimit;
    private int overflowFlushCount;
    private boolean limitLogged;
    private java.util.function.Function<RoadSolidPrimitive, SurfaceOverlayAuthorization> overlayDesign;

    /** Planning scope supplied by the edge or junction facility planner. */
    public void setOverlayDesign(
            java.util.function.Function<RoadSolidPrimitive, SurfaceOverlayAuthorization> overlayDesign) {
        this.overlayDesign = overlayDesign;
    }

    public RoadSolidModel() {
        this(DEFAULT_MAX_DEDUP_KEYS);
    }

    public static int defaultMaxDedupKeys() {
        return DEFAULT_MAX_DEDUP_KEYS;
    }

    /** 测试与分块验证可传入更小上限。 */
    public RoadSolidModel(int maxDedupKeys) {
        this.maxDedupKeys = Math.max(1, maxDedupKeys);
    }

    public void setOverflowHandler(OverflowHandler overflowHandler) {
        this.overflowHandler = overflowHandler;
    }

    /** 去重键按投影后的世界格计算；null 时回退为画布 round。 */
    public void setCoordinateService(ICoordinateService coordinateService) {
        this.coordinateService = coordinateService;
    }

    public boolean add(RoadSolidPrimitive primitive) {
        if (primitive == null) {
            return false;
        }
        if (primitive.overlayAuthorization() == null && overlayDesign != null
                && (primitive.layer() == RoadSolidLayer.MARKING || primitive.layer() == RoadSolidLayer.GUARDRAIL)
                && !com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(primitive.materialId())) {
            SurfaceOverlayAuthorization authorization = overlayDesign.apply(primitive);
            primitive = new RoadSolidPrimitive(primitive.planPoint(), primitive.elevation(), primitive.layer(),
                primitive.materialId() != null || authorization == null ? primitive.materialId() : authorization.materialId(),
                primitive.materialPriority(), primitive.clearancePurpose(), authorization);
        }
        rememberTunnelExpectation(primitive);

        if (dedupKeys.size() >= maxDedupKeys) {
            flushOverflowChunk();
        }
        if (dedupKeys.size() >= maxDedupKeys) {
            droppedDueToLimit++;
            if (!limitLogged) {
                limitLogged = true;
                LOGGER.error(
                    "道路实体图元达到上限 {}，后续方块将被丢弃（已丢弃 {} 个）",
                    maxDedupKeys,
                    droppedDueToLimit);
            }
            return false;
        }

        String key = dedupKey(primitive);
        Integer existingIndex = keyToIndex.get(key);
        if (existingIndex != null) {
            RoadSolidPrimitive existing = primitives.get(existingIndex);
            // Match RoadPlacementRecorder's tie-break so chunk boundaries cannot
            // change the winning material at the same layer and world position.
            if (primitive.materialPriority() > existing.materialPriority()
                    || (primitive.materialPriority() == existing.materialPriority()
                        && primitive.materialId() != null
                        && (existing.materialId() == null
                            || primitive.materialId().compareTo(existing.materialId()) > 0))) {
                ClearancePurpose purpose = ClearancePurpose.preferProtected(
                    existing.clearancePurpose(), primitive.clearancePurpose());
                primitives.set(existingIndex, purpose == primitive.clearancePurpose()
                    ? primitive
                    : new RoadSolidPrimitive(
                        primitive.planPoint(),
                        primitive.elevation(),
                        primitive.layer(),
                        primitive.materialId(),
                        primitive.materialPriority(),
                        purpose, primitive.overlayAuthorization()));
                return true;
            }
            if (primitive.materialPriority() == existing.materialPriority()
                    && Objects.equals(primitive.materialId(), existing.materialId())) {
                ClearancePurpose merged = ClearancePurpose.preferProtected(
                    existing.clearancePurpose(), primitive.clearancePurpose());
                if (merged != existing.clearancePurpose()) {
                    primitives.set(existingIndex, new RoadSolidPrimitive(
                        existing.planPoint(),
                        existing.elevation(),
                        existing.layer(),
                        existing.materialId(),
                        existing.materialPriority(),
                        merged, existing.overlayAuthorization()));
                    return true;
                }
            }
            return false;
        }

        dedupKeys.add(key);
        keyToIndex.put(key, primitives.size());
        primitives.add(primitive);
        return true;
    }

    private String dedupKey(RoadSolidPrimitive primitive) {
        if (coordinateService == null) {
            return primitive.dedupKey();
        }
        BlockPos pos = RoadVoxelRasterizer.toBlockPos(
            primitive.planPoint(), primitive.elevation(), coordinateService);
        return primitive.layer().name()
            + '@' + pos.getX()
            + ',' + pos.getY()
            + ',' + pos.getZ();
    }

    private void rememberTunnelExpectation(RoadSolidPrimitive primitive) {
        if (primitive.layer() != RoadSolidLayer.TUNNEL) {
            return;
        }
        BlockPos pos = expectationBlockPos(primitive);
        String materialId = primitive.materialId();
        if ("minecraft:air".equals(materialId)
                && primitive.clearancePurpose() == ClearancePurpose.TUNNEL_INTERIOR) {
            expectedTunnelCavity.add(pos.toImmutable());
            return;
        }
        if (materialId != null
                && !"minecraft:air".equals(materialId)
                && primitive.materialPriority() >= RoadSolidMaterialPriority.STRUCTURAL
                && primitive.materialPriority() < RoadSolidMaterialPriority.DECORATIVE) {
            expectedTunnelLining.add(pos.toImmutable());
        }
    }

    private BlockPos expectationBlockPos(RoadSolidPrimitive primitive) {
        if (coordinateService != null) {
            return RoadVoxelRasterizer.toBlockPos(
                primitive.planPoint(), primitive.elevation(), coordinateService);
        }
        return new BlockPos(
            (int) Math.round(primitive.planPoint().x),
            primitive.elevation(),
            (int) Math.round(primitive.planPoint().y));
    }

    public Set<BlockPos> expectedTunnelCavityPositions() {
        return Collections.unmodifiableSet(expectedTunnelCavity);
    }

    public Set<BlockPos> expectedTunnelLiningPositions() {
        return Collections.unmodifiableSet(expectedTunnelLining);
    }

    /** TFA07: O(1) lookup across overflow flushes when coordinateService is bound. */
    public boolean hasCoordinateService() {
        return coordinateService != null;
    }

    public boolean hasExpectedTunnelLiningAt(int worldX, int y, int worldZ) {
        return expectedTunnelLining.contains(new BlockPos(worldX, y, worldZ));
    }

    public void recordEmbeddedTunnelLight(Vec2d planPoint, int elevation, String fallbackLiningMaterial) {
        if (planPoint == null || fallbackLiningMaterial == null || fallbackLiningMaterial.isBlank()) {
            return;
        }
        BlockPos pos = expectationBlockPos(new RoadSolidPrimitive(
            planPoint, elevation, RoadSolidLayer.TUNNEL, fallbackLiningMaterial));
        embeddedTunnelLightFallbackLining.put(pos.toImmutable(), fallbackLiningMaterial);
    }

    public Map<BlockPos, String> embeddedTunnelLightFallbackLining() {
        return Collections.unmodifiableMap(embeddedTunnelLightFallbackLining);
    }

    private void flushOverflowChunk() {
        if (overflowHandler == null || primitives.isEmpty()) {
            return;
        }
        overflowFlushCount++;
        LOGGER.info(
            "道路实体图元达到上限 {}，分块落地后继续（第 {} 块）",
            maxDedupKeys,
            overflowFlushCount);
        overflowHandler.onCapacityReached(this);
    }

    public boolean add(Vec2d planPoint, int elevation, RoadSolidLayer layer) {
        return add(new RoadSolidPrimitive(planPoint, elevation, layer));
    }

    public boolean add(Vec2d planPoint, int elevation, RoadSolidLayer layer, String materialId) {
        return add(new RoadSolidPrimitive(planPoint, elevation, layer, materialId));
    }

    public boolean add(
            Vec2d planPoint,
            int elevation,
            RoadSolidLayer layer,
            String materialId,
            int materialPriority) {
        return add(new RoadSolidPrimitive(planPoint, elevation, layer, materialId, materialPriority));
    }

    public boolean add(
            Vec2d planPoint,
            int elevation,
            RoadSolidLayer layer,
            String materialId,
            int materialPriority,
            ClearancePurpose clearancePurpose) {
        return add(new RoadSolidPrimitive(
            planPoint, elevation, layer, materialId, materialPriority, clearancePurpose));
    }

    /**
     * 沿法线方向铺设固定方块宽度的条带，横向步进按画布/世界缩放补偿。
     *
     * @param canvasUnitsPerBlock 1 个世界方块对应的画布坐标长度；1.0 表示画布单位已与方块对齐
     */
    public void addLateralStrip(
            Vec2d center,
            Vec2d leftNormal,
            int widthBlocks,
            int elevation,
            RoadSolidLayer layer,
            String materialId,
            double canvasUnitsPerBlock) {
        if (center == null || leftNormal == null || widthBlocks <= 0) {
            return;
        }
        double scale = canvasUnitsPerBlock > 1e-9 ? canvasUnitsPerBlock : 1.0;
        Vec2d normal = leftNormal.lengthSquared() > 1e-12
            ? leftNormal.normalize()
            : new Vec2d(0, 1);
        int minOffset = RoadDimensionUtils.minLateralOffset(widthBlocks);
        int maxOffset = RoadDimensionUtils.maxLateralOffset(widthBlocks);
        for (int lateral = minOffset; lateral <= maxOffset; lateral++) {
            add(center.add(normal.multiply(lateral * scale)), elevation, layer, materialId);
        }
    }

    public List<RoadSolidPrimitive> primitives() {
        return Collections.unmodifiableList(primitives);
    }

    public List<RoadSolidPrimitive> byLayer(RoadSolidLayer layer) {
        return primitives.stream()
            .filter(primitive -> primitive.layer() == layer)
            .collect(Collectors.toList());
    }

    public int count(RoadSolidLayer layer) {
        return (int) primitives.stream().filter(primitive -> primitive.layer() == layer).count();
    }

    public boolean isEmpty() {
        return primitives.isEmpty();
    }

    /** 因硬顶上限而丢弃的图元数量（去重命中不计入）。 */
    public int getDroppedDueToLimit() {
        return droppedDueToLimit;
    }

    public boolean isAtCapacity() {
        return dedupKeys.size() >= maxDedupKeys;
    }

    /** 因超限而分块落地的次数（不含最终一次 flush）。 */
    public int getOverflowFlushCount() {
        return overflowFlushCount;
    }

    /**
     * 清空所有图元和去重键，释放内存。保留 overflow handler，便于后续分块继续写入。
     */
    public void clear() {
        primitives.clear();
        dedupKeys.clear();
        keyToIndex.clear();
        droppedDueToLimit = 0;
        limitLogged = false;
    }

    /**
     * 分块 overflow 时移除非隧道图元，保留隧道层以便同层材质优先级在整条边内解析。
     */
    public void removeNonTunnelLayers() {
        primitives.removeIf(primitive -> primitive.layer() != RoadSolidLayer.TUNNEL);
        rebuildDedupIndex();
    }

    private void rebuildDedupIndex() {
        dedupKeys.clear();
        keyToIndex.clear();
        for (int i = 0; i < primitives.size(); i++) {
            String key = dedupKey(primitives.get(i));
            dedupKeys.add(key);
            keyToIndex.put(key, i);
        }
    }

    public void addAll(RoadSolidModel other) {
        if (other == null) {
            return;
        }
        for (RoadSolidPrimitive primitive : other.primitives) {
            add(primitive);
        }
        // 合并对端已丢弃计数（用于聚合结果可观测）
        this.droppedDueToLimit += other.droppedDueToLimit;
        if (other.limitLogged) {
            this.limitLogged = true;
        }
    }
}
