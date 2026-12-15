package com.plot.plugin.road.solid;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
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
     * TFB03: explicit design basis for EMBEDDED tunnel lights replacing an inner-face lining cell,
     * binding owner, authorized light material, and fallback structural lining material.
     */
    private final Map<BlockPos, com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign> embeddedTunnelLightDesigns =
        new java.util.LinkedHashMap<>();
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

    /**
     * IGB04: 创建当前实体图元模型的完全隔离副本，供增量缓存安全复用。
     */
    public RoadSolidModel copyForIncrementalReuse() {
        RoadSolidModel copy = new RoadSolidModel(this.maxDedupKeys);
        copy.copyAllFromForIncrementalReuse(this);
        return copy;
    }

    /**
     * IGB04: 将 {@code source} 的全部状态深拷贝到当前空模型中（供 final 字段 {@link com.plot.plugin.road.JunctionBlocks} 隔离复制）。
     */
    public void copyAllFromForIncrementalReuse(RoadSolidModel source) {
        if (source == null || source == this) {
            return;
        }
        this.primitives.clear();
        this.dedupKeys.clear();
        this.keyToIndex.clear();
        this.expectedTunnelCavity.clear();
        this.expectedTunnelLining.clear();
        this.embeddedTunnelLightDesigns.clear();
        this.primitives.addAll(source.primitives);
        this.dedupKeys.addAll(source.dedupKeys);
        this.keyToIndex.putAll(source.keyToIndex);
        this.expectedTunnelCavity.addAll(source.expectedTunnelCavity);
        this.expectedTunnelLining.addAll(source.expectedTunnelLining);
        this.embeddedTunnelLightDesigns.putAll(source.embeddedTunnelLightDesigns);
        this.coordinateService = source.coordinateService;
        this.droppedDueToLimit = source.droppedDueToLimit;
        this.overflowFlushCount = source.overflowFlushCount;
        this.limitLogged = source.limitLogged;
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
        return projectedBlock(primitive.planPoint(), primitive.elevation());
    }

    public BlockPos projectedBlock(Vec2d point, int elevation) {
        if (coordinateService != null) {
            return RoadVoxelRasterizer.toBlockPos(point, elevation, coordinateService);
        }
        return new BlockPos((int) Math.round(point.x), elevation, (int) Math.round(point.y));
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

    public void recordEmbeddedTunnelLight(
            Vec2d planPoint,
            int elevation,
            String ownerId,
            String lightMaterial,
            String fallbackLiningMaterial) {
        if (planPoint == null || lightMaterial == null || lightMaterial.isBlank()
                || fallbackLiningMaterial == null || fallbackLiningMaterial.isBlank()) {
            return;
        }
        BlockPos pos = expectationBlockPos(new RoadSolidPrimitive(
            planPoint, elevation, RoadSolidLayer.TUNNEL, fallbackLiningMaterial));
        embeddedTunnelLightDesigns.put(
            pos.toImmutable(),
            new com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign(
                ownerId, lightMaterial, fallbackLiningMaterial));
    }

    public Map<BlockPos, com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign> embeddedTunnelLightDesigns() {
        return Collections.unmodifiableMap(embeddedTunnelLightDesigns);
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
