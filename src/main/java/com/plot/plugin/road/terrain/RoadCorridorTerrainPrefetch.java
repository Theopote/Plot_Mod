package com.plot.plugin.road.terrain;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.IIntegratedServerScheduler;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.geometry.RoadGeometrySampler;
import com.plot.plugin.road.pipeline.profile.NodeGroundHeightResolver;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 纵断面 / 预览用的道路走廊地形预取。
 * <p>
 * 按纵断面实际采样站与横断面偏移收集列；在集成服上分批加载区块并采样地面+裸露水面；
 * 结果按几何+地形世代缓存。不调整客户端视距。
 */
public final class RoadCorridorTerrainPrefetch {

    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadTerrainPrefetch");

    static final int MAX_COLUMNS = 24_000;
    private static final int CHUNKS_PER_SERVER_BATCH = 8;
    /** 单批最多同步加载/生成的新区块数；已加载区块可继续消费时间预算。 */
    private static final int MAX_NEW_CHUNKS_PER_BATCH = 2;
    private static final int COLUMNS_PER_SERVER_BATCH = 256;
    /** 单批服务端预算，避免大型路网卡死服务端 tick。 */
    private static final long SERVER_BATCH_BUDGET_NS = TimeUnit.MILLISECONDS.toNanos(4);

    private static final Object LOCK = new Object();
    private static final AtomicLong WORLD_TERRAIN_EPOCH = new AtomicLong(1L);
    /** TCB05: 世界重连/项目切换会话序号，避免同服务器同维度重连后误复用断开前的缓存。 */
    private static final AtomicLong WORLD_SESSION_NONCE = new AtomicLong(1L);
    /** LRB03: 锁外预取准备请求单调序号，防止晚完成的旧请求覆盖较新请求。 */
    private static final AtomicLong INFLIGHT_REQUEST_SEQ = new AtomicLong(0L);

    private static CacheEntry cache;
    private static InflightJob inflight;
    /** 最近一次预取覆盖的列 / 区块，供无缓存实体时的走廊邻近兜底失效。 */
    private static Set<Long> lastPrefetchColumnKeys = Set.of();
    private static Set<Long> lastPrefetchChunkKeys = Set.of();
    /** 当前预取 / 足迹所属维度 ID（如 {@code minecraft:overworld}）；跨维破坏不得误伤。 */
    private static String activeWorldKeyId;
    /** TCB01: 已完成完整预览的施工依赖区块集合（独立于 Level-1 预取缓存）。 */
    private static Set<Long> previewConstructionChunkKeys = Set.of();
    private static String previewConstructionWorldKeyId;
    /** TCC02: 在途预览任务的保守施工依赖区块集合（预览开始即注册，与已完成预览所有权分离）。 */
    private static Set<Long> inflightPreviewConstructionChunkKeys = Set.of();
    private static String inflightPreviewConstructionWorldKeyId;
    /** LRB01: 自上次预览基线/全量重置以来累计已确认的局部脏区块集合（不随单次局部重采而过早丢失）。 */
    private static final Set<Long> confirmedDirtyChunksSinceBaseline = new LinkedHashSet<>();
    /** APB05: 详细施工区块足迹尚未注册完成前的保守保护标志（此期间同维度任意方块变更直接递增 WORLD_TERRAIN_EPOCH）。 */
    private static boolean inflightPreviewDependencyPending = false;
    private static volatile IClientWorldAccess clientWorldAccess = IClientWorldAccess.unavailable();

    // TCA04 / Section 9 性能与失效遥测计数（轻量只读快照，不引入用户配置）
    private static volatile long lastColumnCollectNanos;
    private static volatile long lastPrefetchTotalNanos;
    private static volatile long maxServerBatchNanos;
    private static final AtomicLong LOCAL_INVALIDATION_COUNT = new AtomicLong();
    private static final AtomicLong FULL_INVALIDATION_COUNT = new AtomicLong();
    private static final AtomicLong LAST_LOCAL_EVICTED_COLUMNS = new AtomicLong();
    private static final AtomicLong STALE_DISCARD_COUNT = new AtomicLong();

    /** 由道路插件生命周期安装，避免本类直接依赖 MinecraftClient。 */
    public static void installClientWorldAccess(IClientWorldAccess access) {
        clientWorldAccess = access != null ? access : IClientWorldAccess.unavailable();
    }

    /** TCC03: 为任意原始世界会话键附加统一的会话重置序号（供 RoadPreviewManager 与预取共用）。 */
    public static String unifiedWorldSessionKey(String rawSessionKey) {
        if (rawSessionKey == null || rawSessionKey.isBlank()) {
            return "";
        }
        return rawSessionKey + "#s" + WORLD_SESSION_NONCE.get();
    }

    public static long worldSessionNonce() {
        return WORLD_SESSION_NONCE.get();
    }

    /** IGB05: 是否已安装客户端世界访问器（区分真实/模拟世界会话与纯 headless 单测环境）。 */
    public static boolean hasInstalledClientWorldAccess() {
        return clientWorldAccess != null && clientWorldAccess != IClientWorldAccess.unavailable();
    }

