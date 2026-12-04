package com.plot.plugin.road.pipeline;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.material.MaterialMix;
import com.plot.core.material.MaterialMixTypeAdapter;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionBlocks;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Phase 2.6.3.3B (IGA01–IGA03): 单边与局部路口增量生成缓存。
 * <p>
 * <ul>
 *   <li>实例归属 {@link com.plot.plugin.road.RoadNetworkGenerator}，不引入全局 CacheManager；</li>
 *   <li>仅缓存已成功、无丢弃、非 fail-closed 的独立单边与局部路口结果；</li>
 *   <li>复用单边结果时返回完全隔离副本 {@link RoadGenerationResult#copyForIncrementalReuse()}，
 *       杜绝隧道连通/全网聚合污染缓存；</li>
 *   <li>保留完整全网聚合（放置竞争、接缝协调、隧道/铁路/路灯终态验收），绝不对上轮 placementRecords 打补丁。</li>
 * </ul>
 */
public final class RoadIncrementalGenerationCache {

    public static final int DEFAULT_MAX_EDGE_ENTRIES = 6_000;
    public static final int DEFAULT_MAX_JUNCTION_ENTRIES = 2_000;

    private static final Gson KEY_GSON = new GsonBuilder()
        .registerTypeAdapter(MaterialMix.class, new MaterialMixTypeAdapter())
        .create();

    public record EdgeCacheKey(String edgeId, long dependencyHash) {
    }

    public record JunctionCacheKey(String nodeId, long dependencyHash) {
    }

    /**
     * 单次预览会话内的指纹复用上下文：缓存全局配置、坐标探针与每条逻辑道路静态属性的哈希，
     * 避免超长道路（5000 条边共用 1 条 Road）重复序列化配置与横断面。
     */
    public static final class SessionKeyContext {
        private Long configHash;
        private Long coordinateHash;
        private final Map<String, Long> roadStaticHashes = new java.util.HashMap<>();

        long configHash(RoadSystemConfig config) {
            if (configHash == null) {
                configHash = configFingerprint(config);
            }
            return configHash;
        }

        long coordinateHash(ICoordinateService coordinates) {
            if (coordinateHash == null) {
                coordinateHash = coordinateProbeHash(coordinates);
            }
            return coordinateHash;
        }

        long roadStaticHash(Road road) {
            if (road == null || road.getId() == null) {
                return 0L;
            }
            return roadStaticHashes.computeIfAbsent(road.getId(), ignored -> computeRoadStaticHash(road));
        }
    }

    public record StatsSnapshot(
            boolean enabled,
            int cachedEdgeCount,
            int cachedJunctionCount,
            long edgeHits,
            long edgeMisses,
            long junctionHits,
            long junctionMisses) {
    }

    private final int maxEdgeEntries;
    private final int maxJunctionEntries;
    private final Map<EdgeCacheKey, EdgeGenerationResult> edgeCache;
    private final Map<JunctionCacheKey, JunctionBlocks> junctionCache;
    private boolean enabled = true;
    private long edgeHits;
    private long edgeMisses;
    private long junctionHits;
    private long junctionMisses;

    public RoadIncrementalGenerationCache() {
        this(DEFAULT_MAX_EDGE_ENTRIES, DEFAULT_MAX_JUNCTION_ENTRIES);
    }

    public RoadIncrementalGenerationCache(int maxEdgeEntries, int maxJunctionEntries) {
        this.maxEdgeEntries = Math.max(1, maxEdgeEntries);
        this.maxJunctionEntries = Math.max(1, maxJunctionEntries);
        this.edgeCache = new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<EdgeCacheKey, EdgeGenerationResult> eldest) {
                return size() > RoadIncrementalGenerationCache.this.maxEdgeEntries;
            }
        };
        this.junctionCache = new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<JunctionCacheKey, JunctionBlocks> eldest) {
                return size() > RoadIncrementalGenerationCache.this.maxJunctionEntries;
            }
        };
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void clear() {
        edgeCache.clear();
        junctionCache.clear();
    }

    public void resetStats() {
        edgeHits = 0L;
        edgeMisses = 0L;
        junctionHits = 0L;
        junctionMisses = 0L;
    }

    public StatsSnapshot stats() {
        return new StatsSnapshot(
            enabled,
            edgeCache.size(),
            junctionCache.size(),
            edgeHits,
            edgeMisses,
            junctionHits,
            junctionMisses);
    }

    /** 查找并返回一个隔离副本；未命中返回 null。 */
    public EdgeGenerationResult getEdge(EdgeCacheKey key) {
        if (!enabled || key == null) {
            edgeMisses++;
            return null;
        }
        EdgeGenerationResult cached = edgeCache.get(key);
        if (cached == null || !cached.isSuccess() || cached.geometry() == null) {
            edgeMisses++;
            return null;
        }
        edgeHits++;
        return EdgeGenerationResult.success(cached.geometry().copyForIncrementalReuse());
    }

    /** 仅缓存成功且无丢弃实体的独立单边结果（存储隔离副本）。 */
    public void putEdge(EdgeCacheKey key, EdgeGenerationResult outcome) {
        if (!enabled || key == null || outcome == null || !outcome.isSuccess()) {
            return;
        }
        RoadGenerationResult res = outcome.geometry();
        if (res == null || res.droppedSolidCount > 0) {
            return;
        }
        edgeCache.put(key, EdgeGenerationResult.success(res.copyForIncrementalReuse()));
    }

    /** 查找可复用的局部路口结果；未命中返回 null。 */
    public JunctionBlocks getJunction(JunctionCacheKey key) {
        if (!enabled || key == null) {
            junctionMisses++;
            return null;
        }
        JunctionBlocks cached = junctionCache.get(key);
        if (cached == null) {
            junctionMisses++;
            return null;
        }
        junctionHits++;
        return cached;
    }

    /** 仅缓存非 fail-closed 的完整局部路口结果。 */
    public void putJunction(JunctionCacheKey key, JunctionBlocks blocks) {
        if (!enabled || key == null || blocks == null) {
            return;
        }
        if (blocks.constructionContext() != null && blocks.constructionContext().failClosed()) {
            return;
        }
        junctionCache.put(key, blocks);
    }

    // =========================================================================
    // Dependency Fingerprinting (IGA01–IGA03)
    // =========================================================================

    public static EdgeCacheKey computeEdgeKey(
            RoadNetwork network,
            RoadEdge edge,
            RoadNode start,
            RoadNode end,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            TerrainSampler terrain,
            Map<String, Integer> nodeElevations,
            String worldSessionKey,
            long worldTerrainEpoch) {
        return computeEdgeKey(
            network, edge, start, end, config, coordinates, terrain, nodeElevations,
            worldSessionKey, worldTerrainEpoch, null);
    }

    public static EdgeCacheKey computeEdgeKey(
            RoadNetwork network,
            RoadEdge edge,
            RoadNode start,
            RoadNode end,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            TerrainSampler terrain,
            Map<String, Integer> nodeElevations,
            String worldSessionKey,
            long worldTerrainEpoch,
            SessionKeyContext sessionCtx) {
        if (network == null || edge == null || edge.getId() == null) {
            return null;
        }
        long h = 17L;
        h = mix(h, edge.getId());
        h = mix(h, edge.getRoadId());
        h = mix(h, edge.getStartNodeId());
        h = mix(h, edge.getEndNodeId());
        h = mix(h, worldSessionKey);
        h = mix(h, worldTerrainEpoch);
        h = mix(h, sessionCtx != null ? sessionCtx.configHash(config) : configFingerprint(config));
        h = mix(h, sessionCtx != null ? sessionCtx.coordinateHash(coordinates) : coordinateProbeHash(coordinates));
        h = mix(h, network.getElevationMode() != null ? network.getElevationMode().ordinal() : -1);
        h = mix(h, network.getUniformElevationY());

        // Edge geometry (raw + resolved)
        h = mixPoints(h, edge.getCenterlinePoints());
        h = mixPoints(h, RoadPlanGeometry.resolveEdgeCenterline(network, edge));

        // Owning Road: cross-section, VCS, topology/seam, vertical/horizontal alignment, oriented slices
        Road road = network.getRoadForEdge(edge);
        if (road != null) {
            h = mixRoad(h, network, road, edge, config, sessionCtx);
        }

        // Coordinated node elevations & adjacent junction context at BOTH endpoints
        h = mixEndpointContext(h, network, start, config, nodeElevations);
        h = mixEndpointContext(h, network, end, config, nodeElevations);

        // Local terrain signature along this edge (guards custom/modified TerrainSampler)
        h = mixEdgeTerrainSignature(h, start, end, edge, coordinates, terrain);

        return new EdgeCacheKey(edge.getId(), h);
    }

    public static JunctionCacheKey computeJunctionKey(
            RoadNetwork network,
            RoadNode node,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            TerrainSampler terrain,
            Map<String, Integer> nodeElevations,
            Map<String, EdgeCacheKey> edgeKeys,
            Map<String, RoadGenerationResult> edgeResults,
            String worldSessionKey,
            long worldTerrainEpoch) {
        return computeJunctionKey(
            network, node, config, coordinates, terrain, nodeElevations, edgeKeys, edgeResults,
            worldSessionKey, worldTerrainEpoch, null);
    }

    public static JunctionCacheKey computeJunctionKey(
            RoadNetwork network,
            RoadNode node,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            TerrainSampler terrain,
            Map<String, Integer> nodeElevations,
            Map<String, EdgeCacheKey> edgeKeys,
            Map<String, RoadGenerationResult> edgeResults,
            String worldSessionKey,
            long worldTerrainEpoch,
            SessionKeyContext sessionCtx) {
        if (network == null || node == null || node.getId() == null) {
            return null;
        }
        long h = 31L;
        h = mix(h, node.getId());
        h = mix(h, worldSessionKey);
        h = mix(h, worldTerrainEpoch);
        h = mix(h, sessionCtx != null ? sessionCtx.configHash(config) : configFingerprint(config));
        h = mix(h, sessionCtx != null ? sessionCtx.coordinateHash(coordinates) : coordinateProbeHash(coordinates));
        h = mix(h, network.getElevationMode() != null ? network.getElevationMode().ordinal() : -1);
        h = mix(h, network.getUniformElevationY());
        h = mixNodeCore(h, node, nodeElevations);

        // Participating edges (sorted): every connected edge's full dependency key & actual result summary
        List<String> connectedIds = new ArrayList<>(node.getConnectedEdgeIds());
        connectedIds.sort(Comparator.naturalOrder());
        h = mix(h, connectedIds.size());
        for (String edgeId : connectedIds) {
            h = mix(h, edgeId);
            EdgeCacheKey ek = edgeKeys != null ? edgeKeys.get(edgeId) : null;
            if (ek == null) {
                return null; // Cannot safely cache junction if any participating edge lacks a key
            }
            h = mix(h, ek.dependencyHash());
            RoadGenerationResult er = edgeResults != null ? edgeResults.get(edgeId) : null;
            if (er != null) {
                h = mix(h, er.placementRecords.size());
                h = mix(h, er.tunnelBlocks.size());
                h = mix(h, er.bridgeBlocks.size());
                h = mix(h, er.railDesignRuns().size());
            }
        }

        // Local terrain signature at junction center
        if (node.getPosition() != null && terrain != null) {
            h = mixTerrainPoint(h, node.getPosition(), coordinates, terrain);
        }

        return new JunctionCacheKey(node.getId(), h);
    }

    private static long computeRoadStaticHash(Road road) {
        long h = 23L;
        h = mix(h, road.getId());
        h = mix(h, road.getTopologyMode() != null ? road.getTopologyMode().ordinal() : -1);
        h = mixJson(h, road.getLoopSeam());
        h = mix(h, road.getStyleId());
        h = mix(h, road.getThemeId());
        h = mix(h, road.getMaxSlope() != null ? Float.floatToIntBits(road.getMaxSlope()) : Integer.MIN_VALUE);
        h = mix(h, road.getStoredTerrainStyle() != null ? road.getStoredTerrainStyle().ordinal() : -1);
        h = mix(h, road.getVerticalMode() != null ? road.getVerticalMode().ordinal() : -1);
        h = mix(h, road.getStoredProfileSource() != null ? road.getStoredProfileSource().ordinal() : -1);
        h = mix(h, road.getBridgeThreshold() != null ? road.getBridgeThreshold() : Integer.MIN_VALUE);
        h = mixJson(h, road.getStoredTunnelStyle());
        h = mixJson(h, road.getFlatVerticalIntent());
        h = mix(h, road.getGenerateBridgePillars() != null ? (road.getGenerateBridgePillars() ? 1 : 0) : -1);
        h = mix(h, road.getBridgePierSpacingBlocks() != null
            ? Double.doubleToLongBits(road.getBridgePierSpacingBlocks()) : Long.MIN_VALUE);
        h = mix(h, road.getBridgePierMaterial());
        h = mix(h, road.getBridgePierStyle() != null ? road.getBridgePierStyle().ordinal() : -1);
        h = mix(h, road.getBridgePierDiameterBlocks() != null ? road.getBridgePierDiameterBlocks() : Integer.MIN_VALUE);
        h = mix(h, road.getBridgePierOffsetBlocks() != null ? road.getBridgePierOffsetBlocks() : Integer.MIN_VALUE);
        h = mix(h, road.getIncludeBridgeGuardrail() != null ? (road.getIncludeBridgeGuardrail() ? 1 : 0) : -1);
        h = mix(h, road.getBridgeGuardrailMaterial());
        h = mix(h, road.getBridgeGuardrailHeightBlocks() != null ? road.getBridgeGuardrailHeightBlocks() : Integer.MIN_VALUE);

        // Value-based canonical JSON hashes for cross-section, VCS, station facilities, and horizontal alignment
        h = mixJson(h, road.getCrossSection());
        h = mixJson(h, road.getVariableCrossSections());
        h = mixJson(h, road.getStationFacilities());
        h = mixJson(h, road.getHorizontalAlignment());

        // Authoritative vertical alignment (PVIs, vertical curves, constraints)
        RoadVerticalAlignment va = road.getVerticalAlignment();
        if (va != null) {
            h = mix(h, va.getPvis().size());
            for (PointOfVerticalIntersection pvi : va.getPvis()) {
                h = mix(h, Double.doubleToLongBits(pvi.getStation()));
                h = mix(h, Double.doubleToLongBits(pvi.getElevation()));
                h = mix(h, pvi.getCurveLength() != null ? Double.doubleToLongBits(pvi.getCurveLength()) : -1L);
                h = mix(h, pvi.getConstraint() != null ? pvi.getConstraint().ordinal() : -1);
            }
        }
        return h;
    }

    private static long mixRoad(
            long h,
            RoadNetwork network,
            Road road,
            RoadEdge edge,
            RoadSystemConfig config,
            SessionKeyContext sessionCtx) {
        h = mix(h, sessionCtx != null ? sessionCtx.roadStaticHash(road) : computeRoadStaticHash(road));
        h = mix(h, RoadModelUtils.getEffectiveWidth(network, edge, config));

        // Oriented slices for this edge (captures station range, direction, LOOP seam split)
        List<OrientedRoadSegment> slices = RoadStationing.orientedSegmentsForEdge(network, road, edge.getId());
        h = mix(h, slices.size());
        for (OrientedRoadSegment slice : slices) {
            h = mix(h, slice.forward() ? 1 : 0);
            h = mix(h, Double.doubleToLongBits(slice.startStation()));
            h = mix(h, Double.doubleToLongBits(slice.endStation()));
            h = mix(h, Double.doubleToLongBits(slice.geometryChainStart()));
            h = mix(h, Double.doubleToLongBits(slice.geometryChainEnd()));
        }
        return h;
    }

    private static long mixEndpointContext(
            long h,
            RoadNetwork network,
            RoadNode node,
            RoadSystemConfig config,
            Map<String, Integer> nodeElevations) {
        if (node == null) {
            return mix(h, -1L);
        }
        h = mixNodeCore(h, node, nodeElevations);
        // If this node is a junction (degree >= 3) or grade-separated, include neighbor edges' geometry/width/elevation
        if (node.getDegree() >= 3 || node.isGradeSeparated()) {
            List<String> connected = new ArrayList<>(node.getConnectedEdgeIds());
            connected.sort(Comparator.naturalOrder());
            h = mix(h, connected.size());
            for (String eid : connected) {
                h = mix(h, eid);
                RoadEdge ce = network.getEdge(eid);
                if (ce == null) {
                    continue;
                }
                h = mix(h, ce.getRoadId());
                h = mix(h, RoadModelUtils.getEffectiveWidth(network, ce, config));
                String otherId = node.getId().equals(ce.getStartNodeId()) ? ce.getEndNodeId() : ce.getStartNodeId();
                RoadNode other = network.getNode(otherId);
                if (other != null && other.getPosition() != null) {
                    h = mix(h, Double.doubleToLongBits(other.getPosition().x));
                    h = mix(h, Double.doubleToLongBits(other.getPosition().y));
                    Integer otherElev = nodeElevations != null ? nodeElevations.get(otherId) : null;
                    h = mix(h, otherElev != null ? otherElev : Integer.MIN_VALUE);
                }
            }
        }
        return h;
    }

    private static long mixNodeCore(long h, RoadNode node, Map<String, Integer> nodeElevations) {
        h = mix(h, node.getId());
        if (node.getPosition() != null) {
            h = mix(h, Double.doubleToLongBits(node.getPosition().x));
            h = mix(h, Double.doubleToLongBits(node.getPosition().y));
        }
        h = mix(h, node.getDegree());
        h = mix(h, node.isGradeSeparated() ? 1 : 0);
        h = mix(h, node.getElevatedRoadId());
        h = mix(h, node.isStackGradeSeparated() ? 1 : 0);
        if (node.isStackGradeSeparated()) {
            List<String> uppers = new ArrayList<>(node.getStackUpperEdgeIds());
            uppers.sort(Comparator.naturalOrder());
            for (String u : uppers) {
                h = mix(h, u);
            }
        }
        h = mix(h, Double.doubleToLongBits(node.getCornerRadius() != null ? node.getCornerRadius() : -1.0));
        h = mix(h, Double.doubleToLongBits(node.getEffectivePlazaRadius(-1.0)));
        h = mix(h, node.getManualElevation() != null ? Double.doubleToLongBits(node.getManualElevation()) : Long.MIN_VALUE);
        Integer elev = nodeElevations != null ? nodeElevations.get(node.getId()) : null;
        h = mix(h, elev != null ? elev : Integer.MIN_VALUE);
        return h;
    }

    private static long mixEdgeTerrainSignature(
            long h,
            RoadNode start,
            RoadNode end,
            RoadEdge edge,
            ICoordinateService coordinates,
            TerrainSampler terrain) {
        if (terrain == null) {
            return mix(h, 0L);
        }
        h = mix(h, terrain.worldBottomY());
        h = mix(h, terrain.worldTopExclusiveY());
        if (start != null && start.getPosition() != null) {
            h = mixTerrainPoint(h, start.getPosition(), coordinates, terrain);
        }
        if (end != null && end.getPosition() != null) {
            h = mixTerrainPoint(h, end.getPosition(), coordinates, terrain);
        }
        if (start != null && end != null && start.getPosition() != null && end.getPosition() != null) {
            Vec2d mid = start.getPosition().lerp(end.getPosition(), 0.5);
            h = mixTerrainPoint(h, mid, coordinates, terrain);
        }
        return h;
    }

    private static long mixTerrainPoint(
            long h, Vec2d planPoint, ICoordinateService coordinates, TerrainSampler terrain) {
        int sy = terrain.sampleSurfaceY(planPoint);
        h = mix(h, sy);
        OptionalInt water = terrain.findExposedWaterSurface(planPoint);
        h = mix(h, water.isPresent() ? water.getAsInt() : Integer.MIN_VALUE);
        BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coordinates);
        h = mix(h, terrain.isSolidBlock(bp.getX(), sy, bp.getZ()) ? 1 : 0);
        h = mix(h, terrain.isSolidBlock(bp.getX(), sy - 2, bp.getZ()) ? 1 : 0);
        h = mix(h, terrain.isFluidBlock(bp.getX(), sy, bp.getZ()) ? 1 : 0);
        h = mix(h, terrain.isGravityAffectedBlock(bp.getX(), sy, bp.getZ()) ? 1 : 0);
        return h;
    }

    private static long configFingerprint(RoadSystemConfig config) {
        if (config == null) {
            return 0L;
        }
        long h = 17L;
        h = mix(h, config.getRoadWidth());
        h = mix(h, config.isIncludeSidewalk() ? 1 : 0);
        h = mix(h, config.getSidewalkWidth());
        h = mixJson(h, config.getSelectedMaterial());
        h = mix(h, config.getSelectedSidewalkMaterial());
        h = mix(h, config.getRoadThemeId());
        h = mix(h, Float.floatToIntBits(config.getMaxSlope()));
        h = mix(h, config.getTerrainStyle() != null ? config.getTerrainStyle().ordinal() : -1);
        h = mix(h, config.getBridgeThreshold() != null ? config.getBridgeThreshold() : Integer.MIN_VALUE);
        h = mix(h, config.isGenerateBridgePillars() ? 1 : 0);
        h = mix(h, Double.doubleToLongBits(config.getBridgePierSpacingBlocks()));
        h = mix(h, config.getBridgePierMaterial());
        h = mix(h, config.getBridgePierStyle() != null ? config.getBridgePierStyle().ordinal() : -1);
        h = mix(h, config.getBridgePierDiameterBlocks());
        h = mix(h, config.getBridgePierOffsetBlocks());
        h = mix(h, config.isIncludeBridgeGuardrail() ? 1 : 0);
        h = mix(h, config.getBridgeGuardrailMaterial());
        h = mix(h, config.getBridgeGuardrailHeightBlocks());
        h = mixJson(h, config.getTunnelStyle());
        h = mix(h, config.isIncludeShoulder() ? 1 : 0);
        h = mix(h, config.getShoulderWidth());
        h = mix(h, config.getLaneCount());
        h = mix(h, config.getDefaultLaneWidth());
        List<Integer> laneWidths = config.getLaneWidths();
        if (laneWidths != null) {
            h = mix(h, laneWidths.size());
            for (Integer lw : laneWidths) {
                h = mix(h, lw != null ? lw : -1);
            }
        }
        h = mix(h, config.isIncludeBikeLane() ? 1 : 0);
        h = mix(h, config.getBikeLaneWidth());
        h = mix(h, config.isIncludeMedian() ? 1 : 0);
        h = mix(h, config.getMedianWidth());
        h = mix(h, config.getMedianHeight());
        h = mix(h, config.isLaneDividers() ? 1 : 0);
        h = mix(h, config.getCenterLineStyle() != null ? config.getCenterLineStyle().ordinal() : -1);
        h = mix(h, config.isCenterLineSolid() ? 1 : 0);
        h = mix(h, config.getMarkingMaterial());
        h = mix(h, config.getStreetlightSpacing());
        h = mix(h, config.isIncludeSlopeBatter() ? 1 : 0);
        h = mix(h, config.getRoadsideEdgeMode() != null ? config.getRoadsideEdgeMode().ordinal() : -1);
        h = mix(h, config.getSlopeBatterMaxRunBlocks());
        h = mix(h, Double.doubleToLongBits(config.getPathSampleDistance()));
        h = mix(h, Float.floatToIntBits(config.getFillSlopeRatio()));
        h = mix(h, Float.floatToIntBits(config.getCutSlopeRatio()));
        h = mix(h, config.getFillSlopeMaterial());
        h = mix(h, config.getCutSlopeMaterial());
        h = mix(h, config.getRetainingWallMaterial());
        h = mix(h, Float.floatToIntBits(config.getDefaultCornerRadius()));
        h = mix(h, Double.doubleToLongBits(config.getDefaultCrossingClearance()));
        return h;
    }

    private static long mixJson(long h, Object value) {
        if (value == null) {
            return mix(h, 0L);
        }
        String json = KEY_GSON.toJson(value);
        return mix(h, json);
    }

    private static long coordinateProbeHash(ICoordinateService coordinates) {
        if (coordinates == null) {
            return 0L;
        }
        long h = 17L;
        for (Vec2d probe : List.of(new Vec2d(0, 0), new Vec2d(100, 0), new Vec2d(0, 100))) {
            try {
                Vec2d w = coordinates.canvasToMinecraftWorld(probe);
                if (w != null) {
                    h = mix(h, Double.doubleToLongBits(w.x));
                    h = mix(h, Double.doubleToLongBits(w.y));
                }
            } catch (RuntimeException ignored) {
                h = mix(h, 1L);
            }
        }
        return h;
    }

    private static long mixPoints(long h, List<Vec2d> points) {
        if (points == null) {
            return mix(h, 0L);
        }
        h = mix(h, points.size());
        for (Vec2d p : points) {
            if (p != null) {
                h = mix(h, Double.doubleToLongBits(p.x));
                h = mix(h, Double.doubleToLongBits(p.y));
            }
        }
        return h;
    }

    private static long mix(long h, long value) {
        return 31L * h + value;
    }

    private static long mix(long h, String value) {
        return 31L * h + (value != null ? value.hashCode() : 0);
    }
}
