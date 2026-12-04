package com.plot.plugin.road.pipeline.marking;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PHA01/PHA02: 统一、轻量、阶段级不可变铁路设计查询索引。
 * <p>
 * 供 {@link RoadRailDesignAdjacency}、{@link RoadRailPlacementPass}、
 * {@link RoadRailConnectivityValidator}、{@code TunnelFinalVoxelValidator} 及
 * {@code JunctionSeamReconciliationPass} 共用底层坐标/来源边/运行线/端点/路口授权查询，
 * 但不合并各验收模块的独立授权语义。
 */
public final class RailDesignIndex {
    public record Entry(BlockPos pos, int runIndex, String edgeId, boolean endpoint) {
    }

    private static final RailDesignIndex EMPTY = new RailDesignIndex(
        Map.of(), Map.of(), Set.of(), Map.of(), 0, 0, 0L);

    private final Map<Long, List<Entry>> entriesByPos;
    private final Map<Long, List<Entry>> entriesByColumn;
    private final Set<Long> authorizedJunctionRailKeys;
    private final Map<Long, Set<String>> junctionRailParticipants;
    private final int runCount;
    private final int totalDesignPositions;
    private final long buildNanos;

    private RailDesignIndex(
            Map<Long, List<Entry>> entriesByPos,
            Map<Long, List<Entry>> entriesByColumn,
            Set<Long> authorizedJunctionRailKeys,
            Map<Long, Set<String>> junctionRailParticipants,
            int runCount,
            int totalDesignPositions,
            long buildNanos) {
        this.entriesByPos = entriesByPos;
        this.entriesByColumn = entriesByColumn;
        this.authorizedJunctionRailKeys = authorizedJunctionRailKeys;
        this.junctionRailParticipants = junctionRailParticipants;
        this.runCount = runCount;
        this.totalDesignPositions = totalDesignPositions;
        this.buildNanos = buildNanos;
    }

    public static RailDesignIndex empty() {
        return EMPTY;
    }

    public static RailDesignIndex build(RoadGenerationResult result) {
        if (result == null) {
            return EMPTY;
        }
        boolean hasRuns = result.expectedRailRuns != null && !result.expectedRailRuns.isEmpty();
        boolean hasJunctionRails = result.authorizedJunctionRails != null && !result.authorizedJunctionRails.isEmpty();
        if (!hasRuns && !hasJunctionRails) {
            return EMPTY;
        }
        long started = System.nanoTime();
        Map<Long, List<Entry>> byPos = hasRuns ? new HashMap<>() : Map.of();
        Map<Long, List<Entry>> byColumn = hasRuns ? new HashMap<>() : Map.of();
        int totalPositions = 0;
        int runsSize = hasRuns ? result.expectedRailRuns.size() : 0;

        if (hasRuns) {
            for (int runIndex = 0; runIndex < runsSize; runIndex++) {
                List<BlockPos> run = result.expectedRailRuns.get(runIndex);
                if (run == null || run.isEmpty()) {
                    continue;
                }
                String edgeId = result.expectedRailRunEdgeId(runIndex);
                int lastIdx = run.size() - 1;
                for (int i = 0; i < run.size(); i++) {
                    BlockPos raw = run.get(i);
                    if (raw == null) {
                        continue;
                    }
                    BlockPos immutable = raw.toImmutable();
                    boolean endpoint = (i == 0 || i == lastIdx);
                    Entry entry = new Entry(immutable, runIndex, edgeId, endpoint);
                    long posKey = immutable.asLong();
                    byPos.computeIfAbsent(posKey, ignored -> new ArrayList<>(1)).add(entry);
                    long colKey = packColumn(immutable.getX(), immutable.getZ());
                    byColumn.computeIfAbsent(colKey, ignored -> new ArrayList<>(1)).add(entry);
                    totalPositions++;
                }
            }
        }

        Set<Long> junctionKeys = hasJunctionRails ? new HashSet<>(result.authorizedJunctionRails.size() * 2) : Set.of();
        Map<Long, Set<String>> junctionParticipants = Map.of();
        if (hasJunctionRails) {
            Map<Long, Set<String>> participantBuilder = null;
            for (BlockPos pos : result.authorizedJunctionRails) {
                if (pos == null) {
                    continue;
                }
                BlockPos key = pos.toImmutable();
                long packed = key.asLong();
                junctionKeys.add(packed);
                Set<String> participants = result.authorizedJunctionRailParticipants != null
                    ? result.authorizedJunctionRailParticipants.get(key)
                    : null;
                if (participants != null && !participants.isEmpty()) {
                    if (participantBuilder == null) {
                        participantBuilder = new HashMap<>();
                    }
                    participantBuilder.put(packed, Set.copyOf(participants));
                }
            }
            if (participantBuilder != null) {
                junctionParticipants = participantBuilder;
            }
        }

        Map<Long, List<Entry>> frozenByPos = Map.of();
        if (!byPos.isEmpty()) {
            Map<Long, List<Entry>> tmp = new HashMap<>(byPos.size() * 2);
            for (var e : byPos.entrySet()) {
                tmp.put(e.getKey(), List.copyOf(e.getValue()));
            }
            frozenByPos = Collections.unmodifiableMap(tmp);
        }
        Map<Long, List<Entry>> frozenByColumn = Map.of();
        if (!byColumn.isEmpty()) {
            Map<Long, List<Entry>> tmp = new HashMap<>(byColumn.size() * 2);
            for (var e : byColumn.entrySet()) {
                tmp.put(e.getKey(), List.copyOf(e.getValue()));
            }
            frozenByColumn = Collections.unmodifiableMap(tmp);
        }
        long elapsed = Math.max(0L, System.nanoTime() - started);
        return new RailDesignIndex(
            frozenByPos,
            frozenByColumn,
            Collections.unmodifiableSet(junctionKeys),
            Collections.unmodifiableMap(junctionParticipants),
            runsSize,
            totalPositions,
            elapsed);
    }