    public static String currentWorldSessionKey() {
        try {
            return unifiedWorldSessionKey(clientWorldAccess.worldSessionKey());
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** TCB05/TCC03: 断开重连、切项目或插件卸载时递增会话序号与地形世代并清空预取与依赖状态。 */
    public static void notifyWorldSessionReset() {
        WORLD_SESSION_NONCE.incrementAndGet();
        WORLD_TERRAIN_EPOCH.incrementAndGet();
        clear();
    }

    /** TCB01: 注册当前已完成完整预览的保守施工依赖区块集合（独立于地表预取覆盖）。 */
    public static void registerPreviewConstructionChunks(String worldKeyId, Set<Long> chunkKeys) {
        synchronized (LOCK) {
            previewConstructionWorldKeyId = worldKeyId;
            previewConstructionChunkKeys = chunkKeys != null && !chunkKeys.isEmpty()
                ? Set.copyOf(chunkKeys)
                : Set.of();
        }
    }

    /** TCB01: 清空已完成完整预览的施工依赖区块集合。 */
    public static void clearPreviewConstructionChunks() {
        synchronized (LOCK) {
            previewConstructionChunkKeys = Set.of();
            previewConstructionWorldKeyId = null;
        }
    }

    /** APB05: 在详细施工依赖区块集合计算完成前开启保守失效保护，消除点击预览到足迹注册之间的空窗。 */
    public static void markInflightPreviewDependencyPending(String worldKeyId) {
        synchronized (LOCK) {
            inflightPreviewConstructionWorldKeyId = worldKeyId;
            inflightPreviewDependencyPending = true;
        }
    }

    /** APB05: 测试/诊断用，查询是否正处于详细施工依赖注册前的保守保护窗口。 */
    public static boolean isInflightPreviewDependencyPending() {
        synchronized (LOCK) {
            return inflightPreviewDependencyPending;
        }
    }

    /** TCC02: 预览任务开始时立即注册保守在途施工依赖区块集合。 */
    public static void registerInflightPreviewConstructionChunks(String worldKeyId, Set<Long> chunkKeys) {
        synchronized (LOCK) {
            inflightPreviewConstructionWorldKeyId = worldKeyId;
            inflightPreviewConstructionChunkKeys = chunkKeys != null && !chunkKeys.isEmpty()
                ? Set.copyOf(chunkKeys)
                : Set.of();
            inflightPreviewDependencyPending = false;
        }
    }

    /** BGE03: 将 L1/L2 实际采集依赖区块与额外世界方块查询依赖并入在途保护集合（只增不减）。 */
    public static void expandInflightPreviewConstructionChunks(String worldKeyId, Set<Long> additionalChunkKeys) {
        if (additionalChunkKeys == null || additionalChunkKeys.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            if (inflightPreviewConstructionWorldKeyId != null
                    && worldKeyId != null
                    && !inflightPreviewConstructionWorldKeyId.equals(worldKeyId)) {
                return;
            }
            if (inflightPreviewConstructionWorldKeyId == null && worldKeyId != null) {
                inflightPreviewConstructionWorldKeyId = worldKeyId;
            }
            LinkedHashSet<Long> merged = new LinkedHashSet<>(inflightPreviewConstructionChunkKeys);
            merged.addAll(additionalChunkKeys);
            inflightPreviewConstructionChunkKeys = Set.copyOf(merged);
            inflightPreviewDependencyPending = false;
        }
    }

    /** BGE03: 诊断/测试用，返回当前在途保护区块集合只读快照。 */
    public static Set<Long> inflightPreviewConstructionChunksSnapshot() {
        synchronized (LOCK) {
            return inflightPreviewConstructionChunkKeys;
        }
    }

    /** TCC02: 清空在途预览任务的施工依赖区块集合。 */
    public static void clearInflightPreviewConstructionChunks() {
        synchronized (LOCK) {
            inflightPreviewConstructionChunkKeys = Set.of();
            inflightPreviewConstructionWorldKeyId = null;
            inflightPreviewDependencyPending = false;
            confirmedDirtyChunksSinceBaseline.clear();
        }
    }

    /** LRB03 / BGE03: 原子交接在途施工依赖到已完成预览施工依赖（并入在途已扩展的 L1/L2 依赖区块，无检测空窗）。 */
    public static void promoteInflightToCompletedPreviewConstructionChunks(
            String worldKeyId, Set<Long> completedChunks) {
        synchronized (LOCK) {
            LinkedHashSet<Long> merged = new LinkedHashSet<>();
            if (completedChunks != null) {
                merged.addAll(completedChunks);
            }
            if (!inflightPreviewConstructionChunkKeys.isEmpty()
                    && (inflightPreviewConstructionWorldKeyId == null
                        || worldKeyId == null
                        || inflightPreviewConstructionWorldKeyId.equals(worldKeyId))) {
                merged.addAll(inflightPreviewConstructionChunkKeys);
            }
            previewConstructionWorldKeyId = worldKeyId;
            previewConstructionChunkKeys = !merged.isEmpty()
                ? Set.copyOf(merged)
                : Set.of();
            inflightPreviewConstructionChunkKeys = Set.of();
            inflightPreviewConstructionWorldKeyId = null;
            inflightPreviewDependencyPending = false;
            confirmedDirtyChunksSinceBaseline.clear();
        }
    }

    /** LRB01: 返回自上次基线以来累计已确认局部失效的脏区块只读快照（合并当前缓存脏区块）。 */
    public static Set<Long> dirtyChunkKeysSnapshot() {
        synchronized (LOCK) {
            boolean hasCacheDirty = cache != null && !cache.dirtyChunks.isEmpty();
            if (confirmedDirtyChunksSinceBaseline.isEmpty() && !hasCacheDirty) {
                return Set.of();
            }
            LinkedHashSet<Long> merged = new LinkedHashSet<>(confirmedDirtyChunksSinceBaseline);
            if (hasCacheDirty) {
                merged.addAll(cache.dirtyChunks);
            }
            return Set.copyOf(merged);
        }
    }

    /** LRB01: 预览/探针基线刷新完成后，清理已消费的累计脏区块历史。 */
    public static void clearConfirmedDirtyChunksBaseline() {
        synchronized (LOCK) {
            confirmedDirtyChunksSinceBaseline.clear();
        }
    }

    /** LRB02: 连续区块级线段覆盖，纳入实际最大断面半宽（含 VCS）、边坡最大水平跑距与路口圆角/广场范围。 */
    public static Set<Long> computeConservativeNetworkChunkFootprint(
            RoadNetwork network, ICoordinateService coordinates, int chunkMargin) {
        return computeConservativeNetworkChunkFootprint(network, coordinates, null, chunkMargin);
    }

    public static Set<Long> computeConservativeNetworkChunkFootprint(
            RoadNetwork network,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            int extraChunkMargin) {
        return computeConservativeNetworkChunkFootprint(
            network, coordinates, config, extraChunkMargin,
            com.plot.plugin.road.async.RoadPreviewCancellationToken.none());
    }

    /** APB09: 支持协作式取消检查点的保守施工区块足迹计算（节点/边遍历内周期性检查取消）。 */
    public static Set<Long> computeConservativeNetworkChunkFootprint(
            RoadNetwork network,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            int extraChunkMargin,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (network == null) {
            return Set.of();
        }
        int baseMargin = Math.max(0, extraChunkMargin);
        double slopeMaxRun = (config != null && config.isIncludeSlopeBatter())
            ? Math.max(0.0, config.getSlopeBatterMaxRunBlocks())
            : 8.0;
        LinkedHashSet<Long> chunks = new LinkedHashSet<>();
        var localScope = com.plot.plugin.road.station.RoadStationingReadCache.activeFor(network) == null
            ? new com.plot.plugin.road.station.RoadStationingReadCache(network).activate()
            : null;
        try {
            int nodeCount = 0;
            for (RoadNode node : network.getNodes().values()) {
                if ((++nodeCount & 0x3F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (node != null && node.getPosition() != null) {
                    BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(node.getPosition(), coordinates);
                    double nodeExtent = Math.max(
                        node.getEffectivePlazaRadius(4.0),
                        node.getEffectiveCornerRadius(0.0));
                    int nodeMargin = Math.max(baseMargin + 1, (int) Math.ceil((nodeExtent + slopeMaxRun + 4.0) / 16.0));
                    addChunkWithMargin(chunks, bp.getX() >> 4, bp.getZ() >> 4, nodeMargin);
                }
            }
            cancel.throwIfCancelled();
            int edgeCount = 0;
            for (RoadEdge edge : network.getEdges().values()) {
                if ((++edgeCount & 0x0F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (edge == null) {
                    continue;
                }
                List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
                if (path.isEmpty()) {
                    path = edge.getCenterlinePoints();
                }
                if (path == null || path.isEmpty()) {
                    continue;
                }
                double maxHalfWidth = computeMaxEdgeHalfWidth(network, edge, config);
                // LRB02: 覆盖实际最大断面半宽（含路肩/人行道/自行车道/VCS）+ 边坡最大水平跑距 + 隧道/结构外缘 4 格
                int edgeChunkMargin = Math.max(baseMargin, (int) Math.ceil((maxHalfWidth + slopeMaxRun + 4.0) / 16.0));
                BlockPos prevBp = null;
                for (Vec2d pt : path) {
                    if (pt == null) {
                        continue;
                    }
                    BlockPos currBp = WorldCoordinateUtils.canvasToBlockXZ(pt, coordinates);
                    if (prevBp == null) {
                        addChunkWithMargin(chunks, currBp.getX() >> 4, currBp.getZ() >> 4, edgeChunkMargin);
                    } else {
                        rasterizeChunkSegment(chunks, prevBp.getX(), prevBp.getZ(), currBp.getX(), currBp.getZ(), edgeChunkMargin);
                    }
                    prevBp = currBp;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }
        return Set.copyOf(chunks);
    }

    private static double computeMaxEdgeHalfWidth(
            RoadNetwork network, RoadEdge edge, RoadSystemConfig config) {
        if (config == null) {
            return 8.0;
        }
        double maxHalf = RoadDimensionUtils.halfExtentFromCenter(
            RoadModelUtils.resolveCrossSection(network, edge, config).totalHardSurfaceWidthBlocks());
        com.plot.plugin.road.model.Road road = network.getRoadForEdge(edge);
        if (road != null && road.getVariableCrossSections() != null
                && !road.getVariableCrossSections().isEmpty()) {
            for (var stationSection : road.getVariableCrossSections().getStations()) {
                if (stationSection != null && stationSection.getCrossSection() != null) {
                    int w = stationSection.getCrossSection().resolve(config).totalHardSurfaceWidthBlocks();
                    maxHalf = Math.max(maxHalf, RoadDimensionUtils.halfExtentFromCenter(w));
                }
            }
        }
        return maxHalf;
    }

    private static void rasterizeChunkSegment(
            Set<Long> chunks, int x0, int z0, int x1, int z1, int chunkMargin) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double dist = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(dist / 8.0));
        int lastCx = Integer.MIN_VALUE;
        int lastCz = Integer.MIN_VALUE;
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int bx = (int) Math.round(x0 + dx * t);
            int bz = (int) Math.round(z0 + dz * t);
            int cx = bx >> 4;
            int cz = bz >> 4;
            if (cx != lastCx || cz != lastCz) {
                addChunkWithMargin(chunks, cx, cz, chunkMargin);
                lastCx = cx;
                lastCz = cz;
            }
        }
    }

    private static void addChunkWithMargin(Set<Long> chunks, int cx, int cz, int margin) {
        for (int dx = -margin; dx <= margin; dx++) {
            for (int dz = -margin; dz <= margin; dz++) {
                chunks.add((((long) (cx + dx)) & 0xffffffffL)
                    | ((((long) (cz + dz)) & 0xffffffffL) << 32));
            }
        }
    }

    /** TCB01: 由实际放置坐标（或道路控制点）计算带保守边距的区块键集合。 */
    public static Set<Long> computeConservativeChunkFootprint(
            java.util.Collection<BlockPos> positions, int chunkMargin) {
        if (positions == null || positions.isEmpty()) {
            return Set.of();
        }
        int margin = Math.max(0, chunkMargin);
        LinkedHashSet<Long> chunks = new LinkedHashSet<>();
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            int cx = pos.getX() >> 4;
            int cz = pos.getZ() >> 4;
            for (int dx = -margin; dx <= margin; dx++) {
                for (int dz = -margin; dz <= margin; dz++) {
                    chunks.add((((long) (cx + dx)) & 0xffffffffL)
                        | ((((long) (cz + dz)) & 0xffffffffL) << 32));
                }
            }
        }
        return Set.copyOf(chunks);
    }

    /** TCB03: 返回已确认局部失效累计次数，供 UI 重算链路区分局部已确认修改与未知探针变化。 */
    public static long localInvalidationCount() {
        return LOCAL_INVALIDATION_COUNT.get();
    }

    public enum Coverage {
        /** 全部目标地表列已纳入快照（仅 Level-1 地表+水面，非三维施工体素快照）。 */
        COMPLETE,
        /** 因列上限截断或局部区块失效，只覆盖部分目标地表列。 */
        PARTIAL,
        /** 无可用列。 */
        EMPTY
    }

    /**
     * TCA02: 显式区分地表预取完备度与施工依赖就绪度，禁止将有限地表缓存误认为完整三维世界快照。
     */
    public enum Readiness {
        /** 无可用预取数据。 */
        NONE,
        /** 地表/水面部分覆盖（截断或存在局部失效区块），缺失列走实时 fallback。 */
        SURFACE_PARTIAL,
        /** 全部目标地表/水面列就绪；3D 固体/流体/重力/净空仍由实时 fallback 提供。 */
        SURFACE_COMPLETE
    }

    /** Section 9: 走廊地形预取遥测快照。 */
    public record MetricsSnapshot(
            long lastColumnCollectNanos,
            long lastPrefetchTotalNanos,
            long maxServerBatchNanos,
            long localInvalidationCount,
            long fullInvalidationCount,
            long lastLocalEvictedColumns,
            long staleDiscardCount) {
    }

    public static MetricsSnapshot metricsSnapshot() {
        return new MetricsSnapshot(
            lastColumnCollectNanos,
            lastPrefetchTotalNanos,
            maxServerBatchNanos,
            LOCAL_INVALIDATION_COUNT.get(),
            FULL_INVALIDATION_COUNT.get(),
            LAST_LOCAL_EVICTED_COLUMNS.get(),
            STALE_DISCARD_COUNT.get());
    }

    public static void resetMetricsForTest() {
        lastColumnCollectNanos = 0L;
        lastPrefetchTotalNanos = 0L;
        maxServerBatchNanos = 0L;
        LOCAL_INVALIDATION_COUNT.set(0L);
        FULL_INVALIDATION_COUNT.set(0L);
        LAST_LOCAL_EVICTED_COLUMNS.set(0L);
        STALE_DISCARD_COUNT.set(0L);
    }

    /**
     * @param columnCount          已写入快照的列数（known）
     * @param targetColumnCount    本轮目标列数
     * @param uncoveredColumnCount 未覆盖列数（target - known，截断或局部失效）
     */
    public record PrefetchStatus(
            Coverage coverage,
            int columnCount,
            boolean truncated,
            int targetColumnCount,
            int uncoveredColumnCount) {
        public PrefetchStatus(Coverage coverage, int columnCount, boolean truncated) {
            this(
                coverage,
                columnCount,
                truncated,
                columnCount,
                Math.max(0, truncated ? 1 : 0));
        }

        public static PrefetchStatus empty() {
            return new PrefetchStatus(Coverage.EMPTY, 0, false, 0, 0);
        }

        public static PrefetchStatus of(
                Coverage coverage,
                int knownColumns,
                int targetColumns,
                boolean truncated) {
            int target = Math.max(0, targetColumns);
            int known = Math.max(0, knownColumns);
            int uncovered = Math.max(0, target - known);
            Coverage effective = (known <= 0)
                ? Coverage.EMPTY
                : ((truncated || uncovered > 0) ? Coverage.PARTIAL : coverage);
            return new PrefetchStatus(effective, known, truncated, target, uncovered);
        }

        public boolean isUsable() {
            return coverage == Coverage.COMPLETE || coverage == Coverage.PARTIAL;
        }

        /** TCA02: 地表预取语义状态（永不宣称 3D 施工依赖已完整快照）。 */
        public Readiness readiness() {
            return switch (coverage) {
                case COMPLETE -> Readiness.SURFACE_COMPLETE;
                case PARTIAL -> Readiness.SURFACE_PARTIAL;
                case EMPTY -> Readiness.NONE;
            };
        }

        /** TCA02: 地表预取永远不是完整 3D 施工快照，3D 固体/流体/重力/净空必须走实时 fallback。 */
        public boolean coversConstructionVoxels() {
            return false;
        }
    }

    private RoadCorridorTerrainPrefetch() {
    }

    /** 世界方块 / 推土等地形变更时调用，保守使全部预取缓存失效。 */
    public static void notifyWorldTerrainChanged() {
        WORLD_TERRAIN_EPOCH.incrementAndGet();
        FULL_INVALIDATION_COUNT.incrementAndGet();
        synchronized (LOCK) {
            cache = null;
            if (inflight != null) {
                inflight.cancelled = true;
            }
            inflight = null;
            lastPrefetchColumnKeys = Set.of();
            lastPrefetchChunkKeys = Set.of();
            activeWorldKeyId = null;
        }
        LOGGER.debug("走廊地形预取已因世界地形变更全量失效 (epoch={})", WORLD_TERRAIN_EPOCH.get());
    }

    /**
     * 玩家或工具改动单个世界方块时调用：
     * <ul>
     *   <li>TCA04: 分别检查已完成缓存 {@link #cache} 与在途任务 {@link #inflight} 的独立空间覆盖；</li>
     *   <li>若命中已完成缓存的某个区块，仅局部驱逐该区块列并将缓存降级为 {@link Coverage#PARTIAL}，
     *       同时递增 {@link #WORLD_TERRAIN_EPOCH} 以触发建造预览失效（TCA01）；</li>
     *   <li>若命中在途任务，标记该区块为脏，防止旧任务覆盖较新地形；</li>
     *   <li>若命中无实体缓存时的测试足迹或驱逐后为空，保守回退到全量失效。</li>
     * </ul>
     *
     * @return 是否因邻近走廊而触发失效
     */
    public static boolean notifyWorldBlockChanged(BlockPos pos) {
        return notifyWorldBlockChanged((String) null, pos);
    }

    /**
     * 带维度的方块变更通知：世界键与当前预取足迹不一致时直接忽略。
     */
    public static boolean notifyWorldBlockChanged(RegistryKey<World> worldKey, BlockPos pos) {
        String worldKeyId = worldKey != null && worldKey.getValue() != null
            ? worldKey.getValue().toString()
            : null;
        return notifyWorldBlockChanged(worldKeyId, pos);
    }

    /**
     * 带维度 ID 的方块变更通知（单测可避免触发 Minecraft 世界常量初始化）。
     */
    public static boolean notifyWorldBlockChanged(String worldKeyId, BlockPos pos) {
        if (pos == null) {
            return false;
        }
        long columnKey = PrefetchedGroundTerrainSampler.packColumn(pos.getX(), pos.getZ());
        long chunkKey = packChunkKey(pos.getX(), pos.getZ());
        boolean fallbackFullInvalidate = false;
        boolean handledLocally = false;
        int evicted = 0;

        synchronized (LOCK) {
            boolean hitCache = cache != null
                && worldKeyMatches(worldKeyId, cache.worldKeyId)
                && (cache.chunkKeys.contains(chunkKey) || cache.columnKeys.contains(columnKey));
            boolean hitInflight = inflight != null
                && !inflight.cancelled
                && worldKeyMatches(worldKeyId, inflight.worldKeyId)
                && inflight.chunkKeySet.contains(chunkKey);
            boolean hitPreviewConstruction = !previewConstructionChunkKeys.isEmpty()
                && worldKeyMatches(worldKeyId, previewConstructionWorldKeyId)
                && previewConstructionChunkKeys.contains(chunkKey);
            boolean hitInflightPreviewConstruction =
                (inflightPreviewDependencyPending && worldKeyMatches(worldKeyId, inflightPreviewConstructionWorldKeyId))
                || (!inflightPreviewConstructionChunkKeys.isEmpty()
                    && worldKeyMatches(worldKeyId, inflightPreviewConstructionWorldKeyId)
                    && inflightPreviewConstructionChunkKeys.contains(chunkKey));

            if (hitCache || hitInflight || hitPreviewConstruction || hitInflightPreviewConstruction) {
                long newEpoch = WORLD_TERRAIN_EPOCH.incrementAndGet();
                confirmedDirtyChunksSinceBaseline.add(chunkKey);
                if (hitCache) {
                    evicted = cache.builder.removeColumnsInChunk(chunkKey);
                    cache.dirtyChunks.add(chunkKey);
                    cache.epoch = newEpoch;
                    int remaining = cache.builder.knownCount();
                    if (remaining <= 0) {
                        cache = null;
                        lastPrefetchColumnKeys = Set.of();
                        lastPrefetchChunkKeys = Set.of();
                    } else {
                        // TCB02: 锁内原子发布新不可变快照
                        cache.snapshot = cache.builder.toImmutableSnapshot();
                        cache.status = PrefetchStatus.of(
                            Coverage.PARTIAL,
                            remaining,
                            cache.targetColumnCount,
                            cache.truncated);
                    }
                    LOCAL_INVALIDATION_COUNT.incrementAndGet();
                    LAST_LOCAL_EVICTED_COLUMNS.set(evicted);
                    handledLocally = true;
                } else if ((hitPreviewConstruction || hitInflightPreviewConstruction) && cache != null
                        && worldKeyMatches(worldKeyId, cache.worldKeyId)) {
                    // TCB01/TCC02: 命中施工依赖但未命中 Level-1 预取块时，推进 cache.epoch 保持无关预取列可用
                    cache.epoch = newEpoch;
                }
                if (hitInflight) {
                    inflight.dirtyChunks.add(chunkKey);
                    handledLocally = true;
                }
                if (hitPreviewConstruction || hitInflightPreviewConstruction) {
                    LOCAL_INVALIDATION_COUNT.incrementAndGet();
                    handledLocally = true;
                }
            } else {
                // 兼容仅注册了足迹但尚未形成 CacheEntry 的场景
                if (worldKeyMatches(worldKeyId, activeWorldKeyId)
                        && (lastPrefetchColumnKeys.contains(columnKey)
                            || lastPrefetchChunkKeys.contains(chunkKey))) {
                    fallbackFullInvalidate = true;
                }
            }
        }
        if (fallbackFullInvalidate) {
            notifyWorldTerrainChanged();
            LOGGER.debug("走廊邻近方块变更（足迹兜底），预取已全量失效: {}", pos);
            return true;
        }
        if (handledLocally) {
            LOGGER.debug("走廊局部区块失效: pos={} chunk={} evictedColumns={} epoch={}",
                pos, chunkKey, evicted, WORLD_TERRAIN_EPOCH.get());
            return true;
        }
        return false;
    }

    private static boolean worldKeyMatches(String incomingWorldKeyId, String entryWorldKeyId) {
        return incomingWorldKeyId == null
            || entryWorldKeyId == null
            || incomingWorldKeyId.equals(entryWorldKeyId);
    }

    /** 测试：最近一次预取足迹列数。 */
    static int lastPrefetchColumnKeyCountForTest() {
        synchronized (LOCK) {
            return lastPrefetchColumnKeys.size();
        }
    }

    static void rememberPrefetchFootprintForTest(Set<Long> columns, Set<Long> chunks) {
        synchronized (LOCK) {
            lastPrefetchColumnKeys = columns != null ? Set.copyOf(columns) : Set.of();
            lastPrefetchChunkKeys = chunks != null ? Set.copyOf(chunks) : Set.of();
        }
    }

    /** 当前世界地形世代（纳入缓存指纹）。 */
    public static long worldTerrainEpoch() {
        return WORLD_TERRAIN_EPOCH.get();
    }

    /**
     * 非阻塞解析采样器：缓存命中则包装返回；否则启动后台预取并立即返回客户端采样器。
     */
    public static TerrainSampler resolve(
            RoadNetwork network,
            World clientWorld,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            RoadGeometrySampler.CanvasUnitsPerBlockEstimator unitsEstimator,
            TerrainSampler clientSampler) {
        if (network == null || clientWorld == null || clientSampler == null) {
            return clientSampler;
        }
        if (config == null || unitsEstimator == null || coordinates == null) {
            return clientSampler;
        }
        String sessionKey = currentWorldSessionKey();
        // TCB05: 空世界会话身份拒绝跨会话缓存复用，退回实时采样
        if (sessionKey.isBlank()) {
            return clientSampler;
        }
        String baseKey = baseFingerprint(network, clientWorld, config, coordinates, sessionKey);
        CacheEntry hit = takeReadyEntry(baseKey, sessionKey);
        if (hit == null) {
            // LRA03: 在全局地形缓存锁外收集采样列，提交任务前重新校验会话与地形世代
            startInflightOutsideLock(
                baseKey, sessionKey, network, clientWorld, coordinates, config, unitsEstimator);
            return clientSampler;
        }
        // TCB02: 原子读取不可变快照，无锁构造采样器，不与局部驱逐竞争
        PrefetchedGroundTerrainSampler.ColumnSnapshot snapshot = hit.snapshot;
        if (snapshot == null || snapshot.isEmpty()) {
            return clientSampler;
        }
        // TCA04: 若存在局部失效区块，立即可用未受影响列，同时仅增量重采脏区块
        synchronized (LOCK) {
            if (!hit.dirtyChunks.isEmpty()) {
                ensureDirtyRepairInflightLocked(hit, clientWorld);
            }
        }
        return new PrefetchedGroundTerrainSampler(clientSampler, coordinates, snapshot);
    }

    public static boolean isCacheReady(
            RoadNetwork network,
            World world,
            RoadSystemConfig config,
            ICoordinateService coordinates) {
        PrefetchStatus status = cacheStatus(network, world, config, coordinates);
        return status.isUsable();
    }

    public static PrefetchStatus cacheStatus(
            RoadNetwork network,
            World world,
            RoadSystemConfig config,
            ICoordinateService coordinates) {
        if (network == null || world == null) {
            return PrefetchStatus.empty();
        }
        String sessionKey = currentWorldSessionKey();
        String baseKey = baseFingerprint(network, world, config, coordinates, sessionKey);
        CacheEntry hit = takeReadyEntry(baseKey, sessionKey);
        if (hit == null) {
            return PrefetchStatus.empty();
        }
        return hit.status;
    }

    /** 是否有尚未完成的预取任务。 */
    public static boolean isPrefetchPending() {
        synchronized (LOCK) {
            return inflight != null && !inflight.completed;
        }
    }

    /**
     * 客户端每帧轮询：若预取刚完成则调用 {@code onReady}（调用方应已在客户端线程）。
     *
     * @return 是否刚完成一次可用预取
     */
    public static boolean pollCompleted(Runnable onReady) {
        CacheEntry promoted;
        synchronized (LOCK) {
            if (inflight == null || !inflight.completed) {
                return false;
            }
            InflightJob done = inflight;
            inflight = null;
            promoted = promoteCompletedJobLocked(done, currentWorldSessionKey());
        }
        if (promoted != null && onReady != null) {
            onReady.run();
        }
        return promoted != null && promoted.status.isUsable();
    }

    /**
     * TCA03/TCA04: 校验会话身份、取消标记与脏区块后发布预取结果；
     * 过时会话或已被取消的任务一律丢弃并计入 {@link #STALE_DISCARD_COUNT}。
     */
    private static CacheEntry promoteCompletedJobLocked(InflightJob done, String activeSessionKey) {
        if (done == null || done.cancelled) {
            STALE_DISCARD_COUNT.incrementAndGet();
            return null;
        }
        // TCB05: 空会话身份或跨会话延迟任务一律拒绝发布
        if (activeSessionKey == null || activeSessionKey.isBlank()
                || done.worldSessionKey.isBlank()
                || !done.worldSessionKey.equals(activeSessionKey)) {
            STALE_DISCARD_COUNT.incrementAndGet();
            LOGGER.debug("丢弃空会话或跨世界会话的延迟预取结果: jobSession={} currentSession={}",
                done.worldSessionKey, activeSessionKey);
            return null;
        }
        if (done.builder == null || done.builder.isEmpty()) {
            return null;
        }
        // TCA04: 若在途预取期间有区块变脏，剥离脏区块防止旧数据覆盖新地形
        if (!done.dirtyChunks.isEmpty()) {
            for (long dirtyChunk : done.dirtyChunks) {
                done.builder.removeColumnsInChunk(dirtyChunk);
            }
        }
        if (done.builder.isEmpty()) {
            STALE_DISCARD_COUNT.incrementAndGet();
            return null;
        }
        long nowEpoch = WORLD_TERRAIN_EPOCH.get();
        if (done.dirtyRepair && cache != null
                && cache.baseKey.equals(done.baseKey)
                && cache.worldSessionKey.equals(done.worldSessionKey)) {
            cache.builder.mergeFrom(done.builder);
            for (long chunk : done.chunkKeySet) {
                if (!done.dirtyChunks.contains(chunk)) {
                    cache.dirtyChunks.remove(chunk);
                }
            }
            cache.epoch = nowEpoch;
            cache.snapshot = cache.builder.toImmutableSnapshot();
            cache.status = PrefetchStatus.of(
                (cache.truncated || !cache.dirtyChunks.isEmpty()) ? Coverage.PARTIAL : Coverage.COMPLETE,
                cache.builder.knownCount(),
                cache.targetColumnCount,
                cache.truncated);
            return cache;
        }
        PrefetchStatus status = PrefetchStatus.of(
            (done.truncated || !done.dirtyChunks.isEmpty()) ? Coverage.PARTIAL : Coverage.COMPLETE,
            done.builder.knownCount(),
            done.targetColumnCount,
            done.truncated);
        CacheEntry entry = new CacheEntry(
            done.baseKey,
            done.worldSessionKey,
            done.worldKeyId,
            nowEpoch,
            done.columns,
            done.chunkKeySet,
            done.targetColumnCount,
            done.truncated,
            done.builder,
            status,
            new LinkedHashSet<>(done.dirtyChunks));
        cache = entry;
        rememberFootprintLocked(done);
        return entry;
    }

    /** 清空缓存、进行中任务与足迹（插件 disable / 世界切换 / 测试）。 */
    public static void clear() {
        synchronized (LOCK) {
            cache = null;
            if (inflight != null) {
                inflight.cancelled = true;
            }
            inflight = null;
            lastPrefetchColumnKeys = Set.of();
            lastPrefetchChunkKeys = Set.of();
            activeWorldKeyId = null;
            previewConstructionChunkKeys = Set.of();
            previewConstructionWorldKeyId = null;
            inflightPreviewConstructionChunkKeys = Set.of();
            inflightPreviewConstructionWorldKeyId = null;
            inflightPreviewDependencyPending = false;
            confirmedDirtyChunksSinceBaseline.clear();
        }
    }

    /** @deprecated 使用 {@link #clear()} */
    @Deprecated
    public static void clearForTests() {
        clear();
    }

    /** 测试：当前预取足迹所属世界键 ID。 */
    static String activeWorldKeyIdForTest() {
        synchronized (LOCK) {
            return activeWorldKeyId;
        }
    }

    static void setActiveWorldKeyIdForTest(String worldKeyId) {
        synchronized (LOCK) {
            activeWorldKeyId = worldKeyId;
        }
    }

    private static void rememberFootprintLocked(InflightJob job) {
        if (job == null) {
            lastPrefetchColumnKeys = Set.of();
            lastPrefetchChunkKeys = Set.of();
            return;
        }
        LinkedHashSet<Long> columns = new LinkedHashSet<>(job.columns.size());
        for (BlockPos column : job.columns) {
            columns.add(PrefetchedGroundTerrainSampler.packColumn(column.getX(), column.getZ()));
        }
        lastPrefetchColumnKeys = Set.copyOf(columns);
        lastPrefetchChunkKeys = Set.copyOf(job.chunkKeys);
    }

    /** 与 {@link ChunkPos#toLong(int, int)} 同形，避免单测路径触发 ChunkPos 类初始化。 */
    public static long packChunkKey(int blockX, int blockZ) {
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        return ((long) chunkX & 0xffffffffL) | (((long) chunkZ & 0xffffffffL) << 32);
    }

    static ColumnCollectResult collectProfileSampleColumns(
            RoadNetwork network,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            RoadGeometrySampler.CanvasUnitsPerBlockEstimator unitsEstimator) {
        if (network == null || config == null) {
            return ColumnCollectResult.empty();
        }
        // LRA03: 若调用方未激活会话缓存，建立短生命周期只读局部作用域避免单条长路重复 O(N^2) 扫描
        var localScope = com.plot.plugin.road.station.RoadStationingReadCache.activeFor(network) == null
            ? new com.plot.plugin.road.station.RoadStationingReadCache(network).activate()
            : null;
        try {
            return collectProfileSampleColumnsInternal(network, coordinates, config, unitsEstimator);
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }
    }

    private static ColumnCollectResult collectProfileSampleColumnsInternal(
            RoadNetwork network,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            RoadGeometrySampler.CanvasUnitsPerBlockEstimator unitsEstimator) {
        Set<Long> seen = new LinkedHashSet<>();
        List<BlockPos> columns = new ArrayList<>();
        RoadGeometrySampler.CanvasUnitsPerBlockEstimator estimator = unitsEstimator != null
            ? unitsEstimator
            : (path, segs) -> 1.0;
        double pathSampleDistance = Math.max(0.1, config.getPathSampleDistance());
        NodeGroundHeightResolver nodeResolver = new NodeGroundHeightResolver(config);
        boolean truncated = false;

        List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
        edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));
        for (RoadEdge edge : edges) {
            if (edge == null) {
                continue;
            }
            List<Vec2d> pathPoints = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
            if (pathPoints.size() < 2) {
                continue;
            }
            List<PathSegment> segments = RoadGeometrySampler.sample(
                pathPoints, pathSampleDistance, estimator);
            if (segments.isEmpty()) {
                continue;
            }
            double halfWidth = RoadDimensionUtils.halfExtentFromCenter(
                RoadModelUtils.getEffectiveWidth(network, edge, config));
            for (int i = 0; i < segments.size(); i++) {
                PathSegment segment = segments.get(i);
                Vec2d tangent = segment.end.subtract(segment.start);
                appendStationColumns(segment.start, tangent, halfWidth, coordinates, seen, columns);
                if (columns.size() >= MAX_COLUMNS) {
                    truncated = true;
                    return new ColumnCollectResult(columns, true);
                }
                if (i == segments.size() - 1) {
                    appendStationColumns(segment.end, tangent, halfWidth, coordinates, seen, columns);
                    if (columns.size() >= MAX_COLUMNS) {
                        truncated = true;
                        return new ColumnCollectResult(columns, true);
                    }
                }
            }
        }

        for (RoadNode node : network.getNodes().values()) {
            if (node == null || node.getPosition() == null) {
                continue;
            }
            Vec2d tangent = nodeResolver.nodeTangent(node, network);
            double halfWidth = nodeResolver.nodeHalfWidth(node, network);
            appendStationColumns(node.getPosition(), tangent, halfWidth, coordinates, seen, columns);
            if (columns.size() >= MAX_COLUMNS) {
                truncated = true;
                break;
            }
        }
        return new ColumnCollectResult(columns, truncated);
    }

    /** 与 {@link TerrainSampler} 横断面偏移一致：中心 + ±halfWidth。 */
    static List<Integer> crossSectionSampleOffsets(double halfWidth) {
        if (halfWidth <= 0) {
            return List.of(0);
        }
        LinkedHashSet<Integer> offsets = new LinkedHashSet<>();
        offsets.add(0);
        offsets.add((int) Math.round(-halfWidth));
        offsets.add((int) Math.round(halfWidth));
        return List.copyOf(offsets);
    }

    /**
     * TCA03: 缓存身份：世界会话 + 维度 + 完整中心线几何 + 有效半宽 + 采样间距 + 坐标变换探针 + 世界地形世代。
     */
    static String fingerprint(
            RoadNetwork network,
            World world,
            RoadSystemConfig config,
            ICoordinateService coordinates) {
        String sessionKey = currentWorldSessionKey();
        String base = baseFingerprint(network, world, config, coordinates, sessionKey);
        return base + "@e" + WORLD_TERRAIN_EPOCH.get();
    }

    static String baseFingerprint(
            RoadNetwork network,
            World world,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            String worldSessionKey) {
        String worldKey = "";
        if (world != null && world.getRegistryKey() != null) {
            worldKey = world.getRegistryKey().getValue().toString();
        }
        String session = worldSessionKey != null ? worldSessionKey : "";
        long hash = 17L;
        hash = 31L * hash + session.hashCode();
        hash = 31L * hash + worldKey.hashCode();
        if (config != null) {
            hash = 31L * hash + Double.hashCode(config.getPathSampleDistance());
            hash = 31L * hash + config.getRoadWidth();
        }
        hash = 31L * hash + coordinateProbeHash(coordinates);
        if (network != null) {
            var localScope = com.plot.plugin.road.station.RoadStationingReadCache.activeFor(network) == null
                ? new com.plot.plugin.road.station.RoadStationingReadCache(network).activate()
                : null;
            try {
                hash = 31L * hash + network.getEdges().size();
                hash = 31L * hash + network.getNodes().size();
                List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
                edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));
                for (RoadEdge edge : edges) {
                    if (edge == null) {
                        continue;
                    }
                    hash = 31L * hash + edge.getId().hashCode();
                    if (config != null) {
                        hash = 31L * hash + RoadModelUtils.getEffectiveWidth(network, edge, config);
                    }
                    hash = mixCenterline(hash, RoadPlanGeometry.resolveEdgeCenterline(network, edge));
                    hash = mixCenterline(hash, edge.getCenterlinePoints());
                }
                List<RoadNode> nodes = new ArrayList<>(network.getNodes().values());
                nodes.sort(Comparator.comparing(n -> n != null && n.getId() != null ? n.getId() : ""));
                for (RoadNode node : nodes) {
                    if (node == null || node.getPosition() == null) {
                        continue;
                    }
                    hash = 31L * hash + node.getId().hashCode();
                    hash = 31L * hash + Double.hashCode(node.getPosition().x);
                    hash = 31L * hash + Double.hashCode(node.getPosition().y);
                }
            } finally {
                if (localScope != null) {
                    localScope.close();
                }
            }
        }
        return session + "|" + worldKey + "#" + Long.toHexString(hash);
    }

