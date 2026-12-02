package com.plot.plugin.road.pipeline.marking;

import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * 装饰性铁路交汇的轻量连通校验。
 * <ul>
 *   <li>孤立轨格：无四邻占用</li>
 *   <li>轨向不连续：邻格存在但 shape 未双向伸出（含高差/ascending）</li>
 *   <li>已确认缺支撑：生成记录中下方为空气/流体/植物/铁轨等非法道床</li>
 *   <li>支撑信息不足：生成记录未覆盖下方格（世界可能已有实体）</li>
 *   <li>连通分量与短缺口：局部正确但整条运行线断裂</li>
 * </ul>
 */
public final class RoadRailConnectivityValidator {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadRailConnectivity");

    private RoadRailConnectivityValidator() {
    }

    public record Report(
            int railCount,
            int orphanRails,
            int shapeDiscontinuities,
            int unsupportedRails,
            int supportUnknownRails,
            int componentCount,
            int shortGaps,
            int runBreaks,
            int expectedRunBreaks) {
        /**
         * RLD06: shortGaps/runBreaks are geometric diagnostics only — user-closed RAIL gaps
         * must not block as design breaks. expectedRunBreaks remain authoritative.
         */
        public boolean hasIssues() {
            return orphanRails > 0
                || shapeDiscontinuities > 0
                || unsupportedRails > 0
                || expectedRunBreaks > 0;
        }

        public boolean hasGeometricGapAdvisory() {
            return shortGaps > 0 || runBreaks > 0;
        }
    }

    public static Report validate(RoadGenerationResult result) {
        if (result == null) {
            return new Report(0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        boolean hasExpected = result.expectedRailRuns != null && !result.expectedRailRuns.isEmpty();
        // RLC03: empty placement with expected rails is still a failure.
        if (result.placementRecords.isEmpty()) {
            int expectedBreaks = hasExpected ? countMissingExpectedRuns(result) : 0;
            result.railExpectedRunBreakCount = expectedBreaks;
            Report empty = new Report(0, 0, 0, 0, 0, 0, 0, 0, expectedBreaks);
            if (empty.hasIssues()) {
                LOGGER.warn("铁路连通校验：无放置记录，但有 {} 条预期铁路区间未落地", expectedBreaks);
            }
            return empty;
        }
        Map<BlockPos, String> rails = new HashMap<>();
        Set<Long> solidCells = new HashSet<>();
        Set<Long> airCells = new HashSet<>();
        Set<Long> unknownSupportCells = new HashSet<>();
        Set<Long> knownCells = new HashSet<>();
        Map<String, SupportKind> supportCache = new HashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record == null || record.newBlockId == null) {
                continue;
            }
            BlockPos pos = entry.getKey();
            long key = RoadRailPlacementPass.cellKey(pos.getX(), pos.getY(), pos.getZ());
            knownCells.add(key);
            if (RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                rails.put(pos, record.newBlockId);
            } else {
                SupportKind kind = classifySupport(record.newBlockId, supportCache);
                if (kind == SupportKind.SOLID) {
                    solidCells.add(key);
                } else if (kind == SupportKind.NON_SUPPORT) {
                    airCells.add(key);
                } else {
                    unknownSupportCells.add(key);
                }
            }
        }
        if (rails.isEmpty()) {
            int expectedBreaks = hasExpected ? countMissingExpectedRuns(result) : 0;
            result.railBlockCount = 0;
            result.railExpectedRunBreakCount = expectedBreaks;
            Report emptyRails = new Report(0, 0, 0, 0, 0, 0, 0, 0, expectedBreaks);
            if (emptyRails.hasIssues()) {
                LOGGER.warn("铁路连通校验：预期铁路区间 {} 条全部未生成铁轨", expectedBreaks);
            }
            return emptyRails;
        }

        Set<Long> railCells = new HashSet<>();
        for (BlockPos pos : rails.keySet()) {
            railCells.add(RoadRailPlacementPass.cellKey(pos.getX(), pos.getY(), pos.getZ()));
        }

        int orphans = 0;
        int discontinuities = 0;
        int unsupported = 0;
        int supportUnknown = 0;
        Set<Long> countedDiscontinuityEdges = new HashSet<>();
        // FVB06: when design runs exist, only designed adjacencies count as required connections.
        Set<Long> designedEdges = hasExpected ? buildDesignedEdges(result.expectedRailRuns) : Set.of();

        for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
            BlockPos pos = entry.getKey();
            String shapeSpec = entry.getValue();
            var neighbors = RoadRailPlacementPass.neighborsAt(pos, railCells);
            int degree = count(neighbors.north()) + count(neighbors.south())
                + count(neighbors.east()) + count(neighbors.west());
            if (degree == 0 && rails.size() > 1) {
                orphans++;
            }

            discontinuities += countShapeBreak(
                pos, shapeSpec, neighbors, rails, countedDiscontinuityEdges, designedEdges, hasExpected);

            long supportKey = RoadRailPlacementPass.cellKey(pos.getX(), pos.getY() - 1, pos.getZ());
            // RL03: another rail under this rail is not a legal bed.
            if (solidCells.contains(supportKey)) {
                continue;
            }
            if (airCells.contains(supportKey) || railCells.contains(supportKey)) {
                unsupported++;
            } else if (!knownCells.contains(supportKey) || unknownSupportCells.contains(supportKey)) {
                supportUnknown++;
            } else {
                unsupported++;
            }
        }

