package com.plot.plugin.road.pipeline;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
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
import com.plot.plugin.road.vertical.ResolvedProfileAuthority;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Phase 2.6.3.3B / 2.6.3.3B.1 / 2.6.3.4 (IGA01–IGA03, IGB01–IGB05, IGC02, MCA01–MCA04):
 * 单边与局部路口增量生成缓存。
 * <p>
 * <ul>
 *   <li>实例归属 {@link com.plot.plugin.road.RoadNetworkGenerator}，不引入全局 CacheManager；</li>
 *   <li>IGC02: 使用无 {@code String.hashCode()} 压缩的双通道 128 位内容指纹（{@link Fingerprint128}）；</li>
 *   <li>MCA01–MCA02: 同时受条目数量上限与加权重量上限（单边/路口/总重/单条超重预判）约束；</li>
 *   <li>MCA03: 全部重量、峰值、淘汰、超重拒绝、旧世代清理与近似记录数均在 O(1) 内增量维护；</li>
 *   <li>MCA04: 支持按当前世界会话与地形世代主动清理永不再命中的旧世代条目；</li>
 *   <li>保留完整全网聚合（放置竞争、接缝协调、隧道/铁路/路灯终态验收），绝不对上轮 placementRecords 打补丁。</li>
 * </ul>
 */
public final class RoadIncrementalGenerationCache {

    public static final int DEFAULT_MAX_EDGE_ENTRIES = 6_000;
    public static final int DEFAULT_MAX_JUNCTION_ENTRIES = 2_000;
    /** MCA02: 默认加权容量上限（兼顾 N05 5,000 边约 ~770K 权重与多轮编辑峰值受控）。 */
    public static final long DEFAULT_MAX_EDGE_WEIGHT = 1_200_000L;
    public static final long DEFAULT_MAX_JUNCTION_WEIGHT = 350_000L;
    public static final long DEFAULT_MAX_TOTAL_WEIGHT = 1_500_000L;
    /** 单条结果超过此权重时不入缓存（正常生成但跳过缓存副本分配）。 */
    public static final long DEFAULT_MAX_SINGLE_ENTRY_WEIGHT = 150_000L;

    private static final Gson KEY_GSON = new GsonBuilder()
        .registerTypeAdapter(MaterialMix.class, new MaterialMixTypeAdapter())
        .create();

    /** IGC02: 双通道 128 位内容指纹（直接逐字符混入两路独立 64 位状态，不经 32 位 String.hashCode 压缩）。 */
    public record Fingerprint128(long hi, long lo) {
    }

    public record EdgeCacheKey(String edgeId, long hashHi, long hashLo) {
        public EdgeCacheKey(String edgeId, long dependencyHash) {
            this(edgeId, dependencyHash, 0L);
        }

        public long dependencyHash() {
            return hashHi;
        }
    }

    public record JunctionCacheKey(String nodeId, long hashHi, long hashLo) {
        public JunctionCacheKey(String nodeId, long dependencyHash) {
            this(nodeId, dependencyHash, 0L);
        }

        public long dependencyHash() {
            return hashHi;
        }
    }

    private record CachedEdgeEntry(
            EdgeGenerationResult outcome,
            long weight,
            long recordCount,
            String worldSessionKey,
            long terrainEpoch) {
    }

    private record CachedJunctionEntry(
            JunctionBlocks blocks,
            long weight,
            long recordCount,
            String worldSessionKey,
            long terrainEpoch) {
    }

    /**
     * IGC02: 零分配双通道 128 位流式哈希器（FNV-1a 64-bit + 独立 Murmur/SplitMix 64-bit 通道）。
     * 对每个 String 逐字符混入长度与原始 UTF-16 char，彻底避免 32 位 String.hashCode() 碰撞。
     */
    static final class Hasher128 {
        private static final long FNV_OFFSET = 0xcbf29ce484222325L;
        private static final long FNV_PRIME = 0x100000001b3L;
        private static final long ALT_SEED = 0x9e3779b97f4a7c15L;
        private static final long ALT_MULT = 0xbf58476d1ce4e5b9L;

        private long h1;
        private long h2;

        Hasher128(long domainSeed) {
            this.h1 = FNV_OFFSET ^ domainSeed;
            this.h2 = ALT_SEED ^ (domainSeed * 0x94d049bb133111ebL);
        }

        void mixLong(long v) {
            h1 = (h1 ^ v) * FNV_PRIME;
            long z = (v + ALT_SEED);
            z = (z ^ (z >>> 30)) * ALT_MULT;
            h2 = Long.rotateLeft(h2 ^ z, 27) * 0x94d049bb133111ebL + 0x52dce729L;
        }

        void mixInt(int v) {
            mixLong(v & 0xffffffffL);
        }

        void mixBool(boolean v) {
            mixLong(v ? 1L : 0L);
        }

        void mixDouble(double v) {
            mixLong(Double.doubleToLongBits(v));
        }

        void mixFloat(float v) {
            mixInt(Float.floatToIntBits(v));
        }

        void mixFingerprint(Fingerprint128 fp) {
            if (fp == null) {
                mixLong(0L);
                mixLong(0L);
            } else {
                mixLong(fp.hi());
                mixLong(fp.lo());
            }
        }

        void mixString(String s) {
            if (s == null) {
                mixLong(-1L);
                return;
            }
            int len = s.length();
            mixInt(len);
            for (int i = 0; i < len; i++) {
                char c = s.charAt(i);
                h1 = (h1 ^ c) * FNV_PRIME;
                h2 = Long.rotateLeft(h2 ^ (c + (i + 1L) * 0x9e3779b97f4a7c15L), 13) * 0xbf58476d1ce4e5b9L;
            }
        }

        void mixJson(Object value) {
            if (value == null) {
                mixLong(-2L);
                return;
            }
            mixString(KEY_GSON.toJson(value));
        }

        Fingerprint128 finish() {
            long f1 = h1;
            f1 = (f1 ^ (f1 >>> 33)) * 0xff51afd7ed558ccdL;
            f1 = (f1 ^ (f1 >>> 33)) * 0xc4ceb9fe1a85ec53L;
            f1 ^= (f1 >>> 33);

            long f2 = h2 ^ h1;
            f2 = (f2 ^ (f2 >>> 30)) * 0xbf58476d1ce4e5b9L;
            f2 = (f2 ^ (f2 >>> 27)) * 0x94d049bb133111ebL;
            f2 ^= (f2 >>> 31);
            return new Fingerprint128(f1, f2);
        }
    }

    /**
     * 单次预览会话内的指纹复用上下文：缓存全局配置、坐标探针、逻辑道路静态属性与已解析立交跨越方。
     */
    public static final class SessionKeyContext {
        private Fingerprint128 configHash;
        private Fingerprint128 coordinateHash;
        private final Map<String, Fingerprint128> roadStaticHashes = new java.util.HashMap<>();
        private final Map<String, String> resolvedElevatedByNode = new java.util.HashMap<>();

