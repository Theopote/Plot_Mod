package com.plot.plugin.road.station;

import com.plot.plugin.road.model.RoadNetwork;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Session-owned memoization for a generation snapshot whose topology, centerlines
 * and loop seam have already been prepared. Never activate for an editable network.
 * Activation is thread-local and bounded by a generation tick; terrain and profiles
 * are not cached. The owning preview session is used by one thread at a time.
 */
public final class RoadStationingReadCache {
    private record Key(String roadId, boolean loopSeam) { }
    private record CenterlineSampleKey(String edgeId, long spacingBits) { }
    private static final ThreadLocal<RoadStationingReadCache> ACTIVE = new ThreadLocal<>();
    private final RoadNetwork network;
    private boolean disabled;
    private final Map<Key, List<OrientedRoadSegment>> segments = new HashMap<>();
    /** LRA01: 按 roadId -> (edgeId -> 该边全部 traversal slices) 索引，每条 Road 仅构建一次。 */
    private final Map<String, Map<String, List<OrientedRoadSegment>>> segmentsByEdge = new HashMap<>();
    private final Map<String, Boolean> stationable = new HashMap<>();
    private final Map<String, StationDomainMap> domainMaps = new HashMap<>();
    private final Map<String, Double> seamOffsets = new HashMap<>();
    /** LRA02: 按 roadId 缓存实例折线总长，避免 stationAt -> isValid -> canonicalLength 反复 O(N) 求和。 */
    private final Map<String, Double> instanceLengths = new HashMap<>();
    /** LRA02: 按 (edgeId, sampleSpacingBits) 缓存中心线采样列表，避免同边同精度重复采样。 */
    private final Map<CenterlineSampleKey, List<com.plot.plugin.road.alignment.PlanCenterlineSample>> edgeCenterlineSamples =
        new HashMap<>();
    private final Map<String, Integer> haSampleScanCount = new HashMap<>();
    /** 仅在当前预览会话快照内有效的派生对象缓存（如路口排除几何），随会话结束自动销毁。 */
    private final Map<Object, Object> sessionObjects = new HashMap<>();
    // LRA01/LRA04 诊断计数
    private long edgeSegmentIndexBuilds;
    private long edgeSegmentLookups;
    private long edgeSegmentEntriesVisited;
    private long centerlineCacheHits;
    private long centerlineCacheMisses;

    public RoadStationingReadCache(RoadNetwork frozenNetwork) {
        network = frozenNetwork;
    }

    public static RoadStationingReadCache activeFor(RoadNetwork network) {
        var cache = ACTIVE.get();
        return cache != null && !cache.disabled && cache.network == network ? cache : null;
    }

    /** Test-only helper to verify cache-enabled vs cache-disabled generation equivalence. */
    public void disable() {
        this.disabled = true;
    }

    /** A preview tick has already materialized this snapshot's horizontal geometry. */
    public static boolean isActiveFor(RoadNetwork network) {
        return activeFor(network) != null;
    }

    List<OrientedRoadSegment> segments(String roadId, boolean loopSeam,
            Supplier<List<OrientedRoadSegment>> build) {
        var key = new Key(roadId, loopSeam);
        var value = segments.get(key);
        if (value == null) {
            // Building a LOOP traversal can request its base traversal recursively.
            // Avoid computeIfAbsent: the nested request legitimately adds another key.
            value = List.copyOf(build.get());
            segments.put(key, value);
        }
        return value;
    }