        // RLC07: one component assignment shared by stats and expected-run checks.
        Map<BlockPos, Integer> componentIds = assignComponentIds(rails);
        int components = componentIds.values().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
        int shortGaps = countFacingGaps(rails, 1, 1);
        int runBreaks = countFacingGaps(rails, 2, 8);
        int expectedRunBreaks = countExpectedRunBreaks(result, rails, componentIds);

        result.railOrphanCount = orphans;
        result.railShapeDiscontinuityCount = discontinuities;
        result.railUnsupportedCount = unsupported;
        result.railSupportUnknownCount = supportUnknown;
        result.railBlockCount = rails.size();
        result.railComponentCount = components;
        result.railShortGapCount = shortGaps;
        result.railRunBreakCount = runBreaks;
        result.railExpectedRunBreakCount = expectedRunBreaks;

        Report report = new Report(
            rails.size(), orphans, discontinuities, unsupported, supportUnknown,
            components, shortGaps, runBreaks, expectedRunBreaks);
        if (report.hasIssues() || supportUnknown > 0 || components > 1) {
            LOGGER.warn(
                "铁路连通校验：{} 格铁轨，孤立 {}，轨向不连续 {}，确认缺支撑 {}，支撑未知 {}，连通分量 {}，短缺口 {}，运行断轨 {}，预期区间断轨 {}（装饰性交汇）",
                report.railCount(),
                report.orphanRails(),
                report.shapeDiscontinuities(),
                report.unsupportedRails(),
                report.supportUnknownRails(),
                report.componentCount(),
                report.shortGaps(),
                report.runBreaks(),
                report.expectedRunBreaks());
        }
        return report;
    }

    private static int countMissingExpectedRuns(RoadGenerationResult result) {
        int breaks = 0;
        for (java.util.List<BlockPos> run : result.expectedRailRuns) {
            if (run != null && !run.isEmpty()) {
                breaks++;
            }
        }
        return breaks;
    }

    /** RLC03/RLC07: occupancy + shared component membership for each design run. */
    private static int countExpectedRunBreaks(
            RoadGenerationResult result,
            Map<BlockPos, String> rails,
            Map<BlockPos, Integer> componentIds) {
        if (result == null || result.expectedRailRuns == null || result.expectedRailRuns.isEmpty()) {
            return 0;
        }
        int breaks = 0;
        for (java.util.List<BlockPos> run : result.expectedRailRuns) {
            if (run == null || run.isEmpty()) {
                continue;
            }
            if (!isRunIntact(run, rails, componentIds)) {
                breaks++;
            }
        }
        return breaks;
    }

    /**
     * RLD01/RLD02: every design cell must land (Y±1 allowed for authorized bed remap);
     * consecutive design cells must be mutually connected, including loop closure.
     */
    private static boolean isRunIntact(
            java.util.List<BlockPos> run,
            Map<BlockPos, String> rails,
            Map<BlockPos, Integer> componentIds) {
        if (run == null || run.isEmpty()) {
            return true;
        }
        java.util.List<BlockPos> resolved = new java.util.ArrayList<>(run.size());
        for (BlockPos pos : run) {
            BlockPos landed = resolvePresentRail(pos, rails);
            if (landed == null) {
                return false;
            }
            resolved.add(landed);
        }
        // Design start/end (not surviving subset) must share one component.
        Integer startId = componentIds.get(resolved.getFirst());
        Integer endId = componentIds.get(resolved.getLast());
        if (startId == null || endId == null || !startId.equals(endId)) {
            return false;
        }
        for (int i = 1; i < resolved.size(); i++) {
            if (!adjacentMutuallyConnected(resolved.get(i - 1), resolved.get(i), rails)) {
                return false;
            }
        }
        // Closed design run: last cell must reconnect to first (not merely local degree≥2).
        if (run.size() > 2
                && sameColumn(run.getFirst(), run.getLast())
                && distinctColumns(run) > 1) {
            return adjacentMutuallyConnected(resolved.getLast(), resolved.getFirst(), rails);
        }
        return true;
    }

    private static boolean sameColumn(BlockPos a, BlockPos b) {
        return a != null && b != null && a.getX() == b.getX() && a.getZ() == b.getZ();
    }

    private static boolean adjacentMutuallyConnected(
            BlockPos a, BlockPos b, Map<BlockPos, String> rails) {
        if (a == null || b == null || a.equals(b)) {
            return a != null && a.equals(b);
        }
        int dx = b.getX() - a.getX();
        int dy = b.getY() - a.getY();
        int dz = b.getZ() - a.getZ();
        if (Math.abs(dx) + Math.abs(dz) != 1 || Math.abs(dy) > 1) {
            return false;
        }
        RoadRailShapeResolver.Cardinal dir;
        if (dx == 1) {
            dir = RoadRailShapeResolver.Cardinal.EAST;
        } else if (dx == -1) {
            dir = RoadRailShapeResolver.Cardinal.WEST;
        } else if (dz == 1) {
            dir = RoadRailShapeResolver.Cardinal.SOUTH;
        } else {
            dir = RoadRailShapeResolver.Cardinal.NORTH;
        }
        String shapeA = rails.get(a);
        String shapeB = rails.get(b);
        return shapeA != null
            && shapeB != null
            && RoadRailShapeResolver.mutuallyConnected(shapeA, dir, shapeB, dy);
    }

    private static int distinctColumns(java.util.List<BlockPos> run) {
        Set<Long> cols = new HashSet<>();
        for (BlockPos pos : run) {
            cols.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
        return cols.size();
    }

    private static Map<BlockPos, Integer> assignComponentIds(Map<BlockPos, String> rails) {
        Map<BlockPos, Integer> ids = new HashMap<>();
        int nextId = 0;
        for (BlockPos start : rails.keySet()) {
            if (ids.containsKey(start)) {
                continue;
            }
            Queue<BlockPos> queue = new ArrayDeque<>();
            queue.add(start);
            ids.put(start, nextId);
            while (!queue.isEmpty()) {
                BlockPos pos = queue.poll();
                String shape = rails.get(pos);
                for (RoadRailShapeResolver.Cardinal dir : RoadRailShapeResolver.Cardinal.values()) {
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos next = neighbor(pos, dir, dy);
                        if (ids.containsKey(next) || !rails.containsKey(next)) {
                            continue;
                        }
                        String other = rails.get(next);
                        if (other == null
                                || !RoadRailShapeResolver.mutuallyConnected(shape, dir, other, dy)) {
                            continue;
                        }
                        ids.put(next, nextId);
                        queue.add(next);
                    }
                }
            }
            nextId++;
        }
        return ids;
    }

    private static BlockPos resolvePresentRail(BlockPos pos, Map<BlockPos, String> rails) {
        if (pos == null) {
            return null;
        }
        if (rails.containsKey(pos)) {
            return pos;
        }
        BlockPos up = new BlockPos(pos.getX(), pos.getY() + 1, pos.getZ());
        if (rails.containsKey(up)) {
            return up;
        }
        BlockPos down = new BlockPos(pos.getX(), pos.getY() - 1, pos.getZ());
        return rails.containsKey(down) ? down : null;
    }

    /** RL02: BFS over mutually-connected rail neighbors. */
    private static int countConnectedComponents(Map<BlockPos, String> rails) {
        Set<BlockPos> remaining = new HashSet<>(rails.keySet());
        int components = 0;
        while (!remaining.isEmpty()) {
            components++;
            BlockPos start = remaining.iterator().next();
            Queue<BlockPos> queue = new ArrayDeque<>();
            queue.add(start);
            remaining.remove(start);
            while (!queue.isEmpty()) {
                BlockPos pos = queue.poll();
                String shape = rails.get(pos);
                for (RoadRailShapeResolver.Cardinal dir : RoadRailShapeResolver.Cardinal.values()) {
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos next = neighbor(pos, dir, dy);
                        if (!remaining.contains(next)) {
                            continue;
                        }
                        String other = rails.get(next);
                        if (other == null) {
                            continue;
                        }
                        if (!RoadRailShapeResolver.mutuallyConnected(shape, dir, other, dy)) {
                            continue;
                        }
                        remaining.remove(next);
                        queue.add(next);
                    }
                }
            }
        }
        return components;
    }

    /**
     * Detect facing rail ends separated by {@code [minEmpty, maxEmpty]} empty orthogonal cells.
     * Independent designed lines (larger separation) are ignored.
     */
    private static int countFacingGaps(Map<BlockPos, String> rails, int minEmpty, int maxEmpty) {
        Set<Long> counted = new HashSet<>();
        int gaps = 0;
        for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
            BlockPos pos = entry.getKey();
            String shape = entry.getValue();
            for (RoadRailShapeResolver.Cardinal dir : RoadRailShapeResolver.Cardinal.values()) {
                if (!RoadRailShapeResolver.connectsToward(shape, dir)) {
                    continue;
                }
                boolean hasNeighbor = false;
                for (int dy = -1; dy <= 1; dy++) {
                    if (rails.containsKey(neighbor(pos, dir, dy))) {
                        hasNeighbor = true;
                        break;
                    }
                }
                if (hasNeighbor) {
                    continue;
                }
                for (int empty = minEmpty; empty <= maxEmpty; empty++) {
                    BlockPos probe = pos;
                    boolean blocked = false;
                    for (int step = 0; step < empty; step++) {
                        probe = neighbor(probe, dir, 0);
                        if (rails.containsKey(probe)
                                || rails.containsKey(neighbor(probe, dir, 1))
                                || rails.containsKey(neighbor(probe, dir, -1))) {
                            blocked = true;
                            break;
                        }
                    }
                    if (blocked) {
                        break;
                    }
                    boolean matched = false;
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos beyond = neighbor(probe, dir, dy);
                        String other = rails.get(beyond);
                        if (other == null) {
                            continue;
                        }
                        if (!RoadRailShapeResolver.connectsToward(other, dir.opposite())) {
                            continue;
                        }
                        long edge = edgeKey(pos, beyond);
                        if (counted.add(edge)) {
                            gaps++;
                        }
                        matched = true;
                        break;
                    }
                    if (matched) {
                        break;
                    }
                }
            }
        }
        return gaps;
    }

    private static BlockPos neighbor(BlockPos pos, RoadRailShapeResolver.Cardinal dir, int dy) {
        return switch (dir) {
            case NORTH -> new BlockPos(pos.getX(), pos.getY() + dy, pos.getZ() - 1);
            case SOUTH -> new BlockPos(pos.getX(), pos.getY() + dy, pos.getZ() + 1);
            case EAST -> new BlockPos(pos.getX() + 1, pos.getY() + dy, pos.getZ());
            case WEST -> new BlockPos(pos.getX() - 1, pos.getY() + dy, pos.getZ());
        };
    }

    private static int countShapeBreak(
            BlockPos pos,
            String shapeSpec,
            RoadRailShapeResolver.RailNeighbors neighbors,
            Map<BlockPos, String> rails,
            Set<Long> countedEdges,
            Set<Long> designedEdges,
            boolean restrictToDesign) {
        int breaks = 0;
        breaks += checkPair(
            pos, shapeSpec, neighbors.north(), 0, -1, neighbors.northDeltaY(),
            RoadRailShapeResolver.Cardinal.NORTH, rails, countedEdges, designedEdges, restrictToDesign);
        breaks += checkPair(
            pos, shapeSpec, neighbors.south(), 0, 1, neighbors.southDeltaY(),
            RoadRailShapeResolver.Cardinal.SOUTH, rails, countedEdges, designedEdges, restrictToDesign);
        breaks += checkPair(
            pos, shapeSpec, neighbors.east(), 1, 0, neighbors.eastDeltaY(),
            RoadRailShapeResolver.Cardinal.EAST, rails, countedEdges, designedEdges, restrictToDesign);
        breaks += checkPair(
            pos, shapeSpec, neighbors.west(), -1, 0, neighbors.westDeltaY(),
            RoadRailShapeResolver.Cardinal.WEST, rails, countedEdges, designedEdges, restrictToDesign);
        return breaks;
    }

    private static int checkPair(
            BlockPos pos,
            String shapeSpec,
            boolean present,
            int dx,
            int dz,
            int deltaY,
            RoadRailShapeResolver.Cardinal dir,
            Map<BlockPos, String> rails,
            Set<Long> countedEdges,
            Set<Long> designedEdges,
            boolean restrictToDesign) {
        if (!present) {
            return 0;
        }
        BlockPos other = new BlockPos(pos.getX() + dx, pos.getY() + deltaY, pos.getZ() + dz);
        String otherSpec = rails.get(other);
        int resolvedDelta = deltaY;
        if (otherSpec == null) {
            BlockPos up = new BlockPos(pos.getX() + dx, pos.getY() + 1, pos.getZ() + dz);
            BlockPos down = new BlockPos(pos.getX() + dx, pos.getY() - 1, pos.getZ() + dz);
            if (rails.containsKey(up)) {
                other = up;
                otherSpec = rails.get(up);
                resolvedDelta = 1;
            } else if (rails.containsKey(down)) {
                other = down;
                otherSpec = rails.get(down);
                resolvedDelta = -1;
            } else {
                return 0;
            }
        }
        long edge = edgeKey(pos, other);
        if (restrictToDesign && (designedEdges == null || !designedEdges.contains(edge))) {
            // Parallel tracks may touch spatially without a design connection.
            return 0;
        }
        if (!countedEdges.add(edge)) {
            return 0;
        }
        if (RoadRailShapeResolver.mutuallyConnected(shapeSpec, dir, otherSpec, resolvedDelta)) {
            return 0;
        }
        return 1;
    }

    static Set<Long> buildDesignedEdges(java.util.List<java.util.List<BlockPos>> expectedRuns) {
        Set<Long> edges = new HashSet<>();
        if (expectedRuns == null) {
            return edges;
        }
        for (java.util.List<BlockPos> run : expectedRuns) {
            if (run == null || run.size() < 2) {
                continue;
            }
            for (int i = 0; i < run.size() - 1; i++) {
                BlockPos a = run.get(i);
                BlockPos b = run.get(i + 1);
                if (a == null || b == null) {
                    continue;
                }
                edges.add(edgeKey(a, b));
            }
            // Closed loops often repeat first as last; if not, still no forced wrap here —
            // isRunIntact handles loop closure separately.
            BlockPos first = run.getFirst();
            BlockPos last = run.getLast();
            if (first != null && last != null && first.equals(last) && run.size() > 2) {
                // already covered by consecutive pairs including duplicate end
            }
        }
        return edges;
    }

    private static long edgeKey(BlockPos a, BlockPos b) {
        long ka = RoadRailPlacementPass.cellKey(a.getX(), a.getY(), a.getZ());
        long kb = RoadRailPlacementPass.cellKey(b.getX(), b.getY(), b.getZ());
        return ka < kb ? (ka * 31) ^ kb : (kb * 31) ^ ka;
    }

    private static int count(boolean flag) {
        return flag ? 1 : 0;
    }

    enum SupportKind {
        SOLID,
        NON_SUPPORT,
        UNKNOWN
    }

    /**
     * FVB05: classify rail-bed support using BlockState when possible.
     * Unknown / unresolved blocks are UNKNOWN (not silently solid).
     */
    static SupportKind classifySupport(String blockIdOrSpec, Map<String, SupportKind> cache) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank()) {
            return SupportKind.NON_SUPPORT;
        }
        String cacheKey = blockIdOrSpec.trim().toLowerCase(Locale.ROOT);
        if (cache != null) {
            SupportKind cached = cache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        SupportKind kind = classifySupportUncached(blockIdOrSpec);
        if (cache != null) {
            cache.put(cacheKey, kind);
        }
        return kind;
    }

    private static volatile Boolean minecraftBootstrapped;

    private static boolean isMinecraftBootstrapped() {
        Boolean cached = minecraftBootstrapped;
        if (cached != null) {
            return cached;
        }
        try {
            net.minecraft.registry.Registries.BLOCK.getIds();
            minecraftBootstrapped = Boolean.TRUE;
            return true;
        } catch (Throwable ignored) {
            minecraftBootstrapped = Boolean.FALSE;
            return false;
        }
    }

    private static SupportKind classifySupportUncached(String blockIdOrSpec) {
        if (isNonSupportMaterial(blockIdOrSpec)) {
            return SupportKind.NON_SUPPORT;
        }
        BlockSpec spec = BlockSpec.parse(blockIdOrSpec);
        String type = spec.property("type");
        // Bottom slabs never provide a full top face for rails.
        if (type != null && type.equalsIgnoreCase("bottom") && spec.blockId().contains("slab")) {
            return SupportKind.NON_SUPPORT;
        }
        if (type != null && type.equalsIgnoreCase("top") && spec.blockId().contains("slab")) {
            return SupportKind.SOLID;
        }
        // Unit tests run without Bootstrap — keep blacklist-complement SOLID, but never invent
        // support for unknown custom ids outside minecraft/ when BlockState is unavailable.
        if (!isMinecraftBootstrapped()) {
            String id = spec.blockId().toLowerCase(Locale.ROOT);
            if (id.startsWith("minecraft:")) {
                return SupportKind.SOLID;
            }
            return SupportKind.UNKNOWN;
        }
        try {
            String id = spec.blockId();
            int colon = id.indexOf(':');
            String namespace = colon > 0 ? id.substring(0, colon) : "minecraft";
            String path = colon > 0 ? id.substring(colon + 1) : id;
            net.minecraft.util.Identifier identifier = net.minecraft.util.Identifier.of(namespace, path);
            if (!net.minecraft.registry.Registries.BLOCK.containsId(identifier)) {
                return SupportKind.UNKNOWN;
            }
            net.minecraft.block.Block block = net.minecraft.registry.Registries.BLOCK.get(identifier);
            net.minecraft.block.BlockState state = block.getDefaultState();
            for (var property : state.getProperties()) {
                String value = spec.property(property.getName());
                if (value == null) {
                    continue;
                }
                state = applyProperty(state, property, value);
            }
            net.minecraft.util.shape.VoxelShape shape = state.getCollisionShape(
                net.minecraft.world.EmptyBlockView.INSTANCE, BlockPos.ORIGIN);
            if (net.minecraft.block.Block.isFaceFullSquare(shape, net.minecraft.util.math.Direction.UP)
                    || net.minecraft.block.Block.isShapeFullCube(shape)) {
                return SupportKind.SOLID;
            }
            return SupportKind.NON_SUPPORT;
        } catch (Throwable ex) {
            return SupportKind.UNKNOWN;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static net.minecraft.block.BlockState applyProperty(
            net.minecraft.block.BlockState state,
            net.minecraft.state.property.Property property,
            String value) {
        if (state == null || property == null || value == null || value.isBlank()) {
            return state;
        }
        var parsed = property.parse(value);
        if (parsed.isEmpty()) {
            return state;
        }
        return state.with(property, (Comparable) parsed.get());
    }

    /**
     * RLA05: non-support materials for rail beds.
     * Prefer exact ids / attachment fluff over substring traps that reject grass_block / snow_block.
     */
    static boolean isNonSupportMaterial(String blockIdOrSpec) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank()) {
            return true;
        }
        String id = BlockSpec.parse(blockIdOrSpec).blockId().toLowerCase(Locale.ROOT);
        if (id.equals("minecraft:air")
                || id.equals("minecraft:cave_air")
                || id.equals("minecraft:void_air")
                || id.equals("minecraft:water")
                || id.equals("minecraft:lava")
                || id.equals("minecraft:bubble_column")
                || id.equals("minecraft:powder_snow")
                || id.equals("minecraft:snow")
                || id.equals("minecraft:short_grass")
                || id.equals("minecraft:tall_grass")
                || id.equals("minecraft:fern")
                || id.equals("minecraft:large_fern")
                || id.equals("minecraft:dead_bush")
                || id.equals("minecraft:seagrass")
                || id.equals("minecraft:tall_seagrass")
                || id.equals("minecraft:kelp")
                || id.equals("minecraft:kelp_plant")
                || id.equals("minecraft:ladder")
                || id.equals("minecraft:vine")
                || id.equals("minecraft:scaffolding")
                || id.equals("minecraft:torch")
                || id.equals("minecraft:wall_torch")
                || id.equals("minecraft:soul_torch")
                || id.equals("minecraft:soul_wall_torch")
                || id.equals("minecraft:redstone_torch")
                || id.equals("minecraft:redstone_wall_torch")) {
            return true;
        }
        return id.endsWith("_carpet")
            || id.endsWith("_sapling")
            || id.endsWith("_button")
            || id.endsWith("_pressure_plate")
            || id.endsWith("_sign")
            || id.endsWith("_banner")
            || id.endsWith("_candle")
            || id.contains("flower")
            || (id.contains("mushroom") && !id.endsWith("_mushroom_block"))
            || RoadRailShapeResolver.isRailBlockId(id);
    }
}
