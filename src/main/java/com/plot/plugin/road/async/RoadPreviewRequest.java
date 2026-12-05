package com.plot.plugin.road.async;

import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;

import java.util.Objects;
import java.util.UUID;

/**
 * APA02 / APB02 / APB03: 统一不可变预览请求快照。
 * <p>
 * 构造时对 {@link RoadNetwork}、{@link RoadSystemConfig}（含嵌套可变 {@code MaterialMix} / {@code TunnelStyle} / {@code RoadStyle}）
 * 与 {@link ICoordinateService} 执行严格深拷贝/投影冻结。
 * 若源坐标服务无法冻结为不可变投影快照且非显式不可变实现，{@link #isBackgroundEligible()} 返回 {@code false}，
 * 禁止静默回退到实时 {@code CoordinateTransformer} 执行后台计算。
 */
public final class RoadPreviewRequest {
    private final UUID requestId;
    private final long requestSeq;
    private final RoadNetwork networkSnapshot;
    private final RoadSystemConfig configSnapshot;
    private final ICoordinateService coordinateSnapshot;
    private final WorldProjectionSnapshot projectionSnapshot;
    private final boolean backgroundEligible;
    private final String projectId;
    private final long networkEditVersion;
    private final long configVersionFingerprint;
    private final long projectionVersionFingerprint;
    private final String worldSessionKey;
    private final long terrainEpoch;
    private final long incrementalCacheClearEpoch;
    private final boolean showGhost;
    private final RoadPreviewCancellationToken cancellationToken;
    private final long createdAtNanos;

    private RoadPreviewRequest(
            UUID requestId,
            long requestSeq,
            RoadNetwork networkSnapshot,
            RoadSystemConfig configSnapshot,
            ICoordinateService coordinateSnapshot,
            WorldProjectionSnapshot projectionSnapshot,
            boolean backgroundEligible,
            String projectId,
            long networkEditVersion,
            long configVersionFingerprint,
            long projectionVersionFingerprint,
            String worldSessionKey,
            long terrainEpoch,
            long incrementalCacheClearEpoch,
            boolean showGhost,
            RoadPreviewCancellationToken cancellationToken) {
        this.requestId = requestId;
        this.requestSeq = requestSeq;
        this.networkSnapshot = networkSnapshot;
        this.configSnapshot = configSnapshot;
        this.coordinateSnapshot = coordinateSnapshot;
        this.projectionSnapshot = projectionSnapshot;
        this.backgroundEligible = backgroundEligible;
        this.projectId = projectId != null ? projectId : "";
        this.networkEditVersion = networkEditVersion;
        this.configVersionFingerprint = configVersionFingerprint;
        this.projectionVersionFingerprint = projectionVersionFingerprint;
        this.worldSessionKey = worldSessionKey != null ? worldSessionKey : "";
        this.terrainEpoch = terrainEpoch;
        this.incrementalCacheClearEpoch = incrementalCacheClearEpoch;
        this.showGhost = showGhost;
        this.cancellationToken = cancellationToken != null ? cancellationToken : new RoadPreviewCancellationToken();
        this.createdAtNanos = System.nanoTime();
    }

    /**
     * 从当前可变实时状态捕获一份严格隔离的不可变预览请求。
     */
    public static RoadPreviewRequest capture(
            long requestSeq,
            RoadNetwork liveNetwork,
            RoadSystemConfig liveConfig,
            ICoordinateService liveCoordinates,
            String projectId,
            long networkEditVersion,
            String worldSessionKey,
            long terrainEpoch,
            long incrementalCacheClearEpoch,
            boolean showGhost) {
        Objects.requireNonNull(liveNetwork, "liveNetwork");
        Objects.requireNonNull(liveConfig, "liveConfig");
        Objects.requireNonNull(liveCoordinates, "liveCoordinates");
        RoadNetwork netCopy = liveNetwork.snapshot();
        RoadSystemConfig cfgCopy = liveConfig.copyForSnapshot();
        WorldProjectionSnapshot projSnap = liveCoordinates.captureProjection();
        FrozenCoordinateResult frozen = freezeCoordinatesStrict(liveCoordinates, projSnap);
        long cfgFp = computeConfigVersionFingerprint(cfgCopy);
        long projFp = computeProjectionVersionFingerprint(projSnap, frozen.service());
        return new RoadPreviewRequest(
            UUID.randomUUID(),
            requestSeq,
            netCopy,
            cfgCopy,
            frozen.service(),
            projSnap,
            frozen.backgroundEligible(),
            projectId,
            networkEditVersion,
            cfgFp,
            projFp,
            worldSessionKey,
            terrainEpoch,
            incrementalCacheClearEpoch,
            showGhost,
            new RoadPreviewCancellationToken());
    }