    /**
     * LRA01: O(1) 按 edgeId 查询单边全部 traversal slice（保留顺序与 LOOP 多片段）。
     * 每条 Road 的索引仅在首次查询时构建一次。
     */
    List<OrientedRoadSegment> segmentsForEdge(
            String roadId,
            String edgeId,
            Supplier<List<OrientedRoadSegment>> roadSegmentsSupplier) {
        edgeSegmentLookups++;
        Map<String, List<OrientedRoadSegment>> byEdge = segmentsByEdge.get(roadId);
        if (byEdge == null) {
            List<OrientedRoadSegment> all = roadSegmentsSupplier.get();
            Map<String, java.util.ArrayList<OrientedRoadSegment>> grouped = new HashMap<>(
                Math.max(16, (int) (all.size() / 0.75f) + 1));
            for (OrientedRoadSegment seg : all) {
                grouped.computeIfAbsent(seg.edgeId(), k -> new java.util.ArrayList<>(2)).add(seg);
            }
            Map<String, List<OrientedRoadSegment>> frozen = new HashMap<>(
                Math.max(16, (int) (grouped.size() / 0.75f) + 1));
            for (var entry : grouped.entrySet()) {
                frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            byEdge = frozen;
            segmentsByEdge.put(roadId, byEdge);
            edgeSegmentIndexBuilds++;
        }
        List<OrientedRoadSegment> matches = byEdge.getOrDefault(edgeId, List.of());
        edgeSegmentEntriesVisited += matches.size();
        return matches;
    }

    /** LRA02: 缓存单条 Road 的实例总长（O(1) 复用，消除 isValid/canonicalLength 的 O(N) 重复求和）。 */
    public double instanceLength(String roadId, java.util.function.DoubleSupplier build) {
        Double value = instanceLengths.get(roadId);
        if (value == null) {
            value = build.getAsDouble();
            instanceLengths.put(roadId, value);
        }
        return value;
    }

    /** LRA02: 按 (edgeId, sampleSpacingBits) 复用中心线采样列表，确保不同采样间距绝不混用。 */
    public List<com.plot.plugin.road.alignment.PlanCenterlineSample> edgeCenterlineSamples(
            String edgeId,
            double sampleSpacingMeters,
            Supplier<List<com.plot.plugin.road.alignment.PlanCenterlineSample>> build) {
        CenterlineSampleKey key = new CenterlineSampleKey(edgeId, Double.doubleToLongBits(sampleSpacingMeters));
        List<com.plot.plugin.road.alignment.PlanCenterlineSample> existing = edgeCenterlineSamples.get(key);
        if (existing != null) {
            centerlineCacheHits++;
            return existing;
        }
        centerlineCacheMisses++;
        List<com.plot.plugin.road.alignment.PlanCenterlineSample> built = List.copyOf(build.get());
        edgeCenterlineSamples.put(key, built);
        return built;
    }

    public long edgeSegmentIndexBuilds() {
        return edgeSegmentIndexBuilds;
    }

    public long edgeSegmentLookups() {
        return edgeSegmentLookups;
    }

    public long edgeSegmentEntriesVisited() {
        return edgeSegmentEntriesVisited;
    }

    public long centerlineCacheHits() {
        return centerlineCacheHits;
    }

    public long centerlineCacheMisses() {
        return centerlineCacheMisses;
    }

    boolean stationable(String roadId, BooleanSupplier evaluate) {
        var value = stationable.get(roadId);
        if (value == null) {
            value = evaluate.getAsBoolean();
            stationable.put(roadId, value);
        }
        return value;
    }

    StationDomainMap domainMap(String roadId, Supplier<StationDomainMap> build) {
        StationDomainMap value = domainMaps.get(roadId);
        if (value == null) {
            value = build.get();
            domainMaps.put(roadId, value);
        }
        return value;
    }

    public double seamOffset(String roadId, java.util.function.DoubleSupplier build) {
        Double value = seamOffsets.get(roadId);
        if (value == null) {
            value = build.getAsDouble();
            seamOffsets.put(roadId, value);
            haSampleScanCount.merge(roadId, 1, Integer::sum);
        }
        return value;
    }

    /** Test/diagnostic: how many times HA seam sampling ran for a road in this snapshot. */
    public int haSampleScanCount(String roadId) {
        return haSampleScanCount.getOrDefault(roadId, 0);
    }

    @SuppressWarnings("unchecked")
    public <T> T sessionObject(Object key, Supplier<T> build) {
        Object existing = sessionObjects.get(key);
        if (existing != null) {
            return (T) existing;
        }
        T built = build.get();
        if (built != null) {
            sessionObjects.put(key, built);
        }
        return built;
    }

    public Scope activate() {
        var scope = new Scope(ACTIVE.get());
        ACTIVE.set(this);
        return scope;
    }

    public static final class Scope implements AutoCloseable {
        private final RoadStationingReadCache previous;
        private boolean closed;

        private Scope(RoadStationingReadCache previous) { this.previous = previous; }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }
}