    public boolean isEmpty() {
        return entriesByPos.isEmpty() && authorizedJunctionRailKeys.isEmpty();
    }

    public int runCount() {
        return runCount;
    }

    public int totalDesignPositions() {
        return totalDesignPositions;
    }

    public long buildNanos() {
        return buildNanos;
    }

    public int uniqueDesignPosCount() {
        return entriesByPos.size();
    }

    public int uniqueColumnCount() {
        return entriesByColumn.size();
    }

    public int authorizedJunctionRailCount() {
        return authorizedJunctionRailKeys.size();
    }

    public List<Entry> exactEntriesAt(BlockPos pos) {
        if (pos == null || entriesByPos.isEmpty()) {
            return List.of();
        }
        return exactEntriesAt(pos.getX(), pos.getY(), pos.getZ());
    }

    public List<Entry> exactEntriesAt(int x, int y, int z) {
        if (entriesByPos.isEmpty()) {
            return List.of();
        }
        List<Entry> list = entriesByPos.get(BlockPos.asLong(x, y, z));
        return list != null ? list : List.of();
    }

    public List<Entry> columnEntriesAt(int x, int z) {
        if (entriesByColumn.isEmpty()) {
            return List.of();
        }
        List<Entry> list = entriesByColumn.get(packColumn(x, z));
        return list != null ? list : List.of();
    }

    public boolean isAuthorizedJunctionRail(BlockPos pos) {
        return pos != null && authorizedJunctionRailKeys.contains(pos.asLong());
    }

    public Set<String> junctionRailParticipantsAt(BlockPos pos) {
        if (pos == null || junctionRailParticipants.isEmpty()) {
            return Set.of();
        }
        Set<String> set = junctionRailParticipants.get(pos.asLong());
        return set != null ? set : Set.of();
    }