        Fingerprint128 configHash(RoadSystemConfig config) {
            if (configHash == null) {
                configHash = configFingerprint(config);
            }
            return configHash;
        }

        Fingerprint128 coordinateHash(ICoordinateService coordinates) {
            if (coordinateHash == null) {
                coordinateHash = coordinateProbeHash(coordinates);
            }
            return coordinateHash;
        }

        Fingerprint128 roadStaticHash(Road road) {
            if (road == null || road.getId() == null) {
                return new Fingerprint128(0L, 0L);
            }
            return roadStaticHashes.computeIfAbsent(road.getId(), ignored -> computeRoadStaticHash(road));
        }

        String resolvedElevatedRoadId(RoadNode node, Function<RoadNode, String> resolver) {
            if (node == null || node.getId() == null || !node.isGradeSeparated()) {
                return null;
            }
            if (node.getElevatedRoadId() != null) {
                return node.getElevatedRoadId();
            }
            if (resolver == null) {
                return null;
            }
            return resolvedElevatedByNode.computeIfAbsent(node.getId(), ignored -> {
                String resolved = resolver.apply(node);
                return resolved != null ? resolved : "";
            });
        }
    }

    /** MCA03 / IEC02: O(1) 维护的缓存遥测快照（调用 stats() 绝不遍历全表）。 */
    public record StatsSnapshot(
            boolean enabled,
            int cachedEdgeCount,
            int cachedJunctionCount,
            long edgeHits,
            long edgeMisses,
            long junctionHits,
            long junctionMisses,
            long keyComputeNanos,
            long cacheWriteCopyNanos,
            long cacheReadCopyNanos,
            long approximateCachedRecords,
            long currentEdgeWeight,
            long currentJunctionWeight,
            long currentTotalWeight,
            long peakTotalWeight,
            long evictionCount,
            long countEvictionCount,
            long domainWeightEvictionCount,
            long totalWeightEvictionCount,
            long oversizeRejectionCount,
            long staleEpochPurgeCount,
            long staleEpochWriteRejectionCount) {
    }

    /** IEC01: 内部互斥锁，原子保护 access-order LinkedHashMap、重量计数、clearEpoch 与世代门禁提交。 */
    private final Object lock = new Object();
    private final int maxEdgeEntries;
    private final int maxJunctionEntries;
    private final long maxEdgeWeight;
    private final long maxJunctionWeight;
    private final long maxTotalWeight;
    private final long maxSingleEntryWeight;
    private final LinkedHashMap<EdgeCacheKey, CachedEdgeEntry> edgeCache;
    private final LinkedHashMap<JunctionCacheKey, CachedJunctionEntry> junctionCache;
    private boolean enabled = true;

    // MCA03 / IEC02: O(1) maintained telemetry
    private long edgeHits;
    private long edgeMisses;
    private long junctionHits;
    private long junctionMisses;
    private long keyComputeNanos;
    private long cacheWriteCopyNanos;
    private long cacheReadCopyNanos;
    private long currentEdgeWeight;
    private long currentJunctionWeight;
    private long peakTotalWeight;
    private long approximateCachedRecords;
    private long evictionCount;
    private long countEvictionCount;
    private long domainWeightEvictionCount;
    private long totalWeightEvictionCount;
    private long oversizeRejectionCount;
    private long staleEpochPurgeCount;
    private long staleEpochWriteRejectionCount;
    /** MCB05 / IEC01: 每次 clear() 或实际发生 purgeStaleEntries() 时在 lock 内递增。 */
    private long clearEpoch;

    public RoadIncrementalGenerationCache() {
        this(
            DEFAULT_MAX_EDGE_ENTRIES,
            DEFAULT_MAX_JUNCTION_ENTRIES,
            DEFAULT_MAX_EDGE_WEIGHT,
            DEFAULT_MAX_JUNCTION_WEIGHT,
            DEFAULT_MAX_TOTAL_WEIGHT,
            DEFAULT_MAX_SINGLE_ENTRY_WEIGHT);
    }

    public RoadIncrementalGenerationCache(int maxEdgeEntries, int maxJunctionEntries) {
        this(
            maxEdgeEntries,
            maxJunctionEntries,
            DEFAULT_MAX_EDGE_WEIGHT,
            DEFAULT_MAX_JUNCTION_WEIGHT,
            DEFAULT_MAX_TOTAL_WEIGHT,
            DEFAULT_MAX_SINGLE_ENTRY_WEIGHT);
    }

    public RoadIncrementalGenerationCache(
            int maxEdgeEntries,
            int maxJunctionEntries,
            long maxEdgeWeight,
            long maxJunctionWeight,
            long maxTotalWeight,
            long maxSingleEntryWeight) {
        this.maxEdgeEntries = Math.max(1, maxEdgeEntries);
        this.maxJunctionEntries = Math.max(1, maxJunctionEntries);
        this.maxEdgeWeight = Math.max(1L, maxEdgeWeight);
        this.maxJunctionWeight = Math.max(1L, maxJunctionWeight);
        this.maxTotalWeight = Math.max(1L, maxTotalWeight);
        this.maxSingleEntryWeight = Math.max(1L, maxSingleEntryWeight);
        this.edgeCache = new LinkedHashMap<>(256, 0.75f, true);
        this.junctionCache = new LinkedHashMap<>(128, 0.75f, true);
    }

    public boolean isEnabled() {
        synchronized (lock) {
            return enabled;
        }
    }

    public void setEnabled(boolean enabled) {
        synchronized (lock) {
            this.enabled = enabled;
        }
    }

    public void clear() {
        synchronized (lock) {
            edgeCache.clear();
            junctionCache.clear();
            currentEdgeWeight = 0L;
            currentJunctionWeight = 0L;
            approximateCachedRecords = 0L;
            clearEpoch++;
            resetStatsLocked();
        }
    }

    /** MCB05 / IEC01: 返回当前缓存清理世代号（用于原子拦截在途旧会话于 clear/purge 后写回）。 */
    public long clearEpoch() {
        synchronized (lock) {
            return clearEpoch;
        }
    }

    public void resetStats() {
        synchronized (lock) {
            resetStatsLocked();
        }
    }

    private void resetStatsLocked() {
        edgeHits = 0L;
        edgeMisses = 0L;
        junctionHits = 0L;
        junctionMisses = 0L;
        keyComputeNanos = 0L;
        cacheWriteCopyNanos = 0L;
        cacheReadCopyNanos = 0L;
        peakTotalWeight = currentEdgeWeight + currentJunctionWeight;
        evictionCount = 0L;
        countEvictionCount = 0L;
        domainWeightEvictionCount = 0L;
        totalWeightEvictionCount = 0L;
        oversizeRejectionCount = 0L;
        staleEpochPurgeCount = 0L;
        staleEpochWriteRejectionCount = 0L;
    }