    private record FrozenCoordinateResult(ICoordinateService service, boolean backgroundEligible) { }

    /**
     * TSF08: 判断坐标服务是否已验证为严格不可变/无状态冻结实现，允许进入后台线程。
     * 严禁实时 {@code CoordinateTransformer} 或任意未知可变实现直接进入后台。
     */
    public static boolean isVerifiedFrozenCoordinateService(ICoordinateService service) {
        if (service == null) {
            return false;
        }
        if (service instanceof SnapshotCoordinateService) {
            return true;
        }
        return "com.plot.test.world.IdentityCoordinateService".equals(service.getClass().getName());
    }

    /**
     * TSF08: 尝试复用既有严格冻结逻辑冻结坐标服务；若无法冻结为不可变实现则立即抛异常。
     */
    public static ICoordinateService requireFrozenCoordinateService(ICoordinateService source) {
        Objects.requireNonNull(source, "coordinateService");
        if (isVerifiedFrozenCoordinateService(source)) {
            return source;
        }
        WorldProjectionSnapshot captured = source.captureProjection();
        FrozenCoordinateResult frozen = freezeCoordinatesStrict(source, captured);
        if (!frozen.backgroundEligible() || !isVerifiedFrozenCoordinateService(frozen.service())) {
            throw new IllegalArgumentException(
                "Coordinate service is not frozen and cannot be used in SnapshotTerrainSampler: "
                    + source.getClass().getName());
        }
        return frozen.service();
    }

    /**
     * APB02: 严格冻结坐标投影。仅允许 {@link SnapshotCoordinateService} 或显式无状态只读测试坐标服务进入后台；
     * 无法冻结的实时 {@code CoordinateTransformer} 绝不标记为 {@code backgroundEligible}。
     */
    private static FrozenCoordinateResult freezeCoordinatesStrict(
            ICoordinateService source,
            WorldProjectionSnapshot captured) {
        if (source instanceof SnapshotCoordinateService) {
            return new FrozenCoordinateResult(source, true);
        }
        if (captured != null && captured.isValid()) {
            com.plot.api.geometry.Vec2d probeA = source.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            com.plot.api.geometry.Vec2d probeB = source.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(100.0, 50.0));
            com.plot.api.geometry.Vec2d snapA = captured.toWorld(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            com.plot.api.geometry.Vec2d snapB = captured.toWorld(new com.plot.api.geometry.Vec2d(100.0, 50.0));
            if (probeA != null && probeB != null && snapA != null && snapB != null
                    && probeA.distance(snapA) < 1e-4 && probeB.distance(snapB) < 1e-4) {
                return new FrozenCoordinateResult(new SnapshotCoordinateService(captured), true);
            }
        }
        // 显式允许离线无头单元测试使用的无状态恒等坐标服务进入后台；其余任何未冻结坐标服务（如实时 CoordinateTransformer）一律禁止后台执行
        String clsName = source.getClass().getName();
        boolean statelessIdentity = "com.plot.test.world.IdentityCoordinateService".equals(clsName);
        return new FrozenCoordinateResult(source, statelessIdentity);
    }

    public static long computeConfigVersionFingerprint(RoadSystemConfig cfg) {
        if (cfg == null) {
            return 0L;
        }
        int h = Objects.hash(
            cfg.getRoadWidth(),
            cfg.isIncludeSidewalk(),
            cfg.getSidewalkWidth(),
            cfg.getSelectedMaterial() != null ? cfg.getSelectedMaterial().getPrimaryMaterial() : "",
            cfg.getSelectedMaterial() != null ? cfg.getSelectedMaterial().getAccentMaterial() : "",
            cfg.getSelectedMaterial() != null ? cfg.getSelectedMaterial().getAccentRatio() : 0f,
            cfg.getSelectedSidewalkMaterial(),
            cfg.getRoadThemeId(),
            cfg.getMaxSlope(),
            cfg.getTerrainStyle(),
            cfg.getBridgeThreshold(),
            cfg.isGenerateBridgePillars(),
            cfg.getBridgePierSpacingBlocks(),
            cfg.getBridgePierMaterial(),
            cfg.getBridgePierStyle(),
            cfg.getBridgePierDiameterBlocks(),
            cfg.getBridgePierOffsetBlocks(),
            cfg.isIncludeBridgeGuardrail(),
            cfg.getBridgeGuardrailMaterial(),
            cfg.getBridgeGuardrailHeightBlocks(),
            cfg.getTunnelStyle(),
            cfg.isIncludeShoulder(),
            cfg.getShoulderWidth(),
            cfg.getLaneCount(),
            cfg.getDefaultLaneWidth(),
            cfg.getLaneWidths(),
            cfg.isIncludeBikeLane(),
            cfg.getBikeLaneWidth(),
            cfg.isIncludeMedian(),
            cfg.getMedianWidth(),
            cfg.getMedianHeight(),
            cfg.isLaneDividers(),
            cfg.getCenterLineStyle(),
            cfg.isCenterLineSolid(),
            cfg.getMarkingMaterial(),
            cfg.getStreetlightSpacing(),
            cfg.getRoadsideEdgeMode(),
            cfg.getSlopeBatterMaxRunBlocks(),
            cfg.getPathSampleDistance(),
            cfg.getFillSlopeRatio(),
            cfg.getCutSlopeRatio(),
            cfg.getFillSlopeMaterial(),
            cfg.getCutSlopeMaterial(),
            cfg.getRetainingWallMaterial(),
            cfg.getDefaultCornerRadius(),
            cfg.getDefaultCrossingClearance());
        return ((long) h << 32) ^ (cfg.generationInputsFingerprint() & 0xffffffffL);
    }