    /**
     * PHA02: 校验路口铁轨授权是否仍与当前胜出放置记录匹配（过滤已被非铁轨或非 MARKING 层覆盖的过期授权）。
     */
    public boolean isValidAuthorizedJunctionRailRecord(RoadGenerationResult result, BlockPos pos) {
        if (pos == null || !isAuthorizedJunctionRail(pos)) {
            return false;
        }
        if (result == null || result.placementRecords == null || result.placementRecords.isEmpty()) {
            return true;
        }
        BlockRecord record = result.placementRecords.get(pos);
        if (record == null || record.newBlockId == null || !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
            return false;
        }
        if (result.placementLayers != null) {
            RoadSolidLayer layer = result.placementLayers.get(pos);
            if (layer != null && layer != RoadSolidLayer.MARKING) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析路口铁轨授权的参与边集合（优先使用铁轨格记录的参与边，其次回退到正下方路口广场格参与边）。
     */
    public Set<String> resolveJunctionRailParticipants(RoadGenerationResult result, BlockPos pos) {
        if (pos == null) {
            return Set.of();
        }
        Set<String> direct = junctionRailParticipantsAt(pos);
        if (!direct.isEmpty()) {
            return direct;
        }
        if (result != null && result.junctionPlazaParticipantEdges != null) {
            Set<String> atPos = result.junctionPlazaParticipantEdges.get(pos);
            if (atPos != null && !atPos.isEmpty()) {
                return Collections.unmodifiableSet(atPos);
            }
            Set<String> below = result.junctionPlazaParticipantEdges.get(pos.down());
            if (below != null && !below.isEmpty()) {
                return Collections.unmodifiableSet(below);
            }
        }
        return Set.of();
    }

    public boolean isClaimedExactByOtherRun(BlockPos candidate, int runIndex) {
        List<Entry> entries = exactEntriesAt(candidate);
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).runIndex() != runIndex) {
                return true;
            }
        }
        return false;
    }

    /**
     * RFB01/PHA02: 共享同层拓扑节点的相邻边端点在道床调和前可能存在 1 格设计高差。
     * 必须同时满足：双方均是各自运行线的端点、来源边非空且不同、且通过 {@code sameTopologyScope} 验证局部同层拓扑。
     */
    public boolean isSharedEndpointJoin(
            RoadGenerationResult result,
            BlockPos designPos,
            BlockPos candidate,
            int runIndex) {
        if (result == null || result.sameTopologyScope == null || designPos == null || candidate == null) {
            return false;
        }
        if (runIndex < 0 || result.expectedRailRuns == null || runIndex >= result.expectedRailRuns.size()) {
            return false;
        }
        List<BlockPos> run = result.expectedRailRuns.get(runIndex);
        if (run == null || run.isEmpty()) {
            return false;
        }
        boolean isOwnEndpoint = sameColumn(designPos, run.getFirst()) || sameColumn(designPos, run.getLast());
        if (!isOwnEndpoint) {
            return false;
        }
        String ownEdgeId = result.expectedRailRunEdgeId(runIndex);
        if (ownEdgeId.isBlank()) {
            return false;
        }
        List<Entry> candidateEntries = exactEntriesAt(candidate);
        if (candidateEntries.isEmpty()) {
            return false;
        }
        boolean matchedOtherEdge = false;
        for (int i = 0; i < candidateEntries.size(); i++) {
            Entry other = candidateEntries.get(i);
            if (other.runIndex() == runIndex) {
                continue;
            }
            if (!other.endpoint()) {
                return false;
            }
            String otherEdgeId = other.edgeId();
            if (otherEdgeId.isBlank() || ownEdgeId.equals(otherEdgeId)) {
                return false;
            }
            if (!result.sameTopologyScope.sharesLocalAtGradeScope(candidate.down(), ownEdgeId, otherEdgeId)) {
                return false;
            }
            matchedOtherEdge = true;
        }
        return matchedOtherEdge;
    }

    /**
     * RFA01/PHA02: Y±1 偏移落位/授权必须具备合法道床依据，禁止跨道路/无主运行线借用他路道床。
     */
    public boolean isAuthorizedBedRemap(
            RoadGenerationResult result,
            BlockPos designPos,
            BlockPos candidate,
            String railOwner,
            boolean sharedEndpoint,
            Set<Long> solidCells,
            Map<String, RoadRailConnectivityValidator.SupportKind> supportCache) {
        if (designPos == null || candidate == null) {
            return false;
        }
        BlockPos designBed = designPos.down();
        BlockPos candidateBed = candidate.down();
        if (result != null && result.expectedRoadSurfaces != null && !result.expectedRoadSurfaces.isEmpty()) {
            ExpectedRoadSurface candidateSurface = lookupExpectedSurface(result, candidateBed);
            if (candidateSurface == null || !candidateSurface.isCarriageway()) {
                return false;
            }
            if (!isBedOwnerCompatible(result, candidateBed, candidateSurface.roadId(), railOwner)) {
                return false;
            }
            if (!sharedEndpoint) {
                ExpectedRoadSurface designSurface = lookupExpectedSurface(result, designBed);
                if (designSurface != null && designSurface.isCarriageway()) {
                    return false;
                }
            }
            return hasValidSupportIfKnown(result, candidateBed, solidCells, supportCache);
        }
        if (solidCells != null) {
            return solidCells.contains(candidateBed.asLong());
        }
        if (result != null && result.placementRecords != null && !result.placementRecords.isEmpty()) {
            BlockRecord bedRecord = result.placementRecords.get(candidateBed);
            if (bedRecord == null || bedRecord.newBlockId == null) {
                return false;
            }
            if (RoadRailShapeResolver.isRailBlockId(bedRecord.newBlockId)) {
                return false;
            }
            Map<String, RoadRailConnectivityValidator.SupportKind> cache =
                supportCache != null ? supportCache : new HashMap<>(4);
            return RoadRailConnectivityValidator.classifySupport(bedRecord.newBlockId, cache)
                == RoadRailConnectivityValidator.SupportKind.SOLID;
        }
        return false;
    }

    private static boolean isBedOwnerCompatible(
            RoadGenerationResult result,
            BlockPos candidateBed,
            String bedOwner,
            String railOwner) {
        boolean hasBedOwner = bedOwner != null && !bedOwner.isBlank();
        boolean hasRailOwner = railOwner != null && !railOwner.isBlank();
        if (hasRailOwner) {
            if (hasBedOwner) {
                if (railOwner.equals(bedOwner)) {
                    return true;
                }
                return result.sameTopologyScope != null
                    && result.sameTopologyScope.sharesLocalAtGradeScope(candidateBed, railOwner, bedOwner);
            }
            // Junction plaza carriageway surface (blank roadId): verify participant membership if recorded.
            Set<String> plazaParticipants = result.junctionPlazaParticipantEdges != null
                ? result.junctionPlazaParticipantEdges.get(candidateBed)
                : null;
            if (plazaParticipants == null || plazaParticipants.isEmpty()) {
                return true;
            }
            if (plazaParticipants.contains(railOwner)) {
                return true;
            }
            if (result.sameTopologyScope != null) {
                for (String p : plazaParticipants) {
                    if (result.sameTopologyScope.sharesLocalAtGradeScope(candidateBed, railOwner, p)) {
                        return true;
                    }
                }
            }
            return false;
        }
        // Unattributed rail run may NOT Y±1-borrow an explicitly owned road's carriageway bed
        // whenever edge attribution is active on this result (expectedRailRunEdgeIds non-empty).
        if (!hasBedOwner) {
            return true;
        }
        return result.expectedRailRunEdgeIds == null || result.expectedRailRunEdgeIds.isEmpty();
    }

    private static boolean hasValidSupportIfKnown(
            RoadGenerationResult result,
            BlockPos bedPos,
            Set<Long> solidCells,
            Map<String, RoadRailConnectivityValidator.SupportKind> supportCache) {
        if (solidCells != null) {
            if (solidCells.contains(bedPos.asLong())) {
                return true;
            }
            return result == null
                || result.placementRecords == null
                || !result.placementRecords.containsKey(bedPos);
        }
        if (result == null || result.placementRecords == null || result.placementRecords.isEmpty()) {
            return true;
        }
        BlockRecord bedRecord = result.placementRecords.get(bedPos);
        if (bedRecord == null || bedRecord.newBlockId == null) {
            return true;
        }
        if (RoadRailShapeResolver.isRailBlockId(bedRecord.newBlockId)) {
            return false;
        }
        Map<String, RoadRailConnectivityValidator.SupportKind> cache =
            supportCache != null ? supportCache : new HashMap<>(4);
        return RoadRailConnectivityValidator.classifySupport(bedRecord.newBlockId, cache)
            == RoadRailConnectivityValidator.SupportKind.SOLID;
    }

    private static ExpectedRoadSurface lookupExpectedSurface(RoadGenerationResult result, BlockPos pos) {
        ExpectedRoadSurface direct = result.expectedRoadSurfaces.get(pos);
        return direct != null ? direct : result.expectedRoadSurfaces.get(pos.toImmutable());
    }

    private static boolean sameColumn(BlockPos a, BlockPos b) {
        return a != null && b != null && a.getX() == b.getX() && a.getZ() == b.getZ();
    }

    private static long packColumn(int x, int z) {
        return (((long) x) << 32) | (z & 0xffffffffL);
    }
}