    public void recordKeyComputeNanos(long nanos) {
        if (nanos > 0L) {
            synchronized (lock) {
                keyComputeNanos += nanos;
            }
        }
    }

    /** MCA03: O(1) 返回维护中的近似缓存记录数（无遍历）。 */
    public long approximateCachedPlacementRecords() {
        synchronized (lock) {
            return approximateCachedRecords;
        }
    }

    public StatsSnapshot stats() {
        synchronized (lock) {
            long totalWeight = currentEdgeWeight + currentJunctionWeight;
            return new StatsSnapshot(
                enabled,
                edgeCache.size(),
                junctionCache.size(),
                edgeHits,
                edgeMisses,
                junctionHits,
                junctionMisses,
                keyComputeNanos,
                cacheWriteCopyNanos,
                cacheReadCopyNanos,
                approximateCachedRecords,
                currentEdgeWeight,
                currentJunctionWeight,
                totalWeight,
                peakTotalWeight,
                evictionCount,
                countEvictionCount,
                domainWeightEvictionCount,
                totalWeightEvictionCount,
                oversizeRejectionCount,
                staleEpochPurgeCount,
                staleEpochWriteRejectionCount);
        }
    }

    /**
     * MCA01: 估算单边生成结果数据重量 W = 2*P + 2*T + 2*R + 1*S（O(1) 轻量计算）。
     */
    public static long estimateEdgeWeight(RoadGenerationResult res) {
        if (res == null) {
            return 0L;
        }
        long p = res.placementRecords.size();
        long t = res.expectedTunnelCavity.size()
            + res.expectedTunnelLining.size()
            + res.expectedTunnelCavityOwners.size()
            + res.expectedTunnelLiningOwners.size()
            + res.embeddedTunnelLightDesigns.size();
        long railPositions = 0L;
        for (RoadGenerationResult.RailDesignRun run : res.railDesignRuns()) {
            railPositions += run.positions().size();
        }
        long r = railPositions
            + res.authorizedJunctionRails.size()
            + res.authorizedJunctionRailParticipants.size()
            + res.railAxisHints.size();
        long s = res.profileDistances.size()
            + res.profileBuildSamples.size()
            + res.roadLampCandidates.size()
            + res.acceptedRoadLamps.size()
            + res.expectedBridgeDeckSurfaces.size()
            + res.surfaceOverlayAuthorizations.size();
        return Math.max(1L, 2L * p + 2L * t + 2L * r + s);
    }

    /**
     * MCA01: 估算路口蓝图数据重量 W = 2*J_primitives + 2*J_tunnel + 1*J_context_manifest（轻量计算）。
     */
    public static long estimateJunctionWeight(JunctionBlocks blocks) {
        if (blocks == null) {
            return 0L;
        }
        long prims = blocks.getSolids().primitives().size() + blocks.getElevatedSolids().primitives().size();
        long tunnel = blocks.getSolids().expectedTunnelCavityPositions().size()
            + blocks.getSolids().expectedTunnelLiningPositions().size()
            + blocks.getSolids().embeddedTunnelLightDesigns().size()
            + blocks.getElevatedSolids().expectedTunnelCavityPositions().size()
            + blocks.getElevatedSolids().expectedTunnelLiningPositions().size()
            + blocks.getElevatedSolids().embeddedTunnelLightDesigns().size();
        long ctx = blocks.constructionContext() != null ? blocks.constructionContext().estimatedMemoryWeight() : 0L;
        long manifest = 0L;
        if (blocks.validationManifest() != null) {
            manifest = blocks.validationManifest().surfaceExpectations().size()
                + blocks.validationManifest().expectedProtectedBlocks().size()
                + blocks.validationManifest().tunnelPortalSeeds().size();
        }
        return Math.max(1L, 2L * prims + 2L * tunnel + ctx + manifest);
    }

    /**
     * MCA04: 主动清理永不再命中的旧地形世代或旧世界会话条目，同步更新 O(1) 重量与计数。
     *
     * @return 本次清理的条目总数
     */
    public int purgeStaleEntries(String activeWorldSessionKey, long activeTerrainEpoch) {
        synchronized (lock) {
            if (edgeCache.isEmpty() && junctionCache.isEmpty()) {
                return 0;
            }
            int purged = 0;
            Iterator<Map.Entry<EdgeCacheKey, CachedEdgeEntry>> edgeIt = edgeCache.entrySet().iterator();
            while (edgeIt.hasNext()) {
                CachedEdgeEntry e = edgeIt.next().getValue();
                if (e.terrainEpoch() != activeTerrainEpoch
                        || !Objects.equals(e.worldSessionKey(), activeWorldSessionKey)) {
                    edgeIt.remove();
                    currentEdgeWeight = Math.max(0L, currentEdgeWeight - e.weight());
                    approximateCachedRecords = Math.max(0L, approximateCachedRecords - e.recordCount());
                    purged++;
                }
            }
            Iterator<Map.Entry<JunctionCacheKey, CachedJunctionEntry>> jIt = junctionCache.entrySet().iterator();
            while (jIt.hasNext()) {
                CachedJunctionEntry j = jIt.next().getValue();
                if (j.terrainEpoch() != activeTerrainEpoch
                        || !Objects.equals(j.worldSessionKey(), activeWorldSessionKey)) {
                    jIt.remove();
                    currentJunctionWeight = Math.max(0L, currentJunctionWeight - j.weight());
                    approximateCachedRecords = Math.max(0L, approximateCachedRecords - j.recordCount());
                    purged++;
                }
            }
            if (purged > 0) {
                staleEpochPurgeCount += purged;
                clearEpoch++;
            }
            return purged;
        }
    }

    /** IGB03 / IEC01: 查找并返回无损完全隔离副本；未命中返回 null。 */
    public EdgeGenerationResult getEdge(EdgeCacheKey key) {
        return getEdgeInternal(key, false, 0L);
    }

    /** IEC01: 在同一互斥临界区内校验 clearEpoch 后读取单边缓存。 */
    public EdgeGenerationResult getEdgeIfEpochMatches(EdgeCacheKey key, long expectedClearEpoch) {
        return getEdgeInternal(key, true, expectedClearEpoch);
    }

    private EdgeGenerationResult getEdgeInternal(
            EdgeCacheKey key,
            boolean checkEpoch,
            long expectedClearEpoch) {
        RoadGenerationResult sourceGeometry;
        synchronized (lock) {
            if (!enabled || key == null || (checkEpoch && clearEpoch != expectedClearEpoch)) {
                edgeMisses++;
                return null;
            }
            CachedEdgeEntry cached = edgeCache.get(key);
            if (cached == null || cached.outcome() == null || !cached.outcome().isSuccess()
                    || cached.outcome().geometry() == null) {
                edgeMisses++;
                return null;
            }
            edgeHits++;
            // cached.outcome().geometry() 是放入缓存时已隔离的只读副本，可在锁外执行深拷贝避免长持锁
            sourceGeometry = cached.outcome().geometry();
        }
        long t0 = System.nanoTime();
        EdgeGenerationResult copy = EdgeGenerationResult.success(sourceGeometry.copyForIncrementalReuse());
        long elapsed = System.nanoTime() - t0;
        synchronized (lock) {
            cacheReadCopyNanos += elapsed;
        }
        return copy;
    }

