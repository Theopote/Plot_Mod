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
 * APA02: 统一不可变预览请求快照。
 * <p>
 * 构造时对 {@link RoadNetwork}、{@link RoadSystemConfig} 与 {@link ICoordinateService}
 * 执行深拷贝/投影冻结，确保请求创建后实时 UI 参数、全局配置或坐标投影变化不再污染在途生成。
 */
public final class RoadPreviewRequest {
    private final UUID requestId;
    private final long requestSeq;
    private final RoadNetwork networkSnapshot;
    private final RoadSystemConfig configSnapshot;
    private final ICoordinateService coordinateSnapshot;
    private final WorldProjectionSnapshot projectionSnapshot;
    private final String projectId;
    private final long networkEditVersion;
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
            String projectId,
            long networkEditVersion,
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
        this.projectId = projectId != null ? projectId : "";
        this.networkEditVersion = networkEditVersion;
        this.worldSessionKey = worldSessionKey != null ? worldSessionKey : "";
        this.terrainEpoch = terrainEpoch;
        this.incrementalCacheClearEpoch = incrementalCacheClearEpoch;
        this.showGhost = showGhost;
        this.cancellationToken = cancellationToken != null ? cancellationToken : new RoadPreviewCancellationToken();
        this.createdAtNanos = System.nanoTime();
    }

    /**
     * 从当前可变实时状态捕获一份完全隔离的不可变预览请求。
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
        ICoordinateService frozenCoords = freezeCoordinates(liveCoordinates, projSnap);
        return new RoadPreviewRequest(
            UUID.randomUUID(),
            requestSeq,
            netCopy,
            cfgCopy,
            frozenCoords,
            projSnap,
            projectId,
            networkEditVersion,
            worldSessionKey,
            terrainEpoch,
            incrementalCacheClearEpoch,
            showGhost,
            new RoadPreviewCancellationToken());
    }

    private static ICoordinateService freezeCoordinates(
            ICoordinateService source,
            WorldProjectionSnapshot captured) {
        if (source instanceof SnapshotCoordinateService) {
            return source;
        }
        if (captured != null && captured.isValid()) {
            // 验证 snapshot 投影与源坐标服务语义一致（避免 IdentityCoordinateService 等测试替身被默认 800x600 视口改写）
            com.plot.api.geometry.Vec2d probeA = source.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            com.plot.api.geometry.Vec2d probeB = source.canvasToMinecraftWorld(new com.plot.api.geometry.Vec2d(100.0, 50.0));
            com.plot.api.geometry.Vec2d snapA = captured.toWorld(new com.plot.api.geometry.Vec2d(0.0, 0.0));
            com.plot.api.geometry.Vec2d snapB = captured.toWorld(new com.plot.api.geometry.Vec2d(100.0, 50.0));
            if (probeA != null && probeB != null && snapA != null && snapB != null
                    && probeA.distance(snapA) < 1e-4 && probeB.distance(snapB) < 1e-4) {
                return new SnapshotCoordinateService(captured);
            }
        }
        return source;
    }

    public UUID requestId() {
        return requestId;
    }

    public long requestSeq() {
        return requestSeq;
    }

    /** 返回独立工作副本，避免调用方内部物化修改请求持有的原始快照。 */
    public RoadNetwork networkSnapshotCopy() {
        return networkSnapshot.snapshot();
    }

    /** 只读访问请求冻结的路网快照（禁止修改）。 */
    public RoadNetwork frozenNetworkView() {
        return networkSnapshot;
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

    public String projectId() {
        return projectId;
    }

    public long networkEditVersion() {
        return networkEditVersion;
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