    /** 兼容测试：无 config/坐标时仍可算几何指纹。 */
    static String fingerprint(RoadNetwork network, World world) {
        return fingerprint(network, world, null, null);
    }

    private static long mixCenterline(long hash, List<Vec2d> points) {
        if (points == null) {
            return hash;
        }
        hash = 31L * hash + points.size();
        for (Vec2d point : points) {
            if (point == null) {
                continue;
            }
            hash = 31L * hash + Double.hashCode(point.x);
            hash = 31L * hash + Double.hashCode(point.y);
        }
        return hash;
    }

    private static long coordinateProbeHash(ICoordinateService coordinates) {
        if (coordinates == null) {
            return 0L;
        }
        long hash = 17L;
        for (Vec2d probe : List.of(new Vec2d(0, 0), new Vec2d(100, 0), new Vec2d(0, 100))) {
            try {
                Vec2d world = coordinates.canvasToMinecraftWorld(probe);
                if (world != null) {
                    hash = 31L * hash + Double.hashCode(world.x);
                    hash = 31L * hash + Double.hashCode(world.y);
                }
            } catch (RuntimeException ignored) {
                hash = 31L * hash + 1L;
            }
        }
        return hash;
    }

    private static CacheEntry takeReadyEntry(String baseKey, String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return null;
        }
        synchronized (LOCK) {
            long currentEpoch = WORLD_TERRAIN_EPOCH.get();
            if (cache != null
                    && baseKey.equals(cache.baseKey)
                    && sessionKey.equals(cache.worldSessionKey)
                    && cache.epoch == currentEpoch
                    && cache.snapshot != null
                    && !cache.snapshot.isEmpty()) {
                return cache;
            }
            if (inflight != null && inflight.completed) {
                InflightJob done = inflight;
                inflight = null;
                CacheEntry promoted = promoteCompletedJobLocked(done, sessionKey);
                if (promoted != null
                        && baseKey.equals(promoted.baseKey)
                        && sessionKey.equals(promoted.worldSessionKey)
                        && promoted.epoch == WORLD_TERRAIN_EPOCH.get()) {
                    return promoted;
                }
            }
            return null;
        }
    }

    private static void appendStationColumns(
            Vec2d center,
            Vec2d tangent,
            double halfWidth,
            ICoordinateService coordinates,
            Set<Long> seen,
            List<BlockPos> columns) {
        if (center == null) {
            return;
        }
        Vec2d normal = leftUnit(tangent);
        for (int offset : crossSectionSampleOffsets(halfWidth)) {
            Vec2d plan = offset == 0 ? center : center.add(normal.multiply(offset));
            BlockPos column = WorldCoordinateUtils.canvasToBlockXZ(plan, coordinates);
            long key = PrefetchedGroundTerrainSampler.packColumn(column.getX(), column.getZ());
            if (seen.add(key)) {
                columns.add(column);
            }
        }
    }

    private static Vec2d leftUnit(Vec2d direction) {
        if (direction == null || direction.lengthSquared() < 1e-12) {
            return new Vec2d(0, 1);
        }
        Vec2d unit = direction.normalize();
        return new Vec2d(-unit.y, unit.x);
    }

    /**
     * LRA03: 在全局锁外执行采样列收集，提交任务前重新校验世界会话、地形世代与在途任务，
     * 避免大路网几何收集阻塞服务端方块变更回调。
     */
    private static void startInflightOutsideLock(
            String baseKey,
            String sessionKey,
            RoadNetwork network,
            World clientWorld,
            ICoordinateService coordinates,
            RoadSystemConfig config,
            RoadGeometrySampler.CanvasUnitsPerBlockEstimator unitsEstimator) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return;
        }
        long startEpoch;
        long reqSeq = INFLIGHT_REQUEST_SEQ.incrementAndGet();
        synchronized (LOCK) {
            if (inflight != null && !inflight.completed
                    && baseKey.equals(inflight.baseKey)
                    && sessionKey.equals(inflight.worldSessionKey)
                    && !inflight.dirtyRepair) {
                return;
            }
            startEpoch = WORLD_TERRAIN_EPOCH.get();
        }

        long collectStart = System.nanoTime();
        ColumnCollectResult collected = collectProfileSampleColumns(
            network, coordinates, config, unitsEstimator);
        lastColumnCollectNanos = System.nanoTime() - collectStart;
        if (collected.columns().isEmpty()) {
            return;
        }

        RegistryKey<World> worldKey = clientWorld.getRegistryKey();
        String worldKeyId = worldKey != null && worldKey.getValue() != null
            ? worldKey.getValue().toString()
            : null;
        InflightJob job;
        synchronized (LOCK) {
            // LRB03: 锁外收集期间若有更新的请求、世界会话或地形世代已变，丢弃本次旧提交
            if (reqSeq != INFLIGHT_REQUEST_SEQ.get()
                    || !sessionKey.equals(currentWorldSessionKey())
                    || startEpoch != WORLD_TERRAIN_EPOCH.get()) {
                STALE_DISCARD_COUNT.incrementAndGet();
                return;
            }
            if (inflight != null && !inflight.completed
                    && baseKey.equals(inflight.baseKey)
                    && sessionKey.equals(inflight.worldSessionKey)
                    && !inflight.dirtyRepair) {
                return;
            }
            if (inflight != null && !inflight.completed) {
                inflight.cancelled = true;
                STALE_DISCARD_COUNT.incrementAndGet();
            }
            job = new InflightJob(
                baseKey,
                sessionKey,
                worldKeyId,
                collected.columns(),
                collected.columns().size(),
                collected.truncated(),
                false);
            inflight = job;
            activeWorldKeyId = worldKeyId;
            rememberFootprintLocked(job);
        }

        InflightJob scheduledJob = job;
        boolean scheduled = clientWorldAccess.runOnIntegratedServer(scheduler ->
            runBatch(scheduler, worldKey, scheduledJob, 0, 0));
        if (!scheduled) {
            synchronized (LOCK) {
                if (inflight == scheduledJob) {
                    inflight = null;
                    activeWorldKeyId = null;
                    lastPrefetchColumnKeys = Set.of();
                    lastPrefetchChunkKeys = Set.of();
                }
            }
            LOGGER.debug("无集成服，跳过走廊地形预取");
            return;
        }
        LOGGER.debug(
            "已启动走廊地形预取: baseKey={}, session={}, columns={}, truncated={}",
            baseKey,
            sessionKey,
            collected.columns().size(),
            collected.truncated());
    }

    /** TCA04: 仅针对局部失效的脏区块调度增量重采任务，不重采未受影响区块。 */
    private static void ensureDirtyRepairInflightLocked(CacheEntry entry, World clientWorld) {
        if (entry == null || entry.dirtyChunks.isEmpty() || clientWorld == null) {
            return;
        }
        if (inflight != null && !inflight.completed
                && entry.baseKey.equals(inflight.baseKey)
                && entry.worldSessionKey.equals(inflight.worldSessionKey)) {
            return;
        }
        List<BlockPos> dirtyColumns = new ArrayList<>();
        for (BlockPos col : entry.allColumns) {
            if (entry.dirtyChunks.contains(packChunkKey(col.getX(), col.getZ()))) {
                dirtyColumns.add(col);
            }
        }
        if (dirtyColumns.isEmpty()) {
            entry.dirtyChunks.clear();
            return;
        }
        RegistryKey<World> worldKey = clientWorld.getRegistryKey();
        InflightJob repairJob = new InflightJob(
            entry.baseKey,
            entry.worldSessionKey,
            entry.worldKeyId,
            dirtyColumns,
            entry.targetColumnCount,
            entry.truncated,
            true);
        inflight = repairJob;
        boolean scheduled = clientWorldAccess.runOnIntegratedServer(scheduler ->
            runBatch(scheduler, worldKey, repairJob, 0, 0));
        if (!scheduled && inflight == repairJob) {
            inflight = null;
        }
    }

    private static void runBatch(
            IIntegratedServerScheduler scheduler,
            RegistryKey<World> worldKey,
            InflightJob job,
            int chunkIndex,
            int columnIndex) {
        if (job.cancelled) {
            job.completed = true;
            return;
        }
        ServerWorld serverWorld = scheduler.getWorld(worldKey);
        if (serverWorld == null) {
            job.completed = true;
            return;
        }

        long batchStarted = System.nanoTime();
        long deadline = batchStarted + SERVER_BATCH_BUDGET_NS;
        List<Long> chunkKeys = job.chunkKeys;
        int chunksLoaded = 0;
        int newChunksLoaded = 0;
        while (chunkIndex < chunkKeys.size()
                && chunksLoaded < CHUNKS_PER_SERVER_BATCH
                && newChunksLoaded < MAX_NEW_CHUNKS_PER_BATCH
                && System.nanoTime() < deadline) {
            long chunkKey = chunkKeys.get(chunkIndex++);
            int chunkX = ChunkPos.getPackedX(chunkKey);
            int chunkZ = ChunkPos.getPackedZ(chunkKey);
            boolean alreadyLoaded = serverWorld.isChunkLoaded(chunkX, chunkZ);
            // getChunk 可能同步生成/加载，无法在调用内打断；预算是调度目标，新区块另有硬上限。
            serverWorld.getChunk(chunkX, chunkZ);
            chunksLoaded++;
            if (!alreadyLoaded) {
                newChunksLoaded++;
            }
        }
        if (chunkIndex < chunkKeys.size()) {
            logBatchTiming(job, batchStarted, chunksLoaded, 0, false);
            int nextChunk = chunkIndex;
            int nextColumn = columnIndex;
            scheduler.execute(() -> runBatch(scheduler, worldKey, job, nextChunk, nextColumn));
            return;
        }

        EngineeringTerrainService terrain = EngineeringTerrainService.of(serverWorld);
        PrefetchedGroundTerrainSampler.Builder builder = job.builder;
        int sampled = 0;
        List<BlockPos> columns = job.columns;
        while (columnIndex < columns.size()
                && sampled < COLUMNS_PER_SERVER_BATCH
                && System.nanoTime() < deadline) {
            if (job.cancelled) {
                job.completed = true;
                return;
            }
            BlockPos column = columns.get(columnIndex++);
            OptionalInt ground = terrain.findGroundSurface(column.getX(), column.getZ());
            OptionalInt water = terrain.findExposedWaterSurface(column.getX(), column.getZ());
            builder.putColumn(column.getX(), column.getZ(), ground, water);
            sampled++;
        }
        if (columnIndex < columns.size()) {
            logBatchTiming(job, batchStarted, chunksLoaded, sampled, false);
            int nextColumn = columnIndex;
            scheduler.execute(() -> runBatch(scheduler, worldKey, job, chunkKeys.size(), nextColumn));
            return;
        }

        logBatchTiming(job, batchStarted, chunksLoaded, sampled, true);
        lastPrefetchTotalNanos = System.nanoTime() - job.startedNanos;
        job.completed = true;
        LOGGER.info(
            "道路走廊地形预取完成: target={}, known={}, uncovered={}, truncated={}, repair={}",
            columns.size(),
            builder.knownCount(),
            Math.max(0, columns.size() - builder.knownCount()),
            job.truncated,
            job.dirtyRepair);
    }

    private static void logBatchTiming(
            InflightJob job,
            long batchStartedNs,
            int chunksLoaded,
            int columnsSampled,
            boolean finished) {
        long elapsedNs = System.nanoTime() - batchStartedNs;
        if (elapsedNs > maxServerBatchNanos) {
            maxServerBatchNanos = elapsedNs;
        }
        long budgetMs = TimeUnit.NANOSECONDS.toMillis(SERVER_BATCH_BUDGET_NS);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(elapsedNs);
        if (elapsedNs > SERVER_BATCH_BUDGET_NS) {
            LOGGER.debug(
                "走廊地形预取批次超时: elapsed={}ms budget={}ms chunks={} columns={} finished={} truncated={}",
                elapsedMs,
                budgetMs,
                chunksLoaded,
                columnsSampled,
                finished,
                job.truncated);
        }
    }

    /** 测试辅助：直接装载已完成缓存条目，用于验证局部区块失效与跨会话隔离。 */
    static void installCacheEntryForTest(
            String baseKey,
            String worldSessionKey,
            String worldKeyId,
            List<BlockPos> columns,
            PrefetchedGroundTerrainSampler.Builder builder,
            boolean truncated) {
        synchronized (LOCK) {
            LinkedHashSet<Long> chunks = new LinkedHashSet<>();
            for (BlockPos c : columns) {
                chunks.add(packChunkKey(c.getX(), c.getZ()));
            }
            PrefetchStatus status = PrefetchStatus.of(
                truncated ? Coverage.PARTIAL : Coverage.COMPLETE,
                builder.knownCount(),
                columns.size(),
                truncated);
            cache = new CacheEntry(
                baseKey,
                worldSessionKey != null ? worldSessionKey : "",
                worldKeyId,
                WORLD_TERRAIN_EPOCH.get(),
                List.copyOf(columns),
                Set.copyOf(chunks),
                columns.size(),
                truncated,
                builder,
                status,
                new LinkedHashSet<>());
            activeWorldKeyId = worldKeyId;
        }
    }

    /** 测试辅助：装载一个已完成的在途任务，验证 pollCompleted 会话校验与脏区块剥离。 */
    static void installCompletedInflightForTest(
            String baseKey,
            String worldSessionKey,
            String worldKeyId,
            List<BlockPos> columns,
            PrefetchedGroundTerrainSampler.Builder builder,
            boolean truncated,
            boolean dirtyRepair) {
        synchronized (LOCK) {
            InflightJob job = new InflightJob(
                baseKey,
                worldSessionKey != null ? worldSessionKey : "",
                worldKeyId,
                columns,
                columns.size(),
                truncated,
                dirtyRepair);
            job.builder.mergeFrom(builder);
            job.completed = true;
            inflight = job;
            activeWorldKeyId = worldKeyId;
        }
    }

    /** 测试辅助：读取当前缓存的已知列数与脏区块数。 */
    static int cachedKnownColumnCountForTest() {
        synchronized (LOCK) {
            return cache != null && cache.builder != null ? cache.builder.knownCount() : 0;
        }
    }

    static int cachedDirtyChunkCountForTest() {
        synchronized (LOCK) {
            return cache != null ? cache.dirtyChunks.size() : 0;
        }
    }

    static PrefetchStatus currentCacheStatusForTest() {
        synchronized (LOCK) {
            return cache != null ? cache.status : PrefetchStatus.empty();
        }
    }

    static PrefetchedGroundTerrainSampler.ColumnSnapshot currentSnapshotForTest() {
        CacheEntry entry = cache;
        return entry != null ? entry.snapshot : null;
    }

    static int previewConstructionChunkCountForTest() {
        synchronized (LOCK) {
            return previewConstructionChunkKeys.size();
        }
    }

    record ColumnCollectResult(List<BlockPos> columns, boolean truncated) {
        static ColumnCollectResult empty() {
            return new ColumnCollectResult(List.of(), false);
        }
    }

    private static final class CacheEntry {
        final String baseKey;
        final String worldSessionKey;
        final String worldKeyId;
        long epoch;
        final List<BlockPos> allColumns;
        final Set<Long> columnKeys;
        final Set<Long> chunkKeys;
        final int targetColumnCount;
        final boolean truncated;
        final PrefetchedGroundTerrainSampler.Builder builder;
        volatile PrefetchedGroundTerrainSampler.ColumnSnapshot snapshot;
        PrefetchStatus status;
        final Set<Long> dirtyChunks;

        CacheEntry(
                String baseKey,
                String worldSessionKey,
                String worldKeyId,
                long epoch,
                List<BlockPos> allColumns,
                Set<Long> chunkKeys,
                int targetColumnCount,
                boolean truncated,
                PrefetchedGroundTerrainSampler.Builder builder,
                PrefetchStatus status,
                Set<Long> dirtyChunks) {
            this.baseKey = baseKey;
            this.worldSessionKey = worldSessionKey != null ? worldSessionKey : "";
            this.worldKeyId = worldKeyId;
            this.epoch = epoch;
            this.allColumns = allColumns;
            LinkedHashSet<Long> cols = new LinkedHashSet<>(allColumns.size());
            for (BlockPos c : allColumns) {
                cols.add(PrefetchedGroundTerrainSampler.packColumn(c.getX(), c.getZ()));
            }
            this.columnKeys = Set.copyOf(cols);
            this.chunkKeys = chunkKeys;
            this.targetColumnCount = targetColumnCount;
            this.truncated = truncated;
            this.builder = builder;
            this.snapshot = builder != null ? builder.toImmutableSnapshot() : null;
            this.status = status;
            this.dirtyChunks = dirtyChunks;
        }
    }

    private static final class InflightJob {
        final String baseKey;
        final String worldSessionKey;
        final String worldKeyId;
        final List<BlockPos> columns;
        final List<Long> chunkKeys;
        final Set<Long> chunkKeySet;
        final int targetColumnCount;
        final boolean truncated;
        final boolean dirtyRepair;
        final long startedNanos = System.nanoTime();
        final Set<Long> dirtyChunks = new LinkedHashSet<>();
        final PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        volatile boolean cancelled;
        volatile boolean completed;

        InflightJob(
                String baseKey,
                String worldSessionKey,
                String worldKeyId,
                List<BlockPos> columns,
                int targetColumnCount,
                boolean truncated,
                boolean dirtyRepair) {
            this.baseKey = baseKey;
            this.worldSessionKey = worldSessionKey != null ? worldSessionKey : "";
            this.worldKeyId = worldKeyId;
            this.columns = List.copyOf(columns);
            this.targetColumnCount = targetColumnCount;
            this.truncated = truncated;
            this.dirtyRepair = dirtyRepair;
            LinkedHashSet<Long> chunks = new LinkedHashSet<>();
            for (BlockPos column : this.columns) {
                chunks.add(packChunkKey(column.getX(), column.getZ()));
            }
            this.chunkKeys = List.copyOf(chunks);
            this.chunkKeySet = Set.copyOf(chunks);
        }
    }
}