    /** 便捷重载（默认 worldSessionKey="", terrainEpoch=0，供直接单测使用）。 */
    public void putEdge(EdgeCacheKey key, EdgeGenerationResult outcome) {
        putEdge(key, outcome, "", 0L);
    }

    /**
     * IGB03 / MCA02 / IEC01: 仅缓存成功且无丢弃实体的单边结果；
     * 在执行隔离复制之前先做超重预判，避免为必然被拒绝的超大条目分配大副本。
     */
    public void putEdge(
            EdgeCacheKey key,
            EdgeGenerationResult outcome,
            String worldSessionKey,
            long terrainEpoch) {
        putEdgeInternal(key, outcome, worldSessionKey, terrainEpoch, false, 0L);
    }

    /**
     * IEC01: 原子门禁写入。在同一互斥临界区内完成 clearEpoch 校验与缓存提交，
     * 消除后台写入线程与主线程 clear()/purgeStaleEntries() 之间的 TOCTOU 竞态。
     *
     * @return true 表示成功提交到缓存；false 表示被禁用、无效、超重或因 clearEpoch 过期被拒绝
     */
    public boolean putEdgeIfEpochMatches(
            EdgeCacheKey key,
            EdgeGenerationResult outcome,
            String worldSessionKey,
            long terrainEpoch,
            long expectedClearEpoch) {
        return putEdgeInternal(key, outcome, worldSessionKey, terrainEpoch, true, expectedClearEpoch);
    }

    private boolean putEdgeInternal(
            EdgeCacheKey key,
            EdgeGenerationResult outcome,
            String worldSessionKey,
            long terrainEpoch,
            boolean checkEpoch,
            long expectedClearEpoch) {
        if (key == null || outcome == null || !outcome.isSuccess()) {
            return false;
        }
        RoadGenerationResult res = outcome.geometry();
        if (res == null || res.droppedSolidCount > 0) {
            return false;
        }
        long weight = estimateEdgeWeight(res);
        synchronized (lock) {
            if (!enabled) {
                return false;
            }
            if (checkEpoch && clearEpoch != expectedClearEpoch) {
                staleEpochWriteRejectionCount++;
                return false;
            }
            // MCA02: 复制前先检查单条超重与预算资格
            if (weight > maxSingleEntryWeight || weight > maxEdgeWeight || weight > maxTotalWeight) {
                oversizeRejectionCount++;
                return false;
            }
        }
        long recordCount = res.placementRecords.size();
        long t0 = System.nanoTime();
        EdgeGenerationResult storedOutcome = EdgeGenerationResult.success(res.copyForIncrementalReuse());
        long copyElapsed = System.nanoTime() - t0;

        synchronized (lock) {
            cacheWriteCopyNanos += copyElapsed;
            if (!enabled) {
                return false;
            }
            if (checkEpoch && clearEpoch != expectedClearEpoch) {
                staleEpochWriteRejectionCount++;
                return false;
            }
            CachedEdgeEntry prev = edgeCache.put(
                key,
                new CachedEdgeEntry(storedOutcome, weight, recordCount, worldSessionKey != null ? worldSessionKey : "", terrainEpoch));
            if (prev != null) {
                currentEdgeWeight = Math.max(0L, currentEdgeWeight - prev.weight());
                approximateCachedRecords = Math.max(0L, approximateCachedRecords - prev.recordCount());
            }
            currentEdgeWeight += weight;
            approximateCachedRecords += recordCount;
            enforceBudgetsLocked();
            updatePeakWeightLocked();
            return true;
        }
    }

    /** IGB04 / IEC01: 查找并返回完全隔离的局部路口蓝图副本；未命中返回 null。 */
    public JunctionBlocks getJunction(JunctionCacheKey key) {
        return getJunctionInternal(key, false, 0L);
    }

    /** IEC01: 在同一互斥临界区内校验 clearEpoch 后读取路口缓存。 */
    public JunctionBlocks getJunctionIfEpochMatches(JunctionCacheKey key, long expectedClearEpoch) {
        return getJunctionInternal(key, true, expectedClearEpoch);
    }

    private JunctionBlocks getJunctionInternal(
            JunctionCacheKey key,
            boolean checkEpoch,
            long expectedClearEpoch) {
        JunctionBlocks sourceBlocks;
        synchronized (lock) {
            if (!enabled || key == null || (checkEpoch && clearEpoch != expectedClearEpoch)) {
                junctionMisses++;
                return null;
            }
            CachedJunctionEntry cached = junctionCache.get(key);
            if (cached == null || cached.blocks() == null) {
                junctionMisses++;
                return null;
            }
            junctionHits++;
            sourceBlocks = cached.blocks();
        }
        long t0 = System.nanoTime();
        JunctionBlocks copy = sourceBlocks.copyForIncrementalReuse();
        long elapsed = System.nanoTime() - t0;
        synchronized (lock) {
            cacheReadCopyNanos += elapsed;
        }
        return copy;
    }

    /** 便捷重载（默认 worldSessionKey="", terrainEpoch=0，供直接单测使用）。 */
    public void putJunction(JunctionCacheKey key, JunctionBlocks blocks) {
        putJunction(key, blocks, "", 0L);
    }

    /**
     * IGB04 / MCA02 / IEC01: 仅缓存非 fail-closed 且无丢弃实体的完整局部路口结果；
     * 复制前先检查单条超重与预算资格。
     */
    public void putJunction(
            JunctionCacheKey key,
            JunctionBlocks blocks,
            String worldSessionKey,
            long terrainEpoch) {
        putJunctionInternal(key, blocks, worldSessionKey, terrainEpoch, false, 0L);
    }

    /** IEC01: 原子门禁写入，消除路口缓存提交与 clear()/purge 之间的竞态。 */
    public boolean putJunctionIfEpochMatches(
            JunctionCacheKey key,
            JunctionBlocks blocks,
            String worldSessionKey,
            long terrainEpoch,
            long expectedClearEpoch) {
        return putJunctionInternal(key, blocks, worldSessionKey, terrainEpoch, true, expectedClearEpoch);
    }