    public static long computeProjectionVersionFingerprint(
            WorldProjectionSnapshot snap,
            ICoordinateService coords) {
        long h = 0x9E3779B97F4A7C15L;
        if (snap != null && snap.isValid()) {
            h = 31L * h + Objects.hashCode(snap);
        }
        if (coords != null) {
            com.plot.api.geometry.Vec2d a = coords.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            com.plot.api.geometry.Vec2d b = coords.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(100.0, 100.0));
            if (a != null) {
                h = 31L * h + Double.doubleToLongBits(a.x);
                h = 31L * h + Double.doubleToLongBits(a.y);
            }
            if (b != null) {
                h = 31L * h + Double.doubleToLongBits(b.x);
                h = 31L * h + Double.doubleToLongBits(b.y);
            }
        }
        return h;
    }

    public UUID requestId() {
        return requestId;
    }

    public long requestSeq() {
        return requestSeq;
    }

    /** 返回独立工作副本，绝不向外暴露内部持有的可变 {@link RoadNetwork} 引用。 */
    public RoadNetwork networkSnapshotCopy() {
        return networkSnapshot.snapshot();
    }

    public int snapshotNodeCount() {
        return networkSnapshot.getNodes().size();
    }

    public int snapshotEdgeCount() {
        return networkSnapshot.getEdges().size();
    }

    /** 返回隔离配置副本。 */
    public RoadSystemConfig configSnapshotCopy() {
        return configSnapshot.copyForSnapshot();
    }

    public ICoordinateService coordinateSnapshot() {
        return coordinateSnapshot;
    }

    public WorldProjectionSnapshot projectionSnapshot() {
        return projectionSnapshot;
    }

    /** APB02: 是否满足严格不可变坐标前提，允许在后台工作线程执行纯计算。 */
    public boolean isBackgroundEligible() {
        return backgroundEligible;
    }

    public String projectId() {
        return projectId;
    }

    public long networkEditVersion() {
        return networkEditVersion;
    }

    public long configVersionFingerprint() {
        return configVersionFingerprint;
    }

    public long projectionVersionFingerprint() {
        return projectionVersionFingerprint;
    }

    public String worldSessionKey() {
        return worldSessionKey;
    }

    public long terrainEpoch() {
        return terrainEpoch;
    }

    public long incrementalCacheClearEpoch() {
        return incrementalCacheClearEpoch;
    }

    public boolean showGhost() {
        return showGhost;
    }

    public RoadPreviewCancellationToken cancellationToken() {
        return cancellationToken;
    }

    public long createdAtNanos() {
        return createdAtNanos;
    }

    public boolean isCancelled() {
        return cancellationToken.isCancelled();
    }

    public boolean cancel(String reason) {
        return cancellationToken.cancel(reason);
    }

    /**
     * 构造与实时 UI/配置/投影完全隔离的请求专用生成器，同时安全共享线程安全的增量缓存实例。
     */
    public RoadNetworkGenerator createIsolatedGenerator(
            IBlockProjectionService projectionHandler,
            RoadIncrementalGenerationCache sharedCache) {
        RoadGenerator isolatedRoadGen = new RoadGenerator(
            configSnapshot.copyForSnapshot(),
            coordinateSnapshot,
            projectionHandler);
        RoadNetworkGenerator isolatedNetGen = new RoadNetworkGenerator(isolatedRoadGen);
        if (sharedCache != null) {
            isolatedNetGen.setIncrementalCache(sharedCache);
        }
        return isolatedNetGen;
    }
}