    private boolean putJunctionInternal(
            JunctionCacheKey key,
            JunctionBlocks blocks,
            String worldSessionKey,
            long terrainEpoch,
            boolean checkEpoch,
            long expectedClearEpoch) {
        if (key == null || blocks == null) {
            return false;
        }
        if (blocks.constructionContext() != null && blocks.constructionContext().failClosed()) {
            return false;
        }
        if (blocks.getSolids().getDroppedDueToLimit() > 0
                || blocks.getElevatedSolids().getDroppedDueToLimit() > 0) {
            return false;
        }
        long weight = estimateJunctionWeight(blocks);
        synchronized (lock) {
            if (!enabled) {
                return false;
            }
            if (checkEpoch && clearEpoch != expectedClearEpoch) {
                staleEpochWriteRejectionCount++;
                return false;
            }
            if (weight > maxSingleEntryWeight || weight > maxJunctionWeight || weight > maxTotalWeight) {
                oversizeRejectionCount++;
                return false;
            }
        }
        long recordCount = blocks.getSolids().primitives().size() + blocks.getElevatedSolids().primitives().size();
        long t0 = System.nanoTime();
        JunctionBlocks storedBlocks = blocks.copyForIncrementalReuse();
        long copyElapsed = System.nanoTime() - t0;

        synchronized (lock) {
            cacheWriteCopyNanos += copyElapsed;
            if (!enabled) {
                return false;
            }
            if (checkEpoch && clearEpoch != expectedClearEpoch) {
                staleEpochWriteRejectionCount++;
                return false;
            }
            CachedJunctionEntry prev = junctionCache.put(
                key,
                new CachedJunctionEntry(storedBlocks, weight, recordCount, worldSessionKey != null ? worldSessionKey : "", terrainEpoch));
            if (prev != null) {
                currentJunctionWeight = Math.max(0L, currentJunctionWeight - prev.weight());
                approximateCachedRecords = Math.max(0L, approximateCachedRecords - prev.recordCount());
            }
            currentJunctionWeight += weight;
            approximateCachedRecords += recordCount;
            enforceBudgetsLocked();
            updatePeakWeightLocked();
            return true;
        }
    }

    private void enforceBudgetsLocked() {
        while (edgeCache.size() > maxEdgeEntries) {
            if (!evictOldestEdgeLocked(EvictionCause.ENTRY_COUNT)) {
                break;
            }
        }
        while (currentEdgeWeight > maxEdgeWeight) {
            if (!evictOldestEdgeLocked(EvictionCause.DOMAIN_WEIGHT)) {
                break;
            }
        }
        while (junctionCache.size() > maxJunctionEntries) {
            if (!evictOldestJunctionLocked(EvictionCause.ENTRY_COUNT)) {
                break;
            }
        }
        while (currentJunctionWeight > maxJunctionWeight) {
            if (!evictOldestJunctionLocked(EvictionCause.DOMAIN_WEIGHT)) {
                break;
            }
        }
        while (currentEdgeWeight + currentJunctionWeight > maxTotalWeight) {
            // 优先淘汰当前占重更大的分域最旧条目
            boolean evicted = (currentEdgeWeight >= currentJunctionWeight)
                ? (evictOldestEdgeLocked(EvictionCause.TOTAL_WEIGHT) || evictOldestJunctionLocked(EvictionCause.TOTAL_WEIGHT))
                : (evictOldestJunctionLocked(EvictionCause.TOTAL_WEIGHT) || evictOldestEdgeLocked(EvictionCause.TOTAL_WEIGHT));
            if (!evicted) {
                break;
            }
        }
    }

    private enum EvictionCause {
        ENTRY_COUNT,
        DOMAIN_WEIGHT,
        TOTAL_WEIGHT
    }

    private void recordEvictionLocked(EvictionCause cause) {
        evictionCount++;
        switch (cause) {
            case ENTRY_COUNT -> countEvictionCount++;
            case DOMAIN_WEIGHT -> domainWeightEvictionCount++;
            case TOTAL_WEIGHT -> totalWeightEvictionCount++;
        }
    }

    private boolean evictOldestEdgeLocked(EvictionCause cause) {
        Iterator<Map.Entry<EdgeCacheKey, CachedEdgeEntry>> it = edgeCache.entrySet().iterator();
        if (!it.hasNext()) {
            return false;
        }
        CachedEdgeEntry eldest = it.next().getValue();
        it.remove();
        currentEdgeWeight = Math.max(0L, currentEdgeWeight - eldest.weight());
        approximateCachedRecords = Math.max(0L, approximateCachedRecords - eldest.recordCount());
        recordEvictionLocked(cause);
        return true;
    }

    private boolean evictOldestJunctionLocked(EvictionCause cause) {
        Iterator<Map.Entry<JunctionCacheKey, CachedJunctionEntry>> it = junctionCache.entrySet().iterator();
        if (!it.hasNext()) {
            return false;
        }
        CachedJunctionEntry eldest = it.next().getValue();
        it.remove();
        currentJunctionWeight = Math.max(0L, currentJunctionWeight - eldest.weight());
        approximateCachedRecords = Math.max(0L, approximateCachedRecords - eldest.recordCount());
        recordEvictionLocked(cause);
        return true;
    }

    private void updatePeakWeightLocked() {
        long total = currentEdgeWeight + currentJunctionWeight;
        if (total > peakTotalWeight) {
            peakTotalWeight = total;
        }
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
            long worldTerrainEpoch) {
        return computeEdgeKey(
            network, edge, start, end, config, coordinates, terrain, nodeElevations,
            worldSessionKey, worldTerrainEpoch, null, null);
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
        return computeEdgeKey(
            network, edge, start, end, config, coordinates, terrain, nodeElevations,
            worldSessionKey, worldTerrainEpoch, sessionCtx, null);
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
            SessionKeyContext sessionCtx,
            Function<RoadNode, String> elevatedRoadResolver) {
        if (network == null || edge == null || edge.getId() == null) {
            return null;
        }
        // IGB05: 不可信/未声明稳定身份的实时地形或未知世界身份一律 fail-closed，不生成缓存键
        String terrainIdentity = terrain != null ? terrain.incrementalCacheTerrainIdentity() : null;
        if (terrainIdentity == null || terrainIdentity.isBlank()) {
            return null;
        }
        if (worldSessionKey == null || worldSessionKey.isBlank()) {
            return null;
        }

        Hasher128 h = new Hasher128(17L);
        h.mixString(edge.getId());
        h.mixString(edge.getRoadId());
        h.mixString(edge.getSourceRoadId());
        h.mixString(edge.getStartNodeId());
        h.mixString(edge.getEndNodeId());
        h.mixString(worldSessionKey);
        h.mixLong(worldTerrainEpoch);
        h.mixString(terrainIdentity);
        h.mixFingerprint(sessionCtx != null ? sessionCtx.configHash(config) : configFingerprint(config));
        h.mixFingerprint(sessionCtx != null ? sessionCtx.coordinateHash(coordinates) : coordinateProbeHash(coordinates));
        h.mixInt(network.getElevationMode() != null ? network.getElevationMode().ordinal() : -1);
        h.mixInt(network.getUniformElevationY());

        // IGB01: Edge slopeOverrides
        List<RoadEdge.SlopeOverride> slopeOverrides = edge.getSlopeOverrides();
        h.mixInt(slopeOverrides.size());
        for (RoadEdge.SlopeOverride so : slopeOverrides) {
            if (so != null) {
                h.mixDouble(so.startDistance);
                h.mixDouble(so.endDistance);
                h.mixFloat(so.maxSlope);
            }
        }

        // Edge geometry (raw + resolved)
        mixPoints(h, edge.getCenterlinePoints());
        mixPoints(h, RoadPlanGeometry.resolveEdgeCenterline(network, edge));

        // Owning Road: cross-section, VCS, topology/seam, vertical/horizontal alignment, authority, oriented slices
        Road road = network.getRoadForEdge(edge);
        if (road != null) {
            mixRoad(h, network, road, edge, config, sessionCtx);
        }

        // IGB01 & IGB02: Coordinated node elevations, full node metadata, adjacent local geometry/cross-section & AUTO grade sep
        mixEndpointContext(h, network, start, config, nodeElevations, sessionCtx, elevatedRoadResolver);
        mixEndpointContext(h, network, end, config, nodeElevations, sessionCtx, elevatedRoadResolver);

        Fingerprint128 fp = h.finish();
        return new EdgeCacheKey(edge.getId(), fp.hi(), fp.lo());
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
            worldSessionKey, worldTerrainEpoch, null, null);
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
        return computeJunctionKey(
            network, node, config, coordinates, terrain, nodeElevations, edgeKeys, edgeResults,
            worldSessionKey, worldTerrainEpoch, sessionCtx, null);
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
            SessionKeyContext sessionCtx,
            Function<RoadNode, String> elevatedRoadResolver) {
        if (network == null || node == null || node.getId() == null) {
            return null;
        }
        // IGB05: 不可信地形或未知世界身份一律 fail-closed
        String terrainIdentity = terrain != null ? terrain.incrementalCacheTerrainIdentity() : null;
        if (terrainIdentity == null || terrainIdentity.isBlank()) {
            return null;
        }
        if (worldSessionKey == null || worldSessionKey.isBlank()) {
            return null;
        }

        Hasher128 h = new Hasher128(31L);
        h.mixString(node.getId());
        h.mixString(worldSessionKey);
        h.mixLong(worldTerrainEpoch);
        h.mixString(terrainIdentity);
        h.mixFingerprint(sessionCtx != null ? sessionCtx.configHash(config) : configFingerprint(config));
        h.mixFingerprint(sessionCtx != null ? sessionCtx.coordinateHash(coordinates) : coordinateProbeHash(coordinates));
        h.mixInt(network.getElevationMode() != null ? network.getElevationMode().ordinal() : -1);
        h.mixInt(network.getUniformElevationY());
        mixNodeCore(h, node, nodeElevations, sessionCtx, elevatedRoadResolver);

        // Participating edges (sorted): every connected edge's full 128-bit dependency key & actual result summary
        List<String> connectedIds = new ArrayList<>(node.getConnectedEdgeIds());
        connectedIds.sort(Comparator.naturalOrder());
        h.mixInt(connectedIds.size());
        for (String edgeId : connectedIds) {
            h.mixString(edgeId);
            EdgeCacheKey ek = edgeKeys != null ? edgeKeys.get(edgeId) : null;
            if (ek == null) {
                return null;
            }
            h.mixLong(ek.hashHi());
            h.mixLong(ek.hashLo());
            RoadGenerationResult er = edgeResults != null ? edgeResults.get(edgeId) : null;
            if (er != null) {
                h.mixInt(er.placementRecords.size());
                h.mixInt(er.tunnelCount);
                h.mixInt(er.bridgeCount);
                h.mixInt(er.railDesignRuns().size());
                h.mixInt(er.expectedTunnelCavity.size());
                h.mixInt(er.expectedTunnelLining.size());
            }
        }
        Fingerprint128 fp = h.finish();
        return new JunctionCacheKey(node.getId(), fp.hi(), fp.lo());
    }

    private static Fingerprint128 computeRoadStaticHash(Road road) {
        Hasher128 h = new Hasher128(23L);
        h.mixString(road.getId());
        h.mixInt(road.getTopologyMode() != null ? road.getTopologyMode().ordinal() : -1);
        h.mixJson(road.getLoopSeam());
        h.mixString(road.getDesignEntryNodeId());
        h.mixString(road.getDesignEntryEdgeId());
        h.mixInt(road.getEditedGeometrySignature());
        h.mixString(road.getStyleId());
        h.mixString(road.getThemeId());
        h.mixInt(road.getMaxSlope() != null ? Float.floatToIntBits(road.getMaxSlope()) : Integer.MIN_VALUE);
        h.mixInt(road.getStoredTerrainStyle() != null ? road.getStoredTerrainStyle().ordinal() : -1);
        h.mixInt(road.getVerticalMode() != null ? road.getVerticalMode().ordinal() : -1);
        h.mixInt(road.getStoredProfileSource() != null ? road.getStoredProfileSource().ordinal() : -1);
        h.mixInt(road.getBridgeThreshold() != null ? road.getBridgeThreshold() : Integer.MIN_VALUE);
        h.mixJson(road.getStoredTunnelStyle());
        h.mixJson(road.getFlatVerticalIntent());
        h.mixInt(road.getGenerateBridgePillars() != null ? (road.getGenerateBridgePillars() ? 1 : 0) : -1);
        h.mixLong(road.getBridgePierSpacingBlocks() != null
            ? Double.doubleToLongBits(road.getBridgePierSpacingBlocks()) : Long.MIN_VALUE);
        h.mixString(road.getBridgePierMaterial());
        h.mixInt(road.getBridgePierStyle() != null ? road.getBridgePierStyle().ordinal() : -1);
        h.mixInt(road.getBridgePierDiameterBlocks() != null ? road.getBridgePierDiameterBlocks() : Integer.MIN_VALUE);
        h.mixInt(road.getBridgePierOffsetBlocks() != null ? road.getBridgePierOffsetBlocks() : Integer.MIN_VALUE);
        h.mixInt(road.getIncludeBridgeGuardrail() != null ? (road.getIncludeBridgeGuardrail() ? 1 : 0) : -1);
        h.mixString(road.getBridgeGuardrailMaterial());
        h.mixInt(road.getBridgeGuardrailHeightBlocks() != null ? road.getBridgeGuardrailHeightBlocks() : Integer.MIN_VALUE);

        h.mixJson(road.getCrossSection());
        h.mixJson(road.getVariableCrossSections());
        h.mixJson(road.getStationFacilities());
        h.mixJson(road.getHorizontalAlignment());

        RoadVerticalAlignment va = road.getVerticalAlignment();
        if (va != null) {
            h.mixInt(va.pviCount());
            for (PointOfVerticalIntersection pvi : va.getPvis()) {
                h.mixDouble(pvi.getStation());
                h.mixDouble(pvi.getElevation());
                h.mixLong(pvi.getCurveLength() != null ? Double.doubleToLongBits(pvi.getCurveLength()) : -1L);
                h.mixInt(pvi.getConstraint() != null ? pvi.getConstraint().ordinal() : -1);
            }
        }
        return h.finish();
    }

    private static void mixRoad(
            Hasher128 h,
            RoadNetwork network,
            Road road,
            RoadEdge edge,
            RoadSystemConfig config,
            SessionKeyContext sessionCtx) {
        h.mixFingerprint(sessionCtx != null ? sessionCtx.roadStaticHash(road) : computeRoadStaticHash(road));
        h.mixInt(RoadModelUtils.getEffectiveWidth(network, edge, config));
        ResolvedProfileAuthority.Resolution authority = ResolvedProfileAuthority.resolve(network, road);
        h.mixInt(authority != null && authority.kind() != null ? authority.kind().ordinal() : -1);

        List<OrientedRoadSegment> slices = RoadStationing.orientedSegmentsForEdge(network, road, edge.getId());
        h.mixInt(slices.size());
        for (OrientedRoadSegment slice : slices) {
            h.mixBool(slice.forward());
            h.mixDouble(slice.startStation());
            h.mixDouble(slice.endStation());
            h.mixDouble(slice.geometryChainStart());
            h.mixDouble(slice.geometryChainEnd());
        }
    }

    private static void mixEndpointContext(
            Hasher128 h,
            RoadNetwork network,
            RoadNode node,
            RoadSystemConfig config,
            Map<String, Integer> nodeElevations,
            SessionKeyContext sessionCtx,
            Function<RoadNode, String> elevatedRoadResolver) {
        if (node == null) {
            h.mixLong(-1L);
            return;
        }
        mixNodeCore(h, node, nodeElevations, sessionCtx, elevatedRoadResolver);
        if (node.getDegree() >= 3 || node.isGradeSeparated() || node.isStackGradeSeparated()) {
            List<String> connected = new ArrayList<>(node.getConnectedEdgeIds());
            connected.sort(Comparator.naturalOrder());
            h.mixInt(connected.size());
            // IGC03: 按路口实际影响距离（广场/圆角半径 + 边宽余量）确定邻边局部中心线覆盖范围
            double baseInfluenceDist = Math.max(
                node.getEffectivePlazaRadius(4.0),
                node.getEffectiveCornerRadius(0.0)) + 12.0;
            for (String eid : connected) {
                h.mixString(eid);
                RoadEdge ce = network.getEdge(eid);
                if (ce == null) {
                    continue;
                }
                h.mixString(ce.getRoadId());
                int ceWidth = RoadModelUtils.getEffectiveWidth(network, ce, config);
                h.mixInt(ceWidth);
                double coverDist = baseInfluenceDist + ceWidth * 0.5;
                List<Vec2d> resolved = RoadPlanGeometry.resolveEdgeCenterline(network, ce);
                mixLocalBoundaryPointsByDistance(h, resolved, node.getId().equals(ce.getStartNodeId()), coverDist);
                Road neighborRoad = network.getRoadForEdge(ce);
                if (neighborRoad != null) {
                    h.mixFingerprint(sessionCtx != null
                        ? sessionCtx.roadStaticHash(neighborRoad)
                        : computeRoadStaticHash(neighborRoad));
                    List<OrientedRoadSegment> nSlices =
                        RoadStationing.orientedSegmentsForEdge(network, neighborRoad, ce.getId());
                    h.mixInt(nSlices.size());
                    for (OrientedRoadSegment ns : nSlices) {
                        h.mixBool(ns.forward());
                        h.mixDouble(ns.startStation());
                        h.mixDouble(ns.endStation());
                    }
                }
                String otherId = node.getId().equals(ce.getStartNodeId()) ? ce.getEndNodeId() : ce.getStartNodeId();
                RoadNode other = network.getNode(otherId);
                if (other != null && other.getPosition() != null) {
                    h.mixDouble(other.getPosition().x);
                    h.mixDouble(other.getPosition().y);
                    Integer otherElev = nodeElevations != null ? nodeElevations.get(otherId) : null;
                    h.mixInt(otherElev != null ? otherElev : Integer.MIN_VALUE);
                }
            }
        }
    }

    /**
     * IGC03 / MCB04: 按累计弧长覆盖靠近当前路口端的局部中心线点列（至少 6 点且覆盖 {@code minArcDistance}）。
     * 若 64 点内仍未覆盖所需影响距离（如 0.25m 极细采样 + 超大圆角/非单位投影），保守回退为完整邻边中心线指纹，
     * 绝不静默截断路口几何依赖。
     */
    private static void mixLocalBoundaryPointsByDistance(
            Hasher128 h, List<Vec2d> pts, boolean fromStart, double minArcDistance) {
        if (pts == null || pts.isEmpty()) {
            h.mixInt(0);
            return;
        }
        int n = pts.size();
        int maxPoints = Math.min(n, 64);
        double accum = 0.0;
        int emitted = 0;
        Vec2d prev = null;
        if (fromStart) {
            for (int i = 0; i < maxPoints; i++) {
                Vec2d p = pts.get(i);
                if (p != null) {
                    if (prev != null) {
                        accum += Math.hypot(p.x - prev.x, p.y - prev.y);
                    }
                    h.mixDouble(p.x);
                    h.mixDouble(p.y);
                    prev = p;
                    emitted++;
                    if (emitted >= 6 && accum >= minArcDistance) {
                        break;
                    }
                }
            }
        } else {
            for (int i = n - 1; i >= n - maxPoints; i--) {
                Vec2d p = pts.get(i);
                if (p != null) {
                    if (prev != null) {
                        accum += Math.hypot(p.x - prev.x, p.y - prev.y);
                    }
                    h.mixDouble(p.x);
                    h.mixDouble(p.y);
                    prev = p;
                    emitted++;
                    if (emitted >= 6 && accum >= minArcDistance) {
                        break;
                    }
                }
            }
        }
        // MCB04: 若 64 点仍不足以覆盖所需距离，保守哈希整条邻边点列避免静默截断
        if (n > 64 && accum < minArcDistance) {
            h.mixInt(-1);
            mixPoints(h, pts);
        } else {
            h.mixInt(emitted);
        }
    }

    private static void mixNodeCore(
            Hasher128 h,
            RoadNode node,
            Map<String, Integer> nodeElevations,
            SessionKeyContext sessionCtx,
            Function<RoadNode, String> elevatedRoadResolver) {
        h.mixString(node.getId());
        if (node.getPosition() != null) {
            h.mixDouble(node.getPosition().x);
            h.mixDouble(node.getPosition().y);
        }
        h.mixInt(node.getDegree());
        h.mixBool(node.isGradeSeparated());
        h.mixString(node.getElevatedRoadId());
        if (node.isGradeSeparated()) {
            String resolvedElev = sessionCtx != null
                ? sessionCtx.resolvedElevatedRoadId(node, elevatedRoadResolver)
                : (node.getElevatedRoadId() != null ? node.getElevatedRoadId()
                    : (elevatedRoadResolver != null ? elevatedRoadResolver.apply(node) : null));
            h.mixString(resolvedElev);
        }
        h.mixLong(node.getCrossingClearance() != null ? Double.doubleToLongBits(node.getCrossingClearance()) : Long.MIN_VALUE);
        h.mixString(node.getStackCrossingId());
        h.mixBool(node.isStackGradeSeparated());
        h.mixLong(node.getStackCrossingClearance() != null
            ? Double.doubleToLongBits(node.getStackCrossingClearance()) : Long.MIN_VALUE);
        if (node.isStackGradeSeparated() || !node.getStackUpperEdgeIds().isEmpty() || !node.getStackLowerEdgeIds().isEmpty()) {
            List<String> uppers = new ArrayList<>(node.getStackUpperEdgeIds());
            uppers.sort(Comparator.naturalOrder());
            h.mixInt(uppers.size());
            for (String u : uppers) {
                h.mixString(u);
            }
            List<String> lowers = new ArrayList<>(node.getStackLowerEdgeIds());
            lowers.sort(Comparator.naturalOrder());
            h.mixInt(lowers.size());
            for (String l : lowers) {
                h.mixString(l);
            }
        }
        h.mixInt(node.getStopLines() != null ? node.getStopLines().ordinal() : -1);
        h.mixInt(node.getContinuedMarkings() != null ? node.getContinuedMarkings().ordinal() : -1);
        h.mixInt(node.getCrosswalks() != null ? node.getCrosswalks().ordinal() : -1);
        h.mixInt(node.getTurnArrows() != null ? node.getTurnArrows().ordinal() : -1);
        h.mixInt(node.getRailwayJunctionMode() != null ? node.getRailwayJunctionMode().ordinal() : -1);
        h.mixDouble(node.getCornerRadius() != null ? node.getCornerRadius() : -1.0);
        h.mixDouble(node.getPlazaRadius() != null ? node.getPlazaRadius() : -1.0);
        h.mixDouble(node.getEffectivePlazaRadius(-1.0));
        h.mixLong(node.getManualElevation() != null ? Double.doubleToLongBits(node.getManualElevation()) : Long.MIN_VALUE);
        h.mixInt(node.getManualElevationOrigin() != null ? node.getManualElevationOrigin().ordinal() : -1);
        Integer elev = nodeElevations != null ? nodeElevations.get(node.getId()) : null;
        h.mixInt(elev != null ? elev : Integer.MIN_VALUE);
    }

    private static Fingerprint128 configFingerprint(RoadSystemConfig config) {
        if (config == null) {
            return new Fingerprint128(0L, 0L);
        }
        Hasher128 h = new Hasher128(53L);
        h.mixInt(config.getRoadWidth());
        h.mixBool(config.isIncludeSidewalk());
        h.mixInt(config.getSidewalkWidth());
        h.mixJson(config.getSelectedMaterial());
        h.mixString(config.getSelectedSidewalkMaterial());
        h.mixString(config.getRoadThemeId());
        h.mixFloat(config.getMaxSlope());
        h.mixInt(config.getTerrainStyle() != null ? config.getTerrainStyle().ordinal() : -1);
        h.mixInt(config.getBridgeThreshold() != null ? config.getBridgeThreshold() : Integer.MIN_VALUE);
        h.mixBool(config.isGenerateBridgePillars());
        h.mixDouble(config.getBridgePierSpacingBlocks());
        h.mixString(config.getBridgePierMaterial());
        h.mixInt(config.getBridgePierStyle() != null ? config.getBridgePierStyle().ordinal() : -1);
        h.mixInt(config.getBridgePierDiameterBlocks());
        h.mixInt(config.getBridgePierOffsetBlocks());
        h.mixBool(config.isIncludeBridgeGuardrail());
        h.mixString(config.getBridgeGuardrailMaterial());
        h.mixInt(config.getBridgeGuardrailHeightBlocks());
        h.mixJson(config.getTunnelStyle());
        h.mixBool(config.isIncludeShoulder());
        h.mixInt(config.getShoulderWidth());
        h.mixInt(config.getLaneCount());
        h.mixInt(config.getDefaultLaneWidth());
        List<Integer> laneWidths = config.getLaneWidths();
        if (laneWidths != null) {
            h.mixInt(laneWidths.size());
            for (Integer lw : laneWidths) {
                h.mixInt(lw != null ? lw : -1);
            }
        }
        h.mixBool(config.isIncludeBikeLane());
        h.mixInt(config.getBikeLaneWidth());
        h.mixBool(config.isIncludeMedian());
        h.mixInt(config.getMedianWidth());
        h.mixInt(config.getMedianHeight());
        h.mixBool(config.isLaneDividers());
        h.mixInt(config.getCenterLineStyle() != null ? config.getCenterLineStyle().ordinal() : -1);
        h.mixBool(config.isCenterLineSolid());
        h.mixString(config.getMarkingMaterial());
        h.mixInt(config.getStreetlightSpacing());
        h.mixBool(config.isIncludeSlopeBatter());
        h.mixInt(config.getRoadsideEdgeMode() != null ? config.getRoadsideEdgeMode().ordinal() : -1);
        h.mixInt(config.getSlopeBatterMaxRunBlocks());
        h.mixDouble(config.getPathSampleDistance());
        h.mixFloat(config.getFillSlopeRatio());
        h.mixFloat(config.getCutSlopeRatio());
        h.mixString(config.getFillSlopeMaterial());
        h.mixString(config.getCutSlopeMaterial());
        h.mixString(config.getRetainingWallMaterial());
        h.mixFloat(config.getDefaultCornerRadius());
        h.mixDouble(config.getDefaultCrossingClearance());
        return h.finish();
    }

    private static Fingerprint128 coordinateProbeHash(ICoordinateService coordinates) {
        if (coordinates == null) {
            return new Fingerprint128(0L, 0L);
        }
        Hasher128 h = new Hasher128(97L);
        for (Vec2d probe : List.of(new Vec2d(0, 0), new Vec2d(100, 0), new Vec2d(0, 100))) {
            try {
                Vec2d w = coordinates.canvasToMinecraftWorld(probe);
                if (w != null) {
                    h.mixDouble(w.x);
                    h.mixDouble(w.y);
                }
            } catch (RuntimeException ignored) {
                h.mixLong(1L);
            }
        }
        return h.finish();
    }

    private static void mixPoints(Hasher128 h, List<Vec2d> points) {
        if (points == null) {
            h.mixInt(0);
            return;
        }
        h.mixInt(points.size());
        for (Vec2d p : points) {
            if (p != null) {
                h.mixDouble(p.x);
                h.mixDouble(p.y);
            }
        }
    }
}
